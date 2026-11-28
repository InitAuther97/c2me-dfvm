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
import java.math.BigInteger;
import java.util.*;
import java.util.function.Function;

/**
 * Prototype spline sampler with a fixed execution order and shared result storage.
 * Construct with {@code new BatchedSpline(compileContext, densityFunction.spline())}.
 * The root must be a {@link Spline.Implementation}; fixed endpoint values are inlined into
 * their parent's tables, and a {@link Spline.FixedFloatFunction} root is rejected.
 *
 * <p>Coordinates are filled lazily for the entire region, as in Minecraft's batch strategy.
 * Spline evaluation uses chunks of at most 64 positions. Range-covering NaN endpoints mark
 * outer intervals for extrapolation. Construction schedules children before parents to minimize
 * peak live spline results. Each chunk first propagates requested positions from parents to
 * children and records an 8-bit left-endpoint index for each requested point. The evaluation pass
 * loads endpoint values at the same position and writes each result into a reusable 64-float
 * slot. Shared children compute each requested position once, including NaNs.
 * Chunk-relative long masks preserve input and output positions without grouping or compaction.
 * Each spline supports up to 256 endpoint slots, including range-covering markers.
 * Coordinate reads require backing arrays exposed by the SampleBuffer accessor mixin or a
 * cached VarHandle in plain JVM runs. Completed chunks use bulk array copies when output
 * backing storage is available.
 *
 * <p>Compilation snapshots spline tables. Callers can retain a {@link Workspace} for repeated
 * prefilled evaluations. Otherwise, evaluation scratch is local to each call. Scratch is bounded
 * by the chunk size and compiled spline graph rather than the whole region. Requested-position
 * masks reset for every chunk; values never carry over between calls.
 * Coordinate buffers remain live until {@link #fill} finishes. This class is standalone and
 * does not replace Minecraft's spline sampler or participate in IR lowering.
 */
public final class BatchedSpline implements Sampler {

    public static final int DEFAULT_BATCH_SIZE = Long.SIZE;

    private static final int MAX_ENDPOINTS = 1 << Byte.SIZE;

    private final Node root;
    private final Sampler[] coordinates;
    private final Node[] executionOrder;
    private final int resultStorageLength;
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
     * @param batchSize maximum number of positions held in spline evaluation scratch, from 1 to 64
     */
    public <I extends ToFloatFunction<?>> BatchedSpline(
            Spline<I> spline, Function<? super I, ? extends Sampler> coordinateCompiler,
            int batchSize) {
        if (batchSize <= 0 || batchSize > Long.SIZE) {
            throw new IllegalArgumentException("Batch size must be between 1 and " + Long.SIZE);
        }
        final Builder<I> builder = new Builder<>(Objects.requireNonNull(coordinateCompiler));
        this.root = builder.compile(Objects.requireNonNull(spline));
        this.coordinates = builder.coordinates.toArray(Sampler[]::new);
        this.executionOrder = new Node[builder.compiledNodes.size()];
        this.resultStorageLength = schedule(builder.compiledNodes, root, executionOrder);
        this.batchSize = batchSize;
    }

    /** Schedules the DAG and assigns result slots, reusing operands after their last use. */
    private static int schedule(List<Node> nodes, Node root, Node[] executionOrder) {
        final int nodeCount = nodes.size();
        final BigInteger[] operands = new BigInteger[nodeCount];
        final int[] remainingUses = new int[nodeCount];
        for (Node node : nodes) {
            BigInteger inputs = BigInteger.ZERO;
            for (Node child : node.children) {
                if (child != null) {
                    inputs = inputs.setBit(child.id);
                    remainingUses[child.id]++;
                }
            }
            operands[node.id] = inputs;
        }

        final int[] order = new int[nodeCount];
        RPAScheduler.schedule(operands, root.id, order);
        final int[] freeOffsets = new int[nodeCount];
        int freeCount = 0;
        int storageLength = 0;
        for (int i = 0; i < order.length; i++) {
            final Node node = nodes.get(order[i]);
            executionOrder[i] = node;
            // Evaluation reads the endpoints for each position before writing that position.
            for (Node child : node.children) {
                if (child != null && --remainingUses[child.id] == 0) {
                    freeOffsets[freeCount++] = child.resultOffset;
                }
            }
            if (freeCount == 0) {
                node.resultOffset = storageLength;
                storageLength = Math.addExact(storageLength, Long.SIZE);
            } else {
                node.resultOffset = freeOffsets[--freeCount];
            }
        }
        return storageLength;
    }

    @Override
    public void fill(SamplingContext context, SampleBuffer output, SamplingRegion region) {
        if (output.count() != region.getVolume()) {
            throw new IllegalArgumentException("Output size must match the sampling region");
        }
        try (BatchCoordinates input = new BatchCoordinates(context, region, coordinates)) {
            fillBatch(input, output, new Evaluation(this, Math.min(batchSize, output.count())));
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
        fillPrefilledUnchecked(output, coordinateInputs, createWorkspace());
    }

    /** Creates caller-owned scratch for this sampler. Do not share a workspace between concurrent calls. */
    public Workspace createWorkspace() {
        return new Workspace(this);
    }

    /** Reuses caller-owned scratch with classification and result storage preallocated. */
    public void fillPrefilled(SampleBuffer output, float[][] coordinateInputs, Workspace workspace) {
        if (workspace.owner != this) throw new IllegalArgumentException("Workspace belongs to another spline");
        validatePrefilledInputs(output, coordinateInputs);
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
                final float[] values = evaluation.values;
                if (outputElements != null) {
                    System.arraycopy(values, root.resultOffset, outputElements, base, count);
                } else {
                    for (int i = 0; i < count; i++) output.set(base + i, values[root.resultOffset + i]);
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
     * Resolution runs once; batch coordinate inputs require this handle or the Mixin accessor.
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
        final SingleCoordinates input = new SingleCoordinates(context, coordinates, x, y, z);
        final Evaluation evaluation = new Evaluation(this, 1);
        evaluation.coordinates = input;
        evaluation.begin(0);
        execute(evaluation, 1);
        return evaluation.values[root.resultOffset];
    }

    private void execute(Evaluation evaluation, int count) {
        // Callers provide 1..64 positions; keep exactly that many low bits set.
        evaluation.requested[root.id] = -1L >>> (Long.SIZE - count);
        // Reverse topological order collects every parent's requests before visiting a child.
        for (int i = executionOrder.length - 1; i >= 0; i--) {
            final Node node = executionOrder[i];
            final long requested = evaluation.requested[node.id];
            if (requested != 0L) prepare(node, evaluation, requested);
        }
        // Every selected endpoint result is now scheduled before the parent that loads it.
        for (Node node : executionOrder) {
            final long requested = evaluation.requested[node.id];
            if (requested != 0L) evaluate(node, evaluation, requested);
        }
    }

    private void prepare(Node node, Evaluation evaluation, long requested) {
        final float[] coordinateElements = evaluation.coordinates.array(node.coordinate);
        final int endpointOffset = node.id * evaluation.capacity;
        for (long remaining = requested; remaining != 0L; remaining &= remaining - 1L) {
            final int position = Long.numberOfTrailingZeros(remaining);
            final int inputIndex = evaluation.base + position;
            final float input = coordinateElements[inputIndex];
            final int range = findRange(node.locations, input);
            evaluation.endpointIndices[endpointOffset + position] = (byte) range;

            // Outer marker intervals depend only on their adjacent real endpoint.
            final int left = Math.max(range, node.firstEndpoint);
            final int right = Math.min(range + 1, node.lastEndpoint);
            final Node leftChild = node.children[left];
            final Node rightChild = node.children[right];
            final long bit = 1L << position;
            if (leftChild != null) evaluation.requested[leftChild.id] |= bit;
            if (rightChild != null && rightChild != leftChild) evaluation.requested[rightChild.id] |= bit;
        }
    }

    private void evaluate(Node node, Evaluation evaluation, long requested) {
        final float[] coordinateElements = evaluation.coordinates.array(node.coordinate);
        final float[] values = evaluation.values;
        final int endpointOffset = node.id * evaluation.capacity;
        for (long remaining = requested; remaining != 0L; remaining &= remaining - 1L) {
            final int position = Long.numberOfTrailingZeros(remaining);
            final int range = Byte.toUnsignedInt(evaluation.endpointIndices[endpointOffset + position]);
            final int inputIndex = evaluation.base + position;
            final float input = coordinateElements[inputIndex];
            final int endpoint = range < node.firstEndpoint ? node.firstEndpoint
                    : range >= node.lastEndpoint ? node.lastEndpoint : -1;
            float result;
            if (endpoint >= 0) {
                final Node child = node.children[endpoint];
                final float value = child != null ? values[child.resultOffset + position] : node.constants[endpoint];
                result = outside(node, endpoint, input, value);
            } else {
                final float width = node.locations[range + 1] - node.locations[range];
                final float t = (input - node.locations[range]) / width;
                final Node leftChild = node.children[range];
                final Node rightChild = node.children[range + 1];
                final float y1 = leftChild != null ? values[leftChild.resultOffset + position] : node.constants[range];
                final float y2 = rightChild != null ? values[rightChild.resultOffset + position] : node.constants[range + 1];
                final float a = node.derivatives[range] * width - (y2 - y1);
                final float b = -node.derivatives[range + 1] * width + (y2 - y1);
                result = (y1 + t * (y2 - y1)) + t * (1.0F - t) * (a + t * (b - a));
            }
            values[node.resultOffset + position] = result;
        }
    }

    private static float outside(Node node, int endpoint, float input, float value) {
        final float derivative = node.derivatives[endpoint];
        // In particular, avoid 0 * infinity or 0 * NaN when the derivative is zero.
        return derivative == 0.0F ? value : value + derivative * (input - node.locations[endpoint]);
    }

    /** Fixed-trip predecessor search over intervals; construction covers the coordinate range. */
    private static int findRange(float[] locations, float input) {
        int left = 0, right = Math.max(0, locations.length - 2);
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
     * Compiled multipoint spline description shared by all evaluations. Knot tables, inlined
     * constants, and child dependencies share endpoint indices; an interval starts at its left
     * endpoint's index. Its ID indexes classification scratch, and the scheduler assigns
     * its offset into the shared result array during construction.
     */
    private static final class Node {
        private final int id;
        private final int coordinate;
        private final float[] locations;
        private final float[] derivatives;
        private final float[] constants;
        private final Node[] children;
        private final int firstEndpoint, lastEndpoint;
        private int resultOffset;

        private Node(int id, int coordinate, float[] locations, float[] derivatives,
                      float[] constants, Node[] children, int firstEndpoint, int lastEndpoint) {
            this.id = id;
            this.coordinate = coordinate;
            this.locations = locations;
            this.derivatives = derivatives;
            this.constants = constants;
            this.children = children;
            this.firstEndpoint = firstEndpoint;
            this.lastEndpoint = lastEndpoint;
        }
    }

    /**
     * Construction-only state that deduplicates splines and coordinate functions, snapshots knot
     * tables with extrapolation markers, and numbers each node after its children.
     */
    private static final class Builder<I extends ToFloatFunction<?>> {
        private final Function<? super I, ? extends Sampler> compiler;
        private final Map<I, Integer> coordinateIndices = new HashMap<>();
        private final ArrayList<Sampler> coordinates = new ArrayList<>();
        private final Map<Spline<I>, Node> nodes = new HashMap<>();
        private final ArrayList<Node> compiledNodes = new ArrayList<>();

        private Builder(Function<? super I, ? extends Sampler> compiler) {
            this.compiler = compiler;
        }

        private Node compile(Spline<I> spline) {
            final Node existing = nodes.get(spline);
            if (existing != null) return existing;
            final Node node;
            switch (spline) {
                case Spline.FixedFloatFunction<I> ignored ->
                        throw new IllegalArgumentException("FixedFloatFunction cannot be compiled as a spline node; constant endpoints must be inlined");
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
                    if (length > MAX_ENDPOINTS) {
                        throw new IllegalArgumentException("Spline exceeds 256 endpoint slots, including range markers, for 8-bit endpoint indices");
                    }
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
                    node = new Node(compiledNodes.size(), coordinateIndex, locations1, derivatives1, constants, children, first, last);
                }
            }
            nodes.put(spline, node);
            compiledNodes.add(node);
            return node;
        }
    }

    /**
     * Supplies non-null coordinate-function arrays by coordinate ID. Elements are addressed by
     * full-region point index (base + n); single-point sampling uses a one-element array.
     */
    @FunctionalInterface
    private interface Coordinates {
        float[] array(int coordinate);
    }

    /** Borrows caller-provided coordinate arrays for one fillPrefilled call; owns no input storage. */
    private static final class PrefilledCoordinates implements Coordinates {
        private float[][] elements;

        @Override
        public float[] array(int coordinate) {
            return elements[coordinate];
        }
    }

    /**
     * Lazily samples each requested coordinate function over the whole region, retaining its pooled
     * buffer across chunks and both execution passes. Buffers must expose backing arrays; closing
     * releases all buffers it allocated, including when setup or sampling fails.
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
        public float[] array(int coordinate) {
            float[] values = elements[coordinate];
            if (values == null) {
                final PooledSampleBuffer buffer = context.allocateBufferFor(region);
                // Register before fill so exceptional exits also release the allocation.
                buffers[coordinate] = buffer;
                values = backingArray(buffer);
                if (values == null) {
                    throw new IllegalStateException("Coordinate sampling requires direct SampleBuffer array access");
                }
                samplers[coordinate].fill(context, buffer, region);
                elements[coordinate] = values;
            }
            return values;
        }

        @Override
        public void close() {
            for (PooledSampleBuffer buffer : buffers) if (buffer != null) buffer.close();
        }
    }

    /**
     * Adapts one spatial point to the coordinate interface. Caches each coordinate-function sample
     * in a one-element array for reuse by preparation, evaluation, and different spline nodes.
     */
    private static final class SingleCoordinates implements Coordinates {
        private final SamplingContext context;
        private final Sampler[] samplers;
        private final float[][] elements;
        private final int x, y, z;

        private SingleCoordinates(SamplingContext context, Sampler[] samplers, int x, int y, int z) {
            this.context = context;
            this.samplers = samplers;
            this.elements = new float[samplers.length][];
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public float[] array(int coordinate) {
            float[] values = elements[coordinate];
            if (values == null) {
                values = new float[]{samplers[coordinate].sample(context, x, y, z)};
                elements[coordinate] = values;
            }
            return values;
        }
    }

    /**
     * Caller-owned scratch bound to one compiled spline and used by one thread at a time. Allocates
     * classification scratch and the shared result array, retaining them and the input adapter
     * across calls. Computed results are never cached between calls, and the borrowed input
     * arrays are detached when each call finishes.
     */
    public static final class Workspace {
        private final BatchedSpline owner;
        private final PrefilledCoordinates prefilledCoordinates = new PrefilledCoordinates();
        private final Evaluation evaluation;

        private Workspace(BatchedSpline owner) {
            this.owner = owner;
            evaluation = new Evaluation(owner, owner.batchSize);
        }
    }

    /**
     * Execution context shared by both passes. Each node has a request mask and a row of
     * endpoint indices. Only live numerical results occupy the reusable slots in values.
     * Advancing a chunk resets masks. Both passes overwrite every requested position.
     */
    private static final class Evaluation {
        private Coordinates coordinates;
        private final int capacity;
        private final long[] requested;
        private final byte[] endpointIndices;
        private final float[] values;
        private int base;

        private Evaluation(BatchedSpline owner, int capacity) {
            this.capacity = capacity;
            this.requested = new long[owner.executionOrder.length];
            this.endpointIndices = new byte[Math.multiplyExact(requested.length, capacity)];
            this.values = new float[owner.resultStorageLength];
        }

        private void begin(int base) {
            this.base = base;
            Arrays.fill(requested, 0L);
        }
    }
}
