package com.tsuo1951.imyonoise;

import com.mojang.logging.LogUtils;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public final class NativeBridge {
    private static final boolean AVAILABLE = load();
    private NativeBridge() {}
    public static boolean isAvailable() { return AVAILABLE; }
    private static native int ping();

    // Three consecutive planes of X, Y and Z. Native methods never retain Java arrays.
    static native int sampleBatch(byte[] permutation, double xo, double yo, double zo,
                                  double[] xyz, double[] result, boolean neon);

    static native int octaveBatch(byte[] tables, double[] parameters, int split, double factor,
                                  double[] xyz, double[] result, boolean neon);

    private static boolean load() {
        String arch = System.getProperty("os.arch", "");
        if (!arch.equals("aarch64") && !arch.equals("arm64")) return false;
        try (InputStream in = NativeBridge.class.getResourceAsStream("/natives/android-aarch64/libiyn.so")) {
            if (in == null) return false;
            Path dir = Files.createTempDirectory("iyn-");
            dir.toFile().deleteOnExit();
            Path lib = dir.resolve("libiyn.so");
            lib.toFile().deleteOnExit();
            Files.copy(in, lib, StandardCopyOption.REPLACE_EXISTING);
            System.load(lib.toAbsolutePath().toString());
            return ping() == 42;
        } catch (Exception | LinkageError e) {
            LogUtils.getLogger().warn("IYN native backend unavailable; retaining vanilla behavior", e);
            return false;
        }
    }
}
