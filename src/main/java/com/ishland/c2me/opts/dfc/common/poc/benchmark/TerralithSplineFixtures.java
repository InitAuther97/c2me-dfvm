package com.ishland.c2me.opts.dfc.common.poc.benchmark;

import net.minecraft.registry.DynamicRegistryManager;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Spline;
import net.minecraft.world.gen.densityfunction.BinaryOperationDensityFunction;
import net.minecraft.world.gen.densityfunction.CacheDensityFunction;
import net.minecraft.world.gen.densityfunction.ConstantDensityFunction;
import net.minecraft.world.gen.densityfunction.DensityFunction;
import net.minecraft.world.gen.densityfunction.LerpDensityFunction;
import net.minecraft.world.gen.densityfunction.SplineDensityFunction;

/** Selects the inner spline of an Overworld density function loaded by the server. */
public final class TerralithSplineFixtures {

    private TerralithSplineFixtures() {
    }

    public static Spline<SplineDensityFunction.DensityFunctionWrapper> load(DynamicRegistryManager registries, String root) {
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
}
