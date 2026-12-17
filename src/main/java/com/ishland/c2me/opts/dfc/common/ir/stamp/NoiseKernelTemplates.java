package com.ishland.c2me.opts.dfc.common.ir.stamp;

import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.DoubleType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.FloatUtil;
import it.unimi.dsi.fastutil.ints.IntImmutableList;
import net.minecraft.util.math.Interval;
import net.minecraft.util.math.noise.CompositeNoiseSampler;
import net.minecraft.util.math.noise.LatticedNoiseSampler;
import net.minecraft.util.math.noise.LegacyPerlinNoiseSampler;
import net.minecraft.util.math.noise.NoiseSampler;
import net.minecraft.util.math.noise.PerlinNoiseSampler;
import net.minecraft.util.math.noise.SimplexNoiseSampler;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

public final class NoiseKernelTemplates {

    private static final List<IrType> XYZ = List.of(DoubleType.ALL, DoubleType.ALL, DoubleType.ALL);
    private static final ForeignKernelStamp.Template LATTICE = noiseTemplate(XYZ, 1);
    private static final ForeignKernelStamp.Template LEGACY_PERLIN = noiseTemplate(XYZ, 2);
    private static final ForeignKernelStamp.Template END_ISLANDS = noiseTemplate(List.of(IntegerType.BOT, IntegerType.BOT), 1);
    // HIR slots are [volume, outputScale, x, y, z]. The first two are uniform.
    public static final int COMPOSITE_UNIFORM_COUNT = 2;
    private static final ForeignKernelStamp.Template COMPOSITE = noiseTemplate(
            List.of(FloatType.ALL, DoubleType.ALL, DoubleType.ALL, DoubleType.ALL), 1);
    private static final ForeignKernelStamp.TypeRule COMPOSITE_RESULT = (constants, arguments) -> {
        final var payload = (CompositePayload) constants.getFirst();
        final IrType scale = arguments.apply(1);
        if (!scale.isDetermined()) return FloatType.TOP;
        final var factor = (FloatType) scale;
        if (factor.isConstant() && factor.min() == 1.0f) return payload.range();
        return FloatUtil.mul(payload.range(), factor);
    };

    private NoiseKernelTemplates() {
    }

    private static ForeignKernelStamp.Template noiseTemplate(List<IrType> arguments, int constants) {
        final var parameters = KernelNode.launchParameterTypes(arguments);
        // Slot 0 describes the fill. Targets take the remaining arguments and bound constants.
        final int[] permutation = IntStream.range(1, parameters.size() + constants).toArray();
        return new ForeignKernelStamp.Template(ForeignKernelStamp.Kind.C_FUNCTION, parameters, constants, permutation);
    }

    private static FloatType rangeType(Interval range) {
        return range.isNaI() ? FloatType.ALL : FloatType.range(range.getMin(), range.getMax());
    }

    /// Takes i32 block X and Z and returns the final f32 density for the column.
    public static ForeignKernelStamp bindEndIslands(SimplexNoiseSampler islandNoise, Interval range) {
        return END_ISLANDS.build("end_outer_islands", List.of(LatticeData.pack(islandNoise)),
                new ForeignKernelStamp.FixedResult(rangeType(range)));
    }

    public static ForeignKernelStamp bind(Lattice leaf, Interval range) {
        final var result = new ForeignKernelStamp.FixedResult(rangeType(range));
        return switch (leaf.kind()) {
            case LEGACY_PERLIN -> LEGACY_PERLIN.build("legacy_perlin_noise", List.of(leaf.data(), leaf.offsetScale()), result);
            case PERLIN -> LATTICE.build("perlin_noise", List.of(leaf.data()), result);
            case SIMPLEX -> LATTICE.build("simplex_noise", List.of(leaf.data()), result);
        };
    }

    public static ForeignKernelStamp bindComposite(Composite composite, Interval range, Mode mode, double xzScale, double yScale) {
        final var payload = new CompositePayload(composite, rangeType(range), mode, xzScale, yScale);
        return COMPOSITE.build("composite_noise", List.of(payload), COMPOSITE_RESULT);
    }

    /// FILL propagates f64 axis scales and f32 output scale into children sharing one sum.
    /// SHIFTED receives shifted coordinates and finishes each nested sum before weighting it.
    public enum Mode { FILL, SHIFTED }

    /// The range describes the whole noise at unit output scale.
    public record CompositePayload(Composite sampler, FloatType range, Mode mode, double xzScale, double yScale) {
    }

    public sealed interface SamplerData permits Composite, Lattice {
    }

    public record Composite(List<Component> components) implements SamplerData {
        public Composite {
            components = List.copyOf(components);
        }
    }

    public record Component(SamplerData noise, double frequency, float amplitude) {
    }

    public enum LatticeKind { LEGACY_PERLIN, PERLIN, SIMPLEX }

    public record Lattice(LatticeKind kind, LatticeData data, double offsetScale) implements SamplerData {
    }

    /// Snapshot the seeded sampler in accumulation order, retaining nested sum boundaries.
    public static SamplerData pack(NoiseSampler sampler) {
        return switch (sampler) {
            case CompositeNoiseSampler composite -> {
                final var components = new ArrayList<Component>(composite.components.length);
                for (final var layer : composite.components) {
                    components.add(new Component(pack(layer.noise()), layer.frequency(), layer.amplitude()));
                }
                yield new Composite(components);
            }
            // Legacy Perlin extends Perlin and additionally adjusts Y using offsetScale.
            case LegacyPerlinNoiseSampler legacy -> new Lattice(LatticeKind.LEGACY_PERLIN, LatticeData.pack(legacy), legacy.offsetScale);
            case PerlinNoiseSampler perlin -> new Lattice(LatticeKind.PERLIN, LatticeData.pack(perlin), 0.0);
            case SimplexNoiseSampler simplex -> new Lattice(LatticeKind.SIMPLEX, LatticeData.pack(simplex), 0.0);
            default -> throw new UnsupportedOperationException("Unsupported noise sampler: " + sampler.getClass().getName());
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
