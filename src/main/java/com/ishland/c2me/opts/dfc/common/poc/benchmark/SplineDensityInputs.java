package com.ishland.c2me.opts.dfc.common.poc.benchmark;

import com.ishland.c2me.opts.dfc.common.poc.BatchedSpline;
import net.minecraft.util.math.noise.SamplingRegion;
import net.minecraft.world.gen.densityfunction.DensityFunction;
import net.minecraft.world.gen.noise.NoiseConfig;
import net.minecraft.world.gen.sampler.SampleBuffer;
import net.minecraft.world.gen.sampler.SamplingContext;

import java.util.Arrays;

/** Prefills coordinate samples using the Overworld's noise configuration. */
final class SplineDensityInputs {

    private final NoiseConfig noiseConfig;

    SplineDensityInputs(NoiseConfig noiseConfig) {
        this.noiseConfig = noiseConfig;
    }

    float[] sample(DensityFunction function, SamplingRegion region) {
        final int count = region.getVolume();
        final float[] values = new float[BatchedSpline.paddedCoordinateLength(count)];
        final SampleBuffer buffer = SampleBuffer.withCount(count);
        noiseConfig.getOrBake(function).fill(SamplingContext.EMPTY, buffer, region);
        for (int i = 0; i < count; i++) {
            final float value = buffer.get(i);
            if (!Float.isFinite(value)) {
                throw new IllegalStateException("Nonfinite measured input: coordinate=" + function + ", index=" + i);
            }
            values[i] = value;
        }
        Arrays.fill(values, count, values.length, Float.NaN);
        return values;
    }
}
