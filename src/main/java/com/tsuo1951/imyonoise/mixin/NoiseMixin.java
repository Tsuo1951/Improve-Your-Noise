package com.tsuo1951.imyonoise.mixin;

import com.tsuo1951.imyonoise.TerrainNoise;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(DensityFunctions.Noise.class)
abstract class NoiseMixin {
    // Official and SRG selectors for 1.20.1. No refmap or annotation processor required.
    @Inject(method = {"fillArray", "m_207362_"}, at = @At("HEAD"), cancellable = true, remap = false)
    private void iyn$fill(double[] out, DensityFunction.ContextProvider provider, CallbackInfo ci) {
        if (TerrainNoise.fill((DensityFunctions.Noise) (Object) this, out, provider)) ci.cancel();
    }
}
