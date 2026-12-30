package com.tsuo1951.imyonoise;

import com.mojang.logging.LogUtils;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.common.MinecraftForge;
import org.slf4j.Logger;

@Mod(ImproveYourNoise.MOD_ID)
public final class ImproveYourNoise {
    public static final String MOD_ID = "imyonoise";
    private static final Logger LOGGER = LogUtils.getLogger();

    public ImproveYourNoise() {
        MinecraftForge.EVENT_BUS.addListener(NoiseBenchmark::register);
        LOGGER.info("Improve Your Noise: native backend available = {}", NativeBridge.isAvailable());
        TerrainNoise.initialize();
    }
}
