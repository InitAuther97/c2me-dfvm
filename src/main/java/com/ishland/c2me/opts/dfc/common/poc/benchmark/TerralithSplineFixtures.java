package com.ishland.c2me.opts.dfc.common.poc.benchmark;

import net.minecraft.registry.DynamicRegistryManager;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Spline;
import net.minecraft.util.math.noise.SamplingRegion;
import net.minecraft.world.gen.densityfunction.BinaryOperationDensityFunction;
import net.minecraft.world.gen.densityfunction.CacheDensityFunction;
import net.minecraft.world.gen.densityfunction.ConstantDensityFunction;
import net.minecraft.world.gen.densityfunction.DensityFunction;
import net.minecraft.world.gen.densityfunction.LerpDensityFunction;
import net.minecraft.world.gen.densityfunction.SplineDensityFunction;

/** Selects the inner spline of an Overworld density function loaded by the server. */
public final class TerralithSplineFixtures {

    static final String FINAL_DENSITY = "final_density";
    private static final Identifier DUNE_SIZE_SPLINE = Identifier.of("terralith:overworld/dune/size_spline");

    private TerralithSplineFixtures() {
    }

    static boolean isLoaded(Registry<DensityFunction> functions) {
        return functions.containsId(DUNE_SIZE_SPLINE);
    }

    public static Spline<SplineDensityFunction.DensityFunctionWrapper> load(DynamicRegistryManager registries, String root) {
        if (FINAL_DENSITY.equals(root)) {
            final DensityFunction function = registries.getOrThrow(RegistryKeys.DENSITY_FUNCTION).get(DUNE_SIZE_SPLINE);
            if (function instanceof CacheDensityFunction(SplineDensityFunction(var spline))
                    && (function.getVariantAxes() & DensityFunction.AXIS_Y) == 0) {
                return spline;
            }
            throw new IllegalArgumentException("Expected a cached Y-invariant spline in loaded density function " + DUNE_SIZE_SPLINE);
        }

        final boolean offset = switch (root) {
            case "offset" -> true;
            case "factor", "jaggedness" -> false;
            default -> throw new IllegalArgumentException("Unknown Terralith spline root: " + root);
        };
        final Identifier source = Identifier.of("minecraft:overworld/" + root);
        final DensityFunction function = registries.getOrThrow(RegistryKeys.DENSITY_FUNCTION).get(source);
        if (function == null) {
            throw new IllegalArgumentException("Missing loaded density function " + source);
        }
        if (!(function instanceof CacheDensityFunction(LerpDensityFunction(_, _, var inner)))) {
            throw new IllegalArgumentException("Expected a cached blend in loaded density function " + source);
        }

        // The benchmark times the inner spline without its blend or the offset bias.
        DensityFunction body = inner;
        if (offset && body instanceof BinaryOperationDensityFunction(var type, var left, var right)
                && type == BinaryOperationDensityFunction.Type.ADD) {
            if (left instanceof ConstantDensityFunction) {
                body = right;
            } else if (right instanceof ConstantDensityFunction) {
                body = left;
            }
        }
        if (body instanceof SplineDensityFunction(var spline)) {
            return spline;
        }
        throw new IllegalArgumentException("Expected a spline in loaded density function " + source);
    }

    static SamplingRegion samplingRegion(String root, int originX, int originZ) {
        if (!FINAL_DENSITY.equals(root)) {
            return new SamplingRegion(5, 49, 5, originX, -64, originZ, 4, 8, 4);
        }
        // The dune spline feeds final density's four-block interpolator. Its Y-invariant
        // sampler runs on one X/Z slice, including the far edge of the chunk.
        final int chunkSize = 16;
        final int step = 4;
        final int points = chunkSize / step + 1;
        return new SamplingRegion(points, 1, points, Math.floorDiv(originX, chunkSize) * chunkSize, 0,
                Math.floorDiv(originZ, chunkSize) * chunkSize, step, step, step);
    }
}
