package com.tsuo1951.imyonoise;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.synth.ImprovedNoise;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import net.minecraftforge.event.RegisterCommandsEvent;

final class NoiseBenchmark {
    private static final AtomicBoolean RUNNING = new AtomicBoolean();
    private static final int ROUNDS = 9;
    private static final int SAMPLES = 65536;
    private static volatile double sink;

    static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("iyn")
                .requires(source -> source.hasPermission(2))
                .then(Commands.literal("status").executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> Component.literal(TerrainNoise.status()), false);
                    return 1;
                }))
                .then(Commands.literal("benchmark").executes(ctx -> start(ctx.getSource()))));
    }

    private static int start(CommandSourceStack source) {
        if (!NativeBridge.isAvailable()) {
            source.sendFailure(Component.literal("IYN: libiyn.so indisponível neste servidor. Veja latest.log."));
            return 0;
        }
        if (!RUNNING.compareAndSet(false, true)) {
            source.sendFailure(Component.literal("IYN: benchmark já em execução."));
            return 0;
        }
        var server = source.getServer();
        var worker = new Thread(() -> {
            try {
                List<String> report = run();
                report.forEach(line -> LogUtils.getLogger().info("[IYN] {}", line));
                server.execute(() -> report.forEach(line ->
                        source.sendSuccess(() -> Component.literal(line), false)));
            } catch (RuntimeException | LinkageError error) {
                TerrainNoise.disable(error);
                server.execute(() -> source.sendFailure(Component.literal(
                        "IYN: falha no benchmark. Veja latest.log.")));
            } finally {
                RUNNING.set(false);
            }
        }, "IYN benchmark");
        worker.setDaemon(true);
        worker.start();
        source.sendSuccess(() -> Component.literal("IYN: verificando precisão e medindo ImprovedNoise e NormalNoise..."), false);
        return 1;
    }

    private enum Backend { JAVA, RUST, NEON }

    private static final class Batch {
        private final ImprovedNoise vanilla;
        private final byte[] permutation;
        private final NormalNoise normal;
        private final Octaves octaves;
        private final double[] xyz;
        private final double[] result;
        private final int size;

        Batch(long seed, int count, boolean edges) {
            this(seed, count, edges, null);
        }

        Batch(long seed, int count, boolean edges, NormalNoise normal) {
            this.normal = normal;
            octaves = normal == null ? null : new Octaves(normal);
            vanilla = new ImprovedNoise(RandomSource.create(seed));
            permutation = vanilla.p.clone();
            size = count;
            xyz = new double[3 * count];
            result = new double[count];
            var random = new SplittableRandom(seed);
            double[] origin = {vanilla.xo, vanilla.yo, vanilla.zo};
            for (int axis = 0; axis < 3; axis++) {
                for (int i = 0; i < count; i++) {
                    double v = random.nextDouble(-512, 512);
                    if (edges) {
                        double boundary = (i % 513 - 256) - origin[axis];
                        v = switch (i % 7) {
                            case 0 -> boundary;
                            case 1 -> Math.nextDown(boundary);
                            case 2 -> Math.nextUp(boundary);
                            case 3 -> random.nextDouble(-30000000, 30000000);
                            case 4 -> -0.0;
                            default -> v;
                        };
                    }
                    xyz[axis * size + i] = v;
                }
            }
        }

        void sample(Backend backend) {
            if (backend == Backend.JAVA) {
                for (int i = 0; i < size; i++) {
                    result[i] = normal == null
                            ? vanilla.noise(xyz[i], xyz[size + i], xyz[2 * size + i])
                            : normal.getValue(xyz[i], xyz[size + i], xyz[2 * size + i]);
                }
            } else if (octaves != null) {
                octaves.sample(xyz, result, backend == Backend.NEON);
            } else {
                int written = NativeBridge.sampleBatch(permutation, vanilla.xo, vanilla.yo,
                        vanilla.zo, xyz, result, backend == Backend.NEON);
                if (written != size) {
                    throw new IllegalStateException(backend + " JNI result " + written + ", expected " + size);
                }
            }
        }

        void verify(long seed, int[] mismatches) {
            sample(Backend.JAVA);
            double[] expected = result.clone();
            for (Backend backend : new Backend[]{Backend.RUST, Backend.NEON}) {
                Arrays.fill(result, Double.NaN);
                sample(backend);
                for (int i = 0; i < size; i++) {
                    if (Double.doubleToRawLongBits(result[i]) != Double.doubleToRawLongBits(expected[i])) {
                        if (mismatches[backend.ordinal()]++ == 0) {
                            LogUtils.getLogger().warn(
                                    "IYN {} seed={} xyz=({}, {}, {}) Java={} native={}",
                                    backend, seed, xyz[i], xyz[size + i], xyz[2 * size + i],
                                    Double.toHexString(expected[i]), Double.toHexString(result[i]));
                        }
                    }
                }
            }
        }

        long time(Backend backend) {
            int repeats = SAMPLES / size;
            long start = System.nanoTime();
            for (int i = 0; i < repeats; i++) {
                sample(backend);
                sink = result[i % size];
            }
            return System.nanoTime() - start;
        }

        String measure() {
            Backend[] backends = Backend.values();
            long[][] times = new long[backends.length][ROUNDS];
            for (int round = -6; round < ROUNDS; round++) {
                for (int k = 0; k < backends.length; k++) {
                    int slot = Math.floorMod(round + k, backends.length);
                    long elapsed = time(backends[slot]);
                    if (round >= 0) times[slot][round] = elapsed;
                }
            }
            double[] median = new double[3];
            for (int k = 0; k < median.length; k++) {
                Arrays.sort(times[k]);
                median[k] = times[k][ROUNDS / 2] / 1e6;
            }
            return String.format(Locale.ROOT,
                    "Lote %d | Java %.2f ms | Rust %.2f ms (%+.1f%%) | NEON %.2f ms (%+.1f%%)",
                    size, median[0], median[1], 100 * (median[0] / median[1] - 1),
                    median[2], 100 * (median[0] / median[2] - 1))
                    + String.format(Locale.ROOT, " | %.2f / %.2f / %.2f M/s",
                    SAMPLES / (1000 * median[0]), SAMPLES / (1000 * median[1]), SAMPLES / (1000 * median[2]));
        }
    }

    static List<String> run() {
        List<String> report = new ArrayList<>();
        int[] errors = new int[3];
        int checked = 0;
        for (long seed : new long[]{0, -1, 1951, Long.MIN_VALUE + 9}) {
            for (int size : new int[]{1, 2, 3, 63, 257, 4095, 4096}) {
                new Batch(seed, size, true).verify(seed, errors);
                checked += size;
            }
        }
        Batch[] workloads = {new Batch(1951, 64, false), new Batch(1951, 256, false),
                new Batch(1951, 4096, false)};
        for (Batch batch : workloads) {
            batch.verify(1951, errors);
            checked += batch.size;
        }
        report.add("IYN | " + checked + " pontos | divergências em bits: Rust " + errors[1] + ", NEON " + errors[2]);
        if (errors[1] != 0 || errors[2] != 0) {
            TerrainNoise.disable(new IllegalStateException("ImprovedNoise verification failed"));
            report.add("Medição cancelada. Veja o primeiro erro de cada versão no latest.log.");
            return report;
        }
        int comparisons = OctaveCheck.verify();
        var normal = OctaveCheck.sampler(1951);
        Batch[] multi = {new Batch(1951, 64, false, normal), new Batch(1951, 128, false, normal)};
        for (Batch batch : multi) batch.verify(1951, errors);
        if (errors[1] != 0 || errors[2] != 0) {
            TerrainNoise.disable(new IllegalStateException("NormalNoise verification failed"));
            report.add("NormalNoise divergente. Medição cancelada. Veja latest.log.");
            return report;
        }
        report.add("PerlinNoise e NormalNoise | " + comparisons + " comparações bit a bit OK");
        report.add("ImprovedNoise | Mediana de 9 rodadas de 65536 pontos com JNI. M/s = milhões de pontos/s em ordem Java, Rust, NEON.");
        for (Batch batch : workloads) report.add(batch.measure());
        report.add("NormalNoise | 2 x 4 oitavas ativas, mesmos critérios");
        for (Batch batch : multi) report.add(batch.measure());
        return report;
    }
}
