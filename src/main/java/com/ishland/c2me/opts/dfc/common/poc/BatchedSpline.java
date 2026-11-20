package com.ishland.c2me.opts.dfc.common.poc;

import com.ishland.c2me.opts.dfc.mixin.accessor.SampleBufferAccessor;
import net.minecraft.util.function.ToFloatFunction;
import net.minecraft.util.math.Interval;
import net.minecraft.util.math.Spline;
import net.minecraft.util.math.noise.SamplingRegion;
import net.minecraft.world.gen.densityfunction.DensityFunction;
import net.minecraft.world.gen.densityfunction.SplineDensityFunction;
import net.minecraft.world.gen.sampler.PooledSampleBuffer;
import net.minecraft.world.gen.sampler.SampleBuffer;
import net.minecraft.world.gen.sampler.Sampler;
import net.minecraft.world.gen.sampler.SamplingContext;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Prototype spline sampler with uniform interval bucketing and grouped child evaluation.
 * Construct with {@code new BatchedSpline(compileContext, densityFunction.spline())}.
 *
 * <p>Coordinates are filled lazily for the entire region, as in Minecraft's batch strategy.
 * Spline evaluation uses bounded chunks. Inputs are bucketed uniformly into intervals;
 * range-covering NaN endpoints mark outer buckets for subsequent extrapolation. Small groups
 * use scalar recursion. Shared sub-splines are memoized per position,
 * including NaN results. Interpolation arithmetic runs in separate contiguous array loops
 * suitable for JIT vectorization; this prototype does not require the incubating Vector API.
 * With the SampleBuffer accessor mixin applied, coordinate reads use backing arrays and
 * completed chunks use bulk array copies. Plain JVM runs use a cached VarHandle when
 * the backing field is accessible, retaining get/set as a fallback.
 *
 * <p>Compilation snapshots spline tables. Callers can retain a {@link Workspace} for repeated
 * prefilled evaluations. Otherwise, evaluation scratch is local to each call. Scratch is bounded
 * by the chunk size and compiled spline graph rather than the whole region. Memo readiness is
 * reset for every chunk; values never carry over between calls.
 * Coordinate buffers remain live until {@link #fill} finishes. This class is standalone and
 * does not replace Minecraft's spline sampler or participate in IR lowering.
 */
public final class BatchedSpline implements Sampler {

    public static final int DEFAULT_BATCH_SIZE = 1024;
    public static final int DEFAULT_MIN_GROUP_SIZE = 16;

    private final Node root;
    private final Sampler[] coordinates;
    private final int nodeCount;
    private final int batchSize;
    private final int minimumGroupSize;

    public BatchedSpline(DensityFunction.CompileContext context,
                         Spline<SplineDensityFunction.DensityFunctionWrapper> spline) {
        this(spline, wrapper -> wrapper.function().compile(context));
    }

    /** Allows using already compiled coordinate samplers or other spline coordinate types. */
    public <I extends ToFloatFunction<?>> BatchedSpline(
            Spline<I> spline, Function<? super I, ? extends Sampler> coordinateCompiler) {
        this(spline, coordinateCompiler, DEFAULT_BATCH_SIZE, DEFAULT_MIN_GROUP_SIZE);
    }

    /**
     * @param batchSize maximum number of positions held in spline evaluation scratch
     * @param minimumGroupSize groups smaller than this use memoized scalar recursion
     */
    public <I extends ToFloatFunction<?>> BatchedSpline(
            Spline<I> spline, Function<? super I, ? extends Sampler> coordinateCompiler,
            int batchSize, int minimumGroupSize) {
        if (batchSize <= 0 || minimumGroupSize <= 0) {
            throw new IllegalArgumentException("Batch size and minimum group size must be positive");
        }
        final Builder<I> builder = new Builder<>(Objects.requireNonNull(coordinateCompiler));
        this.root = builder.compile(Objects.requireNonNull(spline));
        this.coordinates = builder.coordinates.toArray(Sampler[]::new);
        this.nodeCount = builder.nodes.size();
        this.batchSize = batchSize;
        this.minimumGroupSize = minimumGroupSize;
    }

    @Override
    public void fill(SamplingContext context, SampleBuffer output, SamplingRegion region) {
        if (output.count() != region.getVolume()) {
            throw new IllegalArgumentException("Output size must match the sampling region");
        }
        if (root.coordinate < 0) {
            output.fill(root.constant);
            return;
        }
        try (BatchCoordinates input = new BatchCoordinates(context, region, coordinates)) {
            fillBatch(input, output, new Evaluation(nodeCount, Math.min(batchSize, output.count())));
        }
    }

    /**
     * Evaluates already sampled coordinates without allocating or filling coordinate buffers.
     * Arrays follow the order in which {@code coordinateCompiler} was called at construction,
     * contain at least {@code output.count()} positions, and must remain unchanged during this call.
     * Inputs must respect the coordinate functions' declared {@code getRange()} bounds.
     * Use the workspace overload to reuse evaluation scratch between calls.
     */
    public void fillPrefilled(SampleBuffer output, float[][] coordinateInputs) {
        validatePrefilledInputs(output, coordinateInputs);
        if (root.coordinate < 0) {
            output.fill(root.constant);
            return;
        }
        fillPrefilledUnchecked(output, coordinateInputs, createWorkspace());
    }

    /** Creates caller-owned scratch for this sampler. Do not share a workspace between concurrent calls. */
    public Workspace createWorkspace() {
        return new Workspace(this);
    }

    /** Reuses caller-owned scratch, growing memo buffers and frames lazily as paths are reached. */
    public void fillPrefilled(SampleBuffer output, float[][] coordinateInputs, Workspace workspace) {
        if (workspace.owner != this) throw new IllegalArgumentException("Workspace belongs to another spline");
        validatePrefilledInputs(output, coordinateInputs);
        if (root.coordinate < 0) {
            output.fill(root.constant);
            return;
        }
        fillPrefilledUnchecked(output, coordinateInputs, workspace);
    }

    private void validatePrefilledInputs(SampleBuffer output, float[][] coordinateInputs) {
        if (coordinateInputs.length != coordinates.length) {
            throw new IllegalArgumentException("Expected " + coordinates.length + " coordinate arrays");
        }
        for (int i = 0; i < coordinateInputs.length; i++) {
            if (coordinateInputs[i] == null || coordinateInputs[i].length < output.count()) {
                throw new IllegalArgumentException("Coordinate " + i + " does not cover the output");
            }
        }
    }

    private void fillPrefilledUnchecked(SampleBuffer output, float[][] coordinateInputs, Workspace workspace) {
        workspace.prefilledCoordinates.elements = coordinateInputs;
        try {
            fillBatch(workspace.prefilledCoordinates, output, workspace.evaluation);
        } finally {
            workspace.prefilledCoordinates.elements = null;
        }
    }

    private void fillBatch(Coordinates input, SampleBuffer output, Evaluation evaluation) {
        final int capacity = Math.min(evaluation.capacity, output.count());
        final float[] outputElements = backingArray(output);
        evaluation.coordinates = input;
        try {
            int base = 0;
            while (base < output.count()) {
                final int count = Math.min(capacity, output.count() - base);
                evaluation.begin(base);
                evaluate(root, evaluation.positions, count, evaluation, 0);
                final float[] values = evaluation.memo(root).values;
                if (outputElements != null) {
                    System.arraycopy(values, 0, outputElements, base, count);
                } else {
                    for (int i = 0; i < count; i++) output.set(base + i, values[i]);
                }
                base += count;
            }
        } finally {
            evaluation.coordinates = null;
        }
    }

    private static float[] backingArray(SampleBuffer buffer) {
        if (buffer instanceof SampleBufferAccessor accessor) return accessor.c2me$dfc$getElements();
        final VarHandle elements = PlainBufferAccess.ELEMENTS;
        return elements != null ? (float[]) elements.get(buffer) : null;
    }

    /** Resolved once, only when buffers have not been transformed by Mixin. */
    private static final class PlainBufferAccess {
        private static final VarHandle ELEMENTS = findElements();

        private static VarHandle findElements() {
            try {
                return MethodHandles.privateLookupIn(SampleBuffer.class, MethodHandles.lookup())
                        .findVarHandle(SampleBuffer.class, "elems", float[].class);
            } catch (ReflectiveOperationException e) {
                // The mapped field name may be unavailable outside a development runtime.
                return null;
            }
        }
    }

    @Override
    public float sample(SamplingContext context, int x, int y, int z) {
        if (root.coordinate < 0) return root.constant;
        final SingleCoordinates input = new SingleCoordinates(context, coordinates, x, y, z);
        final Evaluation evaluation = new Evaluation(nodeCount, 1);
        evaluation.coordinates = input;
        return sample(root, 0, evaluation);
    }

    private void evaluate(Node node, int[] positions, int count, Evaluation evaluation, int depth) {
        final Memo memo = evaluation.memo(node);
        if (node.firstEndpoint == node.lastEndpoint && node.children[node.firstEndpoint] == null) {
            final float location = node.locations[node.firstEndpoint];
            final float derivative = node.derivatives[node.firstEndpoint];
            final float value = node.constants[node.firstEndpoint];
            final float[] coordinateElements = evaluation.coordinates.array(node.coordinate);
            for (int i = 0; i < count; i++) {
                final int position = positions[i];
                if (memo.ready.get(position)) continue;
                final int inputIndex = evaluation.base + position;
                final float input = coordinateElements != null ? coordinateElements[inputIndex]
                        : evaluation.coordinates.get(node.coordinate, inputIndex);
                memo.values[position] = derivative == 0.0F ? value : value + derivative * (input - location);
                memo.ready.set(position);
            }
            return;
        }
        final Frame frame = evaluation.frame(depth, node.groups.length);
        int missingCount = 0;
        for (int i = 0; i < count; i++) {
            final int position = positions[i];
            if (!memo.ready.get(position)) frame.positions[missingCount++] = position;
        }
        if (missingCount == 0) return;

        final float[] coordinateElements = evaluation.coordinates.array(node.coordinate);
        for (int i = 0; i < missingCount; i++) {
            final int position = frame.positions[i];
            final int inputIndex = evaluation.base + position;
            final float input = coordinateElements != null ? coordinateElements[inputIndex]
                    : evaluation.coordinates.get(node.coordinate, inputIndex);
            final int range = findRange(node.locations, input);
            frame.inputs[i] = input;
            frame.enqueue(range, i);
        }

        int blendCount = 0;
        for (int i = 0; i < frame.activeGroupCount; i++) {
            final int groupIndex = frame.activeGroups[i];
            final Group group = node.groups[groupIndex];
            int groupCount = 0;
            for (int slot = frame.heads[groupIndex]; slot >= 0; slot = frame.next[slot]) {
                frame.groupSlots[groupCount] = slot;
                frame.groupPositions[groupCount++] = frame.positions[slot];
            }
            if (groupCount < minimumGroupSize) {
                for (int j = 0; j < groupCount; j++) {
                    final int position = frame.groupPositions[j];
                    if (group.left != null) sample(group.left, position, evaluation);
                    if (group.right != null) sample(group.right, position, evaluation);
                }
            } else {
                if (group.left != null) evaluate(group.left, frame.groupPositions, groupCount, evaluation, depth + 1);
                if (group.right != null) evaluate(group.right, frame.groupPositions, groupCount, evaluation, depth + 1);
            }
            if (group.extrapolationEndpoint >= 0) {
                final int endpoint = group.extrapolationEndpoint;
                final float[] values = group.left != null ? evaluation.memo(group.left).values : null;
                for (int j = 0; j < groupCount; j++) {
                    final int position = frame.groupPositions[j];
                    final float value = values != null ? values[position] : node.constants[endpoint];
                    memo.values[position] = outside(node, endpoint, frame.inputs[frame.groupSlots[j]], value);
                    memo.ready.set(position);
                }
                continue;
            }
            final int range = group.range;
            final float width = node.locations[range + 1] - node.locations[range];
            final float[] leftValues = group.left != null ? evaluation.memo(group.left).values : null;
            final float[] rightValues = group.right != null ? evaluation.memo(group.right).values : null;
            for (int j = 0; j < groupCount; j++) {
                final int position = frame.groupPositions[j];
                final int blend = blendCount++;
                frame.blendPositions[blend] = position;
                frame.widths[blend] = width;
                frame.alphas[blend] = (frame.inputs[frame.groupSlots[j]] - node.locations[range]) / width;
                frame.leftDerivatives[blend] = node.derivatives[range];
                frame.rightDerivatives[blend] = node.derivatives[range + 1];
                frame.left[blend] = leftValues != null ? leftValues[position] : node.constants[range];
                frame.right[blend] = rightValues != null ? rightValues[position] : node.constants[range + 1];
            }
        }

        blend(frame, blendCount);
        for (int i = 0; i < blendCount; i++) {
            final int position = frame.blendPositions[i];
            memo.values[position] = frame.results[i];
            memo.ready.set(position);
        }
    }

    /** Kept separate from interval search, recursion, and result scattering. */
    private static void blend(Frame frame, int count) {
        final float[] left = frame.left;
        final float[] right = frame.right;
        final float[] widths = frame.widths;
        final float[] alphas = frame.alphas;
        final float[] leftDerivatives = frame.leftDerivatives;
        final float[] rightDerivatives = frame.rightDerivatives;
        final float[] results = frame.results;
        for (int i = 0; i < count; i++) {
            final float y1 = left[i];
            final float y2 = right[i];
            final float t = alphas[i];
            final float a = leftDerivatives[i] * widths[i] - (y2 - y1);
            final float b = -rightDerivatives[i] * widths[i] + (y2 - y1);
            results[i] = (y1 + t * (y2 - y1)) + t * (1.0F - t) * (a + t * (b - a));
        }
    }

    private static float sample(Node node, int position, Evaluation evaluation) {
        final Memo memo = evaluation.memo(node);
        if (memo.ready.get(position)) return memo.values[position];
        final float result;
        if (node.coordinate < 0) {
            result = node.constant;
        } else {
            final float input = evaluation.coordinates.get(node.coordinate, evaluation.base + position);
            final int range = findRange(node.locations, input);
            final int endpoint = node.groups[range].extrapolationEndpoint;
            if (endpoint >= 0) {
                result = outside(node, endpoint, input, endpoint(node, endpoint, position, evaluation));
            } else {
                final float width = node.locations[range + 1] - node.locations[range];
                final float t = (input - node.locations[range]) / width;
                final float y1 = endpoint(node, range, position, evaluation);
                final float y2 = endpoint(node, range + 1, position, evaluation);
                final float a = node.derivatives[range] * width - (y2 - y1);
                final float b = -node.derivatives[range + 1] * width + (y2 - y1);
                result = (y1 + t * (y2 - y1)) + t * (1.0F - t) * (a + t * (b - a));
            }
        }
        memo.values[position] = result;
        memo.ready.set(position);
        return result;
    }

    private static float endpoint(Node node, int endpoint, int position, Evaluation evaluation) {
        final Node child = node.children[endpoint];
        return child == null ? node.constants[endpoint] : sample(child, position, evaluation);
    }

    private static float outside(Node node, int endpoint, float input, float value) {
        final float derivative = node.derivatives[endpoint];
        // In particular, avoid 0 * infinity or 0 * NaN when the derivative is zero.
        return derivative == 0.0F ? value : value + derivative * (input - node.locations[endpoint]);
    }

    /** Fixed-trip predecessor search over intervals; construction covers the coordinate range. */
    private static int findRange(float[] locations, float input) {
        int left = 0, right = locations.length - 2;
        final int loopTrip = 32 - Integer.numberOfLeadingZeros(right);
        for (int i = 0; i < loopTrip; i++) {
            final int middle = (left + right + 1) >>> 1;
            final int mask = input < locations[middle] ? -1 : 0;
            right ^= (right ^ (middle - 1)) & mask;
            left ^= (left ^ middle) & ~mask;
        }
        return left;
    }

    private record Group(int range, Node left, Node right, int extrapolationEndpoint) {
    }

    private static final class Node {
        private final int id;
        private final int coordinate;
        private final float constant;
        private final float[] locations;
        private final float[] derivatives;
        private final float[] constants;
        private final Node[] children;
        private final int firstEndpoint, lastEndpoint;
        private final Group[] groups;

        private Node(int id, int coordinate, float constant, float[] locations, float[] derivatives,
                      float[] constants, Node[] children, int firstEndpoint, int lastEndpoint) {
            this.id = id;
            this.coordinate = coordinate;
            this.constant = constant;
            this.locations = locations;
            this.derivatives = derivatives;
            this.constants = constants;
            this.children = children;
            this.firstEndpoint = firstEndpoint;
            this.lastEndpoint = lastEndpoint;
            this.groups = new Group[Math.max(0, locations.length - 1)];
            for (int range = 0; range < groups.length; range++) {
                final int endpoint = range < firstEndpoint ? firstEndpoint : range >= lastEndpoint ? lastEndpoint : -1;
                groups[range] = endpoint >= 0
                        ? new Group(range, children[endpoint], null, endpoint)
                        : new Group(range, children[range], children[range + 1], -1);
            }
        }
    }

    private static final class Builder<I extends ToFloatFunction<?>> {
        private final Function<? super I, ? extends Sampler> compiler;
        private final Map<I, Integer> coordinateIndices = new HashMap<>();
        private final ArrayList<Sampler> coordinates = new ArrayList<>();
        private final Map<Spline<I>, Node> nodes = new HashMap<>();

        private Builder(Function<? super I, ? extends Sampler> compiler) {
            this.compiler = compiler;
        }

        private Node compile(Spline<I> spline) {
            final Node existing = nodes.get(spline);
            if (existing != null) return existing;
            final Node node;
            switch (spline) {
                case Spline.FixedFloatFunction<I> fixed ->
                        node = new Node(nodes.size(), -1, fixed.value(), new float[0], new float[0], new float[0], new Node[0], 0, -1);
                case Spline.Implementation<I> multipoint -> {
                    final I coordinate = multipoint.locationFunction();
                    Integer coordinateIndex = coordinateIndices.get(coordinate);
                    if (coordinateIndex == null) {
                        coordinateIndex = coordinates.size();
                        coordinates.add(Objects.requireNonNull(compiler.apply(coordinate), "Compiled coordinate sampler"));
                        coordinateIndices.put(coordinate, coordinateIndex);
                    }
                    final int count = multipoint.values().size();
                    final Interval inputRange = coordinate.getRange();
                    final float min = inputRange.isNaI() ? Float.NEGATIVE_INFINITY : inputRange.getMin();
                    final float max = inputRange.isNaI() ? Float.POSITIVE_INFINITY : inputRange.getMax();
                    final boolean extendLower = min < multipoint.locations()[0];
                    // Intervals are half-open: retain extrapolation at the last real knot itself.
                    final boolean extendUpper = max >= multipoint.locations()[count - 1];
                    final int first = extendLower ? 1 : 0;
                    final int last = first + count - 1;
                    final int length = count + first + (extendUpper ? 1 : 0);
                    final float[] locations = new float[length];
                    final float[] derivatives = new float[length];
                    final float[] constants = new float[length];
                    final Node[] children = new Node[length];
                    System.arraycopy(multipoint.locations(), 0, locations, first, count);
                    System.arraycopy(multipoint.derivatives(), 0, derivatives, first, count);
                    if (extendLower) {
                        locations[0] = min;
                        derivatives[0] = constants[0] = Float.NaN;
                    }
                    if (extendUpper) {
                        locations[length - 1] = Math.nextUp(max);
                        derivatives[length - 1] = constants[length - 1] = Float.NaN;
                    }
                    for (int i = 0; i < count; i++) {
                        final Spline<I> value = multipoint.values().get(i);
                        if (value instanceof Spline.FixedFloatFunction<I> fixed) constants[first + i] = fixed.value();
                        else children[first + i] = compile(value);
                    }
                    node = new Node(nodes.size(), coordinateIndex, 0.0F, locations, derivatives, constants, children, first, last);
                }
            }
            nodes.put(spline, node);
            return node;
        }
    }

    @FunctionalInterface
    private interface Coordinates {
        float get(int coordinate, int position);

        default float[] array(int coordinate) {
            return null;
        }
    }

    private static final class PrefilledCoordinates implements Coordinates {
        private float[][] elements;

        @Override
        public float get(int coordinate, int position) {
            return elements[coordinate][position];
        }

        @Override
        public float[] array(int coordinate) {
            return elements[coordinate];
        }
    }

    private static final class BatchCoordinates implements Coordinates, AutoCloseable {
        private final SamplingContext context;
        private final SamplingRegion region;
        private final Sampler[] samplers;
        private final PooledSampleBuffer[] buffers;
        private final float[][] elements;

        private BatchCoordinates(SamplingContext context, SamplingRegion region, Sampler[] samplers) {
            this.context = context;
            this.region = region;
            this.samplers = samplers;
            this.buffers = new PooledSampleBuffer[samplers.length];
            this.elements = new float[samplers.length][];
        }

        @Override
        public float get(int coordinate, int position) {
            final PooledSampleBuffer buffer = buffer(coordinate);
            final float[] values = elements[coordinate];
            return values != null ? values[position] : buffer.get(position);
        }

        @Override
        public float[] array(int coordinate) {
            buffer(coordinate);
            return elements[coordinate];
        }

        private PooledSampleBuffer buffer(int coordinate) {
            PooledSampleBuffer buffer = buffers[coordinate];
            if (buffer == null) {
                buffer = context.allocateBufferFor(region);
                // Register before fill so exceptional exits also release the allocation.
                buffers[coordinate] = buffer;
                elements[coordinate] = backingArray(buffer);
                samplers[coordinate].fill(context, buffer, region);
            }
            return buffer;
        }

        @Override
        public void close() {
            for (PooledSampleBuffer buffer : buffers) if (buffer != null) buffer.close();
        }
    }

    private static final class SingleCoordinates implements Coordinates {
        private final SamplingContext context;
        private final Sampler[] samplers;
        private final float[] values;
        private final boolean[] ready;
        private final int x, y, z;

        private SingleCoordinates(SamplingContext context, Sampler[] samplers, int x, int y, int z) {
            this.context = context;
            this.samplers = samplers;
            this.values = new float[samplers.length];
            this.ready = new boolean[samplers.length];
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public float get(int coordinate, int position) {
            if (!ready[coordinate]) {
                values[coordinate] = samplers[coordinate].sample(context, x, y, z);
                ready[coordinate] = true;
            }
            return values[coordinate];
        }
    }

    private static final class Memo {
        private final float[] values;
        private final BitSet ready;

        private Memo(int capacity) {
            this.values = new float[capacity];
            this.ready = new BitSet(capacity);
        }
    }

    /** Mutable scratch owned by the caller, bound to one compiled spline and used by one thread at a time. */
    public static final class Workspace {
        private final BatchedSpline owner;
        private final PrefilledCoordinates prefilledCoordinates = new PrefilledCoordinates();
        private final Evaluation evaluation;

        private Workspace(BatchedSpline owner) {
            this.owner = owner;
            evaluation = new Evaluation(owner.nodeCount, owner.batchSize);
        }
    }

    private static final class Evaluation {
        private Coordinates coordinates;
        private final int capacity;
        private final int[] positions;
        private final Memo[] memos;
        private final ArrayList<Frame> frames = new ArrayList<>();
        private int base;

        private Evaluation(int nodeCount, int capacity) {
            this.capacity = capacity;
            this.memos = new Memo[nodeCount];
            this.positions = new int[capacity];
            for (int i = 0; i < capacity; i++) positions[i] = i;
        }

        private void begin(int base) {
            this.base = base;
            for (Memo memo : memos) if (memo != null) memo.ready.clear();
        }

        private Memo memo(Node node) {
            Memo memo = memos[node.id];
            if (memo == null) memos[node.id] = memo = new Memo(capacity);
            return memo;
        }

        private Frame frame(int depth, int groupCount) {
            if (depth == frames.size()) frames.add(new Frame(capacity));
            final Frame frame = frames.get(depth);
            frame.begin(groupCount);
            return frame;
        }
    }

    private static final class Frame {
        private final int[] positions, blendPositions, next, groupPositions, groupSlots;
        private final float[] inputs, left, right, widths, alphas, leftDerivatives, rightDerivatives, results;
        private int[] heads = new int[0];
        private int[] activeGroups = new int[0];
        private int activeGroupCount;

        private Frame(int capacity) {
            positions = new int[capacity];
            blendPositions = new int[capacity];
            next = new int[capacity];
            groupPositions = new int[capacity];
            groupSlots = new int[capacity];
            inputs = new float[capacity];
            left = new float[capacity];
            right = new float[capacity];
            widths = new float[capacity];
            alphas = new float[capacity];
            leftDerivatives = new float[capacity];
            rightDerivatives = new float[capacity];
            results = new float[capacity];
        }

        private void begin(int groupCount) {
            if (heads.length < groupCount) {
                heads = new int[groupCount];
                activeGroups = new int[groupCount];
            }
            Arrays.fill(heads, 0, groupCount, -1);
            activeGroupCount = 0;
        }

        private void enqueue(int group, int slot) {
            if (heads[group] < 0) activeGroups[activeGroupCount++] = group;
            next[slot] = heads[group];
            heads[group] = slot;
        }
    }
}
