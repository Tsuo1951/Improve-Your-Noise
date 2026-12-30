package com.tsuo1951.imyonoise;

import net.minecraft.world.level.levelgen.synth.ImprovedNoise;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import net.minecraft.world.level.levelgen.synth.PerlinNoise;

/** Snapshot without references to the seed, world or live Minecraft samplers. */
final class Octaves {
    private final byte[] tables;
    private final double[] parameters;
    private final int split;
    private final double factor;

    Octaves(NormalNoise normal) {
        this(normal.first, normal.second, normal.valueFactor);
    }

    Octaves(PerlinNoise perlin) {
        this(perlin, null, 1.0);
    }

    private Octaves(PerlinNoise first, PerlinNoise second, double factor) {
        int a = count(first);
        int total = second == null ? a : a + count(second);
        if (total > 64 || !Double.isFinite(factor)) throw new IllegalArgumentException("Unsupported noise");
        this.factor = factor;
        split = second == null ? -1 : a;
        tables = new byte[256 * total];
        parameters = new double[6 * total];
        pack(first, 0);
        if (second != null) pack(second, a);
    }

    private static int count(PerlinNoise perlin) {
        int count = 0;
        for (ImprovedNoise level : perlin.noiseLevels) if (level != null) count++;
        if (count == 0 || perlin.getClass() != PerlinNoise.class) {
            throw new IllegalArgumentException("Unsupported PerlinNoise");
        }
        return count;
    }

    private void pack(PerlinNoise perlin, int index) {
        double frequency = perlin.lowestFreqInputFactor;
        double weight = perlin.lowestFreqValueFactor;
        for (int i = 0; i < perlin.noiseLevels.length; i++) {
            ImprovedNoise level = perlin.noiseLevels[i];
            if (level != null) {
                System.arraycopy(level.p, 0, tables, 256 * index, 256);
                int k = 6 * index++;
                parameters[k] = level.xo;
                parameters[k + 1] = level.yo;
                parameters[k + 2] = level.zo;
                parameters[k + 3] = frequency;
                parameters[k + 4] = perlin.amplitudes.getDouble(i);
                parameters[k + 5] = weight;
            }
            frequency *= 2.0;
            weight /= 2.0;
        }
    }

    void sample(double[] xyz, double[] result, boolean neon) {
        int written = NativeBridge.octaveBatch(tables, parameters, split, factor, xyz, result, neon);
        if (written != result.length) throw new IllegalStateException("IYN octaveBatch returned " + written);
    }
}
