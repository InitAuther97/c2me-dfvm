
package com.ishland.c2me.opts.dfc.common.ir;

import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.CacheNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.FindFirstNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.ISTable;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.IntervalSelectNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelArgumentNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelRootNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.group.GroupNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelInvokeNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.PackedVolumeNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.UnpackVolumeNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.spline.SplineNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.value.BeardifierNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.value.LerpNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.value.PowNFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.value.PowerFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.value.ScaleNegativeFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.value.SqueezeFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.value.TestFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.value.TestINode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.DoubleConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.FloatConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.IntConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.AbsFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.AddFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.AddINode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.DivFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.DivINode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.FPConvertNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.LogFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.MaxFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.MaxINode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.MinFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.MinINode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.ModINode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.MulFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.MulINode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.NegateFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.RoundFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.SigNumFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.SqrtFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.SubFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.SubINode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.cond.SelectNode;
import com.ishland.c2me.opts.dfc.common.ir.stamp.ForeignKernelStamp;
import com.ishland.c2me.opts.dfc.common.ir.stamp.NoiseKernelTemplates;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;
import it.unimi.dsi.fastutil.floats.FloatList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.DistanceMetric;
import net.minecraft.util.math.Interval;
import net.minecraft.util.math.Spline;
import net.minecraft.util.math.noise.BlendedNoiseSampler;
import net.minecraft.util.math.noise.CompositeNoiseSampler;
import net.minecraft.util.math.noise.LatticedNoiseSampler;
import net.minecraft.util.math.noise.NoiseSampler;
import net.minecraft.world.gen.densityfunction.BinaryOperationDensityFunction;
import net.minecraft.world.gen.densityfunction.BlendDensityDensityFunction;
import net.minecraft.world.gen.densityfunction.BlendDensityFunction;
import net.minecraft.world.gen.densityfunction.CacheDensityFunction;
import net.minecraft.world.gen.densityfunction.ClampDensityFunction;
import net.minecraft.world.gen.densityfunction.ConstantDensityFunction;
import net.minecraft.world.gen.densityfunction.DensityFunction;
import net.minecraft.world.gen.densityfunction.DensityFunctionTypes;
import net.minecraft.world.gen.densityfunction.DistanceToPointDensityFunction;
import net.minecraft.world.gen.densityfunction.EndOuterIslandsDensityFunction;
import net.minecraft.world.gen.densityfunction.FindTopSurfaceDensityFunction;
import net.minecraft.world.gen.densityfunction.GradientDensityFunction;
import net.minecraft.world.gen.densityfunction.IntervalSelectDensityFunction;
import net.minecraft.world.gen.densityfunction.InterpolatedDensityFunction;
import net.minecraft.world.gen.densityfunction.LerpDensityFunction;
import net.minecraft.world.gen.densityfunction.NoiseDensityFunction;
import net.minecraft.world.gen.densityfunction.OffsetDensityFunction;
import net.minecraft.world.gen.densityfunction.PowerDensityFunction;
import net.minecraft.world.gen.densityfunction.RangeChoiceDensityFunction;
import net.minecraft.world.gen.densityfunction.RoundingDensityFunction;
import net.minecraft.world.gen.densityfunction.SliceDensityFunction;
import net.minecraft.world.gen.densityfunction.SplineDensityFunction;
import net.minecraft.world.gen.densityfunction.SplineDensityFunction.DensityFunctionWrapper;
import net.minecraft.world.gen.densityfunction.UnaryOperationDensityFunction;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// Lowers vanilla {@link DensityFunction} trees into a shared HIR graph.
///
/// Value types map to ordinary IR operations. A {@link KernelInvokeNode}
/// samples the callee at an explicit work item supplied by the caller.
/// A slice is a single invocation with one substituted
/// coordinate; an interpolation samples the eight corners of the lane's
/// containing cell with eight invocations and combines them with vanilla's
/// lerp3. The invocation lowering batches invokes of the same callee into one
/// volume fill with per-lane loads; bit-exactness with vanilla's bulk fill
/// accumulation is intentionally dropped for interpolation.
///
/// An {@link IntervalSelectNode} dispatches to branch kernels through an
/// {@link ISTable}. It supplies the same launch and coordinate operands to
/// each branch.
///
/// Standard body kernels take the packed launch volume followed by the
/// work-item offset. The body unpacks the volume and computes the sample
/// position as origin plus offset. Each kernel body is a pure value DAG attached to a
/// KernelRootNode. Each group has its own lowering instance, so every generated
/// descriptor, including foreign callees, consumes the group's marker.
///
/// A {@link FindFirstNode} predicate receives the shared volume of search
/// lines and the offsets of one probe. It returns whether the density at
/// that probe is positive. Shared density function instances are
/// mapped once per kernel; sharing across a kernel boundary is intentionally
/// not preserved because the work-item space differs. Foreign kernels bind
/// their value operands according to their stamp. The supplied compile context
/// resolves seeded noise before any noise kernel descriptors are created.
/// Unsupported forms throw {@link UnsupportedOperationException}.
public class AstToIR {

    private static final List<IrType> POINT_TYPES = List.of(IntegerType.BOT, IntegerType.BOT, IntegerType.BOT);
    private static final List<IrType> BODY_PARAMETERS = KernelNode.launchParameterTypes(POINT_TYPES);

    private record Point(int x, int y, int z) {
    }

    private record Axis(int origin, int size, int stride, boolean projected) {
        private Axis(int origin, int size, int stride) {
            this(origin, size, stride, false);
        }
    }

    private record Launch(Axis x, Axis y, Axis z) {
    }

    private record Coordinates(Launch launch, Point offset, Point position) {
    }

    private record Kernel(int descriptor, int root, int volume) {
    }

    /// Lowers a single anonymous entry in its own group, first among the roots under START.
    public static GraphContext lower(DensityFunction function, DensityFunction.CompileContext compileContext) {
        final AstToIR lowering = new AstToIR(new GraphContext(), compileContext);
        lowering.buildKernel(function, null);
        return lowering.context;
    }

    /// Each map defines a separate sharing scope. Its keys identify exported
    /// kernels within that group, even when several keys refer to the same DF.
    public static GraphContext lower(Collection<? extends Map<Identifier, ? extends DensityFunction>> groups,
                                     DensityFunction.CompileContext compileContext) {
        if (groups.stream().allMatch(Map::isEmpty)) {
            throw new IllegalArgumentException("HIR requires at least one density function");
        }
        final GraphContext context = new GraphContext();
        for (final var functions : groups) {
            final AstToIR lowering = new AstToIR(context, compileContext);
            for (final var entry : functions.entrySet()) {
                lowering.buildKernel(entry.getValue(), null, entry.getKey().toString());
            }
        }
        return context;
    }

    private final GraphContext context;
    private final DensityFunction.CompileContext compileContext;
    private final IrGraph graph;
    private final int group;
    private final Map<LatticedNoiseSampler, Integer> noiseKernels = new IdentityHashMap<>();
    private int endIslandsKernel = -1;
    private int nextKernelId;

    private AstToIR(GraphContext context, DensityFunction.CompileContext compileContext) {
        this.context = context;
        this.compileContext = Objects.requireNonNull(compileContext, "compileContext");
        this.graph = context.getIrGraph();
        this.group = graph.addNode(GroupNode.TAG);
    }

    /// Builds a density kernel with the standard coordinate arguments and returns
    /// the callee's descriptor id.
    private int buildKernel(DensityFunction function, @Nullable Launch callLaunch) {
        return buildKernel(function, callLaunch, null);
    }

    private int buildKernel(DensityFunction function, @Nullable Launch callLaunch, @Nullable String exportId) {
        final Kernel kernel = createKernel(new KernelNode("df/" + this.nextKernelId++ + ": " + function.getClass().getSimpleName(),
                FloatType.TOP, null, BODY_PARAMETERS, 1, exportId));
        final int value = mapFunction(function, new IdentityHashMap<>(), kernelCoordinates(kernel, callLaunch));
        finishKernel(kernel, value);
        return kernel.descriptor();
    }

    /// Builds a boolean predicate with the standard volume and offset signature.
    private int buildPredicateKernel(DensityFunction function, Launch probeLaunch) {
        final Kernel kernel = createKernel(new KernelNode("predicate/" + this.nextKernelId++ + ": " + function.getClass().getSimpleName(),
                BODY_PARAMETERS, 1));
        final int value = mapFunction(function, new IdentityHashMap<>(), kernelCoordinates(kernel, probeLaunch));
        final int predicate = addNode(TestFPNode.MIN_INCLUSIVE_MAX_INCLUSIVE,
                addNode(FPConvertNode.F2D, value),
                addNode(new DoubleConstantNode(Math.nextUp(0.0))),
                addNode(new DoubleConstantNode(Double.MAX_VALUE)));
        finishKernel(kernel, predicate);
        return kernel.descriptor();
    }

    private Coordinates kernelCoordinates(Kernel kernel, @Nullable Launch callLaunch) {
        final Launch launch = unpackLaunch(kernel.volume(), callLaunch);
        final Point offset = new Point(addArgument(kernel.descriptor(), 1, "offsetX"),
                addArgument(kernel.descriptor(), 2, "offsetY"), addArgument(kernel.descriptor(), 3, "offsetZ"));
        final Point position = new Point(addNode(AddINode.ADD_I, launch.x().origin(), offset.x()),
                addNode(AddINode.ADD_I, launch.y().origin(), offset.y()), addNode(AddINode.ADD_I, launch.z().origin(), offset.z()));
        return new Coordinates(launch, offset, position);
    }

    private Kernel createKernel(KernelNode node) {
        final int descriptor = graph.addNode(node);
        graph.getMemory().appendEdge(group, descriptor);
        final int root = graph.addNode(KernelRootNode.ROOT);
        graph.getMemory().appendEdge(descriptor, root);
        graph.getControl().appendEdge(context.getProgramStart(), root);
        graph.getControl().appendEdge(root, context.getProgramEnd());
        return new Kernel(descriptor, root, addArgument(descriptor, 0, "volume"));
    }

    private int addArgument(int descriptor, int slot, String name) {
        final var kernel = (KernelNode) graph.getNode(descriptor);
        final int argument = graph.addNode(new KernelArgumentNode(slot, name, kernel.parameterTypes().get(slot)));
        graph.getMemory().appendEdge(descriptor, argument);
        return argument;
    }

    private void finishKernel(Kernel kernel, int value) {
        graph.getValue().appendEdge(value, kernel.root());
    }

    private int mapFunction(DensityFunction function, Map<DensityFunction, Integer> mapped, Coordinates coordinates) {
        final Integer existing = mapped.get(function);
        if (existing != null) {
            return existing;
        }
        final int id = switch (function) {
            case DensityFunctionTypes.RegistryEntryHolder holder ->
                    mapFunction(holder.function().value(), mapped, coordinates);
            case ConstantDensityFunction constant ->
                    addNode(new FloatConstantNode(constant.value()));
            case BinaryOperationDensityFunction binary ->
                    mapBinary(binary, mapped, coordinates);
            case UnaryOperationDensityFunction unary ->
                    mapUnary(unary, mapped, coordinates);
            case RoundingDensityFunction rounding ->
                    mapRounding(rounding, mapped, coordinates);
            case PowerDensityFunction power ->
                    mapPower(power, mapped, coordinates);
            case ClampDensityFunction clamp ->
                    mapClamp(clamp, mapped, coordinates);
            case GradientDensityFunction gradient ->
                    mapGradient(gradient, coordinates);
            case DistanceToPointDensityFunction distance ->
                    mapDistanceToPoint(distance, coordinates.position());
            case NoiseDensityFunction noise ->
                    mapNoise(noise, mapped, coordinates);
            case OffsetDensityFunction offset ->
                    mapOffsetNoise(offset, coordinates);
            case BlendedNoiseSampler blendedNoise ->
                    mapBlendedNoise(blendedNoise, coordinates);
            case EndOuterIslandsDensityFunction islands ->
                    mapEndIslands(islands, coordinates);
            case BlendDensityFunction blend ->
                    mapBlend(blend, coordinates);
            // With an absent or empty blender, fill leaves the input unchanged.
            case BlendDensityDensityFunction blend ->
                    mapFunction(blend.input(), mapped, coordinates);
            case IntervalSelectDensityFunction intervalSelect ->
                    mapIntervalSelect(intervalSelect, mapped, coordinates);
            case RangeChoiceDensityFunction rangeChoice ->
                    mapRangeChoice(rangeChoice, mapped, coordinates);
            case CacheDensityFunction cache ->
                    addNode(CacheNode.INSTANCE, mapFunction(cache.input(), mapped, coordinates));
            case SplineDensityFunction spline ->
                    mapSpline(spline.spline(), mapped, coordinates, new IdentityHashMap<>());
            case LerpDensityFunction lerp ->
                    mapLerp(lerp, mapped, coordinates);
            case InterpolatedDensityFunction interpolated ->
                    mapInterpolated(interpolated, coordinates);
            case SliceDensityFunction slice ->
                    mapSlice(slice, coordinates);
            case FindTopSurfaceDensityFunction findTopSurface ->
                    mapFindTopSurface(findTopSurface, coordinates);
            default -> throw new UnsupportedOperationException(
                    "Unsupported density function type: " + function.getClass().getName());
        };
        mapped.put(function, id);
        return id;
    }

    /// Keep fixed endpoints in the knot table. Each dynamic knot has its own
    /// operand slot, but repeated references share the same child computation.
    private int mapSpline(Spline<DensityFunctionWrapper> spline, Map<DensityFunction, Integer> mapped,
                          Coordinates coordinates, Map<Spline<DensityFunctionWrapper>, Integer> splines) {
        final Integer existing = splines.get(spline);
        if (existing != null) return existing;
        final int id = switch (spline) {
            case Spline.FixedFloatFunction<DensityFunctionWrapper> fixed ->
                    addNode(new FloatConstantNode(fixed.value()));
            case Spline.Implementation<DensityFunctionWrapper>(var coordinate, var locations, var values, var derivatives) -> {
                final IntArrayList operands = new IntArrayList();
                operands.add(mapFunction(coordinate.function(), mapped, coordinates));
                final float[] endpoints = new float[values.size()];
                for (int i = 0; i < values.size(); i++) {
                    final var endpoint = values.get(i);
                    if (endpoint instanceof Spline.FixedFloatFunction<DensityFunctionWrapper> fixed) {
                        if (Float.isNaN(fixed.value())) throw new IllegalArgumentException("NaN spline constant");
                        endpoints[i] = fixed.value();
                    } else {
                        endpoints[i] = Float.NaN;
                        operands.add(mapSpline(endpoint, mapped, coordinates, splines));
                    }
                }
                // Snapshot the two arrays owned by Minecraft. The IR can share them from here on.
                yield addNode(new SplineNode(derivatives.clone(), locations.clone(), endpoints), operands.toIntArray());
            }
        };
        splines.put(spline, id);
        return id;
    }

    private int mapBinary(BinaryOperationDensityFunction binary, Map<DensityFunction, Integer> mapped, Coordinates coordinates) {
        final var type = binary.type();
        if (type == BinaryOperationDensityFunction.Type.MIN || type == BinaryOperationDensityFunction.Type.MAX) {
            // Vanilla compiles disjoint ranges to the selected sampler.
            final boolean min = type == BinaryOperationDensityFunction.Type.MIN;
            final var leftRange = binary.left().getRange();
            final var rightRange = binary.right().getRange();
            if (min ? leftRange.getMax() < rightRange.getMin() : leftRange.getMin() > rightRange.getMax()) {
                return mapFunction(binary.left(), mapped, coordinates);
            }
            if (min ? rightRange.getMax() < leftRange.getMin() : rightRange.getMin() > leftRange.getMax()) {
                return mapFunction(binary.right(), mapped, coordinates);
            }
        }

        final int left = mapFunction(binary.left(), mapped, coordinates);
        // Keep zero divisors visible to DivFPNode's diagnostic and constant fold.
        if (type == BinaryOperationDensityFunction.Type.DIV
                && !(binary.left() instanceof ConstantDensityFunction)
                && binary.right() instanceof ConstantDensityFunction(float divisor)
                && divisor != 0.0F) {
            return addNode(MulFPNode.MUL_F, left, addNode(new FloatConstantNode(1.0F / divisor)));
        }
        final int right = mapFunction(binary.right(), mapped, coordinates);
        final var node = switch (type) {
            case ADD -> AddFPNode.ADD_F;
            case SUB -> SubFPNode.SUB_F;
            case MUL -> MulFPNode.MUL_F;
            case DIV -> DivFPNode.DIV_F;
            case MIN -> MinFPNode.MIN_F;
            case MAX -> MaxFPNode.MAX_F;
        };
        return addNode(node, left, right);
    }

    private int mapDistanceToPoint(DistanceToPointDensityFunction function, Point position) {
        final var point = function.point();
        final int deltaX = distanceDelta(point.getX(), position.x());
        final int deltaY = distanceDelta(point.getY(), position.y());
        final int deltaZ = distanceDelta(point.getZ(), position.z());

        final DistanceMetric metric = function.metric();
        return switch (metric) {
            case EUCLIDEAN, EUCLIDEAN_SQUARED -> {
                final int squareX = squareFloat(deltaX);
                final int squareY = squareFloat(deltaY);
                final int squareZ = squareFloat(deltaZ);
                final int squaredDistance = addNode(AddFPNode.ADD_F, addNode(AddFPNode.ADD_F, squareX, squareY), squareZ);
                yield metric == DistanceMetric.EUCLIDEAN ? addNode(SqrtFPNode.SQRT_F, squaredDistance) : squaredDistance;
            }
            case MANHATTAN, CHEBYSHEV -> {
                final int absX = addNode(AbsFPNode.ABS_F, deltaX);
                final int absY = addNode(AbsFPNode.ABS_F, deltaY);
                final int absZ = addNode(AbsFPNode.ABS_F, deltaZ);
                final IrNode combine = metric == DistanceMetric.MANHATTAN ? AddFPNode.ADD_F : MaxFPNode.MAX_F;
                yield addNode(combine, addNode(combine, absX, absY), absZ);
            }
        };
    }

    private int distanceDelta(int target, int coordinate) {
        // Vanilla subtracts the integer coordinates before converting the delta to f32.
        return addNode(FPConvertNode.I2F, addNode(SubINode.SUB_I, addNode(new IntConstantNode(target)), coordinate));
    }

    private int mapNoise(NoiseDensityFunction function, Map<DensityFunction, Integer> mapped, Coordinates coordinates) {
        final NoiseSampler noise = compileContext.getNoiseSampler(function.noise());
        final int volume = packVolume(coordinates.launch());
        final Point position = widenCoordinates(coordinates.position());
        final DensityFunction zero = DensityFunctionTypes.zero();
        final boolean shiftY = !function.shiftY().equals(zero);
        if (!shiftY && function.shiftX().equals(zero) && function.shiftZ().equals(zero)) {
            return mapUnshiftedNoise(noise, volume, position, function.xzScale(), function.yScale(), 1.0f);
        }

        final Point scaled = scaleNoisePosition(position, function.xzScale(), function.yScale());
        final int x = addNoiseShift(scaled.x(), mapFunction(function.shiftX(), mapped, coordinates));
        final int z = addNoiseShift(scaled.z(), mapFunction(function.shiftZ(), mapped, coordinates));
        final int y = shiftY ? addNoiseShift(scaled.y(), mapFunction(function.shiftY(), mapped, coordinates)) : scaled.y();
        return mapShiftedNoise(noise, volume, new Point(x, y, z));
    }

    private int mapOffsetNoise(OffsetDensityFunction function, Coordinates coordinates) {
        final NoiseSampler noise = compileContext.getNoiseSampler(function.offsetNoise());
        final Launch launch = coordinates.launch();
        final Point position = coordinates.position();
        if (function instanceof OffsetDensityFunction.ShiftB) {
            final int one = addNode(new IntConstantNode(1));
            final int zero = addNode(new IntConstantNode(0));
            final Launch transposed = new Launch(launch.z(), launch.x(), new Axis(zero, one, one));
            // ShiftB passes its output scale into the fill, before octave accumulation.
            return mapUnshiftedNoise(noise, packVolume(transposed), widenCoordinates(new Point(position.z(), position.x(), zero)),
                    0.25, 0.25, 4.0f);
        }
        final double yScale = switch (function) {
            case OffsetDensityFunction.Shift ignored -> 0.25;
            case OffsetDensityFunction.ShiftA ignored -> 0.0;
            default -> throw new UnsupportedOperationException("Unsupported offset density function: " + function.getClass().getName());
        };
        final int result = mapUnshiftedNoise(noise, packVolume(launch), widenCoordinates(position), 0.25, yScale, 1.0f);
        return addNode(MulFPNode.MUL_F, result, addNode(new FloatConstantNode(4.0f)));
    }

    private int mapEndIslands(EndOuterIslandsDensityFunction function, Coordinates coordinates) {
        if (endIslandsKernel == -1) {
            // Let Vanilla initialize the simplex sampler with the world's seed and RNG skip.
            final var sampler = (EndOuterIslandsDensityFunction.Sampler) function.compile(compileContext);
            endIslandsKernel = createNoiseKernel(NoiseKernelTemplates.bindEndIslands(sampler.islandNoise()), function.getRange());
        }
        // Vanilla fills each Y column with a single density computed at block X/Z.
        final Launch parent = coordinates.launch();
        final int zero = addNode(new IntConstantNode(0));
        final int one = addNode(new IntConstantNode(1));
        final int volume = packVolume(new Launch(parent.x(), new Axis(zero, one, one), parent.z()));
        return invoke(endIslandsKernel, volume, coordinates.position().x(), coordinates.position().z());
    }

    /// Assume the fallback alpha and offset. Structure weights still depend on the fill.
    private int mapBlend(BlendDensityFunction function, Coordinates coordinates) {
        return switch (function) {
            case BLEND_ALPHA -> addNode(new FloatConstantNode(1.0f));
            case BLEND_OFFSET -> addNode(new FloatConstantNode(0.0f));
            case BEARDIFIER -> {
                final Point offset = coordinates.offset();
                yield addNode(BeardifierNode.BEARDIFIER, packVolume(coordinates.launch()), offset.x(), offset.y(), offset.z());
            }
        };
    }

    private int mapBlendedNoise(BlendedNoiseSampler function, Coordinates coordinates) {
        final var noise = function.createBlendedNoise(compileContext.getRandom(BlendedNoiseSampler.RANDOM_GENERATOR_ID));
        final double xzScale = 684.412 * function.xzScale();
        final double yScale = 684.412 * function.yScale();
        final int volume = packVolume(coordinates.launch());
        final Point position = widenCoordinates(coordinates.position());
        final int main = mapUnshiftedNoise(noise.mainNoise(), volume, position,
                xzScale / function.xzFactor(), yScale / function.yFactor(), 1.0f);
        final int alpha = clampFloat(addNode(AddFPNode.ADD_F, main, addNode(new FloatConstantNode(0.5f))), 0.0f, 1.0f);
        final int min = mapUnshiftedNoise(noise.minLimitNoise(), volume, position, xzScale, yScale, 1.0f);
        final int max = mapUnshiftedNoise(noise.maxLimitNoise(), volume, position, xzScale, yScale, 1.0f);
        return addNode(LerpNode.LERP_EXACT, alpha, min, max);
    }

    private int mapUnshiftedNoise(NoiseSampler noise, int volume, Point position, double xzScale, double yScale, float outputScale) {
        return accumulateNoise(noise, volume, position, xzScale, yScale, outputScale, addNode(new FloatConstantNode(0.0f)));
    }

    /// CompositeNoiseSampler.fill forwards the same output buffer through nested
    /// composites. Round scales before applying them and accumulate leaves in order.
    private int accumulateNoise(NoiseSampler noise, int volume, Point position,
                                double xzScale, double yScale, float outputScale, int sum) {
        if (noise instanceof CompositeNoiseSampler composite) {
            for (final var layer : composite.components) {
                sum = accumulateNoise(layer.noise(), volume, position,
                        xzScale * layer.frequency(), yScale * layer.frequency(), outputScale * layer.amplitude(), sum);
            }
            return sum;
        }
        final int value = invokeNoise(noise, volume, scaleNoisePosition(position, xzScale, yScale));
        return addNoiseLayer(sum, outputScale, value);
    }

    /// Shifted fills apply frequency after the shift. A nested composite returns
    /// its own rounded sum before the enclosing layer applies its amplitude.
    private int mapShiftedNoise(NoiseSampler noise, int volume, Point position) {
        if (noise instanceof CompositeNoiseSampler composite) {
            int sum = addNode(new FloatConstantNode(0.0f));
            for (final var layer : composite.components) {
                final Point input = scaleNoisePosition(position, layer.frequency(), layer.frequency());
                final int value = mapShiftedNoise(layer.noise(), volume, input);
                sum = addNoiseLayer(sum, layer.amplitude(), value);
            }
            return sum;
        }
        return invokeNoise(noise, volume, position);
    }

    private int addNoiseLayer(int sum, float amplitude, int value) {
        final int scaled = addNode(MulFPNode.MUL_F, addNode(new FloatConstantNode(amplitude)), value);
        return addNode(AddFPNode.ADD_F, sum, scaled);
    }

    private Point scaleNoisePosition(Point position, double xzScale, double yScale) {
        final int xz = addNode(new DoubleConstantNode(xzScale));
        final int y = xzScale == yScale ? xz : addNode(new DoubleConstantNode(yScale));
        return new Point(addNode(MulFPNode.MUL_D, position.x(), xz),
                addNode(MulFPNode.MUL_D, position.y(), y),
                addNode(MulFPNode.MUL_D, position.z(), xz));
    }

    private int addNoiseShift(int scaledCoordinate, int shift) {
        return addNode(AddFPNode.ADD_D, scaledCoordinate, addNode(FPConvertNode.F2D, shift));
    }

    private Point widenCoordinates(Point position) {
        return new Point(addNode(FPConvertNode.I2D, position.x()),
                addNode(FPConvertNode.I2D, position.y()), addNode(FPConvertNode.I2D, position.z()));
    }

    private int invokeNoise(NoiseSampler noise, int volume, Point position) {
        if (!(noise instanceof LatticedNoiseSampler lattice)) {
            throw new UnsupportedOperationException("Unsupported noise sampler: " + noise.getClass().getName());
        }
        final int callee = noiseKernels.computeIfAbsent(lattice, sampler ->
                createNoiseKernel(NoiseKernelTemplates.bind(sampler), sampler.getRange()));
        return invoke(callee, volume, position);
    }

    private int createNoiseKernel(ForeignKernelStamp stamp, Interval range) {
        final FloatType type = range.isNaI() ? FloatType.ALL : FloatType.range(range.getMin(), range.getMax());
        final int callee = graph.addNode(new KernelNode(stamp.target(), type, stamp));
        graph.getMemory().appendEdge(group, callee);
        return callee;
    }

    private int mapIntervalSelect(IntervalSelectDensityFunction function, Map<DensityFunction, Integer> mapped, Coordinates coordinates) {
        final int selector = mapFunction(function.input(), mapped, coordinates);
        final int table = graph.addNode(new ISTable(function.thresholds()));
        for (DensityFunction branch : function.functions()) {
            final int callee = buildKernel(branch, coordinates.launch());
            graph.getMemory().appendEdge(callee, table);
        }
        return addIntervalSelect(IntervalSelectNode.INTERVAL_SELECT, selector, table, coordinates);
    }

    private int mapRangeChoice(RangeChoiceDensityFunction function, Map<DensityFunction, Integer> mapped, Coordinates coordinates) {
        final int selector = mapFunction(function.input(), mapped, coordinates);
        final float min = function.minInclusive();
        final float max = function.maxExclusive();
        // Equal thresholds leave the middle branch unreachable for an empty range.
        final FloatList thresholds = min < max ? FloatList.of(min, max) : FloatList.of(0.0F, 0.0F);
        final int table = graph.addNode(new ISTable(thresholds));
        final int outside = buildKernel(function.whenOutOfRange(), coordinates.launch());
        final int inside = buildKernel(function.whenInRange(), coordinates.launch());
        graph.getMemory().appendEdge(outside, table);
        graph.getMemory().appendEdge(inside, table);
        graph.getMemory().appendEdge(outside, table);
        return addIntervalSelect(IntervalSelectNode.RANGE_CHOICE, selector, table, coordinates);
    }

    private int addIntervalSelect(IntervalSelectNode operation, int selector, int table, Coordinates coordinates) {
        final Point offset = coordinates.offset();
        final int select = addNode(operation, selector, packVolume(coordinates.launch()), offset.x(), offset.y(), offset.z());
        graph.getMemory().appendEdge(table, select);
        return select;
    }

    private int mapUnary(UnaryOperationDensityFunction unary, Map<DensityFunction, Integer> mapped, Coordinates coordinates) {
        final int input = mapFunction(unary.input(), mapped, coordinates);
        return switch (unary.type()) {
            case ABS -> addNode(AbsFPNode.ABS_F, input);
            case SQUARE -> squareFloat(input);
            case CUBE -> cubeFloat(input);
            case SQRT -> addNode(SqrtFPNode.SQRT_F, input);
            case HALF_NEGATIVE -> addNode(new ScaleNegativeFPNode(0.5F), FloatType.TOP, input);
            case QUARTER_NEGATIVE -> addNode(new ScaleNegativeFPNode(0.25F), FloatType.TOP, input);
            case RECIPROCAL -> reciprocalFloat(input);
            case NEGATE -> addNode(NegateFPNode.NEGATE_F, input);
            case SQUEEZE -> addNode(SqueezeFPNode.SQUEEZE, FloatType.TOP, clampFloat(input, -1.0F, 1.0F));
            case LOG -> addNode(LogFPNode.LOG_F, input);
            case SIGN -> addNode(SigNumFPNode.SIGNUM_F, input);
        };
    }

    private int mapRounding(RoundingDensityFunction function, Map<DensityFunction, Integer> mapped, Coordinates coordinates) {
        final RoundFPNode operation = switch (function.type()) {
            case FLOOR -> RoundFPNode.FLOOR_F;
            case ROUND -> RoundFPNode.NEAREST_HALF_UP_F;
            case CEIL -> RoundFPNode.CEIL_F;
            case TRUNCATE -> RoundFPNode.TRUNCATE_F;
        };
        final int input = mapFunction(function.input(), mapped, coordinates);
        if (function.multiple() instanceof ConstantDensityFunction(float multiple)) {
            if (multiple == 0.0F) return input;
            if (multiple == 1.0F) return addNode(operation, input);
        }

        final int multiple = mapFunction(function.multiple(), mapped, coordinates);
        final int quotient = addNode(DivFPNode.DIV_F, input, multiple);
        final int scaled = addNode(MulFPNode.MUL_F, addNode(operation, quotient), multiple);
        final int zero = addNode(new FloatConstantNode(0.0F));
        final int isZero = addNode(TestFPNode.MIN_INCLUSIVE_MAX_INCLUSIVE, multiple, zero, zero);
        return addNode(SelectNode.SELECT, FloatType.TOP, isZero, input, scaled);
    }

    private int mapPower(PowerDensityFunction function, Map<DensityFunction, Integer> mapped, Coordinates coordinates) {
        final int base = mapFunction(function.base(), mapped, coordinates);
        // Vanilla gives a literal base precedence over exponent specialization.
        if (!(function.base() instanceof ConstantDensityFunction)
                && function.exponent() instanceof ConstantDensityFunction(float exponent)) {
            final float magnitude = Math.abs(exponent);
            final int specialized;
            if (magnitude == 0.5F) {
                specialized = addNode(SqrtFPNode.SQRT_F, base);
            } else if (magnitude == 2.0F) {
                specialized = squareFloat(base);
            } else if (magnitude == 3.0F) {
                specialized = cubeFloat(base);
            } else {
                specialized = -1;
            }
            if (specialized >= 0) {
                return exponent < 0.0F ? reciprocalFloat(specialized) : specialized;
            }
        }

        // POWER_F's peephole handles the equivalent f32 cases for +1 and -1.
        final int exponent = mapFunction(function.exponent(), mapped, coordinates);
        return addNode(PowerFPNode.POWER_F, base, exponent);
    }

    private int squareFloat(int input) {
        return addNode(PowNFPNode.SQUARE, FloatType.TOP, input);
    }

    private int cubeFloat(int input) {
        return addNode(PowNFPNode.CUBE, FloatType.TOP, input);
    }

    private int reciprocalFloat(int input) {
        return addNode(DivFPNode.DIV_F, addNode(new FloatConstantNode(1.0F)), input);
    }

    private int mapClamp(ClampDensityFunction clamp, Map<DensityFunction, Integer> mapped, Coordinates coordinates) {
        return clampFloat(mapFunction(clamp.input(), mapped, coordinates), clamp.min(), clamp.max());
    }

    private int clampFloat(int input, float lowerBound, float upperBound) {
        final int min = addNode(new FloatConstantNode(lowerBound));
        final int max = addNode(new FloatConstantNode(upperBound));
        return addNode(MinFPNode.MIN_F, addNode(MaxFPNode.MAX_F, input, min), max);
    }

    /// Mirrors vanilla's compiled gradient sampler: `coordinateFactor` is
    /// computed once from the endpoints, then the tiled (clamped, for
    /// CLAMP_TO_EDGE) relative coordinate is multiplied by it and offset by
    /// `fromValue`.
    private int mapGradient(GradientDensityFunction gradient, Coordinates coordinates) {
        final int coordinate = switch (gradient.axis()) {
            case X -> coordinates.position().x();
            case Y -> coordinates.position().y();
            case Z -> coordinates.position().z();
        };
        final int from = gradient.fromCoordinate();
        final int to = gradient.toCoordinate();
        final float factor = (gradient.toValue() - gradient.fromValue()) / (to - from);
        final int local = switch (gradient.tiling()) {
            case CLAMP_TO_EDGE -> {
                final int clamped = addNode(MinINode.MIN_I,
                        addNode(MaxINode.MAX_I, coordinate,
                                addNode(new IntConstantNode(Math.min(from, to)))),
                        addNode(new IntConstantNode(Math.max(from, to))));
                yield addNode(SubINode.SUB_I, clamped, addNode(new IntConstantNode(from)));
            }
            case REPEAT -> addNode(ModINode.MOD_FLOOR,
                    addNode(SubINode.SUB_I, coordinate, addNode(new IntConstantNode(from))),
                    addNode(new IntConstantNode(to - from)));
            case MIRRORED_REPEAT -> {
                final int relative = addNode(SubINode.SUB_I, coordinate, addNode(new IntConstantNode(from)));
                final int range = addNode(new IntConstantNode(to - from));
                final int tileIndex = addNode(DivINode.DIV_FLOOR, relative, range);
                final int localCoordinate = addNode(SubINode.SUB_I, relative,
                        addNode(MulINode.MUL_I, tileIndex, range));
                final int reversed = addNode(SubINode.SUB_I, range, localCoordinate);
                final int parity = addNode(ModINode.MOD_TRUNC, tileIndex, addNode(new IntConstantNode(2)));
                final int even = addNode(TestINode.MIN_INCLUSIVE_MAX_INCLUSIVE, parity,
                        addNode(new IntConstantNode(0)), addNode(new IntConstantNode(0)));
                yield addNode(SelectNode.SELECT, even, localCoordinate, reversed);
            }
        };
        return addNode(AddFPNode.ADD_F,
                addNode(new FloatConstantNode(gradient.fromValue())),
                addNode(MulFPNode.MUL_F,
                        addNode(FPConvertNode.I2F, local),
                        addNode(new FloatConstantNode(factor))));
    }

    /// A lerp blends first and second by alpha, matching MathHelper.lerp:
    /// `first + alpha * (second - first)`, with the sampler's exact
    /// `alpha == 1` fast path. The `alpha == 0` fast path is not modeled. The
    /// optimizer demotes the exact variant when `1.0F` cannot occur.
    private int mapLerp(LerpDensityFunction lerp, Map<DensityFunction, Integer> mapped, Coordinates coordinates) {
        final int alpha = mapFunction(lerp.alpha(), mapped, coordinates);
        final int first = mapFunction(lerp.first(), mapped, coordinates);
        final int second = mapFunction(lerp.second(), mapped, coordinates);
        return addNode(LerpNode.LERP_EXACT, alpha, first, second);
    }

    /// A slice substitutes one axis of the lane's coordinate and samples the
    /// input there: a single per-item invocation, with no combine step.
    private int mapSlice(SliceDensityFunction slice, Coordinates coordinates) {
        return invokeSlice(slice.input(), coordinates, slice.axis(), slice.coordinate());
    }

    private int invokeSlice(DensityFunction function, Coordinates coordinates, Direction.Axis axis, int coordinate) {
        final int fixed = addNode(new IntConstantNode(coordinate));
        final int one = addNode(new IntConstantNode(1));
        final int zero = addNode(new IntConstantNode(0));
        final Launch parent = coordinates.launch();
        final Axis fixedAxis = new Axis(fixed, one, one);
        final Point offset = coordinates.offset();
        final Launch launch = switch (axis) {
            case X -> new Launch(fixedAxis, parent.y(), parent.z());
            case Y -> new Launch(parent.x(), fixedAxis, parent.z());
            case Z -> new Launch(parent.x(), parent.y(), fixedAxis);
        };
        final Point slicedOffset = switch (axis) {
            case X -> new Point(zero, offset.y(), offset.z());
            case Y -> new Point(offset.x(), zero, offset.z());
            case Z -> new Point(offset.x(), offset.y(), zero);
        };
        return invoke(buildKernel(function, launch), launch, slicedOffset);
    }

    /// An interpolator samples the input at the eight corners of the lane's
    /// containing cell and interpolates them with vanilla's lerp3. Each corner
    /// is a per-item invocation (the cell origin and the in-cell position are
    /// derived from the lane's coordinate); batching these invocations into a
    /// single volume fill is the invocation lowering's job.
    private int mapInterpolated(InterpolatedDensityFunction interpolated, Coordinates coordinates) {
        final int cellSizeXzNode = addNode(new IntConstantNode(interpolated.cellSizeXz()));
        final int cellSizeYNode = addNode(new IntConstantNode(interpolated.cellSizeY()));
        final int one = addNode(new IntConstantNode(1));
        final int two = addNode(new IntConstantNode(2));
        final Launch parent = coordinates.launch();
        final Launch launch = new Launch(interpolationAxis(parent.x(), cellSizeXzNode, one, two),
                interpolationAxis(parent.y(), cellSizeYNode, one, two), interpolationAxis(parent.z(), cellSizeXzNode, one, two));
        final int callee = buildKernel(interpolated.input(), launch);
        final int volume = packVolume(launch);
        final Point position = coordinates.position();

        final int xInCell = addNode(ModINode.MOD_FLOOR, position.x(), cellSizeXzNode);
        final int yInCell = addNode(ModINode.MOD_FLOOR, position.y(), cellSizeYNode);
        final int zInCell = addNode(ModINode.MOD_FLOOR, position.z(), cellSizeXzNode);
        final int cellX = addNode(SubINode.SUB_I, addNode(SubINode.SUB_I, position.x(), xInCell), launch.x().origin());
        final int cellY = addNode(SubINode.SUB_I, addNode(SubINode.SUB_I, position.y(), yInCell), launch.y().origin());
        final int cellZ = addNode(SubINode.SUB_I, addNode(SubINode.SUB_I, position.z(), zInCell), launch.z().origin());
        final int nextX = addNode(AddINode.ADD_I, cellX, cellSizeXzNode);
        final int nextY = addNode(AddINode.ADD_I, cellY, cellSizeYNode);
        final int nextZ = addNode(AddINode.ADD_I, cellZ, cellSizeXzNode);

        final int alphaX = floatDivide(xInCell, interpolated.cellSizeXz());
        final int alphaY = floatDivide(yInCell, interpolated.cellSizeY());
        final int alphaZ = floatDivide(zInCell, interpolated.cellSizeXz());

        final int v000 = invoke(callee, volume, new Point(cellX, cellY, cellZ));
        final int v100 = invoke(callee, volume, new Point(nextX, cellY, cellZ));
        final int v010 = invoke(callee, volume, new Point(cellX, nextY, cellZ));
        final int v110 = invoke(callee, volume, new Point(nextX, nextY, cellZ));
        final int v001 = invoke(callee, volume, new Point(cellX, cellY, nextZ));
        final int v101 = invoke(callee, volume, new Point(nextX, cellY, nextZ));
        final int v011 = invoke(callee, volume, new Point(cellX, nextY, nextZ));
        final int v111 = invoke(callee, volume, new Point(nextX, nextY, nextZ));

        // MathHelper.lerp3: lerp(alphaZ, lerp2(alphaX, alphaY, lower),
        // lerp2(alphaX, alphaY, upper))
        final int lower = addNode(LerpNode.LERP, alphaY,
                addNode(LerpNode.LERP, alphaX, v000, v100),
                addNode(LerpNode.LERP, alphaX, v010, v110));
        final int upper = addNode(LerpNode.LERP, alphaY,
                addNode(LerpNode.LERP, alphaX, v001, v101),
                addNode(LerpNode.LERP, alphaX, v011, v111));
        return addNode(LerpNode.LERP, alphaZ, lower, upper);
    }

    /// Covers both corners of every cell reached by the parent samples.
    private Axis interpolationAxis(Axis parent, int cellSize, int one, int two) {
        if (parent.projected()) return parent;
        final int firstCell = addNode(DivINode.DIV_FLOOR, parent.origin(), cellSize);
        final int lastOffset = addNode(MulINode.MUL_I, addNode(SubINode.SUB_I, parent.size(), one), parent.stride());
        final int lastCell = addNode(DivINode.DIV_FLOOR, addNode(AddINode.ADD_I, parent.origin(), lastOffset), cellSize);
        final int origin = addNode(MulINode.MUL_I, firstCell, cellSize);
        final int size = addNode(AddINode.ADD_I, addNode(SubINode.SUB_I, lastCell, firstCell), two);
        return new Axis(origin, size, cellSize);
    }

    /// FindTopSurface samples the upper bound at (x, 0, z) (vanilla wraps the
    /// compiled sampler in a Y-slice at 0), floors it down onto the cell grid
    /// and scans from there toward lowerBound in cellHeight steps for the
    /// first position where the density is positive, falling back to
    /// lowerBound. The descent is expressed as a negative step; when the
    /// floored upper bound is at or below lowerBound the scan is empty and
    /// {@link FindFirstNode} returns lowerBound without probing, matching
    /// vanilla. The shared probe volume describes the X/Z grid, with the
    /// actual Y coordinate supplied by each probe.
    private int mapFindTopSurface(FindTopSurfaceDensityFunction function, Coordinates coordinates) {
        final Launch parent = coordinates.launch();
        final Launch probeLaunch = new Launch(parent.x(), projectedAxis(), parent.z());
        final int predicate = buildPredicateKernel(function.density(), probeLaunch);
        final int cellHeight = function.cellHeight();
        final int upperBound = invokeSlice(function.upperBound(), coordinates, Direction.Axis.Y, 0);
        // topY = floor(upperBound / cellHeight) * cellHeight
        final int topY = addNode(MulINode.MUL_I,
                addNode(FPConvertNode.F2I, addNode(RoundFPNode.FLOOR_F,
                        addNode(DivFPNode.DIV_F, upperBound, addNode(new FloatConstantNode(cellHeight))))),
                addNode(new IntConstantNode(cellHeight)));
        final int findFirst = addNode(FindFirstNode.SCAN_Y,
                packVolume(probeLaunch),
                addNode(new IntConstantNode(-cellHeight)),
                addNode(new IntConstantNode(function.lowerBound())),
                topY,
                coordinates.offset().x(),
                coordinates.offset().z());
        graph.getMemory().appendEdge(predicate, findFirst);
        return addNode(FPConvertNode.I2F, findFirst);
    }

    private Axis projectedAxis() {
        final int zero = addNode(new IntConstantNode(0));
        final int one = addNode(new IntConstantNode(1));
        return new Axis(zero, zero, one, true);
    }

    private Launch unpackLaunch(int volume, @Nullable Launch callLaunch) {
        return new Launch(
                callLaunch != null && callLaunch.x().projected() ? projectedAxis() : new Axis(
                        addNode(UnpackVolumeNode.ORIGIN_X, volume), addNode(UnpackVolumeNode.SIZE_X, volume), addNode(UnpackVolumeNode.STRIDE_X, volume)),
                callLaunch != null && callLaunch.y().projected() ? projectedAxis() : new Axis(
                        addNode(UnpackVolumeNode.ORIGIN_Y, volume), addNode(UnpackVolumeNode.SIZE_Y, volume), addNode(UnpackVolumeNode.STRIDE_Y, volume)),
                callLaunch != null && callLaunch.z().projected() ? projectedAxis() : new Axis(
                        addNode(UnpackVolumeNode.ORIGIN_Z, volume), addNode(UnpackVolumeNode.SIZE_Z, volume), addNode(UnpackVolumeNode.STRIDE_Z, volume)));
    }

    private int packVolume(Launch launch) {
        return addNode(PackedVolumeNode.PACK,
                launch.x().origin(), launch.y().origin(), launch.z().origin(),
                launch.x().size(), launch.y().size(), launch.z().size(),
                launch.x().stride(), launch.y().stride(), launch.z().stride());
    }

    private int invoke(int callee, Launch launch, Point workItem) {
        return invoke(callee, packVolume(launch), workItem);
    }

    private int invoke(int callee, int volume, Point workItem) {
        return invoke(callee, volume, workItem.x(), workItem.y(), workItem.z());
    }

    private int invoke(int callee, int... arguments) {
        final int invoke = addNode(KernelInvokeNode.INVOKE, FloatType.TOP, arguments);
        graph.getMemory().appendEdge(callee, invoke);
        return invoke;
    }

    /// `(float) value / cellSize`, matching vanilla's float division of the
    /// converted operands.
    private int floatDivide(int value, int cellSize) {
        return addNode(DivFPNode.DIV_F,
                addNode(FPConvertNode.I2F, value),
                addNode(new FloatConstantNode(cellSize)));
    }

    private int addNode(IrNode node, int... valueOperands) {
        return addNode(node, node.initialType(), valueOperands);
    }

    private int addNode(IrNode node, IrType initialType, int... valueOperands) {
        final int id = graph.addNode(node, initialType);
        for (final int operand : valueOperands) {
            graph.getValue().appendEdge(operand, id);
        }
        return id;
    }
}
