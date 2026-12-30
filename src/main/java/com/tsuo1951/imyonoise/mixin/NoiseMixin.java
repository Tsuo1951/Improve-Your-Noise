package com.tsuo1951.imyonoise.mixin;

import com.tsuo1951.imyonoise.TerrainNoise;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(NoiseChunk.class)
abstract class NoiseMixin implements TerrainNoise.Installed {
    // 1.20.1 official and production SRG names. Preserve vanilla's resolved node.
    @Inject(method = {"wrapNew", "m_209233_"}, at = @At("RETURN"),
            cancellable = true, remap = false, require = 1)
    private void iyn$wrap(DensityFunction input, CallbackInfoReturnable<DensityFunction> callback) {
        DensityFunction resolved = callback.getReturnValue();
        DensityFunction result = TerrainNoise.wrap(resolved);
        if (result != resolved) callback.setReturnValue(result);
    }
}
