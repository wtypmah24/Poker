package io.pokerplatform.nn;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Компактная многослойная Actor-Critic нейросеть на чистом Java:
 * Input(36) -> Hidden1(LeakyReLU) -> Hidden2(LeakyReLU) -> PolicyLogits(6) + StateValue(1).
 * Обучается оптимизатором Adam с gradient clipping.
 */
public final class ActorCriticNetwork {
    private static final int MAGIC = 0x504B4E4E; // "PKNN"
    private static final int FORMAT_VERSION = 1;
    private static final float LEAKY_SLOPE = 0.05f;

    public final int inputDim;
    public final int hidden1;
    public final int hidden2;
    public final int actionDim;

    // Параметры слоёв
    private final float[] w1, b1;
    private final float[] w2, b2;
    private final float[] wPolicy, bPolicy;
    private final float[] wValue, bValue;

    // Буферы Adam
    private final float[] mw1, vw1, mb1, vb1;
    private final float[] mw2, vw2, mb2, vb2;
    private final float[] mwP, vwP, mbP, vbP;
    private final float[] mwV, vwV, mbV, vbV;
    private int adamStep = 0;

    public record ForwardPass(
            float[] x,
            float[] z1, float[] a1,
            float[] z2, float[] a2,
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
        this.inputDim = inputDim;
        this.hidden1 = hidden1;
        this.hidden2 = hidden2;
        this.actionDim = actionDim;

        this.w1 = new float[inputDim * hidden1];
        this.b1 = new float[hidden1];
        this.w2 = new float[hidden1 * hidden2];
        this.b2 = new float[hidden2];
        this.wPolicy = new float[hidden2 * actionDim];
        this.bPolicy = new float[actionDim];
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
        this.mwV = new float[wValue.length];
        this.vwV = new float[wValue.length];
        this.mbV = new float[1];
        this.vbV = new float[1];

        Random rng = new Random(seed);
        initHe(w1, inputDim, rng);
        initHe(w2, hidden1, rng);
        initXavier(wPolicy, hidden2, actionDim, rng);
        initXavier(wValue, hidden2, 1, rng);
    }

    private ActorCriticNetwork(
            int inputDim, int hidden1, int hidden2, int actionDim,
            float[] w1, float[] b1, float[] w2, float[] b2,
            float[] wPolicy, float[] bPolicy, float[] wValue, float[] bValue
    ) {
        this.inputDim = inputDim;
        this.hidden1 = hidden1;
        this.hidden2 = hidden2;
        this.actionDim = actionDim;
        this.w1 = w1.clone();
        this.b1 = b1.clone();
        this.w2 = w2.clone();
        this.b2 = b2.clone();
        this.wPolicy = wPolicy.clone();
        this.bPolicy = bPolicy.clone();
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
        this.mwV = new float[wValue.length];
        this.vwV = new float[wValue.length];
        this.mbV = new float[1];
        this.vbV = new float[1];
    }

    public synchronized ActorCriticNetwork copySnapshot() {
        return new ActorCriticNetwork(
                inputDim, hidden1, hidden2, actionDim,
                w1, b1, w2, b2, wPolicy, bPolicy, wValue, bValue
        );
    }

    public synchronized ForwardPass forward(float[] x, boolean[] mask, float temperature) {
        float[] z1 = new float[hidden1];
        float[] a1 = new float[hidden1];
        for (int j = 0; j < hidden1; j++) {
            float sum = b1[j];
            for (int i = 0; i < inputDim; i++) {
                sum += x[i] * w1[i * hidden1 + j];
            }
            z1[j] = sum;
            a1[j] = sum > 0f ? sum : LEAKY_SLOPE * sum;
        }

        float[] z2 = new float[hidden2];
        float[] a2 = new float[hidden2];
        for (int j = 0; j < hidden2; j++) {
            float sum = b2[j];
            for (int i = 0; i < hidden1; i++) {
                sum += a1[i] * w2[i * hidden2 + j];
            }
            z2[j] = sum;
            a2[j] = sum > 0f ? sum : LEAKY_SLOPE * sum;
        }

        float[] logits = new float[actionDim];
        for (int k = 0; k < actionDim; k++) {
            float sum = bPolicy[k];
            for (int j = 0; j < hidden2; j++) {
                sum += a2[j] * wPolicy[j * actionDim + k];
            }
            logits[k] = sum;
        }

        float value = bValue[0];
        for (int j = 0; j < hidden2; j++) {
            value += a2[j] * wValue[j];
        }

        float[] probs = maskedSoftmax(logits, mask, Math.max(0.1f, temperature));
        return new ForwardPass(x, z1, a1, z2, a2, probs, value, mask);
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
        return trainInternal(batch, lr, entropyCoef, true);
    }

    public synchronized LossMetrics trainActorCriticBatch(
            List<TrainingStep> batch,
            float lr,
            float entropyCoef
    ) {
        return trainInternal(batch, lr, entropyCoef, false);
    }

    private LossMetrics trainInternal(
            List<TrainingStep> batch,
            float lr,
            float entropyCoef,
            boolean supervisedMode
    ) {
        if (batch.isEmpty()) {
            return new LossMetrics(0f, 0f, 0f);
        }

        int n = batch.size();
        float[] advs = new float[n];
        if (!supervisedMode) {
            float mean = 0f;
            for (int i = 0; i < n; i++) {
                TrainingStep s = batch.get(i);
                advs[i] = s.rewardReturn() - s.forward().value();
                mean += advs[i];
            }
            mean /= n;
            float var = 0f;
            for (int i = 0; i < n; i++) {
                float d = advs[i] - mean;
                var += d * d;
            }
            float std = (float) Math.sqrt(var / n) + 1e-6f;
            for (int i = 0; i < n; i++) {
                float norm = (advs[i] - mean) / std;
                advs[i] = Math.max(-4f, Math.min(4f, norm));
            }
        }

        float[] gw1 = new float[w1.length];
        float[] gb1 = new float[b1.length];
        float[] gw2 = new float[w2.length];
        float[] gb2 = new float[b2.length];
        float[] gwP = new float[wPolicy.length];
        float[] gbP = new float[bPolicy.length];
        float[] gwV = new float[wValue.length];
        float[] gbV = new float[1];

        float totalPolicyLoss = 0f;
        float totalValueLoss = 0f;
        float totalEntropy = 0f;

        for (int idx = 0; idx < n; idx++) {
            TrainingStep step = batch.get(idx);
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

            float logP = (float) Math.log(Math.max(1e-7f, probs[act]));
            float weight = supervisedMode ? 1.0f : advs[idx];
            totalPolicyLoss += -logP * weight;

            float valErr = fp.value() - step.rewardReturn();
            totalValueLoss += 0.5f * valErr * valErr;
            float dVal = 0.5f * Math.max(-3f, Math.min(3f, valErr));

            float[] dLogits = new float[actionDim];
            for (int k = 0; k < actionDim; k++) {
                if (!mask[k]) continue;
                float target = (k == act) ? 1f : 0f;
                float pgGrad = (probs[k] - target) * weight;
                float entGrad = entropyCoef * probs[k] * ((float) Math.log(Math.max(1e-7f, probs[k])) + entropy);
                dLogits[k] = pgGrad + entGrad;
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

            gbV[0] += dVal;
            for (int j = 0; j < hidden2; j++) {
                gwV[j] += fp.a2()[j] * dVal;
                da2[j] += wValue[j] * dVal;
            }

            float[] dz2 = new float[hidden2];
            for (int j = 0; j < hidden2; j++) {
                dz2[j] = da2[j] * (fp.z2()[j] > 0f ? 1f : LEAKY_SLOPE);
            }

            float[] da1 = new float[hidden1];
            for (int j = 0; j < hidden2; j++) {
                float d2 = dz2[j];
                gb2[j] += d2;
                for (int i = 0; i < hidden1; i++) {
                    gw2[i * hidden2 + j] += fp.a1()[i] * d2;
                    da1[i] += w2[i * hidden2 + j] * d2;
                }
            }

            float[] dz1 = new float[hidden1];
            for (int i = 0; i < hidden1; i++) {
                dz1[i] = da1[i] * (fp.z1()[i] > 0f ? 1f : LEAKY_SLOPE);
            }

            for (int j = 0; j < hidden1; j++) {
                float d1 = dz1[j];
                gb1[j] += d1;
                for (int i = 0; i < inputDim; i++) {
                    gw1[i * hidden1 + j] += fp.x()[i] * d1;
                }
            }
        }

        float invN = 1.0f / n;
        scaleAndAddDecay(gw1, w1, invN, 1e-4f);
        scale(gb1, invN);
        scaleAndAddDecay(gw2, w2, invN, 1e-4f);
        scale(gb2, invN);
        scaleAndAddDecay(gwP, wPolicy, invN, 1e-4f);
        scale(gbP, invN);
        scaleAndAddDecay(gwV, wValue, invN, 1e-4f);
        scale(gbV, invN);

        clipGlobalNorm(1.0f, gw1, gb1, gw2, gb2, gwP, gbP, gwV, gbV);

        adamStep++;
        adamUpdate(w1, gw1, mw1, vw1, lr, adamStep);
        adamUpdate(b1, gb1, mb1, vb1, lr, adamStep);
        adamUpdate(w2, gw2, mw2, vw2, lr, adamStep);
        adamUpdate(b2, gb2, mb2, vb2, lr, adamStep);
        adamUpdate(wPolicy, gwP, mwP, vwP, lr, adamStep);
        adamUpdate(bPolicy, gbP, mbP, vbP, lr, adamStep);
        adamUpdate(wValue, gwV, mwV, vwV, lr, adamStep);
        adamUpdate(bValue, gbV, mbV, vbV, lr, adamStep);

        return new LossMetrics(totalPolicyLoss / n, totalValueLoss / n, totalEntropy / n);
    }

    public synchronized void save(Path path) throws IOException {
        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(path)))) {
            out.writeInt(MAGIC);
            out.writeInt(FORMAT_VERSION);
            out.writeInt(inputDim);
            out.writeInt(hidden1);
            out.writeInt(hidden2);
            out.writeInt(actionDim);
            writeArray(out, w1);
            writeArray(out, b1);
            writeArray(out, w2);
            writeArray(out, b2);
            writeArray(out, wPolicy);
            writeArray(out, bPolicy);
            writeArray(out, wValue);
            writeArray(out, bValue);
        }
    }

    public static ActorCriticNetwork load(Path path) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            int magic = in.readInt();
            if (magic != MAGIC) {
                throw new IOException("Неверный формат файла нейросети: " + path);
            }
            int ver = in.readInt();
            if (ver != FORMAT_VERSION) {
                throw new IOException("Неподдерживаемая версия формата: " + ver);
            }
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
            return new ActorCriticNetwork(inDim, h1, h2, actDim, w1, b1, w2, b2, wP, bP, wV, bV);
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
        for (int i = 0; i < w.length; i++) {
            w[i] = (float) (rng.nextGaussian() * std);
        }
    }

    private static void initXavier(float[] w, int fanIn, int fanOut, Random rng) {
        double std = Math.sqrt(2.0 / (fanIn + fanOut)) * 0.5;
        for (int i = 0; i < w.length; i++) {
            w[i] = (float) (rng.nextGaussian() * std);
        }
    }

    private static void scale(float[] g, float factor) {
        for (int i = 0; i < g.length; i++) g[i] *= factor;
    }

    private static void scaleAndAddDecay(float[] g, float[] w, float factor, float decay) {
        for (int i = 0; i < g.length; i++) {
            g[i] = g[i] * factor + decay * w[i];
        }
    }

    private static void clipGlobalNorm(float maxNorm, float[]... arrays) {
        double sq = 0.0;
        for (float[] arr : arrays) {
            for (float v : arr) sq += (double) v * v;
        }
        double norm = Math.sqrt(sq);
        if (norm > maxNorm && norm > 0.0) {
            float scale = (float) (maxNorm / norm);
            for (float[] arr : arrays) {
                for (int i = 0; i < arr.length; i++) arr[i] *= scale;
            }
        }
    }

    private static void adamUpdate(float[] p, float[] g, float[] m, float[] v, float lr, int t) {
        float b1 = 0.9f;
        float b2 = 0.999f;
        float eps = 1e-8f;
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

    public static void zeroCheck(float[] arr) {
        Arrays.fill(arr, 0f);
    }
}