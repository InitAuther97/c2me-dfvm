package com.ishland.c2me.opts.dfc.common.ir.stamp;

import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.DoubleType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;
import it.unimi.dsi.fastutil.ints.IntImmutableList;
import net.minecraft.util.math.noise.LatticedNoiseSampler;
import net.minecraft.util.math.noise.LegacyPerlinNoiseSampler;
import net.minecraft.util.math.noise.PerlinNoiseSampler;
import net.minecraft.util.math.noise.SimplexNoiseSampler;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.stream.IntStream;

public final class NoiseKernelTemplates {

    private static final List<IrType> XYZ = List.of(DoubleType.ALL, DoubleType.ALL, DoubleType.ALL);
    private static final ForeignKernelStamp.Template LATTICE = noiseTemplate(XYZ, 1);
    private static final ForeignKernelStamp.Template LEGACY_PERLIN = noiseTemplate(XYZ, 2);
    private static final ForeignKernelStamp.Template END_ISLANDS = noiseTemplate(List.of(IntegerType.BOT, IntegerType.BOT), 1);

    private NoiseKernelTemplates() {
    }

    private static ForeignKernelStamp.Template noiseTemplate(List<IrType> coordinates, int constants) {
        final var parameters = KernelNode.launchParameterTypes(coordinates);
        // Slot 0 describes the fill. Targets take coordinates and bound constants.
        final int[] permutation = IntStream.range(1, parameters.size() + constants).toArray();
        return new ForeignKernelStamp.Template(ForeignKernelStamp.Kind.C_FUNCTION, parameters, constants, permutation);
    }

    /// Takes i32 block X and Z and returns the final f32 density for the column.
    public static ForeignKernelStamp bindEndIslands(SimplexNoiseSampler islandNoise) {
        return END_ISLANDS.build("end_outer_islands", List.of(LatticeData.pack(islandNoise)));
    }

    public static ForeignKernelStamp bind(LatticedNoiseSampler sampler) {
        final LatticeData data = LatticeData.pack(sampler);
        return switch (sampler) {
            // Legacy Perlin extends Perlin and additionally adjusts Y using offsetScale.
            case LegacyPerlinNoiseSampler legacy -> LEGACY_PERLIN.build("legacy_perlin_noise", List.of(data, legacy.offsetScale));
            case PerlinNoiseSampler ignored -> LATTICE.build("perlin_noise", List.of(data));
            case SimplexNoiseSampler ignored -> LATTICE.build("simplex_noise", List.of(data));
            default -> throw new UnsupportedOperationException("Unsupported lattice sampler: " + sampler.getClass().getName());
        };
    }

    /// Immutable snapshot for structural stamp equality. Permutation byte i
    /// occupies bits 8*(i % 4) through 8*(i % 4)+7 of word i / 4.
    public record LatticeData(double originX, double originY, double originZ, IntImmutableList permutation) {
        private static LatticeData pack(LatticedNoiseSampler sampler) {
            final int[] words = new int[256 / Integer.BYTES];
            ByteBuffer.wrap(sampler.permutation).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(words);
            return new LatticeData(sampler.originX, sampler.originY, sampler.originZ, new IntImmutableList(words));
        }
    }
}
