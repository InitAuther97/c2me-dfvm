package com.ishland.c2me.opts.dfc.common.ir.stamp;

import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.DoubleType;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.util.math.noise.BlendedNoiseSampler;
import net.minecraft.util.math.noise.FractalNoiseParameters;

import java.util.List;
import java.util.stream.IntStream;

public final class NoiseKernelTemplates {

    /// Takes unscaled f64 coordinates. The source and two scales are bound.
    private static final ForeignKernelStamp.Template UNSHIFTED_NOISE = noiseTemplate(3);

    /// Samples the same fractal noise at coordinates already scaled and shifted in f64.
    private static final ForeignKernelStamp.Template SHIFTED_NOISE = noiseTemplate(1);

    private NoiseKernelTemplates() {
    }

    private static ForeignKernelStamp.Template noiseTemplate(int constants) {
        final var parameters = KernelNode.launchParameterTypes(List.of(DoubleType.ALL, DoubleType.ALL, DoubleType.ALL));
        // This scalar target takes the sample coordinates and bound constants.
        final int[] permutation = IntStream.range(1, parameters.size() + constants).toArray();
        return new ForeignKernelStamp.Template(ForeignKernelStamp.Kind.C_FUNCTION, parameters, constants, permutation);
    }

    public static ForeignKernelStamp bindUnshiftedNoise(
            RegistryEntry<FractalNoiseParameters> noise, double xzScale, double yScale) {
        return bindUnshiftedSource(noise, xzScale, yScale);
    }

    public static ForeignKernelStamp bindShiftedNoise(RegistryEntry<FractalNoiseParameters> noise) {
        return SHIFTED_NOISE.build("c2me_shifted_noise", List.of(noise));
    }

    public static ForeignKernelStamp bindBlendedComponent(
            BlendedNoiseSampler settings, BlendedComponent component, double xzScale, double yScale) {
        return bindUnshiftedSource(new BlendedNoiseSource(settings, component), xzScale, yScale);
    }

    private static ForeignKernelStamp bindUnshiftedSource(Object source, double xzScale, double yScale) {
        return UNSHIFTED_NOISE.build("c2me_unshifted_noise", List.of(source, xzScale, yScale));
    }

    /// Selects one component from a shared BlendedNoise initialized from the terrain RNG.
    public record BlendedNoiseSource(BlendedNoiseSampler settings, BlendedComponent component) {
    }

    public enum BlendedComponent {
        MIN_LIMIT, MAX_LIMIT, MAIN
    }
}
