package com.tsuo1951.imyonoise;

import java.util.SplittableRandom;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

final class OctaveCheck {
    private OctaveCheck() {}

    static NormalNoise sampler(long seed) {
        return NormalNoise.create(RandomSource.create(seed), -5, 1.0, 0.0, 0.5, 0.25, 0.0, 1.0);
    }

    static int verify() {
        int checked = 0;
        for (long seed : new long[]{0, -1951, Long.MAX_VALUE}) {
            NormalNoise normal = seed == 0
                    ? NormalNoise.create(RandomSource.create(seed), -2, 1.0, 0.5, 0.25)
                    : sampler(seed);
            Octaves perlin = new Octaves(normal.first);
            Octaves both = new Octaves(normal);
            var random = new SplittableRandom(seed);
            for (int n : new int[]{1, 2, 49, 128, 257}) {
                double[] xyz = new double[n * 3];
                double[] out = new double[n];
                for (int i = 0; i < xyz.length; i++) {
                    xyz[i] = switch (i % 11) {
                        case 0 -> -0.0;
                        case 1 -> 16777216.0;
                        case 2 -> -16777216.0;
                        case 3 -> Math.nextDown(16777216.0);
                        case 4 -> Math.nextUp(-16777216.0);
                        case 5 -> random.nextDouble(-30000000, 30000000);
                        default -> random.nextDouble(-2048, 2048);
                    };
                }
                for (boolean neon : new boolean[]{false, true}) {
                    perlin.sample(xyz, out, neon);
                    for (int i = 0; i < n; i++) {
                        check("Perlin", seed, neon, i, out[i],
                                normal.first.getValue(xyz[i], xyz[n + i], xyz[2 * n + i]));
                    }
                    both.sample(xyz, out, neon);
                    for (int i = 0; i < n; i++) {
                        check("Normal", seed, neon, i, out[i],
                                normal.getValue(xyz[i], xyz[n + i], xyz[2 * n + i]));
                    }
                    checked += 2 * n;
                }
            }
        }
        return checked;
    }

    private static void check(String kind, long seed, boolean neon, int index, double actual, double expected) {
        if (!Double.isFinite(actual) || Double.doubleToRawLongBits(actual) != Double.doubleToRawLongBits(expected)) {
            throw new IllegalStateException(kind + " seed=" + seed + " neon=" + neon + " index=" + index
                    + " Java=" + Double.toHexString(expected) + " native=" + Double.toHexString(actual));
        }
    }
}
