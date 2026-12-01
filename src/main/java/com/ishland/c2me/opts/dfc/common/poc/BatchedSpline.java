package com.ishland.c2me.opts.dfc.common.poc;

import com.ishland.c2me.opts.dfc.mixin.accessor.SampleBufferAccessor;
import jdk.incubator.vector.*;
import net.minecraft.util.function.ToFloatFunction;
import net.minecraft.util.math.Interval;
import net.minecraft.util.math.Spline;
import net.minecraft.world.gen.sampler.SampleBuffer;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.math.BigInteger;
import java.util.*;
import java.util.function.Consumer;

/**
 * Prototype spline evaluator for prefilled coordinates with a fixed execution order and shared
 * result storage.
 * The root must be a {@link Spline.Implementation}; fixed endpoint values are inlined into
 * their parent's tables, and a {@link Spline.FixedFloatFunction} root is rejected.
 *
 * <p>Execution takes whole vector groups in batches of at most 64 positions.
 * Construction schedules children before parents to minimize peak live spline results.
 * Preparation marks a child for the whole batch as
 * soon as any position selects it. A single-knot spline always selects its sole endpoint.
 * Other marked splines record an 8-bit bucket for every valid position.
 * The last knot's index selects right extrapolation. A spline reserves bucket 255 for
 * left extrapolation when its coordinate's range can fall below the first knot. Evaluation runs
 * each marked spline once per batch and writes its results in a reusable 64-float slot.
 * Each spline supports up to 256 locations, or 255 with left extrapolation.
 * The compiled graph supports up to 64 nodes and 64 result slots. Endpoint tables store
 * non-NaN constants and quiet NaNs carrying a child node ID and its result slot.
 * Batch sampling uses the SampleBuffer accessor mixin to access backing arrays and bulk copy
 * completed results.
 *
 * <p>Compilation snapshots spline tables. Callers can retain a {@link Workspace} for repeated
 * prefilled evaluations. Otherwise, evaluation scratch is local to each call. Scratch is bounded
 * by the chunk size and compiled spline graph rather than the whole region. Batch request flags
 * reset before each batch.
 * Prefilled coordinate arrays remain live for the duration of each call.
 */
public final class BatchedSpline {

    private static final int MAX_LOCATIONS = 1 << Byte.SIZE;
    private static final int LEFT_EXTRAPOLATION = MAX_LOCATIONS - 1;
    private static final int NODE_ID_MASK = 0xff;
    private static final int MAX_NODES = Long.SIZE;
    private static final int MAX_RESULT_SLOTS = 1 << 6;
    private static final int RESULT_SLOT_MASK = MAX_RESULT_SLOTS - 1;
    private static final int QUIET_NAN_BITS = 0x7fc00000;

    private static final VectorSpecies<Float> PREPARE_SPECIES = FloatVector.SPECIES_256;
    private static final VectorSpecies<Integer> PREPARE_INT_SPECIES = IntVector.SPECIES_256;

    /** Number of vector groups in the default batch. */
    public static final int DEFAULT_BATCH_SIZE = Long.SIZE / PREPARE_SPECIES.length();

    private static final MemorySegment INDICES_ALIGNED = Arena.ofAuto().allocate(
            (long) Integer.BYTES * PREPARE_INT_SPECIES.length(),
            (long) Integer.BYTES * PREPARE_SPECIES.length()
    );
    private final Node root;
    private final int coordinateCount;
    private final Node[] executionOrder;
    private final int resultStorageLength;
    private final int batchCapacity;

    /** Reports each coordinate in the order used by the prefilled input arrays. */
    public <I extends ToFloatFunction<?>> BatchedSpline(
            Spline<I> spline, Consumer<? super I> coordinateConsumer) {
        this(spline, coordinateConsumer, DEFAULT_BATCH_SIZE);
    }

    /**
     * @param batchCount number of eight-lane vector groups per batch, from 1 to 8
     */
    public <I extends ToFloatFunction<?>> BatchedSpline(
            Spline<I> spline, Consumer<? super I> coordinateConsumer,
            int batchCount) {
        if (batchCount <= 0 || batchCount > DEFAULT_BATCH_SIZE) {
            throw new IllegalArgumentException("Vector group count must be between 1 and " + DEFAULT_BATCH_SIZE);
        }
        final Builder<I> builder = new Builder<>(Objects.requireNonNull(coordinateConsumer));
        this.root = builder.compile(Objects.requireNonNull(spline));
        this.coordinateCount = builder.coordinateIndices.size();
        this.executionOrder = new Node[builder.compiledNodes.size()];
        this.resultStorageLength = schedule(builder.compiledNodes, root, executionOrder);
        this.batchCapacity = batchCount * PREPARE_SPECIES.length();
    }

    private static float encodeEndpoint(int id, int slot) {
        return Float.intBitsToFloat(QUIET_NAN_BITS | (slot << Short.SIZE) | id);
    }

    private static int childId(float endpoint) {
        if (!Float.isNaN(endpoint)) return -1;
        return Float.floatToRawIntBits(endpoint) & NODE_ID_MASK;
    }

    private static int slotOffset(int slot) {
        return slot * Long.SIZE;
    }

    /** Schedules the DAG and assigns result slots, reusing operands after their last use. */
    private static int schedule(List<Node> nodes, Node root, Node[] executionOrder) {
        final int nodeCount = nodes.size();
        final BigInteger[] operands = new BigInteger[nodeCount];
        final int[] remainingUses = new int[nodeCount];
        for (Node node : nodes) {
            BigInteger inputs = BigInteger.ZERO;
            for (float endpoint : node.endpointValues) {
                final int child = childId(endpoint);
                if (child >= 0) {
                    inputs = inputs.setBit(child);
                    remainingUses[child]++;
                }
            }
            if (inputs.bitCount() > MAX_RESULT_SLOTS) {
                throw new IllegalArgumentException("Spline node needs more than " + MAX_RESULT_SLOTS + " child result slots");
            }
            operands[node.id] = inputs;
        }

        final int[] order = new int[nodeCount];
        final int slotCount = RPAScheduler.schedule(operands, root.id, order);
        if (slotCount > MAX_RESULT_SLOTS) {
            throw new IllegalArgumentException("Spline needs " + slotCount + " result slots, exceeding " + MAX_RESULT_SLOTS);
        }
        long freeSlots = -1L >>> (Long.SIZE - slotCount);
        for (int i = 0; i < order.length; i++) {
            final Node node = nodes.get(order[i]);
            executionOrder[i] = node;
            // Evaluation reads the endpoints for each position before writing that position.
            for (int j = 0; j < node.endpointValues.length; j++) {
                final int child = childId(node.endpointValues[j]);
                if (child >= 0) {
                    final int slot = nodes.get(child).resultSlot;
                    node.endpointValues[j] = encodeEndpoint(child, slot);
                    if (--remainingUses[child] == 0) freeSlots |= 1L << slot;
                }
            }
            node.resultSlot = Long.numberOfTrailingZeros(freeSlots);
            freeSlots &= freeSlots - 1L;
        }
        return slotCount * Long.SIZE;
    }

    /**
     * Evaluates already sampled coordinates. Use
     * {@link #paddedCoordinateLength(int)} and fill the extra elements with NaN to avoid input copies.
     * Arrays follow the order in which {@code coordinateConsumer} was called at construction,
     * contain at least {@code output.count()} positions, and must remain unchanged during this call.
     * Sample coordinates must be non-NaN.
     * The declared coordinate range must cover any input below the first knot.
     * Use the workspace overload to reuse evaluation scratch between calls.
     */
    public void fillPrefilled(SampleBuffer output, float[][] coordinateInputs) {
        fillPrefilled(output, coordinateInputs, createWorkspace());
    }

    /** Creates caller-owned scratch for this spline. Do not share a workspace between concurrent calls. */
    public Workspace createWorkspace() {
        return new Workspace(this, new int[PREPARE_INT_SPECIES.length()]);
    }

    /** Creates a workspace borrowing an index map that the caller keeps exclusive during evaluation. */
    public Workspace createWorkspace(int[] gatherIndices) {
        if (gatherIndices.length < PREPARE_INT_SPECIES.length()) {
            throw new IllegalArgumentException("Gather index map must fit " + PREPARE_INT_SPECIES.length() + " lanes");
        }
        return new Workspace(this, gatherIndices);
    }

    /** Reuses caller-owned scratch with classification and result storage preallocated. */
    public void fillPrefilled(SampleBuffer output, float[][] coordinateInputs, Workspace workspace) {
        if (workspace.owner != this) throw new IllegalArgumentException("Workspace belongs to another spline");
        fillBatch(preparePrefilledInputs(output.count(), coordinateInputs), output, workspace.evaluation);
    }

    /** Returns the array length for a coordinate input padded to a whole vector group. */
    public static int paddedCoordinateLength(int count) {
        final int lanes = PREPARE_SPECIES.length();
        return Math.multiplyExact(Math.ceilDiv(count, lanes), lanes);
    }

    private static float[] padCoordinateTail(float[] values, int count, int paddedLength) {
        if (values.length < paddedLength) values = Arrays.copyOf(values, paddedLength);
        Arrays.fill(values, count, paddedLength, Float.NaN);
        return values;
    }

    private float[][] preparePrefilledInputs(int count, float[][] coordinateInputs) {
        if (coordinateInputs.length != coordinateCount) {
            throw new IllegalArgumentException("Expected " + coordinateCount + " coordinate arrays");
        }
        final int paddedLength = paddedCoordinateLength(count);
        float[][] prepared = coordinateInputs;
        for (int i = 0; i < coordinateInputs.length; i++) {
            final float[] values = coordinateInputs[i];
            if (values == null || values.length < count) {
                throw new IllegalArgumentException("Coordinate " + i + " does not cover the output");
            }
            if (values.length < paddedLength) {
                if (prepared == coordinateInputs) prepared = coordinateInputs.clone();
                prepared[i] = padCoordinateTail(values, count, paddedLength);
            }
        }
        return prepared;
    }

    private void fillBatch(float[][] input, SampleBuffer output, Evaluation evaluation) {
        final int outputCount = output.count();
        final float[] outputElements = ((SampleBufferAccessor) output).c2me$dfc$getElements();
        final int resultOffset = slotOffset(root.resultSlot);
        evaluation.coordinates = input;
        try {
            int base = 0;
            while (base < outputCount) {
                final int sampleCount = Math.min(batchCapacity, outputCount - base);
                evaluation.begin(base, sampleCount);
                execute(evaluation, Math.ceilDiv(sampleCount, PREPARE_SPECIES.length()));
                final float[] values = evaluation.values;
                System.arraycopy(values, resultOffset, outputElements, base, sampleCount);
                base += sampleCount;
            }
        } finally {
            evaluation.coordinates = null;
        }
    }

    private void execute(Evaluation evaluation, int batchCount) {
        final int lanes = PREPARE_SPECIES.length();
        final int sampleCount = evaluation.sampleCount;
        if (sampleCount <= 0 || sampleCount > batchCapacity || evaluation.base % lanes != 0
                || batchCount != Math.ceilDiv(sampleCount, lanes)) {
            throw new IllegalArgumentException("Execution requires aligned vector groups within the configured batch capacity");
        }
        evaluation.markRequested(root.id);
        // Reverse topological order collects every parent's requests before visiting a child.
        for (int i = executionOrder.length - 1; i >= 0; i--) {
            final Node node = executionOrder[i];
            if (evaluation.isRequested(node.id)) node.prepare(evaluation, batchCount);
        }
        // Every selected endpoint result is now scheduled before the parent that loads it.
        for (Node node : executionOrder) {
            if (!evaluation.isRequested(node.id)) continue;
            if (node instanceof Node1) {
                evaluateSingleKnot(node, evaluation, sampleCount);
            } else {
                evaluate(node, evaluation, sampleCount);
            }
        }
    }

    private static void prepare(Node node, Evaluation evaluation, int batchCount) {
        final float[] locationArr = node.locations;
        final float[] coordinateElements = evaluation.coordinates[node.coordinate];
        final int[] gatherIndices = evaluation.gatherIndices;
        final byte[] bucketIds = evaluation.bucketIds;
        final int bucketOffset = node.id * Long.SIZE;
        final int laneCount = PREPARE_INT_SPECIES.length();
        final int loopTrip = Integer.SIZE - Integer.numberOfLeadingZeros(node.lastEndpoint);
        final IntVector firstKnot = IntVector.zero(PREPARE_INT_SPECIES);
        final IntVector lastKnot = IntVector.broadcast(PREPARE_INT_SPECIES, node.lastEndpoint);
        final IntVector childMask = ByteVector.broadcast(ByteVector.SPECIES_64, (byte) -1)
                .convertShape(VectorOperators.ZERO_EXTEND_B2I, PREPARE_INT_SPECIES, 0)
                .reinterpretAsInts();
        final LongVector all1 = LongVector.broadcast(LongVector.SPECIES_256, 1);
        LongVector acc = LongVector.zero(LongVector.SPECIES_256);
        for (int group = 0; group < batchCount; group++) {
            final int groupBase = group * laneCount;
            final FloatVector inputs = FloatVector.fromArray(PREPARE_SPECIES, coordinateElements,
                    evaluation.base + groupBase);

            IntVector left = firstKnot;
            IntVector right = lastKnot;
            for (int i = 0; i < loopTrip; i++) {
                final IntVector middle = left.add(right).add(1).lanewise(VectorOperators.LSHR, 1);
                middle.intoArray(gatherIndices, 0);
                // Every midpoint is a valid knot index, including in padding lanes.
                final FloatVector locations = FloatVector.fromArray(PREPARE_SPECIES, locationArr,
                        0, gatherIndices, 0);
                final VectorMask<Integer> goLeft = inputs.compare(VectorOperators.LT, locations).cast(PREPARE_INT_SPECIES);
                right = right.blend(middle.sub(1), goLeft);
                left = middle.blend(left, goLeft);
            }
            // InitAuther97: this doesn't affect the result correctness
            final VectorMask<Integer> belowFirst = inputs
                    .compare(VectorOperators.LT, locationArr[0])
                    .cast(PREPARE_INT_SPECIES);
            final IntVector index = left.blend(LEFT_EXTRAPOLATION, belowFirst);
            final ByteVector bucketBytes = (ByteVector) index.convertShape(VectorOperators.I2B, ByteVector.SPECIES_64, 0);
            // Each eight-byte group fits in its node's 64-byte row, including a short batch.
            bucketBytes.intoArray(bucketIds, bucketOffset + groupBase);

            // InitAuther97: For NaN input, never trust them
            final VectorMask<Integer> inputNaN = inputs
                    .test(VectorOperators.IS_NAN)
                    .cast(PREPARE_INT_SPECIES);

            // Extrapolated ones are also untrusted on the second gather
            final VectorMask<Integer> aboveLast = left
                    .compare(VectorOperators.EQ, node.lastEndpoint);
            final VectorMask<Integer> extMask = belowFirst.or(aboveLast);
            // We need left side node index
            // Using left automatically deals with endpoint selection
            // right and left extrapolation all picks their respective bucket
            // Borrow the array for a use below
            for (int i = 0; i < 2; i++) {
                if (i == 1) {
                    // InitAuther97: prevent AIOOBE
                    left = left.add(1).blend(0, extMask);
                }
                left.intoArray(gatherIndices, 0);
                FloatVector values = FloatVector.fromArray(PREPARE_SPECIES, node.endpointValues, 0, gatherIndices, 0);
                // InitAuther97: mask them out here
                if (i == 1) {
                    values = values.blend(0.0F, extMask.cast(FloatVector.SPECIES_256));
                }
                // InitAuther97: After you mask them out, they're not nodes anymore
                final VectorMask<Integer> isNode = values.test(VectorOperators.IS_NAN)
                        .cast(PREPARE_INT_SPECIES)
                        .andNot(inputNaN);
                IntVector children = values.reinterpretAsInts()
                        .lanewise(VectorOperators.AND, childMask);
                final IntVector mask = isNode.not().toVector().reinterpretAsInts();
                for (int j = 0; j < 2; j++) {
                    final LongVector idxLow = children
                            .reinterpretShape(IntVector.SPECIES_128, j)
                            .convertShape(VectorOperators.I2L, LongVector.SPECIES_256, 0)
                            .reinterpretAsLongs();
                    final VectorMask<Long> bitMask = mask
                            .reinterpretShape(IntVector.SPECIES_128, j)
                            .convertShape(VectorOperators.I2L, LongVector.SPECIES_256, 0)
                            .reinterpretAsLongs()
                            .test(VectorOperators.IS_NEGATIVE);
                    LongVector bit = all1;
                    // For all runs, remove bits contributed by non-nodes
                    bit = bit.blend(0L, bitMask);
                    bit = bit.lanewise(VectorOperators.LSHL, idxLow);
                    acc = acc.lanewise(VectorOperators.OR, bit);
                }
            }
        }
        evaluation.requested |= acc.reduceLanes(VectorOperators.OR);
    }

    private static int extrapolationEndpoint(Node node, int bucket) {
        if (bucket == node.lastEndpoint) return bucket;
        return bucket == LEFT_EXTRAPOLATION ? 0 : -1;
    }

    private static void evaluateSingleKnot(Node node, Evaluation evaluation, int count) {
        final float[] coordinateElements = evaluation.coordinates[node.coordinate];
        final float[] values = evaluation.values;
        final int base = evaluation.base;
        final int resultOffset = slotOffset(node.resultSlot);
        final float endpointValue = node.endpointValues[0];
        for (int position = 0; position < count; position++) {
            final float value = loadEndpoint(endpointValue, values, position);
            values[resultOffset + position] = outside(node, 0, coordinateElements[base + position], value);
        }
    }

    private void evaluate(Node node, Evaluation evaluation, int count) {
        final float[] coordinateElements = evaluation.coordinates[node.coordinate];
        final float[] values = evaluation.values;
        final int bucketOffset = node.id * Long.SIZE;
        final int resultOffset = slotOffset(node.resultSlot);
        for (int position = 0; position < count; position++) {
            final int bucket = Byte.toUnsignedInt(evaluation.bucketIds[bucketOffset + position]);
            final int inputIndex = evaluation.base + position;
            final float input = coordinateElements[inputIndex];
            final int endpoint = extrapolationEndpoint(node, bucket);
            float result;
            if (endpoint >= 0) {
                final float value = loadEndpoint(node.endpointValues[endpoint], values, position);
                result = outside(node, endpoint, input, value);
            } else {
                final float width = node.locations[bucket + 1] - node.locations[bucket];
                final float t = (input - node.locations[bucket]) / width;
                final float y1 = loadEndpoint(node.endpointValues[bucket], values, position);
                final float y2 = loadEndpoint(node.endpointValues[bucket + 1], values, position);
                final float a = node.derivatives[bucket] * width - (y2 - y1);
                final float b = -node.derivatives[bucket + 1] * width + (y2 - y1);
                result = (y1 + t * (y2 - y1)) + t * (1.0F - t) * (a + t * (b - a));
            }
            values[resultOffset + position] = result;
        }
    }

    private static float loadEndpoint(float endpoint, float[] values, int position) {
        if (!Float.isNaN(endpoint)) return endpoint;
        final int slot = (Float.floatToRawIntBits(endpoint) >>> Short.SIZE) & RESULT_SLOT_MASK;
        return values[slotOffset(slot) + position];
    }

    private static float outside(Node node, int endpoint, float input, float value) {
        final float derivative = node.derivatives[endpoint];
        // In particular, avoid 0 * infinity or 0 * NaN when the derivative is zero.
        return derivative == 0.0F ? value : value + derivative * (input - node.locations[endpoint]);
    }

    /**
     * Compiled spline description shared by all evaluations. The location, derivative,
     * and value tables share endpoint indices. The value table holds constants and quiet NaNs
     * encoding child references. The node ID indexes classification scratch. The scheduler assigns
     * the result slot during construction.
     */
    private abstract static sealed class Node permits Node1, Node8, Node16, NodeMulti {
        private final int id;
        private final int coordinate;
        private final float[] locations;
        private final float[] derivatives;
        private final float[] endpointValues;
        private final int lastEndpoint;
        private final boolean mayExtrapolateLeft;
        private int resultSlot;

        private Node(int id, int coordinate, float[] locations, float[] derivatives,
                     float[] endpointValues, boolean mayExtrapolateLeft) {
            this.id = id;
            this.coordinate = coordinate;
            this.locations = locations;
            this.derivatives = derivatives;
            this.endpointValues = endpointValues;
            this.lastEndpoint = locations.length - 1;
            this.mayExtrapolateLeft = mayExtrapolateLeft;
        }

        private static Node create(int id, int coordinate, float[] locations, float[] derivatives,
                                   float[] endpointValues, boolean mayExtrapolateLeft) {
            if (locations.length == 1) {
                return new Node1(id, coordinate, locations, derivatives, endpointValues, mayExtrapolateLeft);
            }
            if (locations.length <= 8) {
                return new Node8(id, coordinate, locations, derivatives, endpointValues, mayExtrapolateLeft);
            }
            if (locations.length <= 16) {
                return new Node16(id, coordinate, locations, derivatives, endpointValues, mayExtrapolateLeft);
            }
            return new NodeMulti(id, coordinate, locations, derivatives, endpointValues, mayExtrapolateLeft);
        }

        abstract void prepare(Evaluation evaluation, int batchCount);
    }

    /** A single knot selects the same endpoint on both sides of its location. */
    private static final class Node1 extends Node {
        private final long childRequest;

        private Node1(int id, int coordinate, float[] locations, float[] derivatives,
                      float[] endpointValues, boolean mayExtrapolateLeft) {
            super(id, coordinate, locations, derivatives, endpointValues, mayExtrapolateLeft);
            final int child = childId(endpointValues[0]);
            this.childRequest = child < 0 ? 0L : 1L << child;
        }

        @Override
        void prepare(Evaluation evaluation, int batchCount) {
            evaluation.requested |= childRequest;
        }
    }

    private static final class Node8 extends Node {
        private Node8(int id, int coordinate, float[] locations, float[] derivatives,
                      float[] endpointValues, boolean mayExtrapolateLeft) {
            super(id, coordinate, locations, derivatives, endpointValues, mayExtrapolateLeft);
        }

        @Override
        void prepare(Evaluation evaluation, int batchCount) {
            BatchedSpline.prepare(this, evaluation, batchCount);
        }
    }

    private static final class Node16 extends Node {
        private Node16(int id, int coordinate, float[] locations, float[] derivatives,
                       float[] endpointValues, boolean mayExtrapolateLeft) {
            super(id, coordinate, locations, derivatives, endpointValues, mayExtrapolateLeft);
        }

        @Override
        void prepare(Evaluation evaluation, int batchCount) {
            BatchedSpline.prepare(this, evaluation, batchCount);
        }
    }

    private static final class NodeMulti extends Node {
        private NodeMulti(int id, int coordinate, float[] locations, float[] derivatives,
                          float[] endpointValues, boolean mayExtrapolateLeft) {
            super(id, coordinate, locations, derivatives, endpointValues, mayExtrapolateLeft);
        }

        @Override
        void prepare(Evaluation evaluation, int batchCount) {
            BatchedSpline.prepare(this, evaluation, batchCount);
        }
    }

    /**
     * Construction-only state that deduplicates splines and coordinate functions, snapshots knot
     * tables, and numbers each node after its children.
     */
    private static final class Builder<I extends ToFloatFunction<?>> {
        private final Consumer<? super I> coordinateConsumer;
        private final Map<I, Integer> coordinateIndices = new HashMap<>();
        private final Map<Spline<I>, Node> nodes = new HashMap<>();
        private final ArrayList<Node> compiledNodes = new ArrayList<>();

        private Builder(Consumer<? super I> coordinateConsumer) {
            this.coordinateConsumer = coordinateConsumer;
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
                        coordinateIndex = coordinateIndices.size();
                        coordinateConsumer.accept(coordinate);
                        coordinateIndices.put(coordinate, coordinateIndex);
                    }
                    final int count = values.size();
                    final Interval inputRange = coordinate.getRange();
                    final float minimumInput = inputRange.isNaI() ? Float.NEGATIVE_INFINITY : inputRange.getMin();
                    final boolean mayExtrapolateLeft = minimumInput < locations[0];
                    final int maxLocations = mayExtrapolateLeft ? MAX_LOCATIONS - 1 : MAX_LOCATIONS;
                    if (count > maxLocations) {
                        throw new IllegalArgumentException("Spline exceeds " + maxLocations + " locations");
                    }
                    final float[] endpointValues = new float[count];
                    for (int i = 0; i < count; i++) {
                        final Spline<I> value = values.get(i);
                        if (value instanceof Spline.FixedFloatFunction<I>(float value1)) {
                            endpointValues[i] = value1;
                        } else {
                            // The scheduler fills in the result slot.
                            endpointValues[i] = encodeEndpoint(compile(value).id, 0);
                        }
                    }
                    final int id = compiledNodes.size();
                    if (id >= MAX_NODES) {
                        throw new IllegalArgumentException("Spline exceeds " + MAX_NODES + " compiled nodes");
                    }
                    node = Node.create(id, coordinateIndex, locations.clone(), derivatives.clone(), endpointValues,
                            mayExtrapolateLeft);
                }
            }
            nodes.put(spline, node);
            compiledNodes.add(node);
            return node;
        }
    }

    /**
     * Caller-owned scratch bound to one compiled spline and used by one thread at a time.
     * Retains classification scratch and the shared result array across calls. Each call
     * releases its references to the borrowed coordinate arrays.
     */
    public static final class Workspace {
        private final BatchedSpline owner;
        private final Evaluation evaluation;

        private Workspace(BatchedSpline owner, int[] gatherIndices) {
            this.owner = owner;
            evaluation = new Evaluation(owner, gatherIndices);
        }
    }

    /**
     * Execution context shared by both passes. Each node has one bit in the request mask and a 64-byte row
     * of bucket IDs. Only live numerical results occupy the reusable slots in values.
     * Advancing a batch resets the flags. Classification writes buckets for marked multi-knot nodes.
     * Evaluation writes a result for every valid position of each marked node.
     */
    private static final class Evaluation {
        private float[][] coordinates;
        private long requested;
        private final byte[] bucketIds;
        private final int[] gatherIndices;
        private final float[] values;
        private int base;
        private int sampleCount;

        private Evaluation(BatchedSpline owner, int[] gatherIndices) {
            final int nodeCount = owner.executionOrder.length;
            this.bucketIds = new byte[Math.multiplyExact(nodeCount, Long.SIZE)];
            this.gatherIndices = gatherIndices;
            this.values = new float[owner.resultStorageLength];
        }

        private void begin(int base, int sampleCount) {
            this.base = base;
            this.sampleCount = sampleCount;
            requested = 0L;
        }

        private void markRequested(int nodeId) {
            requested |= 1L << nodeId;
        }

        private boolean isRequested(int nodeId) {
            return (requested & (1L << nodeId)) != 0L;
        }
    }
}
