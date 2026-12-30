package com.tsuo1951.imyonoise;

import com.mojang.logging.LogUtils;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

public final class TerrainNoise {
    private static final boolean VERIFY_ALL = Boolean.getBoolean("imyonoise.verifyAll");
    private static final ClassValue<Boolean> VANILLA_PROVIDER = new ClassValue<>() {
        @Override protected Boolean computeValue(Class<?> type) {
            return type == NoiseChunk.class || type.getEnclosingClass() == NoiseChunk.class;
        }
    };
    private static final ThreadLocal<Workspace> LOCAL = ThreadLocal.withInitial(Workspace::new);
    private static final LongAdder BATCHES = new LongAdder();
    private static final LongAdder POINTS = new LongAdder();
    private static final LongAdder CHECKED = new LongAdder();
    private static volatile String state = "aguardando validação";
    private static volatile boolean enabled;

    public interface Installed {}

    private static final LongAdder WRAPPED = new LongAdder();
    private static final LongAdder CALLS = new LongAdder();
    private static final LongAdder SIZE = new LongAdder();
    private static final LongAdder PROVIDER = new LongAdder();
    private static final LongAdder UNSUPPORTED = new LongAdder();
    private static final LongAdder BUSY = new LongAdder();
    private static final java.util.concurrent.atomic.LongAccumulator MIN =
            new java.util.concurrent.atomic.LongAccumulator(Long::min, Long.MAX_VALUE);
    private static final java.util.concurrent.atomic.LongAccumulator MAX =
            new java.util.concurrent.atomic.LongAccumulator(Long::max, 0);

    private TerrainNoise() {}

    public static DensityFunction wrap(DensityFunction resolved) {
        if (!enabled || !(resolved instanceof DensityFunctions.Noise noise)) return resolved;
        WRAPPED.increment();
        return new BatchedNoise(noise);
    }

    // Runtime only. Delegate scalar operations and future graph remapping to vanilla.
    private record BatchedNoise(DensityFunctions.Noise node) implements DensityFunction {
        @Override public void fillArray(double[] out, ContextProvider provider) {
            if (!TerrainNoise.fill(node, out, provider)) node.fillArray(out, provider);
        }
        @Override public double compute(FunctionContext ctx) { return node.compute(ctx); }
        @Override public DensityFunction mapAll(Visitor visitor) { return node.mapAll(visitor); }
        @Override public double minValue() { return node.minValue(); }
        @Override public double maxValue() { return node.maxValue(); }
        @Override public KeyDispatchDataCodec<? extends DensityFunction> codec() { return node.codec(); }
    }

    static void initialize() {
        if (!Boolean.parseBoolean(System.getProperty("imyonoise.worldgen", "true"))) {
            state = "desativado por configuração";
        } else if (!NativeBridge.isAvailable()) {
            state = "biblioteca indisponível";
        } else {
            try {
                int points = OctaveCheck.verify();
                state = VERIFY_ALL ? "NEON com verificação contínua" : "NEON habilitado";
                enabled = true;
                LogUtils.getLogger().info("IYN PerlinNoise/NormalNoise passed {} comparisons", points);
            } catch (RuntimeException | LinkageError error) {
                disable(error);
            }
        }
        LogUtils.getLogger().info("{}", status());
    }

    static String status() {
        return "IYN | " + state + " | lotes nativos: " + BATCHES.sum()
                + " | pontos: " + POINTS.sum() + " | conferidos no terreno: " + CHECKED.sum()
                + "\nMixin NoiseChunk: " + (Installed.class.isAssignableFrom(NoiseChunk.class) ? "OK" : "ausente")
                + " | nós: " + WRAPPED.sum() + " | chamadas: " + CALLS.sum()
                + " | tamanhos: " + (MIN.get() == Long.MAX_VALUE ? "-" : MIN.get() + ".." + MAX.get())
                + "\nRecusas por tamanho: " + SIZE.sum() + " | provedor: " + PROVIDER.sum()
                + " | sampler: " + UNSUPPORTED.sum() + " | reentrada: " + BUSY.sum();
    }

    static void disable(Throwable error) {
        enabled = false;
        state = "fallback Java após falha, veja latest.log";
        LogUtils.getLogger().error("IYN disabled native terrain sampling", error);
    }

    private static boolean reject(LongAdder counter) {
        counter.increment();
        return false;
    }

    public static boolean fill(DensityFunctions.Noise node, double[] out, DensityFunction.ContextProvider provider) {
        CALLS.increment();
        MIN.accumulate(out.length);
        MAX.accumulate(out.length);
        if (!enabled) return false;
        if (out.length < 2 || out.length > 4096) return reject(SIZE);
        // Only vanilla cell and slice providers have the traversal contract used below.
        if (!VANILLA_PROVIDER.get(provider.getClass())) return reject(PROVIDER);
        NormalNoise normal = node.noise().noise();
        if (normal == null || normal.getClass() != NormalNoise.class) return reject(UNSUPPORTED);
        Workspace w = LOCAL.get();
        if (w.node != null) return reject(BUSY);
        Entry entry;
        try {
            entry = w.samplers.computeIfAbsent(normal, Entry::new);
        } catch (RuntimeException | LinkageError error) {
            disable(error);
            return false;
        }
        if (entry.stack == null) return reject(UNSUPPORTED);
        w.prepare(node, out.length, VERIFY_ALL || !entry.checked);
        try {
            // Traverse exactly once, including the provider's interpolation counter updates.
            provider.fillAllDirectly(out, w);
            if (w.index != out.length) {
                disable(new IllegalStateException("Unexpected noise traversal length"));
                w.restore(normal, out);
                return true;
            }
            try {
                entry.stack.sample(w.xyz, w.nativeValues, true);
                if (w.verify) {
                    for (int i = 0; i < out.length; i++) {
                        if (Double.doubleToRawLongBits(out[i]) != Double.doubleToRawLongBits(w.nativeValues[i])) {
                            throw new IllegalStateException("Terrain mismatch at index " + i
                                    + ": Java=" + Double.toHexString(out[i])
                                    + " native=" + Double.toHexString(w.nativeValues[i]));
                        }
                    }
                    CHECKED.add(out.length);
                    entry.checked = true;
                }
            } catch (RuntimeException | LinkageError error) {
                disable(error);
                w.restore(normal, out);
                return true;
            }
            if (!enabled) {
                w.restore(normal, out);
                return true;
            }
            System.arraycopy(w.nativeValues, 0, out, 0, out.length);
            BATCHES.increment();
            POINTS.add(out.length);
            return true;
        } finally {
            w.node = null;
        }
    }

    private static final class Entry {
        final Octaves stack;
        boolean checked;

        Entry(NormalNoise normal) {
            Octaves snapshot;
            try {
                snapshot = new Octaves(normal);
            } catch (IllegalArgumentException unsupported) {
                snapshot = null;
            }
            stack = snapshot;
        }
    }

    private static final class Workspace implements DensityFunction.SimpleFunction {
        final WeakHashMap<NormalNoise, Entry> samplers = new WeakHashMap<>();
        DensityFunctions.Noise node;
        int index;
        boolean verify;
        double[] xyz = new double[0];
        double[] nativeValues = new double[0];
        double[] previousXYZ = xyz;
        double[] previousValues = nativeValues;

        void prepare(DensityFunctions.Noise node, int n, boolean verify) {
            if (nativeValues.length != n) {
                // Reuse both sizes when alternating between vertical slices and cells.
                boolean reuse = previousValues.length == n;
                double[] coordinates = reuse ? previousXYZ : new double[3 * n];
                double[] results = reuse ? previousValues : new double[n];
                previousXYZ = xyz;
                previousValues = nativeValues;
                xyz = coordinates;
                nativeValues = results;
            }
            this.node = node;
            this.verify = verify;
            index = 0;
        }

        @Override
        public double compute(DensityFunction.FunctionContext ctx) {
            int n = nativeValues.length;
            int i = index++;
            xyz[i] = ctx.blockX() * node.xzScale();
            xyz[n + i] = ctx.blockY() * node.yScale();
            xyz[2 * n + i] = ctx.blockZ() * node.xzScale();
            return verify ? node.compute(ctx) : 0.0;
        }

        void restore(NormalNoise normal, double[] out) {
            if (verify) return; // The provider already wrote the reference values.
            int n = out.length;
            for (int i = 0; i < index; i++) {
                out[i] = normal.getValue(xyz[i], xyz[n + i], xyz[2 * n + i]);
            }
        }

        @Override public double minValue() { return node.minValue(); }
        @Override public double maxValue() { return node.maxValue(); }
        @Override public KeyDispatchDataCodec<? extends DensityFunction> codec() { return node.codec(); }
    }
}
