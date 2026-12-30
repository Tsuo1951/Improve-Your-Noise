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
    private static final LongAdder SCALAR = new LongAdder();
    private static final LongAdder RANGES = new LongAdder();
    private static final LongAdder BINARY = new LongAdder();
    private static final LongAdder SELECTED = new LongAdder();
    private static final ThreadLocal<Scratch> BRANCH = ThreadLocal.withInitial(Scratch::new);

    private static final class Scratch {
        final Selection inside = new Selection();
        final Selection outside = new Selection();
        boolean busy;
    }

    // NoiseChunk reuses one mutable context. Copy coordinates immediately, never retain it.
    private static final class Selection implements DensityFunction.ContextProvider, DensityFunction.FunctionContext {
        private int[] coords = new int[0];
        private double[] values = new double[0];
        private int count, cursor;

        void reset(int capacity) {
            count = 0;
            if (coords.length < capacity * 4) coords = new int[capacity * 4];
        }

        void add(int index, DensityFunction.FunctionContext ctx) {
            int pos = count++ * 4;
            coords[pos] = index;
            coords[pos + 1] = ctx.blockX();
            coords[pos + 2] = ctx.blockY();
            coords[pos + 3] = ctx.blockZ();
        }

        @Override public int blockX() { return coords[cursor + 1]; }
        @Override public int blockY() { return coords[cursor + 2]; }
        @Override public int blockZ() { return coords[cursor + 3]; }
        @Override public DensityFunction.FunctionContext forIndex(int i) {
            cursor = i * 4;
            return this;
        }
        @Override public void fillAllDirectly(double[] out, DensityFunction fn) {
            for (int i = 0; i < count; i++) out[i] = fn.compute(forIndex(i));
        }

        void scatter(double[] out, DensityFunction fn, DensityFunctions.Ap2 op) {
            if (count == 0) return;
            SELECTED.add(count);
            if (values.length != count) values = new double[count];
            if (count == 1) values[0] = fn.compute(forIndex(0));
            else fn.fillArray(values, this);
            for (int i = 0; i < count; i++) {
                int at = coords[i * 4];
                double value = values[i];
                out[at] = op == null ? value : switch (op.type()) {
                    case MIN -> Math.min(out[at], value);
                    case MAX -> Math.max(out[at], value);
                    case MUL -> out[at] * value;
                    default -> throw new IllegalStateException("Unexpected binary operation");
                };
            }
        }
    }

    private record Branch(DensityFunction node) implements DensityFunction {
        @Override public double compute(FunctionContext ctx) { return node.compute(ctx); }
        @Override public DensityFunction mapAll(Visitor visitor) { return node.mapAll(visitor); }
        @Override public double minValue() { return node.minValue(); }
        @Override public double maxValue() { return node.maxValue(); }
        @Override public KeyDispatchDataCodec<? extends DensityFunction> codec() { return node.codec(); }

        @Override public void fillArray(double[] out, ContextProvider provider) {
            if (!enabled || out.length < 2 || out.length > 4096 || !VANILLA_PROVIDER.get(provider.getClass())) {
                node.fillArray(out, provider);
                return;
            }
            Scratch s = BRANCH.get();
            if (s.busy) {
                node.fillArray(out, provider);
                return;
            }
            // Nested input nodes can finish their own batches before we borrow scratch.
            if (node instanceof DensityFunctions.RangeChoice r) r.input().fillArray(out, provider);
            else ((DensityFunctions.Ap2) node).argument1().fillArray(out, provider);
            s.busy = true;
            try {
                s.inside.reset(out.length);
                if (node instanceof DensityFunctions.RangeChoice r) {
                    RANGES.increment();
                    s.outside.reset(out.length);
                    for (int i = 0; i < out.length; i++) {
                        boolean in = out[i] >= r.minInclusive() && out[i] < r.maxExclusive();
                        DensityFunction fn = in ? r.whenInRange() : r.whenOutOfRange();
                        FunctionContext ctx = provider.forIndex(i);
                        if (fn instanceof BatchedNoise) (in ? s.inside : s.outside).add(i, ctx);
                        else out[i] = fn.compute(ctx);
                    }
                    s.inside.scatter(out, r.whenInRange(), null);
                    s.outside.scatter(out, r.whenOutOfRange(), null);
                } else {
                    BINARY.increment();
                    DensityFunctions.Ap2 op = (DensityFunctions.Ap2) node;
                    DensityFunction right = op.argument2();
                    for (int i = 0; i < out.length; i++) {
                        double left = out[i];
                        switch (op.type()) {
                            case MIN -> { if (left < right.minValue()) continue; }
                            case MAX -> { if (left > right.maxValue()) continue; }
                            case MUL -> { if (left == 0.0) { out[i] = 0.0; continue; } }
                            default -> throw new IllegalStateException("Unexpected binary operation");
                        }
                        s.inside.add(i, provider.forIndex(i));
                    }
                    s.inside.scatter(out, right, op);
                }
            } finally {
                s.busy = false;
            }
        }
    }


    public static DensityFunction wrap(DensityFunction resolved) {
        if (!enabled) return resolved;
        if (resolved instanceof DensityFunctions.RangeChoice r
                && (r.whenInRange() instanceof BatchedNoise || r.whenOutOfRange() instanceof BatchedNoise)) {
            return new Branch(r);
        }
        if (resolved instanceof DensityFunctions.Ap2 a && a.argument2() instanceof BatchedNoise
                && a.type() != DensityFunctions.TwoArgumentSimpleFunction.Type.ADD) {
            return new Branch(a);
        }
        if (!(resolved instanceof DensityFunctions.Noise noise)) return resolved;
        WRAPPED.increment();
        return new BatchedNoise(noise);
    }

    // Runtime only. Delegate scalar operations and future graph remapping to vanilla.
    private record BatchedNoise(DensityFunctions.Noise node) implements DensityFunction {
        @Override public void fillArray(double[] out, ContextProvider provider) {
            if (!TerrainNoise.fill(node, out, provider)) node.fillArray(out, provider);
        }
        @Override public double compute(FunctionContext ctx) { SCALAR.increment(); return node.compute(ctx); }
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
                + " | sampler: " + UNSUPPORTED.sum() + " | reentrada: " + BUSY.sum()
                + "\ncompute: " + SCALAR.sum() + " | RangeChoice: " + RANGES.sum()
                + " | MIN/MAX/MUL: " + BINARY.sum() + " | selecionados: " + SELECTED.sum();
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
        if (!(provider instanceof Selection) && !VANILLA_PROVIDER.get(provider.getClass())) return reject(PROVIDER);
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
