package com.ishland.c2me.opts.dfc.common.poc.benchmark;

import net.minecraft.registry.DynamicRegistryManager;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Spline;
import net.minecraft.util.math.noise.SamplingRegion;
import net.minecraft.world.gen.chunk.GenerationShapeConfig;
import net.minecraft.world.gen.chunk.NoiseChunkGenerator;
import net.minecraft.world.gen.densityfunction.DensityFunction;
import net.minecraft.world.gen.densityfunction.InterpolatedDensityFunction;
import net.minecraft.world.gen.densityfunction.SplineDensityFunction;

/** Selects Y-varying splines under JJThunder's final-density interpolator. */
final class JJThunderSplineFixtures {

    static final String UNFIXED_OLD = "unfixed_old";
    static final String CAVE_SMALL = "cave_small";
    private static final Identifier INTERPOLATOR = Identifier.ofVanilla("new_combination/interpolated");

    private JJThunderSplineFixtures() {
    }

    static boolean isLoaded(Registry<DensityFunction> functions) {
        return functions.containsId(INTERPOLATOR);
    }

    static Spline<SplineDensityFunction.DensityFunctionWrapper> load(DynamicRegistryManager registries, String root) {
        final Identifier source = switch (root) {
            case UNFIXED_OLD -> Identifier.ofVanilla("new_combination/unfixed_old");
            case CAVE_SMALL -> Identifier.ofVanilla("baseline/cave/small");
            default -> throw new IllegalArgumentException("Unknown JJThunder spline root: " + root);
        };
        final DensityFunction function = registries.getOrThrow(RegistryKeys.DENSITY_FUNCTION).get(source);
        if (function instanceof SplineDensityFunction(var spline) && (function.getVariantAxes() & DensityFunction.AXIS_Y) != 0) {
            return spline;
        }
        throw new IllegalArgumentException("Expected a Y-varying spline in loaded density function " + source);
    }

    static SamplingRegion samplingRegion(ServerWorld world, int originX, int originZ) {
        final DensityFunction function = world.getRegistryManager().getOrThrow(RegistryKeys.DENSITY_FUNCTION).get(INTERPOLATOR);
        if (!(function instanceof InterpolatedDensityFunction(_, int stepXZ, int stepY))) {
            throw new IllegalArgumentException("Expected a loaded interpolator at " + INTERPOLATOR);
        }
        if (!(world.getChunkManager().getChunkGenerator() instanceof NoiseChunkGenerator generator)) {
            throw new IllegalArgumentException("The JJThunder benchmark requires a noise-based Overworld");
        }
        final GenerationShapeConfig shape = generator.getSettings().value().generationShapeConfig().trimHeight(world);
        if (shape.verticalSize() <= 0) {
            throw new IllegalArgumentException("The JJThunder Overworld has no noise generation height");
        }

        final int chunkSize = 16;
        final int chunkX = Math.floorDiv(originX, chunkSize) * chunkSize;
        final int chunkZ = Math.floorDiv(originZ, chunkSize) * chunkSize;
        final int firstX = Math.floorDiv(chunkX, stepXZ) * stepXZ;
        final int firstY = Math.floorDiv(shape.minimumY(), stepY) * stepY;
        final int firstZ = Math.floorDiv(chunkZ, stepXZ) * stepXZ;
        return new SamplingRegion(
                latticeSize(firstX, chunkX + chunkSize - 1, stepXZ),
                latticeSize(firstY, shape.minimumY() + shape.verticalSize() - 1, stepY),
                latticeSize(firstZ, chunkZ + chunkSize - 1, stepXZ),
                firstX, firstY, firstZ, stepXZ, stepY, stepXZ);
    }

    private static int latticeSize(int firstSample, int lastBlock, int step) {
        // Include the far endpoint of the cell containing the last block.
        return (lastBlock - firstSample) / step + 2;
    }
}
