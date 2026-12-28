package io.pokerplatform.nn;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;

/**
 * Decoupled Actor-Critic Multi-Layer Perceptron with self-describing feature metadata (v3 format).
 *
 * <h2>Architecture</h2>
 * <ul>
 *   <li><b>Two Independent MLP Towers:</b> Both the policy network (Actor, {@code outDim = actionDim})
 *       and value baseline (Critic, {@code outDim = 1}) use a 2-hidden-layer architecture
 *       ({@code inputDim -> hidden1 -> hidden2 -> outDim}) with LeakyReLU activations
 *       (negative slope {@value #LEAKY_SLOPE}). Decoupling prevents value-loss gradients from
 *       destabilizing policy logits. (Legacy v1 checkpoints with {@code sharedCritic = true} remain
 *       supported for inference.)</li>
 *   <li><b>Optimization:</b> Uses Adam with decoupled L2 weight decay, separate Actor/Critic learning
 *       rate scales, global L2 gradient norm clipping, optional entropy regularization, and an
 *       optional KL-divergence anchor against a reference checkpoint to prevent policy collapse.</li>
 *   <li><b>Supervised Imitation Mode:</b> Weights actions by rarity ({@value #SUPERVISED_ADV_FOLD} for fold,
 *       {@value #SUPERVISED_ADV_PASSIVE} for check/call, {@value #SUPERVISED_ADV_AGGRO} for bets/raises)
 *       so infrequent aggressive actions are not drowned out by common folds.</li>
 * </ul>
 */
public final class ActorCriticNetwork {
    private static final float LEAKY_SLOPE = 0.05f;
    private static final float MIN_TEMPERATURE = 0.1f;
    private static final float MIN_GRAD_CLIP = 0.1f;
    private static final int FALLBACK_ACTION = 1;

    private static final float VALUE_ERR_CLIP = 5.0f;
    private static final float ADVANTAGE_CLIP = 5.0f;
    private static final float SUPERVISED_ADV_FOLD = 0.35f;
    private static final float SUPERVISED_ADV_PASSIVE = 1.5f;
    private static final float SUPERVISED_ADV_AGGRO = 2.0f;

    private static final float LOG_EPS = 1e-7f;
    private static final float KL_PROB_EPS = 1e-6f;
    private static final double XAVIER_OUT_SCALE = 0.5;

    private static final float ADAM_BETA1 = 0.9f;
    private static final float ADAM_BETA2 = 0.999f;
    private static final float ADAM_EPS = 1e-8f;

    public final int inputDim;
    public final int hidden1;
    public final int hidden2;
    public final int actionDim;
    public final boolean sharedCritic;
    public final boolean allowDeepAllIn;
    public final List<String> featureNames;

    private final MlpTower actor;
    private final MlpTower critic;

    public record ForwardPass(
            float[] x,
            float[] z1, float[] a1, float[] z2, float[] a2,
            float[] cz1, float[] ca1, float[] cz2, float[] ca2,
            float[] probs,
            float value,
            boolean[] mask
    ) {
    }

    public record TrainingStep(
            ForwardPass forward,
            int chosenAction,
            float rewardReturn
    ) {
    }

    public record LossMetrics(float policyLoss, float valueLoss, float entropy) {
    }

    public ActorCriticNetwork(int inputDim, int hidden1, int hidden2, int actionDim, long seed) {
        this(
                FeatureExtractor.CURRENT_FEATURES.subList(
                        0, Math.max(1, Math.min(FeatureExtractor.CURRENT_FEATURES.size(), inputDim))
                ),
                hidden1, hidden2, actionDim, false, seed
        );
    }

    public ActorCriticNetwork(
            List<String> featureNames,
            int hidden1,
            int hidden2,
            int actionDim,
            boolean allowDeepAllIn,
            long seed
    ) {
        this.featureNames = Collections.unmodifiableList(new ArrayList<>(featureNames));
        this.inputDim = this.featureNames.size();
        this.hidden1 = hidden1;
        this.hidden2 = hidden2;
        this.actionDim = actionDim;
        this.sharedCritic = false;
        this.allowDeepAllIn = allowDeepAllIn;

        Random rng = new Random(seed);
        this.actor = new MlpTower(inputDim, hidden1, hidden2, actionDim, rng);
        this.critic = new MlpTower(inputDim, hidden1, hidden2, 1, rng);
    }

    private ActorCriticNetwork(NetworkCodec.Snapshot s) {
        this.featureNames = Collections.unmodifiableList(new ArrayList<>(s.featureNames()));
        this.inputDim = this.featureNames.size();
        this.hidden1 = s.hidden1();
        this.hidden2 = s.hidden2();
        this.actionDim = s.actionDim();
        this.sharedCritic = s.sharedCritic();
        this.allowDeepAllIn = s.allowDeepAllIn();

        this.actor = new MlpTower(
                inputDim, hidden1, hidden2, actionDim,
                s.w1(), s.b1(), s.w2(), s.b2(), s.wPolicy(), s.bPolicy()
        );
        this.critic = new MlpTower(
                inputDim, hidden1, hidden2, 1,
                s.cw1(), s.cb1(), s.cw2(), s.cb2(), s.wValue(), s.bValue()
        );
    }

    public synchronized ActorCriticNetwork copySnapshot() {
        return new ActorCriticNetwork(toSnapshot());
    }

    public synchronized ForwardPass forward(float[] x, boolean[] mask, float temperature) {
        TowerPass actorPass = actor.forward(x);
        float[] probs = maskedSoftmax(actorPass.out(), mask, Math.max(MIN_TEMPERATURE, temperature));

        float[] cz1 = null, ca1 = null, cz2 = null, ca2 = null;
        float value;
        if (sharedCritic) {
            value = critic.bOut[0];
            for (int j = 0; j < hidden2; j++) {
                value += actorPass.a2()[j] * critic.wOut[j];
            }
        } else {
            TowerPass criticPass = critic.forward(x);
            cz1 = criticPass.z1();
            ca1 = criticPass.a1();
            cz2 = criticPass.z2();
            ca2 = criticPass.a2();
            value = criticPass.out()[0];
        }

        return new ForwardPass(
                x,
                actorPass.z1(), actorPass.a1(), actorPass.z2(), actorPass.a2(),
                cz1, ca1, cz2, ca2,
                probs, value, mask
        );
    }

    public static int sampleAction(float[] probs, boolean[] mask, Random rng) {
        double r = rng.nextDouble();
        double acc = 0.0;
        int lastLegal = FALLBACK_ACTION;
        for (int i = 0; i < probs.length; i++) {
            if (!mask[i]) continue;
            lastLegal = i;
            acc += probs[i];
            if (r <= acc) return i;
        }
        return lastLegal;
    }

    public synchronized LossMetrics trainSupervisedBatch(
            List<TrainingStep> batch,
            float lr,
            float entropyCoef,
            TrainingModels.OptimizerOptions opts
    ) {
        return trainInternal(batch, lr, entropyCoef, null, 0f, true,
                opts != null ? opts : TrainingModels.OptimizerOptions.defaults());
    }

    public synchronized LossMetrics trainActorCriticBatch(
            List<TrainingStep> batch,
            float lr,
            float entropyCoef,
            ActorCriticNetwork refAnchor,
            float klCoef,
            TrainingModels.OptimizerOptions opts
    ) {
        return trainInternal(batch, lr, entropyCoef, refAnchor, klCoef, false,
                opts != null ? opts : TrainingModels.OptimizerOptions.defaults());
    }

    public synchronized void save(Path path) throws IOException {
        NetworkCodec.save(path, toSnapshot());
    }

    public static ActorCriticNetwork load(Path path) throws IOException {
        return new ActorCriticNetwork(NetworkCodec.load(path));
    }

    private NetworkCodec.Snapshot toSnapshot() {
        return new NetworkCodec.Snapshot(
                featureNames, hidden1, hidden2, actionDim, sharedCritic, allowDeepAllIn,
                actor.w1, actor.b1, actor.w2, actor.b2, actor.wOut, actor.bOut,
                critic.w1, critic.b1, critic.w2, critic.b2, critic.wOut, critic.bOut
        );
    }

    private LossMetrics trainInternal(
            List<TrainingStep> batch,
            float lr,
            float entropyCoef,
            ActorCriticNetwork refAnchor,
            float klCoef,
            boolean supervisedMode,
            TrainingModels.OptimizerOptions opts
    ) {
        if (batch.isEmpty()) {
            return new LossMetrics(0f, 0f, 0f);
        }

        int n = batch.size();
        TowerGrad actorGrad = actor.newGradBuffer();
        TowerGrad criticGrad = critic.newGradBuffer();

        float totalPolicyLoss = 0f;
        float totalValueLoss = 0f;
        float totalEntropy = 0f;

        for (TrainingStep step : batch) {
            ForwardPass fp = step.forward();
            int act = step.chosenAction();
            float[] probs = fp.probs();
            boolean[] mask = fp.mask();

            float entropy = computeEntropy(probs, mask);
            totalEntropy += entropy;

            // Critic update
            float valErr = fp.value() - step.rewardReturn();
            totalValueLoss += 0.5f * valErr * valErr;
            float dVal = Math.max(-VALUE_ERR_CLIP, Math.min(VALUE_ERR_CLIP, valErr));

            criticGrad.gbOut[0] += dVal;
            float[] dca2 = new float[hidden2];
            for (int j = 0; j < hidden2; j++) {
                criticGrad.gwOut[j] += fp.ca2()[j] * dVal;
                dca2[j] = critic.wOut[j] * dVal;
            }
            critic.backpropHidden(fp.x(), fp.cz1(), fp.ca1(), fp.cz2(), dca2, criticGrad);

            // Actor update
            float advantage = supervisedMode
                    ? (act == 0 ? SUPERVISED_ADV_FOLD : (act == 1 ? SUPERVISED_ADV_PASSIVE : SUPERVISED_ADV_AGGRO))
                    : Math.max(-ADVANTAGE_CLIP, Math.min(ADVANTAGE_CLIP, step.rewardReturn() - fp.value()));
            float logP = (float) Math.log(Math.max(LOG_EPS, probs[act]));
            totalPolicyLoss += -logP * advantage;

            float[] refProbs = (refAnchor != null && klCoef > 0f)
                    ? refAnchor.forward(fp.x(), mask, 1.0f).probs()
                    : null;
            float[] dLogits = computePolicyLogitGradients(probs, mask, act, advantage, entropy, entropyCoef, refProbs, klCoef);

            float[] da2 = new float[hidden2];
            for (int k = 0; k < actionDim; k++) {
                float dl = dLogits[k];
                actorGrad.gbOut[k] += dl;
                for (int j = 0; j < hidden2; j++) {
                    actorGrad.gwOut[j * actionDim + k] += fp.a2()[j] * dl;
                    da2[j] += actor.wOut[j * actionDim + k] * dl;
                }
            }
            actor.backpropHidden(fp.x(), fp.z1(), fp.a1(), fp.z2(), da2, actorGrad);
        }

        float invN = 1.0f / n;
        float wd = Math.max(0f, opts.weightDecay());
        float policyWd = Math.max(0f, opts.policyWeightDecay());

        float actorLr = supervisedMode ? lr * opts.warmupLrMultiplier() : lr * opts.actorLrScale();
        actor.applyStep(
                actorGrad, invN, actorLr, wd, policyWd, policyWd,
                Math.max(MIN_GRAD_CLIP, opts.actorGradClip())
        );

        float criticLr = lr * opts.criticLrScale();
        critic.applyStep(
                criticGrad, invN, criticLr, wd, wd, 0f,
                Math.max(MIN_GRAD_CLIP, opts.criticGradClip())
        );

        return new LossMetrics(totalPolicyLoss / n, totalValueLoss / n, totalEntropy / n);
    }

    private float[] computePolicyLogitGradients(
            float[] probs, boolean[] mask, int act, float advantage,
            float entropy, float entropyCoef, float[] refProbs, float klCoef
    ) {
        float klSum = 0f;
        float[] logRatios = null;
        if (refProbs != null) {
            logRatios = new float[actionDim];
            for (int k = 0; k < actionDim; k++) {
                if (mask[k]) {
                    logRatios[k] = (float) Math.log(Math.max(KL_PROB_EPS, probs[k]) / Math.max(KL_PROB_EPS, refProbs[k]));
                    klSum += probs[k] * logRatios[k];
                }
            }
        }

        float[] dLogits = new float[actionDim];
        for (int k = 0; k < actionDim; k++) {
            if (!mask[k]) continue;
            float target = (k == act) ? 1f : 0f;
            float pgGrad = (probs[k] - target) * advantage;
            float entGrad = entropyCoef * probs[k] * ((float) Math.log(Math.max(LOG_EPS, probs[k])) + entropy);
            float klGrad = (refProbs != null) ? klCoef * probs[k] * (logRatios[k] - klSum) : 0f;
            dLogits[k] = pgGrad + entGrad + klGrad;
        }
        return dLogits;
    }

    private float computeEntropy(float[] probs, boolean[] mask) {
        float entropy = 0f;
        for (int k = 0; k < actionDim; k++) {
            if (mask[k] && probs[k] > LOG_EPS) {
                entropy -= probs[k] * (float) Math.log(probs[k]);
            }
        }
        return entropy;
    }

    private record TowerPass(float[] z1, float[] a1, float[] z2, float[] a2, float[] out) {
    }

    private record TowerGrad(
            float[] gw1,
            float[] gb1,
            float[] gw2,
            float[] gb2,
            float[] gwOut,
            float[] gbOut
    ) {
        TowerGrad(
                int w1Len,
                int b1Len,
                int w2Len,
                int b2Len,
                int wOutLen,
                int bOutLen
        ) {
            this(
                    new float[w1Len],
                    new float[b1Len],
                    new float[w2Len],
                    new float[b2Len],
                    new float[wOutLen],
                    new float[bOutLen]
            );
        }
    }

    /**
     * Reusable 2-hidden-layer MLP tower owning weights, biases, and Adam first/second moments.
     */
    private static final class MlpTower {
        final int inDim, h1, h2, outDim;
        final float[] w1, b1, w2, b2, wOut, bOut;
        final float[] mw1, vw1, mb1, vb1, mw2, vw2, mb2, vb2, mwOut, vwOut, mbOut, vbOut;
        int step = 0;

        MlpTower(int inDim, int h1, int h2, int outDim, Random rng) {
            this(
                    inDim, h1, h2, outDim,
                    new float[inDim * h1], new float[h1],
                    new float[h1 * h2], new float[h2],
                    new float[h2 * outDim], new float[outDim]
            );
            initHe(w1, inDim, rng);
            initHe(w2, h1, rng);
            initXavier(wOut, h2, outDim, rng);
        }

        MlpTower(
                int inDim, int h1, int h2, int outDim,
                float[] w1, float[] b1, float[] w2, float[] b2, float[] wOut, float[] bOut
        ) {
            this.inDim = inDim;
            this.h1 = h1;
            this.h2 = h2;
            this.outDim = outDim;

            this.w1 = w1.clone();
            this.b1 = b1.clone();
            this.w2 = w2.clone();
            this.b2 = b2.clone();
            this.wOut = wOut.clone();
            this.bOut = bOut.clone();

            this.mw1 = new float[this.w1.length];
            this.vw1 = new float[this.w1.length];
            this.mb1 = new float[this.b1.length];
            this.vb1 = new float[this.b1.length];
            this.mw2 = new float[this.w2.length];
            this.vw2 = new float[this.w2.length];
            this.mb2 = new float[this.b2.length];
            this.vb2 = new float[this.b2.length];
            this.mwOut = new float[this.wOut.length];
            this.vwOut = new float[this.wOut.length];
            this.mbOut = new float[this.bOut.length];
            this.vbOut = new float[this.bOut.length];
        }

        TowerPass forward(float[] x) {
            float[] z1 = new float[h1];
            float[] a1 = new float[h1];
            forwardHiddenLayer(x, w1, b1, inDim, h1, z1, a1);

            float[] z2 = new float[h2];
            float[] a2 = new float[h2];
            forwardHiddenLayer(a1, w2, b2, h1, h2, z2, a2);

            float[] out = new float[outDim];
            for (int k = 0; k < outDim; k++) {
                float sum = bOut[k];
                for (int j = 0; j < h2; j++) {
                    sum += a2[j] * wOut[j * outDim + k];
                }
                out[k] = sum;
            }
            return new TowerPass(z1, a1, z2, a2, out);
        }

        TowerGrad newGradBuffer() {
            return new TowerGrad(w1.length, b1.length, w2.length, b2.length, wOut.length, bOut.length);
        }

        void backpropHidden(float[] x, float[] z1, float[] a1, float[] z2, float[] da2, TowerGrad g) {
            float[] dz2 = new float[h2];
            for (int j = 0; j < h2; j++) {
                dz2[j] = da2[j] * (z2[j] > 0f ? 1f : LEAKY_SLOPE);
            }
            float[] da1 = new float[h1];
            for (int j = 0; j < h2; j++) {
                float d2 = dz2[j];
                g.gb2[j] += d2;
                for (int i = 0; i < h1; i++) {
                    g.gw2[i * h2 + j] += a1[i] * d2;
                    da1[i] += w2[i * h2 + j] * d2;
                }
            }
            float[] dz1 = new float[h1];
            for (int i = 0; i < h1; i++) {
                dz1[i] = da1[i] * (z1[i] > 0f ? 1f : LEAKY_SLOPE);
            }
            for (int j = 0; j < h1; j++) {
                float d1 = dz1[j];
                g.gb1[j] += d1;
                for (int i = 0; i < inDim; i++) {
                    g.gw1[i * h1 + j] += x[i] * d1;
                }
            }
        }

        void applyStep(
                TowerGrad g,
                float invN,
                float lr,
                float hiddenDecay,
                float outWeightDecay,
                float outBiasDecay,
                float maxGradNorm
        ) {
            scaleAndAddDecay(g.gw1, w1, invN, hiddenDecay);
            scale(g.gb1, invN);
            scaleAndAddDecay(g.gw2, w2, invN, hiddenDecay);
            scale(g.gb2, invN);
            scaleAndAddDecay(g.gwOut, wOut, invN, outWeightDecay);
            if (outBiasDecay > 0f) {
                scaleAndAddDecay(g.gbOut, bOut, invN, outBiasDecay);
            } else {
                scale(g.gbOut, invN);
            }
            clipGlobalNorm(maxGradNorm, g.gw1, g.gb1, g.gw2, g.gb2, g.gwOut, g.gbOut);

            step++;
            adamUpdate(w1, g.gw1, mw1, vw1, lr, step);
            adamUpdate(b1, g.gb1, mb1, vb1, lr, step);
            adamUpdate(w2, g.gw2, mw2, vw2, lr, step);
            adamUpdate(b2, g.gb2, mb2, vb2, lr, step);
            adamUpdate(wOut, g.gwOut, mwOut, vwOut, lr, step);
            adamUpdate(bOut, g.gbOut, mbOut, vbOut, lr, step);
        }
    }

    private static void forwardHiddenLayer(float[] in, float[] w, float[] b, int inD, int outD, float[] z, float[] a) {
        for (int j = 0; j < outD; j++) {
            float sum = b[j];
            for (int i = 0; i < inD; i++) {
                sum += in[i] * w[i * outD + j];
            }
            z[j] = sum;
            a[j] = sum > 0f ? sum : LEAKY_SLOPE * sum;
        }
    }

    private static float[] maskedSoftmax(float[] logits, boolean[] mask, float temp) {
        float max = Float.NEGATIVE_INFINITY;
        int legalCount = 0;
        for (int i = 0; i < logits.length; i++) {
            if (mask[i]) {
                legalCount++;
                if (logits[i] > max) max = logits[i];
            }
        }
        float[] probs = new float[logits.length];
        if (legalCount == 0) {
            probs[FALLBACK_ACTION] = 1f;
            return probs;
        }
        double sum = 0.0;
        for (int i = 0; i < logits.length; i++) {
            if (mask[i]) {
                double e = Math.exp((logits[i] - max) / temp);
                probs[i] = (float) e;
                sum += e;
            }
        }
        if (sum <= 0.0 || Double.isNaN(sum)) {
            float u = 1f / legalCount;
            for (int i = 0; i < probs.length; i++) probs[i] = mask[i] ? u : 0f;
            return probs;
        }
        for (int i = 0; i < probs.length; i++) {
            probs[i] = (float) (probs[i] / sum);
        }
        return probs;
    }

    private static void initHe(float[] w, int fanIn, Random rng) {
        double std = Math.sqrt(2.0 / fanIn);
        for (int i = 0; i < w.length; i++) w[i] = (float) (rng.nextGaussian() * std);
    }

    private static void initXavier(float[] w, int fanIn, int fanOut, Random rng) {
        double std = Math.sqrt(2.0 / (fanIn + fanOut)) * XAVIER_OUT_SCALE;
        for (int i = 0; i < w.length; i++) w[i] = (float) (rng.nextGaussian() * std);
    }

    private static void scale(float[] g, float factor) {
        for (int i = 0; i < g.length; i++) g[i] *= factor;
    }

    private static void scaleAndAddDecay(float[] g, float[] w, float factor, float decay) {
        for (int i = 0; i < g.length; i++) g[i] = g[i] * factor + decay * w[i];
    }

    private static void clipGlobalNorm(float maxNorm, float[]... arrays) {
        double sq = 0.0;
        for (float[] arr : arrays) for (float v : arr) sq += (double) v * v;
        double norm = Math.sqrt(sq);
        if (norm > maxNorm && norm > 0.0) {
            float scale = (float) (maxNorm / norm);
            for (float[] arr : arrays) for (int i = 0; i < arr.length; i++) arr[i] *= scale;
        }
    }

    private static void adamUpdate(float[] p, float[] g, float[] m, float[] v, float lr, int t) {
        float corr1 = 1f - (float) Math.pow(ADAM_BETA1, t);
        float corr2 = 1f - (float) Math.pow(ADAM_BETA2, t);
        for (int i = 0; i < p.length; i++) {
            m[i] = ADAM_BETA1 * m[i] + (1f - ADAM_BETA1) * g[i];
            v[i] = ADAM_BETA2 * v[i] + (1f - ADAM_BETA2) * g[i] * g[i];
            float mHat = m[i] / corr1;
            float vHat = v[i] / corr2;
            p[i] -= lr * mHat / ((float) Math.sqrt(vHat) + ADAM_EPS);
        }
    }
}