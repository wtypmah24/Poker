package io.pokerplatform.nn;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Раздельная Actor-Critic нейросеть с самоописываемым форматом весов (v3):
 * каждая модель хранит собственный список имён признаков и настройки, поэтому модели
 * любых поколений (v1, v2, v3, v4...) могут загружаться и играть одновременно.
 */
public final class ActorCriticNetwork {
    private static final int MAGIC = 0x504B4E4E; // "PKNN"
    private static final int FORMAT_VERSION = 3;
    private static final float LEAKY_SLOPE = 0.05f;

    public final int inputDim;
    public final int hidden1;
    public final int hidden2;
    public final int actionDim;
    public final boolean sharedCritic;
    public final boolean allowDeepAllIn;
    public final List<String> featureNames;

    private final float[] w1, b1, w2, b2, wPolicy, bPolicy;
    private final float[] mw1, vw1, mb1, vb1, mw2, vw2, mb2, vb2, mwP, vwP, mbP, vbP;

    private final float[] cw1, cb1, cw2, cb2, wValue, bValue;
    private final float[] mcw1, vcw1, mcb1, vcb1, mcw2, vcw2, mcb2, vcb2, mwV, vwV, mbV, vbV;

    private int actorStep = 0;
    private int criticStep = 0;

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
        this(FeatureExtractor.CURRENT_FEATURES, hidden1, hidden2, actionDim, false, seed);
    }

    public ActorCriticNetwork(
            List<String> featureNames,
            int hidden1,
            int hidden2,
            int actionDim,
            boolean allowDeepAllIn,
            long seed
    ) {
        this.featureNames = List.copyOf(featureNames);
        this.inputDim = this.featureNames.size();
        this.hidden1 = hidden1;
        this.hidden2 = hidden2;
        this.actionDim = actionDim;
        this.sharedCritic = false;
        this.allowDeepAllIn = allowDeepAllIn;

        this.w1 = new float[inputDim * hidden1];
        this.b1 = new float[hidden1];
        this.w2 = new float[hidden1 * hidden2];
        this.b2 = new float[hidden2];
        this.wPolicy = new float[hidden2 * actionDim];
        this.bPolicy = new float[actionDim];

        this.cw1 = new float[inputDim * hidden1];
        this.cb1 = new float[hidden1];
        this.cw2 = new float[hidden1 * hidden2];
        this.cb2 = new float[hidden2];
        this.wValue = new float[hidden2];
        this.bValue = new float[1];

        this.mw1 = new float[w1.length];
        this.vw1 = new float[w1.length];
        this.mb1 = new float[b1.length];
        this.vb1 = new float[b1.length];
        this.mw2 = new float[w2.length];
        this.vw2 = new float[w2.length];
        this.mb2 = new float[b2.length];
        this.vb2 = new float[b2.length];
        this.mwP = new float[wPolicy.length];
        this.vwP = new float[wPolicy.length];
        this.mbP = new float[bPolicy.length];
        this.vbP = new float[bPolicy.length];

        this.mcw1 = new float[cw1.length];
        this.vcw1 = new float[cw1.length];
        this.mcb1 = new float[cb1.length];
        this.vcb1 = new float[cb1.length];
        this.mcw2 = new float[cw2.length];
        this.vcw2 = new float[cw2.length];
        this.mcb2 = new float[cb2.length];
        this.vcb2 = new float[cb2.length];
        this.mwV = new float[wValue.length];
        this.vwV = new float[wValue.length];
        this.mbV = new float[1];
        this.vbV = new float[1];

        Random rng = new Random(seed);
        initHe(w1, inputDim, rng);
        initHe(w2, hidden1, rng);
        initXavier(wPolicy, hidden2, actionDim, rng);

        initHe(cw1, inputDim, rng);
        initHe(cw2, hidden1, rng);
        initXavier(wValue, hidden2, 1, rng);
    }

    private ActorCriticNetwork(
            List<String> featureNames, int hidden1, int hidden2, int actionDim,
            boolean sharedCritic, boolean allowDeepAllIn,
            float[] w1, float[] b1, float[] w2, float[] b2, float[] wPolicy, float[] bPolicy,
            float[] cw1, float[] cb1, float[] cw2, float[] cb2, float[] wValue, float[] bValue
    ) {
        this.featureNames = List.copyOf(featureNames);
        this.inputDim = this.featureNames.size();
        this.hidden1 = hidden1;
        this.hidden2 = hidden2;
        this.actionDim = actionDim;
        this.sharedCritic = sharedCritic;
        this.allowDeepAllIn = allowDeepAllIn;

        this.w1 = w1.clone();
        this.b1 = b1.clone();
        this.w2 = w2.clone();
        this.b2 = b2.clone();
        this.wPolicy = wPolicy.clone();
        this.bPolicy = bPolicy.clone();

        this.cw1 = cw1.clone();
        this.cb1 = cb1.clone();
        this.cw2 = cw2.clone();
        this.cb2 = cb2.clone();
        this.wValue = wValue.clone();
        this.bValue = bValue.clone();

        this.mw1 = new float[w1.length];
        this.vw1 = new float[w1.length];
        this.mb1 = new float[b1.length];
        this.vb1 = new float[b1.length];
        this.mw2 = new float[w2.length];
        this.vw2 = new float[w2.length];
        this.mb2 = new float[b2.length];
        this.vb2 = new float[b2.length];
        this.mwP = new float[wPolicy.length];
        this.vwP = new float[wPolicy.length];
        this.mbP = new float[bPolicy.length];
        this.vbP = new float[bPolicy.length];

        this.mcw1 = new float[cw1.length];
        this.vcw1 = new float[cw1.length];
        this.mcb1 = new float[cb1.length];
        this.vcb1 = new float[cb1.length];
        this.mcw2 = new float[cw2.length];
        this.vcw2 = new float[cw2.length];
        this.mcb2 = new float[cb2.length];
        this.vcb2 = new float[cb2.length];
        this.mwV = new float[wValue.length];
        this.vwV = new float[wValue.length];
        this.mbV = new float[1];
        this.vbV = new float[1];
    }

    public synchronized ActorCriticNetwork copySnapshot() {
        return new ActorCriticNetwork(
                featureNames, hidden1, hidden2, actionDim, sharedCritic, allowDeepAllIn,
                w1, b1, w2, b2, wPolicy, bPolicy,
                cw1, cb1, cw2, cb2, wValue, bValue
        );
    }

    public synchronized ForwardPass forward(float[] x, boolean[] mask, float temperature) {
        float[] z1 = new float[hidden1];
        float[] a1 = new float[hidden1];
        forwardLayer(x, w1, b1, inputDim, hidden1, z1, a1);

        float[] z2 = new float[hidden2];
        float[] a2 = new float[hidden2];
        forwardLayer(a1, w2, b2, hidden1, hidden2, z2, a2);

        float[] logits = new float[actionDim];
        for (int k = 0; k < actionDim; k++) {
            float sum = bPolicy[k];
            for (int j = 0; j < hidden2; j++) sum += a2[j] * wPolicy[j * actionDim + k];
            logits[k] = sum;
        }
        float[] probs = maskedSoftmax(logits, mask, Math.max(0.1f, temperature));

        float[] cz1 = null, ca1 = null, cz2 = null, ca2 = null;
        float value = bValue[0];
        if (sharedCritic) {
            for (int j = 0; j < hidden2; j++) value += a2[j] * wValue[j];
        } else {
            cz1 = new float[hidden1];
            ca1 = new float[hidden1];
            forwardLayer(x, cw1, cb1, inputDim, hidden1, cz1, ca1);
            cz2 = new float[hidden2];
            ca2 = new float[hidden2];
            forwardLayer(ca1, cw2, cb2, hidden1, hidden2, cz2, ca2);
            for (int j = 0; j < hidden2; j++) value += ca2[j] * wValue[j];
        }

        return new ForwardPass(x, z1, a1, z2, a2, cz1, ca1, cz2, ca2, probs, value, mask);
    }

    public static int sampleAction(float[] probs, boolean[] mask, Random rng) {
        double r = rng.nextDouble();
        double acc = 0.0;
        int lastLegal = 1;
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
            float entropyCoef
    ) {
        return trainInternal(batch, lr, entropyCoef, null, 0f, true, TrainingModels.OptimizerOptions.defaults());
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
            float klCoef
    ) {
        return trainInternal(batch, lr, entropyCoef, refAnchor, klCoef, false, TrainingModels.OptimizerOptions.defaults());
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

        float[] gw1 = new float[w1.length];
        float[] gb1 = new float[b1.length];
        float[] gw2 = new float[w2.length];
        float[] gb2 = new float[b2.length];
        float[] gwP = new float[wPolicy.length];
        float[] gbP = new float[bPolicy.length];

        float[] gcw1 = new float[cw1.length];
        float[] gcb1 = new float[cb1.length];
        float[] gcw2 = new float[cw2.length];
        float[] gcb2 = new float[cb2.length];
        float[] gwV = new float[wValue.length];
        float[] gbV = new float[1];

        float totalPolicyLoss = 0f;
        float totalValueLoss = 0f;
        float totalEntropy = 0f;

        for (TrainingStep step : batch) {
            ForwardPass fp = step.forward();
            int act = step.chosenAction();
            float[] probs = fp.probs();
            boolean[] mask = fp.mask();

            float entropy = 0f;
            for (int k = 0; k < actionDim; k++) {
                if (mask[k] && probs[k] > 1e-7f) {
                    entropy -= probs[k] * (float) Math.log(probs[k]);
                }
            }
            totalEntropy += entropy;

            // Critic
            float valErr = fp.value() - step.rewardReturn();
            totalValueLoss += 0.5f * valErr * valErr;
            float dVal = Math.clamp(valErr, -5f, 5f);

            gbV[0] += dVal;
            float[] dca2 = new float[hidden2];
            for (int j = 0; j < hidden2; j++) {
                gwV[j] += fp.ca2()[j] * dVal;
                dca2[j] = wValue[j] * dVal;
            }
            backpropHidden(fp.x(), fp.cz1(), fp.ca1(), fp.cz2(), dca2, cw1, cw2, gcw1, gcb1, gcw2, gcb2);

            // Actor
            float advantage = supervisedMode
                    ? (act == 0 ? 0.35f : (act == 1 ? 1.5f : 2.0f))
                    : Math.clamp(step.rewardReturn() - fp.value(), -5f, 5f);
            float logP = (float) Math.log(Math.max(1e-7f, probs[act]));
            totalPolicyLoss += -logP * advantage;

            float[] refProbs = (refAnchor != null && klCoef > 0f)
                    ? refAnchor.forward(fp.x(), mask, 1.0f).probs()
                    : null;

            float klSum = 0f;
            float[] logRatios = null;
            if (refProbs != null) {
                logRatios = new float[actionDim];
                for (int k = 0; k < actionDim; k++) {
                    if (mask[k]) {
                        logRatios[k] = (float) Math.log(Math.max(1e-6f, probs[k]) / Math.max(1e-6f, refProbs[k]));
                        klSum += probs[k] * logRatios[k];
                    }
                }
            }

            float[] dLogits = new float[actionDim];
            for (int k = 0; k < actionDim; k++) {
                if (!mask[k]) continue;
                float target = (k == act) ? 1f : 0f;
                float pgGrad = (probs[k] - target) * advantage;
                float entGrad = entropyCoef * probs[k] * ((float) Math.log(Math.max(1e-7f, probs[k])) + entropy);
                float klGrad = (refProbs != null) ? klCoef * probs[k] * (logRatios[k] - klSum) : 0f;
                dLogits[k] = pgGrad + entGrad + klGrad;
            }

            float[] da2 = new float[hidden2];
            for (int k = 0; k < actionDim; k++) {
                float dl = dLogits[k];
                gbP[k] += dl;
                for (int j = 0; j < hidden2; j++) {
                    gwP[j * actionDim + k] += fp.a2()[j] * dl;
                    da2[j] += wPolicy[j * actionDim + k] * dl;
                }
            }
            backpropHidden(fp.x(), fp.z1(), fp.a1(), fp.z2(), da2, w1, w2, gw1, gb1, gw2, gb2);
        }

        float invN = 1.0f / n;
        float wd = Math.max(0f, opts.weightDecay());
        float policyWd = Math.max(0f, opts.policyWeightDecay());
        float actorClip = Math.max(0.1f, opts.actorGradClip());
        float criticClip = Math.max(0.1f, opts.criticGradClip());

        scaleAndAddDecay(gw1, w1, invN, wd);
        scale(gb1, invN);
        scaleAndAddDecay(gw2, w2, invN, wd);
        scale(gb2, invN);
        scaleAndAddDecay(gwP, wPolicy, invN, policyWd);
        scaleAndAddDecay(gbP, bPolicy, invN, policyWd);
        clipGlobalNorm(actorClip, gw1, gb1, gw2, gb2, gwP, gbP);

        float actorLr = supervisedMode ? lr * opts.warmupLrMultiplier() : lr * opts.actorLrScale();
        actorStep++;
        adamUpdate(w1, gw1, mw1, vw1, actorLr, actorStep);
        adamUpdate(b1, gb1, mb1, vb1, actorLr, actorStep);
        adamUpdate(w2, gw2, mw2, vw2, actorLr, actorStep);
        adamUpdate(b2, gb2, mb2, vb2, actorLr, actorStep);
        adamUpdate(wPolicy, gwP, mwP, vwP, actorLr, actorStep);
        adamUpdate(bPolicy, gbP, mbP, vbP, actorLr, actorStep);

        scaleAndAddDecay(gcw1, cw1, invN, wd);
        scale(gcb1, invN);
        scaleAndAddDecay(gcw2, cw2, invN, wd);
        scale(gcb2, invN);
        scaleAndAddDecay(gwV, wValue, invN, wd);
        scale(gbV, invN);
        clipGlobalNorm(criticClip, gcw1, gcb1, gcw2, gcb2, gwV, gbV);

        float criticLr = lr * opts.criticLrScale();
        criticStep++;
        adamUpdate(cw1, gcw1, mcw1, vcw1, criticLr, criticStep);
        adamUpdate(cb1, gcb1, mcb1, vcb1, criticLr, criticStep);
        adamUpdate(cw2, gcw2, mcw2, vcw2, criticLr, criticStep);
        adamUpdate(cb2, gcb2, mcb2, vcb2, criticLr, criticStep);
        adamUpdate(wValue, gwV, mwV, vwV, criticLr, criticStep);
        adamUpdate(bValue, gbV, mbV, vbV, criticLr, criticStep);

        return new LossMetrics(totalPolicyLoss / n, totalValueLoss / n, totalEntropy / n);
    }

    private void forwardLayer(float[] in, float[] w, float[] b, int inD, int outD, float[] z, float[] a) {
        for (int j = 0; j < outD; j++) {
            float sum = b[j];
            for (int i = 0; i < inD; i++) {
                sum += in[i] * w[i * outD + j];
            }
            z[j] = sum;
            a[j] = sum > 0f ? sum : LEAKY_SLOPE * sum;
        }
    }

    private void backpropHidden(
            float[] x, float[] z1, float[] a1, float[] z2, float[] da2,
            float[] lw1, float[] lw2,
            float[] glw1, float[] glb1, float[] glw2, float[] glb2
    ) {
        float[] dz2 = new float[hidden2];
        for (int j = 0; j < hidden2; j++) {
            dz2[j] = da2[j] * (z2[j] > 0f ? 1f : LEAKY_SLOPE);
        }
        float[] da1 = new float[hidden1];
        for (int j = 0; j < hidden2; j++) {
            float d2 = dz2[j];
            glb2[j] += d2;
            for (int i = 0; i < hidden1; i++) {
                glw2[i * hidden2 + j] += a1[i] * d2;
                da1[i] += lw2[i * hidden2 + j] * d2;
            }
        }
        float[] dz1 = new float[hidden1];
        for (int i = 0; i < hidden1; i++) {
            dz1[i] = da1[i] * (z1[i] > 0f ? 1f : LEAKY_SLOPE);
        }
        for (int j = 0; j < hidden1; j++) {
            float d1 = dz1[j];
            glb1[j] += d1;
            for (int i = 0; i < inputDim; i++) {
                glw1[i * hidden1 + j] += x[i] * d1;
            }
        }
    }

    public synchronized void save(Path path) throws IOException {
        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(path)))) {
            out.writeInt(MAGIC);
            out.writeInt(FORMAT_VERSION);
            out.writeInt(featureNames.size());
            for (String fn : featureNames) {
                out.writeUTF(fn);
            }
            out.writeBoolean(allowDeepAllIn);
            out.writeInt(hidden1);
            out.writeInt(hidden2);
            out.writeInt(actionDim);
            writeArray(out, w1);
            writeArray(out, b1);
            writeArray(out, w2);
            writeArray(out, b2);
            writeArray(out, wPolicy);
            writeArray(out, bPolicy);
            writeArray(out, cw1);
            writeArray(out, cb1);
            writeArray(out, cw2);
            writeArray(out, cb2);
            writeArray(out, wValue);
            writeArray(out, bValue);
        }
    }

    public static ActorCriticNetwork load(Path path) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            int magic = in.readInt();
            if (magic != MAGIC) throw new IOException("Неверный формат файла нейросети: " + path);
            int ver = in.readInt();

            if (ver == 1) {
                int inDim = in.readInt();
                int h1 = in.readInt();
                int h2 = in.readInt();
                int actDim = in.readInt();
                float[] w1 = readArray(in, inDim * h1);
                float[] b1 = readArray(in, h1);
                float[] w2 = readArray(in, h1 * h2);
                float[] b2 = readArray(in, h2);
                float[] wP = readArray(in, h2 * actDim);
                float[] bP = readArray(in, actDim);
                float[] wV = readArray(in, h2);
                float[] bV = readArray(in, 1);
                List<String> names = FeatureExtractor.V1_FEATURES.subList(0, Math.min(inDim, FeatureExtractor.V1_FEATURES.size()));
                return new ActorCriticNetwork(
                        names, h1, h2, actDim, true, true,
                        w1, b1, w2, b2, wP, bP,
                        new float[0], new float[0], new float[0], new float[0], wV, bV
                );
            }

            if (ver == 2) {
                int inDim = in.readInt();
                int h1 = in.readInt();
                int h2 = in.readInt();
                int actDim = in.readInt();
                float[] w1 = readArray(in, inDim * h1);
                float[] b1 = readArray(in, h1);
                float[] w2 = readArray(in, h1 * h2);
                float[] b2 = readArray(in, h2);
                float[] wP = readArray(in, h2 * actDim);
                float[] bP = readArray(in, actDim);
                float[] cw1 = readArray(in, inDim * h1);
                float[] cb1 = readArray(in, h1);
                float[] cw2 = readArray(in, h1 * h2);
                float[] cb2 = readArray(in, h2);
                float[] wV = readArray(in, h2);
                float[] bV = readArray(in, 1);
                List<String> names = FeatureExtractor.CURRENT_FEATURES.subList(0, Math.min(inDim, FeatureExtractor.CURRENT_FEATURES.size()));
                return new ActorCriticNetwork(
                        names, h1, h2, actDim, false, false,
                        w1, b1, w2, b2, wP, bP,
                        cw1, cb1, cw2, cb2, wV, bV
                );
            }

            if (ver == 3) {
                int featCount = in.readInt();
                List<String> names = new ArrayList<>(featCount);
                for (int i = 0; i < featCount; i++) {
                    names.add(in.readUTF());
                }
                boolean deepAllIn = in.readBoolean();
                int h1 = in.readInt();
                int h2 = in.readInt();
                int actDim = in.readInt();
                int inDim = names.size();
                float[] w1 = readArray(in, inDim * h1);
                float[] b1 = readArray(in, h1);
                float[] w2 = readArray(in, h1 * h2);
                float[] b2 = readArray(in, h2);
                float[] wP = readArray(in, h2 * actDim);
                float[] bP = readArray(in, actDim);
                float[] cw1 = readArray(in, inDim * h1);
                float[] cb1 = readArray(in, h1);
                float[] cw2 = readArray(in, h1 * h2);
                float[] cb2 = readArray(in, h2);
                float[] wV = readArray(in, h2);
                float[] bV = readArray(in, 1);
                return new ActorCriticNetwork(
                        names, h1, h2, actDim, false, deepAllIn,
                        w1, b1, w2, b2, wP, bP,
                        cw1, cb1, cw2, cb2, wV, bV
                );
            }

            throw new IOException("Неподдерживаемая версия формата модели: " + ver);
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
            probs[1] = 1f;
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
        double std = Math.sqrt(2.0 / (fanIn + fanOut)) * 0.5;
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
        float b1 = 0.9f, b2 = 0.999f, eps = 1e-8f;
        float corr1 = 1f - (float) Math.pow(b1, t);
        float corr2 = 1f - (float) Math.pow(b2, t);
        for (int i = 0; i < p.length; i++) {
            m[i] = b1 * m[i] + (1f - b1) * g[i];
            v[i] = b2 * v[i] + (1f - b2) * g[i] * g[i];
            float mHat = m[i] / corr1;
            float vHat = v[i] / corr2;
            p[i] -= lr * mHat / ((float) Math.sqrt(vHat) + eps);
        }
    }

    private static void writeArray(DataOutputStream out, float[] arr) throws IOException {
        for (float v : arr) out.writeFloat(v);
    }

    private static float[] readArray(DataInputStream in, int len) throws IOException {
        float[] arr = new float[len];
        for (int i = 0; i < len; i++) arr[i] = in.readFloat();
        return arr;
    }
}