package com.ishland.c2me.opts.dfc.common.poc.benchmark;

import net.minecraft.util.math.noise.SamplingRegion;
import net.minecraft.world.gen.densityfunction.DensityFunction;
import net.minecraft.world.gen.noise.NoiseConfig;
import net.minecraft.world.gen.sampler.SampleBuffer;
import net.minecraft.world.gen.sampler.SamplingContext;

/** Prefills coordinate samples using the Overworld's noise configuration. */
final class TerralithDensityInputs {

    private final NoiseConfig noiseConfig;

    TerralithDensityInputs(NoiseConfig noiseConfig) {
        this.noiseConfig = noiseConfig;
    }

    float[] sample(DensityFunction function, SamplingRegion region) {
        final float[] values = new float[region.getVolume()];
        final SampleBuffer buffer = SampleBuffer.withCount(values.length);
        noiseConfig.getOrBake(function).fill(SamplingContext.EMPTY, buffer, region);
        for (int i = 0; i < values.length; i++) {
            final float value = buffer.get(i);
            if (!Float.isFinite(value)) {
                throw new IllegalStateException("Nonfinite measured input: coordinate=" + function + ", index=" + i);
            }
            values[i] = value;
        }
        return values;
    }
}
