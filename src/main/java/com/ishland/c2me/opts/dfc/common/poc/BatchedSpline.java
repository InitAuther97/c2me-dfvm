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
import java.util.*;
import java.util.function.Function;

/**
 * Prototype spline sampler with uniform interval bucketing and a fixed spline execution order.
 * Construct with {@code new BatchedSpline(compileContext, densityFunction.spline())}.
 *
 * <p>Coordinates are filled lazily for the entire region, as in Minecraft's batch strategy.
 * Spline evaluation uses bounded chunks. Inputs are bucketed uniformly into intervals;
 * range-covering NaN endpoints mark outer buckets for subsequent extrapolation. Construction
 * schedules children before parents. Each chunk first propagates requested positions from
 * parents to children, then evaluates that fixed schedule without recursive spline calls.
 * Shared children combine all requests and compute each position once, including NaN results.
 * Bucket membership uses chunk-relative bit sets; coordinate reads and result writes use
 * those same positions without packing intermediate arrays.
 * With the SampleBuffer accessor mixin applied, coordinate reads use backing arrays and
 * completed chunks use bulk array copies. Plain JVM runs use a cached VarHandle when
 * the backing field is accessible, retaining get/set as a fallback.
 *
 * <p>Compilation snapshots spline tables. Callers can retain a {@link Workspace} for repeated
 * prefilled evaluations. Otherwise, evaluation scratch is local to each call. Scratch is bounded
 * by the chunk size and compiled spline graph rather than the whole region. Requested-position
 * masks reset for every chunk; values never carry over between calls.
 * Coordinate buffers remain live until {@link #fill} finishes. This class is standalone and
 * does not replace Minecraft's spline sampler or participate in IR lowering.
 */
public final class BatchedSpline implements Sampler {

    public static final int DEFAULT_BATCH_SIZE = 1024;

    private final Node root;
    private final Sampler[] coordinates;
    private final Node[] executionOrder;
    private final int batchSize;

    public BatchedSpline(DensityFunction.CompileContext context,
                         Spline<SplineDensityFunction.DensityFunctionWrapper> spline) {
        this(spline, wrapper -> wrapper.function().compile(context));
    }

    /** Allows using already compiled coordinate samplers or other spline coordinate types. */
    public <I extends ToFloatFunction<?>> BatchedSpline(
            Spline<I> spline, Function<? super I, ? extends Sampler> coordinateCompiler) {
        this(spline, coordinateCompiler, DEFAULT_BATCH_SIZE);
    }

    /**
     * @param batchSize maximum number of positions held in spline evaluation scratch
     */
    public <I extends ToFloatFunction<?>> BatchedSpline(
            Spline<I> spline, Function<? super I, ? extends Sampler> coordinateCompiler,
            int batchSize) {
        if (batchSize <= 0) {
            throw new IllegalArgumentException("Batch size must be positive");
        }
        final Builder<I> builder = new Builder<>(Objects.requireNonNull(coordinateCompiler));
        this.root = builder.compile(Objects.requireNonNull(spline));
        this.coordinates = builder.coordinates.toArray(Sampler[]::new);
        this.executionOrder = builder.executionOrder.toArray(Node[]::new);
        this.batchSize = batchSize;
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
            fillBatch(input, output, new Evaluation(executionOrder.length, Math.min(batchSize, output.count())));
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

    /** Reuses caller-owned scratch, allocating node buffers lazily as their positions are requested. */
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
                execute(evaluation, count);
                final float[] values = evaluation.states[root.id].values;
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

    /**
     * Caches reflective access to SampleBuffer storage when the Mixin accessor is unavailable.
     * Resolution runs once; failure leaves coordinate reads and output writes using get/set.
     */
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
        final Evaluation evaluation = new Evaluation(executionOrder.length, 1);
        evaluation.coordinates = input;
        evaluation.begin(0);
        execute(evaluation, 1);
        return evaluation.states[root.id].values[0];
    }

    private void execute(Evaluation evaluation, int count) {
        evaluation.state(root).requested.set(0, count);
        // Reverse topological order collects every parent's requests before visiting a child.
        for (int i = executionOrder.length - 1; i >= 0; i--) {
            final Node node = executionOrder[i];
            final NodeState state = evaluation.states[node.id];
            if (state != null && !state.requested.isEmpty()) prepare(node, state, evaluation);
        }
        // Every selected endpoint result is now scheduled before the parent that loads it.
        for (Node node : executionOrder) {
            final NodeState state = evaluation.states[node.id];
            if (state != null && !state.requested.isEmpty()) evaluate(node, state, evaluation);
        }
    }

    private void prepare(Node node, NodeState state, Evaluation evaluation) {
        if (node.coordinate < 0
                || node.firstEndpoint == node.lastEndpoint && node.children[node.firstEndpoint] == null) return;

        final float[] coordinateElements = evaluation.coordinates.array(node.coordinate);
        for (int position = state.requested.nextSetBit(0); position >= 0; position = state.requested.nextSetBit(position + 1)) {
            final int inputIndex = evaluation.base + position;
            final float input = coordinateElements != null ? coordinateElements[inputIndex]
                    : evaluation.coordinates.get(node.coordinate, inputIndex);
            state.enqueue(findRange(node.locations, input), position);
        }

        for (int i = 0; i < state.activeGroupCount; i++) {
            final int groupIndex = state.activeGroups[i];
            final Group group = node.groups[groupIndex];
            final BitSet positions = state.groups[groupIndex];
            if (group.left != null) evaluation.state(group.left).requested.or(positions);
            if (group.right != null && group.right != group.left) evaluation.state(group.right).requested.or(positions);
        }
    }

    private void evaluate(Node node, NodeState state, Evaluation evaluation) {
        if (node.coordinate < 0) {
            for (int position = state.requested.nextSetBit(0); position >= 0; position = state.requested.nextSetBit(position + 1)) {
                state.values[position] = node.constant;
            }
            return;
        }
        final float[] coordinateElements = evaluation.coordinates.array(node.coordinate);
        if (node.firstEndpoint == node.lastEndpoint && node.children[node.firstEndpoint] == null) {
            final float location = node.locations[node.firstEndpoint];
            final float derivative = node.derivatives[node.firstEndpoint];
            final float value = node.constants[node.firstEndpoint];
            for (int position = state.requested.nextSetBit(0); position >= 0; position = state.requested.nextSetBit(position + 1)) {
                final int inputIndex = evaluation.base + position;
                final float input = coordinateElements != null ? coordinateElements[inputIndex]
                        : evaluation.coordinates.get(node.coordinate, inputIndex);
                state.values[position] = derivative == 0.0F ? value : value + derivative * (input - location);
            }
            return;
        }

        for (int i = 0; i < state.activeGroupCount; i++) {
            final int groupIndex = state.activeGroups[i];
            final Group group = node.groups[groupIndex];
            final BitSet positions = state.groups[groupIndex];
            if (group.extrapolationEndpoint >= 0) {
                final int endpoint = group.extrapolationEndpoint;
                final float[] values = group.left != null ? evaluation.states[group.left.id].values : null;
                for (int position = positions.nextSetBit(0); position >= 0; position = positions.nextSetBit(position + 1)) {
                    final int inputIndex = evaluation.base + position;
                    final float input = coordinateElements != null ? coordinateElements[inputIndex]
                            : evaluation.coordinates.get(node.coordinate, inputIndex);
                    final float value = values != null ? values[position] : node.constants[endpoint];
                    state.values[position] = outside(node, endpoint, input, value);
                }
                continue;
            }
            final int range = group.range;
            final float width = node.locations[range + 1] - node.locations[range];
            final float leftDerivative = node.derivatives[range];
            final float rightDerivative = node.derivatives[range + 1];
            final float[] leftValues = group.left != null ? evaluation.states[group.left.id].values : null;
            final float[] rightValues = group.right != null ? evaluation.states[group.right.id].values : null;
            for (int position = positions.nextSetBit(0); position >= 0; position = positions.nextSetBit(position + 1)) {
                final int inputIndex = evaluation.base + position;
                final float input = coordinateElements != null ? coordinateElements[inputIndex]
                        : evaluation.coordinates.get(node.coordinate, inputIndex);
                final float t = (input - node.locations[range]) / width;
                final float y1 = leftValues != null ? leftValues[position] : node.constants[range];
                final float y2 = rightValues != null ? rightValues[position] : node.constants[range + 1];
                final float a = leftDerivative * width - (y2 - y1);
                final float b = -rightDerivative * width + (y2 - y1);
                state.values[position] = (y1 + t * (y2 - y1)) + t * (1.0F - t) * (a + t * (b - a));
            }
        }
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

    /**
     * Immutable interval metadata: nonconstant endpoint dependencies are nodes, while nulls select
     * constants from the containing Node. An outer bucket uses left as its sole dependency and
     * extrapolationEndpoint identifies the real endpoint to extrapolate from.
     */
    private record Group(int range, Node left, Node right, int extrapolationEndpoint) {
    }

    /**
     * Compiled spline description shared by all evaluations: knot tables, endpoint dependencies,
     * and interval metadata. Its ID indexes both the fixed execution order and per-node scratch.
     */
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

    /**
     * Construction-only state that deduplicates splines and coordinate functions, snapshots knot
     * tables with extrapolation markers, and emits each node after its children.
     */
    private static final class Builder<I extends ToFloatFunction<?>> {
        private final Function<? super I, ? extends Sampler> compiler;
        private final Map<I, Integer> coordinateIndices = new HashMap<>();
        private final ArrayList<Sampler> coordinates = new ArrayList<>();
        private final Map<Spline<I>, Node> nodes = new HashMap<>();
        private final ArrayList<Node> executionOrder = new ArrayList<>();

        private Builder(Function<? super I, ? extends Sampler> compiler) {
            this.compiler = compiler;
        }

        private Node compile(Spline<I> spline) {
            final Node existing = nodes.get(spline);
            if (existing != null) return existing;
            final Node node;
            switch (spline) {
                case Spline.FixedFloatFunction<I> fixed ->
                        node = new Node(executionOrder.size(), -1, fixed.value(), new float[0], new float[0], new float[0], new Node[0], 0, -1);
                case Spline.Implementation<I>(I coordinate, float[] locations, List<Spline<I>> values, float[] derivatives) -> {
                    Integer coordinateIndex = coordinateIndices.get(coordinate);
                    if (coordinateIndex == null) {
                        coordinateIndex = coordinates.size();
                        coordinates.add(Objects.requireNonNull(compiler.apply(coordinate), "Compiled coordinate sampler"));
                        coordinateIndices.put(coordinate, coordinateIndex);
                    }
                    final int count = values.size();
                    final Interval inputRange = coordinate.getRange();
                    final float min = inputRange.isNaI() ? Float.NEGATIVE_INFINITY : inputRange.getMin();
                    final float max = inputRange.isNaI() ? Float.POSITIVE_INFINITY : inputRange.getMax();
                    final boolean extendLower = min < locations[0];
                    // Intervals are half-open: retain extrapolation at the last real knot itself.
                    final boolean extendUpper = max >= locations[count - 1];
                    final int first = extendLower ? 1 : 0;
                    final int last = first + count - 1;
                    final int length = count + first + (extendUpper ? 1 : 0);
                    final float[] locations1 = new float[length];
                    final float[] derivatives1 = new float[length];
                    final float[] constants = new float[length];
                    final Node[] children = new Node[length];
                    System.arraycopy(locations, 0, locations1, first, count);
                    System.arraycopy(derivatives, 0, derivatives1, first, count);
                    if (extendLower) {
                        locations1[0] = min;
                        derivatives1[0] = constants[0] = Float.NaN;
                    }
                    if (extendUpper) {
                        locations1[length - 1] = Math.nextUp(max);
                        derivatives1[length - 1] = constants[length - 1] = Float.NaN;
                    }
                    for (int i = 0; i < count; i++) {
                        final Spline<I> value = values.get(i);
                        if (value instanceof Spline.FixedFloatFunction<I>(float value1)) {
                            constants[first + i] = value1;
                        } else {
                            children[first + i] = compile(value);
                        }
                    }
                    node = new Node(executionOrder.size(), coordinateIndex, 0.0F, locations1, derivatives1, constants, children, first, last);
                }
            }
            nodes.put(spline, node);
            // All children are compiled first; IDs also index the children-before-parents schedule.
            executionOrder.add(node);
            return node;
        }
    }

    /**
     * Supplies coordinate-function values by coordinate ID and full-region point index (base + n).
     * Implementations may expose backing arrays to bypass individual get calls.
     */
    @FunctionalInterface
    private interface Coordinates {
        float get(int coordinate, int position);

        default float[] array(int coordinate) {
            return null;
        }
    }

    /** Borrows caller-provided coordinate arrays for one fillPrefilled call; owns no input storage. */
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

    /**
     * Lazily samples each requested coordinate function over the whole region, retaining its pooled
     * buffer across chunks and both execution passes. Closing releases all buffers it allocated.
     */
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

    /**
     * Adapts one spatial point to the coordinate interface. Caches each coordinate-function sample
     * so preparation and evaluation, including different spline nodes, can reuse that input.
     */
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

    /**
     * Caller-owned scratch bound to one compiled spline and used by one thread at a time. Retains
     * the input adapter and evaluation buffers across calls; computed results are never cached
     * between calls, and the borrowed input arrays are detached when each call finishes.
     */
    public static final class Workspace {
        private final BatchedSpline owner;
        private final PrefilledCoordinates prefilledCoordinates = new PrefilledCoordinates();
        private final Evaluation evaluation;

        private Workspace(BatchedSpline owner) {
            this.owner = owner;
            evaluation = new Evaluation(owner.executionOrder.length, owner.batchSize);
        }
    }

    /**
     * Execution context shared by both passes and all spline nodes: current coordinate source,
     * chunk base, capacity, and lazily allocated per-node scratch. Advancing a chunk resets masks
     * while retaining allocated storage for reuse.
     */
    private static final class Evaluation {
        private Coordinates coordinates;
        private final int capacity;
        private final NodeState[] states;
        private int base;

        private Evaluation(int nodeCount, int capacity) {
            this.capacity = capacity;
            this.states = new NodeState[nodeCount];
        }

        private void begin(int base) {
            this.base = base;
            for (NodeState state : states) if (state != null) state.begin();
        }

        private NodeState state(Node node) {
            NodeState state = states[node.id];
            if (state == null) states[node.id] = state = new NodeState(capacity, node.groups.length);
            return state;
        }
    }

    /**
     * Scratch for one compiled spline. Preparation unions parent requests into requested and
     * partitions them into interval masks; evaluation writes results directly to values[n].
     * Every bit n denotes point base + n. The fixed schedule makes selected child results
     * available before parent reads, so no per-result readiness flags are needed.
     */
    private static final class NodeState {
        private final int capacity;
        private final float[] values;
        private final BitSet requested;
        private final BitSet[] groups;
        private final int[] activeGroups;
        private int activeGroupCount;

        private NodeState(int capacity, int groupCount) {
            this.capacity = capacity;
            this.values = new float[capacity];
            this.requested = new BitSet(capacity);
            this.groups = new BitSet[groupCount];
            this.activeGroups = new int[groupCount];
        }

        private void begin() {
            requested.clear();
            for (int i = 0; i < activeGroupCount; i++) groups[activeGroups[i]].clear();
            activeGroupCount = 0;
        }

        private void enqueue(int group, int position) {
            BitSet positions = groups[group];
            if (positions == null) groups[group] = positions = new BitSet(capacity);
            if (positions.isEmpty()) activeGroups[activeGroupCount++] = group;
            positions.set(position);
        }
    }
}
