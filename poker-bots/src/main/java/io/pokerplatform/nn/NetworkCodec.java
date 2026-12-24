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

/**
 * Binary serializer and backward-compatible loader (v1, v2, v3) for {@link ActorCriticNetwork} checkpoints.
 */
final class NetworkCodec {
    private static final int MAGIC = 0x504B4E4E; // "PKNN"
    private static final int FORMAT_VERSION = 3;

    record Snapshot(
            List<String> featureNames,
            int hidden1,
            int hidden2,
            int actionDim,
            boolean sharedCritic,
            boolean allowDeepAllIn,
            float[] w1, float[] b1, float[] w2, float[] b2, float[] wPolicy, float[] bPolicy,
            float[] cw1, float[] cb1, float[] cw2, float[] cb2, float[] wValue, float[] bValue
    ) {
    }

    private NetworkCodec() {
    }

    static void save(Path path, Snapshot s) throws IOException {
        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(path)))) {
            out.writeInt(MAGIC);
            out.writeInt(FORMAT_VERSION);
            out.writeInt(s.featureNames().size());
            for (String fn : s.featureNames()) {
                out.writeUTF(fn);
            }
            out.writeBoolean(s.allowDeepAllIn());
            out.writeInt(s.hidden1());
            out.writeInt(s.hidden2());
            out.writeInt(s.actionDim());
            writeArray(out, s.w1());
            writeArray(out, s.b1());
            writeArray(out, s.w2());
            writeArray(out, s.b2());
            writeArray(out, s.wPolicy());
            writeArray(out, s.bPolicy());
            writeArray(out, s.cw1());
            writeArray(out, s.cb1());
            writeArray(out, s.cw2());
            writeArray(out, s.cb2());
            writeArray(out, s.wValue());
            writeArray(out, s.bValue());
        }
    }

    static Snapshot load(Path path) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            int magic = in.readInt();
            if (magic != MAGIC) {
                throw new IOException("Invalid neural network file format: " + path);
            }
            int ver = in.readInt();
            return switch (ver) {
                case 1 -> loadV1(in);
                case 2 -> loadV2(in);
                case 3 -> loadV3(in);
                default -> throw new IOException("Unsupported model format version: " + ver);
            };
        }
    }

    private static Snapshot loadV1(DataInputStream in) throws IOException {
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
        return new Snapshot(
                names, h1, h2, actDim, true, true,
                w1, b1, w2, b2, wP, bP,
                new float[0], new float[0], new float[0], new float[0], wV, bV
        );
    }

    private static Snapshot loadV2(DataInputStream in) throws IOException {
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
        return new Snapshot(
                names, h1, h2, actDim, false, false,
                w1, b1, w2, b2, wP, bP,
                cw1, cb1, cw2, cb2, wV, bV
        );
    }

    private static Snapshot loadV3(DataInputStream in) throws IOException {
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
        return new Snapshot(
                names, h1, h2, actDim, false, deepAllIn,
                w1, b1, w2, b2, wP, bP,
                cw1, cb1, cw2, cb2, wV, bV
        );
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