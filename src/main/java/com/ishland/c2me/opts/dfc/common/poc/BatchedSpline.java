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
 * Construction schedules children before parents to minimize peak live spline results and
 * assigns node IDs in that order.
 * Preparation marks a child for the whole batch as
 * soon as any position selects it. A single-knot spline always selects its sole endpoint.
 * Other marked splines record an 8-bit bucket for every lane, including padding. Padding
 * can request extra children. Evaluation and output copies cover only valid positions.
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
        final int rootId = builder.compile(Objects.requireNonNull(spline));
        this.coordinateCount = builder.coordinateIndices.size();
        this.executionOrder = new Node[builder.compiledNodes.size()];
        this.resultStorageLength = builder.schedule(rootId, executionOrder);
        // Every scheduled node is reachable from the root, so the root is last.
        this.root = executionOrder[executionOrder.length - 1];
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
                // Preparation rounds up to a vector group. Copy only the valid samples.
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
        long requested = 1L << root.id;
        evaluation.requested = requested;
        // Reverse topological order collects every parent's requests before visiting a child.
        while (requested != 0L) {
            final int id = Long.SIZE - 1 - Long.numberOfLeadingZeros(requested);
            final Node node = executionOrder[id];
            if (node.anyChildren) {
                node.prepare(evaluation, batchCount);
            } else {
                node.prepareWithoutChildren(evaluation, batchCount);
            }
            // Include new requests and keep only the nodes earlier in the schedule.
            requested = evaluation.requested & ((1L << id) - 1L);
        }

        // Every selected endpoint result is now scheduled before the parent that loads it.
        requested = evaluation.requested;
        while (requested != 0L) {
            final int id = Long.numberOfTrailingZeros(requested);
            requested &= requested - 1L;
            final Node node = executionOrder[id];
            if (node instanceof Node1) {
                evaluateSingleKnot(node, evaluation, sampleCount);
            } else {
                evaluate(node, evaluation, batchCount);
            }
        }
    }

    private static IntVector loadTable(float[] values, int offset) {
        return FloatVector.fromArray(PREPARE_SPECIES, values, offset).reinterpretAsInts();
    }

    private static void storeBuckets(byte[] bucketIds, int offset, IntVector left, VectorMask<Integer> belowFirst) {
        final IntVector index = left.blend(LEFT_EXTRAPOLATION, belowFirst);
        final ByteVector bucketBytes = (ByteVector) index.convertShape(VectorOperators.I2B, ByteVector.SPECIES_64, 0);
        // Each eight-byte group fits in its node's 64-byte row, including a short batch.
        bucketBytes.intoArray(bucketIds, offset);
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

    private void evaluate(Node node, Evaluation evaluation, int batchCount) {
        final float[] coordinateElements = evaluation.coordinates[node.coordinate];
        final float[] values = evaluation.values;
        final int[] gatherIndices = evaluation.gatherIndices;
        final int bucketOffset = node.id * Long.SIZE;
        final int resultOffset = slotOffset(node.resultSlot);
        final int lastEndpoint = node.derivatives.length - 1;
        final int laneCount = PREPARE_SPECIES.length();
        final IntVector laneOffsets = IntVector.zero(PREPARE_INT_SPECIES).addIndex(1);
        final FloatVector one = FloatVector.broadcast(PREPARE_SPECIES, 1.0F);
        for (int group = 0; group < batchCount; group++) {
            final int groupBase = group * laneCount;
            final FloatVector inputs = FloatVector.fromArray(PREPARE_SPECIES, coordinateElements,
                    evaluation.base + groupBase);
            final ByteVector bucketBytes = ByteVector.fromArray(ByteVector.SPECIES_64, evaluation.bucketIds,
                    bucketOffset + groupBase);
            final IntVector buckets = bucketBytes.convertShape(VectorOperators.ZERO_EXTEND_B2I, PREPARE_INT_SPECIES, 0)
                    .reinterpretAsInts();
            final VectorMask<Integer> atLastKnot = buckets.eq(lastEndpoint);
            // Bucket 255 represents the actual last knot in a 256-knot spline.
            final VectorMask<Integer> belowFirst = buckets.eq(LEFT_EXTRAPOLATION).andNot(atLastKnot);
            final VectorMask<Integer> extrapolate = atLastKnot.or(belowFirst);
            final IntVector left = buckets.blend(0, belowFirst);
            // Extrapolated lanes reuse their selected knot to keep the right-hand gathers in bounds.
            final IntVector right = left.add(1).blend(left, extrapolate);

            left.intoArray(gatherIndices, 0);
            final FloatVector leftLocation = FloatVector.fromArray(PREPARE_SPECIES, node.locations, 0, gatherIndices, 0);
            final FloatVector leftDerivative = FloatVector.fromArray(PREPARE_SPECIES, node.derivatives, 0, gatherIndices, 0);
            FloatVector y1 = FloatVector.fromArray(PREPARE_SPECIES, node.endpointValues, 0, gatherIndices, 0);
            right.intoArray(gatherIndices, 0);
            final FloatVector rightLocation = FloatVector.fromArray(PREPARE_SPECIES, node.locations, 0, gatherIndices, 0);
            final FloatVector rightDerivative = FloatVector.fromArray(PREPARE_SPECIES, node.derivatives, 0, gatherIndices, 0);
            FloatVector y2 = FloatVector.fromArray(PREPARE_SPECIES, node.endpointValues, 0, gatherIndices, 0);
            if (node.anyChildren) {
                final IntVector positions = laneOffsets.add(groupBase);
                y1 = resolveEndpoints(y1, values, positions, gatherIndices);
                y2 = resolveEndpoints(y2, values, positions, gatherIndices);
            }

            final FloatVector distance = inputs.sub(leftLocation);
            final FloatVector width = rightLocation.sub(leftLocation);
            final FloatVector t = distance.div(width);
            final FloatVector delta = y2.sub(y1);
            final FloatVector a = leftDerivative.mul(width).sub(delta);
            final FloatVector b = rightDerivative.neg().mul(width).add(delta);
            final FloatVector linear = y1.add(t.mul(delta));
            final FloatVector correction = t.mul(one.sub(t)).mul(a.add(t.mul(b.sub(a))));
            final FloatVector extrapolated = y1.add(leftDerivative.mul(distance)).blend(y1, leftDerivative.eq(0.0F));
            linear.add(correction).blend(extrapolated, extrapolate.cast(PREPARE_SPECIES))
                    .intoArray(values, resultOffset + groupBase);
        }
    }

    private static FloatVector resolveEndpoints(FloatVector endpoints, float[] values, IntVector positions,
                                                int[] gatherIndices) {
        final VectorMask<Float> children = endpoints.test(VectorOperators.IS_NAN);
        // Give constant lanes a valid gather address even though they keep their original value.
        final IntVector slots = endpoints.reinterpretAsInts().lanewise(VectorOperators.LSHR, Short.SIZE)
                .and(RESULT_SLOT_MASK).blend(0, children.cast(PREPARE_INT_SPECIES).not());
        slots.mul(Long.SIZE).add(positions).intoArray(gatherIndices, 0);
        return endpoints.blend(FloatVector.fromArray(PREPARE_SPECIES, values, 0, gatherIndices, 0), children);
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
     * and value tables share endpoint indices. Small splines pad their location and value tables
     * to full vectors. The derivative table retains the knot count. Values are constants or quiet
     * NaNs encoding child references. The node ID indexes execution order and classification scratch.
     */
    private abstract static sealed class Node permits Node1, Node8, Node16, NodeMulti {
        final int id;
        final int coordinate;
        final float[] locations;
        final float[] derivatives;
        final float[] endpointValues;
        private final boolean anyChildren;
        private final int resultSlot;

        private Node(int id, int resultSlot, int coordinate, float[] locations, float[] derivatives,
                     float[] endpointValues, boolean anyChildren) {
            this.id = id;
            this.resultSlot = resultSlot;
            this.coordinate = coordinate;
            this.locations = locations;
            this.derivatives = derivatives;
            this.endpointValues = endpointValues;
            this.anyChildren = anyChildren;
        }

        private static Node create(int id, int resultSlot, int coordinate, float[] locations, float[] derivatives,
                                   float[] endpointValues, boolean anyChildren) {
            final int count = derivatives.length;
            if (count == 1) {
                return new Node1(id, resultSlot, coordinate, locations, derivatives, endpointValues, anyChildren);
            }
            if (count <= 8) {
                return new Node8(id, resultSlot, coordinate, locations, derivatives, endpointValues, anyChildren);
            }
            if (count <= 16) {
                return new Node16(id, resultSlot, coordinate, locations, derivatives, endpointValues, anyChildren);
            }
            return new NodeMulti(id, resultSlot, coordinate, locations, derivatives, endpointValues, anyChildren);
        }

        abstract void prepare(Evaluation evaluation, int batchCount);

        abstract void prepareWithoutChildren(Evaluation evaluation, int batchCount);
    }

    /** A single knot selects the same endpoint on both sides of its location. */
    private static final class Node1 extends Node {
        private final long childRequest;

        private Node1(int id, int resultSlot, int coordinate, float[] locations, float[] derivatives,
                      float[] endpointValues, boolean anyChildren) {
            super(id, resultSlot, coordinate, locations, derivatives, endpointValues, anyChildren);
            final int child = childId(endpointValues[0]);
            this.childRequest = child < 0 ? 0L : 1L << child;
        }

        @Override
        void prepare(Evaluation evaluation, int batchCount) {
            evaluation.requested |= childRequest;
        }

        @Override
        void prepareWithoutChildren(Evaluation evaluation, int batchCount) {
            // A single constant endpoint needs no preparation.
        }
    }

    private static final class Node8 extends Node {
        private Node8(int id, int resultSlot, int coordinate, float[] locations, float[] derivatives,
                      float[] endpointValues, boolean anyChildren) {
            super(id, resultSlot, coordinate, locations, derivatives, endpointValues, anyChildren);
        }

        @Override
        void prepare(Evaluation evaluation, int batchCount) {
            final IntVector locationTable = loadTable(locations, 0);
            final IntVector endpointTable = loadTable(endpointValues, 0);
            final float firstLocation = Float.intBitsToFloat(locationTable.lane(0));
            final float[] coordinates = evaluation.coordinates[coordinate];
            final int bucketOffset = id * Long.SIZE;
            final int laneCount = PREPARE_INT_SPECIES.length();
            final int lastEndpoint = derivatives.length - 1;
            final IntVector lastKnot = IntVector.broadcast(PREPARE_INT_SPECIES, lastEndpoint);
            LongVector acc = LongVector.zero(LongVector.SPECIES_256);
            for (int group = 0; group < batchCount; group++) {
                final int groupBase = group * laneCount;
                final FloatVector inputs = FloatVector.fromArray(PREPARE_SPECIES, coordinates,
                        evaluation.base + groupBase);
                final IntVector left = findLeftKnot(inputs, locationTable, lastKnot, lastEndpoint);
                final VectorMask<Integer> belowFirst = inputs.compare(VectorOperators.LT, firstLocation)
                        .cast(PREPARE_INT_SPECIES);
                storeBuckets(evaluation.bucketIds, bucketOffset + groupBase, left, belowFirst);

                // Selection wraps within the table. Extrapolated lanes contribute only their left endpoint.
                final VectorMask<Integer> extrapolate = belowFirst.or(left.compare(VectorOperators.EQ, lastEndpoint));
                // Keep accumulation in the loop so its vectors can stay unboxed through both endpoints.
                for (int side = 0; side < 2; side++) {
                    final IntVector selected = left.add(side).selectFrom(endpointTable);
                    final FloatVector values = (side == 0 ? selected : selected.blend(0, extrapolate))
                            .reinterpretAsFloats();
                    final VectorMask<Integer> isNode = values.test(VectorOperators.IS_NAN).cast(PREPARE_INT_SPECIES);
                    // Each long lane holds two samples, with the child ID in the low six bits of each int.
                    final LongVector endpointBits = values.reinterpretAsLongs();
                    final LongVector nodeLanes = isNode.toVector().reinterpretAsLongs();
                    acc = acc.or(nodeLanes.and(1L).lanewise(VectorOperators.LSHL, endpointBits));
                    acc = acc.or(nodeLanes.lanewise(VectorOperators.LSHR, Long.SIZE - 1)
                            .lanewise(VectorOperators.LSHL, endpointBits.lanewise(VectorOperators.LSHR, Integer.SIZE)));
                }
            }
            evaluation.requested |= acc.reduceLanes(VectorOperators.OR);
        }

        @Override
        void prepareWithoutChildren(Evaluation evaluation, int batchCount) {
            final IntVector locationTable = loadTable(locations, 0);
            final float firstLocation = Float.intBitsToFloat(locationTable.lane(0));
            final float[] coordinates = evaluation.coordinates[coordinate];
            final int bucketOffset = id * Long.SIZE;
            final int laneCount = PREPARE_INT_SPECIES.length();
            final int lastEndpoint = derivatives.length - 1;
            final IntVector lastKnot = IntVector.broadcast(PREPARE_INT_SPECIES, lastEndpoint);
            for (int group = 0; group < batchCount; group++) {
                final int groupBase = group * laneCount;
                final FloatVector inputs = FloatVector.fromArray(PREPARE_SPECIES, coordinates,
                        evaluation.base + groupBase);
                final IntVector left = findLeftKnot(inputs, locationTable, lastKnot, lastEndpoint);
                final VectorMask<Integer> belowFirst = inputs.compare(VectorOperators.LT, firstLocation)
                        .cast(PREPARE_INT_SPECIES);
                storeBuckets(evaluation.bucketIds, bucketOffset + groupBase, left, belowFirst);
            }
        }

        private static IntVector findLeftKnot(FloatVector inputs, IntVector locationTable,
                                              IntVector lastKnot, int initialSearchBit) {
            IntVector left = IntVector.zero(PREPARE_INT_SPECIES);
            IntVector right = lastKnot;
            for (int bits = initialSearchBit; bits != 0; bits >>>= 1) {
                final IntVector middle = left.add(right).add(1).lanewise(VectorOperators.LSHR, 1);
                final FloatVector pivot = middle.selectFrom(locationTable).reinterpretAsFloats();
                final VectorMask<Integer> goLeft = inputs.compare(VectorOperators.LT, pivot).cast(PREPARE_INT_SPECIES);
                right = right.blend(middle.sub(1), goLeft);
                left = middle.blend(left, goLeft);
            }
            return left;
        }
    }

    private static final class Node16 extends Node {
        private Node16(int id, int resultSlot, int coordinate, float[] locations, float[] derivatives,
                       float[] endpointValues, boolean anyChildren) {
            super(id, resultSlot, coordinate, locations, derivatives, endpointValues, anyChildren);
        }

        @Override
        void prepare(Evaluation evaluation, int batchCount) {
            final int laneCount = PREPARE_INT_SPECIES.length();
            final IntVector locationsLow = loadTable(locations, 0);
            final IntVector locationsHigh = loadTable(locations, laneCount);
            final IntVector endpointsLow = loadTable(endpointValues, 0);
            final IntVector endpointsHigh = loadTable(endpointValues, laneCount);
            final float firstLocation = Float.intBitsToFloat(locationsLow.lane(0));
            final float[] coordinates = evaluation.coordinates[coordinate];
            final int bucketOffset = id * Long.SIZE;
            final int lastEndpoint = derivatives.length - 1;
            final IntVector lastKnot = IntVector.broadcast(PREPARE_INT_SPECIES, lastEndpoint);
            LongVector acc = LongVector.zero(LongVector.SPECIES_256);
            for (int group = 0; group < batchCount; group++) {
                final int groupBase = group * laneCount;
                final FloatVector inputs = FloatVector.fromArray(PREPARE_SPECIES, coordinates,
                        evaluation.base + groupBase);
                final IntVector left = findLeftKnot(inputs, locationsLow, locationsHigh, lastKnot, lastEndpoint);
                final VectorMask<Integer> belowFirst = inputs.compare(VectorOperators.LT, firstLocation)
                        .cast(PREPARE_INT_SPECIES);
                storeBuckets(evaluation.bucketIds, bucketOffset + groupBase, left, belowFirst);

                final VectorMask<Integer> extrapolate = belowFirst.or(left.compare(VectorOperators.EQ, lastEndpoint));
                for (int side = 0; side < 2; side++) {
                    final IntVector selected = select(left.add(side), endpointsLow, endpointsHigh);
                    final FloatVector values = (side == 0 ? selected : selected.blend(0, extrapolate))
                            .reinterpretAsFloats();
                    final VectorMask<Integer> isNode = values.test(VectorOperators.IS_NAN).cast(PREPARE_INT_SPECIES);
                    final LongVector endpointBits = values.reinterpretAsLongs();
                    final LongVector nodeLanes = isNode.toVector().reinterpretAsLongs();
                    acc = acc.or(nodeLanes.and(1L).lanewise(VectorOperators.LSHL, endpointBits));
                    acc = acc.or(nodeLanes.lanewise(VectorOperators.LSHR, Long.SIZE - 1)
                            .lanewise(VectorOperators.LSHL, endpointBits.lanewise(VectorOperators.LSHR, Integer.SIZE)));
                }
            }
            evaluation.requested |= acc.reduceLanes(VectorOperators.OR);
        }

        @Override
        void prepareWithoutChildren(Evaluation evaluation, int batchCount) {
            final int laneCount = PREPARE_INT_SPECIES.length();
            final IntVector locationsLow = loadTable(locations, 0);
            final IntVector locationsHigh = loadTable(locations, laneCount);
            final float firstLocation = Float.intBitsToFloat(locationsLow.lane(0));
            final float[] coordinates = evaluation.coordinates[coordinate];
            final int bucketOffset = id * Long.SIZE;
            final int lastEndpoint = derivatives.length - 1;
            final IntVector lastKnot = IntVector.broadcast(PREPARE_INT_SPECIES, lastEndpoint);
            for (int group = 0; group < batchCount; group++) {
                final int groupBase = group * laneCount;
                final FloatVector inputs = FloatVector.fromArray(PREPARE_SPECIES, coordinates,
                        evaluation.base + groupBase);
                final IntVector left = findLeftKnot(inputs, locationsLow, locationsHigh, lastKnot, lastEndpoint);
                final VectorMask<Integer> belowFirst = inputs.compare(VectorOperators.LT, firstLocation)
                        .cast(PREPARE_INT_SPECIES);
                storeBuckets(evaluation.bucketIds, bucketOffset + groupBase, left, belowFirst);
            }
        }

        private static IntVector findLeftKnot(FloatVector inputs, IntVector locationsLow, IntVector locationsHigh,
                                              IntVector lastKnot, int initialSearchBit) {
            IntVector left = IntVector.zero(PREPARE_INT_SPECIES);
            IntVector right = lastKnot;
            for (int bits = initialSearchBit; bits != 0; bits >>>= 1) {
                final IntVector middle = left.add(right).add(1).lanewise(VectorOperators.LSHR, 1);
                final FloatVector pivot = select(middle, locationsLow, locationsHigh).reinterpretAsFloats();
                final VectorMask<Integer> goLeft = inputs.compare(VectorOperators.LT, pivot).cast(PREPARE_INT_SPECIES);
                right = right.blend(middle.sub(1), goLeft);
                left = middle.blend(left, goLeft);
            }
            return left;
        }

        private static IntVector select(IntVector indices, IntVector low, IntVector high) {
            // Each permute wraps its index to eight lanes. Bit 3 selects the upper table.
            final VectorMask<Integer> upper = indices.compare(VectorOperators.GE, PREPARE_INT_SPECIES.length());
            return indices.selectFrom(low).blend(indices.selectFrom(high), upper);
        }
    }

    private static final class NodeMulti extends Node {
        private NodeMulti(int id, int resultSlot, int coordinate, float[] locations, float[] derivatives,
                          float[] endpointValues, boolean anyChildren) {
            super(id, resultSlot, coordinate, locations, derivatives, endpointValues, anyChildren);
        }

        @Override
        void prepare(Evaluation evaluation, int batchCount) {
            final float[] coordinates = evaluation.coordinates[coordinate];
            final int[] gatherIndices = evaluation.gatherIndices;
            final int bucketOffset = id * Long.SIZE;
            final int laneCount = PREPARE_INT_SPECIES.length();
            final int lastEndpoint = endpointValues.length - 1;
            final IntVector lastKnot = IntVector.broadcast(PREPARE_INT_SPECIES, lastEndpoint);
            LongVector acc = LongVector.zero(LongVector.SPECIES_256);
            for (int group = 0; group < batchCount; group++) {
                final int groupBase = group * laneCount;
                final FloatVector inputs = FloatVector.fromArray(PREPARE_SPECIES, coordinates,
                        evaluation.base + groupBase);
                final IntVector left = findLeftKnot(inputs, locations, gatherIndices, lastKnot, lastEndpoint);
                final VectorMask<Integer> belowFirst = inputs.compare(VectorOperators.LT, locations[0])
                        .cast(PREPARE_INT_SPECIES);
                storeBuckets(evaluation.bucketIds, bucketOffset + groupBase, left, belowFirst);

                final VectorMask<Integer> extrapolate = belowFirst.or(left.compare(VectorOperators.EQ, lastEndpoint));
                for (int side = 0; side < 2; side++) {
                    // Extrapolated lanes gather from knot zero and contribute no right endpoint.
                    final IntVector indices = side == 0 ? left : left.add(1).blend(0, extrapolate);
                    indices.intoArray(gatherIndices, 0);
                    final FloatVector selected = FloatVector.fromArray(PREPARE_SPECIES, endpointValues,
                            0, gatherIndices, 0);
                    final FloatVector values = side == 0 ? selected : selected.blend(0.0F, extrapolate.cast(PREPARE_SPECIES));
                    final VectorMask<Integer> isNode = values.test(VectorOperators.IS_NAN).cast(PREPARE_INT_SPECIES);
                    final LongVector endpointBits = values.reinterpretAsLongs();
                    final LongVector nodeLanes = isNode.toVector().reinterpretAsLongs();
                    acc = acc.or(nodeLanes.and(1L).lanewise(VectorOperators.LSHL, endpointBits));
                    acc = acc.or(nodeLanes.lanewise(VectorOperators.LSHR, Long.SIZE - 1)
                            .lanewise(VectorOperators.LSHL, endpointBits.lanewise(VectorOperators.LSHR, Integer.SIZE)));
                }
            }
            evaluation.requested |= acc.reduceLanes(VectorOperators.OR);
        }

        @Override
        void prepareWithoutChildren(Evaluation evaluation, int batchCount) {
            final float[] coordinates = evaluation.coordinates[coordinate];
            final int[] gatherIndices = evaluation.gatherIndices;
            final int bucketOffset = id * Long.SIZE;
            final int laneCount = PREPARE_INT_SPECIES.length();
            final int lastEndpoint = locations.length - 1;
            final IntVector lastKnot = IntVector.broadcast(PREPARE_INT_SPECIES, lastEndpoint);
            for (int group = 0; group < batchCount; group++) {
                final int groupBase = group * laneCount;
                final FloatVector inputs = FloatVector.fromArray(PREPARE_SPECIES, coordinates,
                        evaluation.base + groupBase);
                final IntVector left = findLeftKnot(inputs, locations, gatherIndices, lastKnot, lastEndpoint);
                final VectorMask<Integer> belowFirst = inputs.compare(VectorOperators.LT, locations[0])
                        .cast(PREPARE_INT_SPECIES);
                storeBuckets(evaluation.bucketIds, bucketOffset + groupBase, left, belowFirst);
            }
        }

        private static IntVector findLeftKnot(FloatVector inputs, float[] locations, int[] gatherIndices,
                                              IntVector lastKnot, int initialSearchBit) {
            IntVector left = IntVector.zero(PREPARE_INT_SPECIES);
            IntVector right = lastKnot;
            // Shift through the same number of steps to avoid C2's counted-loop unrolling.
            for (int bit = initialSearchBit; bit != 0; bit >>>= 1) {
                final IntVector middle = left.add(right).add(1).lanewise(VectorOperators.LSHR, 1);
                middle.intoArray(gatherIndices, 0);
                // Every midpoint is a valid knot index, including in padding lanes.
                final FloatVector pivot = FloatVector.fromArray(PREPARE_SPECIES, locations, 0, gatherIndices, 0);
                final VectorMask<Integer> goLeft = inputs.compare(VectorOperators.LT, pivot).cast(PREPARE_INT_SPECIES);
                right = right.blend(middle.sub(1), goLeft);
                left = middle.blend(left, goLeft);
            }
            return left;
        }
    }

    /**
     * Construction-only state that deduplicates splines and coordinate functions, snapshots knot
     * tables, and collects dependencies using temporary IDs.
     */
    private static final class Builder<I extends ToFloatFunction<?>> {
        private record PendingNode<I extends ToFloatFunction<?>>(
                int coordinate, float[] locations, float[] derivatives, List<Spline<I>> values,
                int[] childIds, BigInteger inputs, float[] endpointValues) {}

        private final Consumer<? super I> coordinateConsumer;
        private final Map<I, Integer> coordinateIndices = new HashMap<>();
        private final Map<Spline<I>, Integer> nodeIds = new HashMap<>();
        private final ArrayList<PendingNode<I>> compiledNodes = new ArrayList<>();
        private final int[] remainingUses = new int[MAX_NODES];

        private Builder(Consumer<? super I> coordinateConsumer) {
            this.coordinateConsumer = coordinateConsumer;
        }

        private int compile(Spline<I> spline) {
            final Integer existing = nodeIds.get(spline);
            if (existing != null) return existing;
            final PendingNode<I> node = switch (spline) {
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
                    BigInteger inputs = BigInteger.ZERO;
                    int[] childIds = null;
                    for (int i = 0; i < count; i++) {
                        final Spline<I> value = values.get(i);
                        if (value instanceof Spline.FixedFloatFunction<I>) continue;
                        final int childId = compile(value);
                        if (childIds == null) childIds = new int[count];
                        childIds[i] = childId;
                        inputs = inputs.setBit(childId);
                        remainingUses[childId]++;
                    }
                    if (inputs.bitCount() > MAX_RESULT_SLOTS) {
                        throw new IllegalArgumentException("Spline node needs more than " + MAX_RESULT_SLOTS + " child result slots");
                    }
                    final int tableLength = count > 1 && count <= 16 ? paddedCoordinateLength(count) : count;
                    yield new PendingNode<>(coordinateIndex, Arrays.copyOf(locations, tableLength), derivatives.clone(),
                            values, childIds, inputs, new float[tableLength]);
                }
            };
            final int id = compiledNodes.size();
            if (id >= MAX_NODES) {
                throw new IllegalArgumentException("Spline exceeds " + MAX_NODES + " compiled nodes");
            }
            nodeIds.put(spline, id);
            compiledNodes.add(node);
            return id;
        }

        /** Fills endpoint tables with final node IDs and reuses result slots after their last use. */
        private int schedule(int rootId, Node[] executionOrder) {
            final int nodeCount = compiledNodes.size();
            final BigInteger[] operands = new BigInteger[nodeCount];
            for (int id = 0; id < nodeCount; id++) operands[id] = compiledNodes.get(id).inputs;

            final int[] order = new int[nodeCount];
            final int slotCount = RPAScheduler.schedule(operands, rootId, order);
            if (slotCount > MAX_RESULT_SLOTS) {
                throw new IllegalArgumentException("Spline needs " + slotCount + " result slots, exceeding " + MAX_RESULT_SLOTS);
            }

            final Node[] nodesByTemporaryId = new Node[nodeCount];
            long freeSlots = -1L >>> (Long.SIZE - slotCount);
            for (int id = 0; id < order.length; id++) {
                final int temporaryId = order[id];
                final PendingNode<I> pending = compiledNodes.get(temporaryId);
                // Evaluation reads the endpoints for each position before writing that position.
                for (int knot = 0; knot < pending.values.size(); knot++) {
                    if (pending.values.get(knot) instanceof Spline.FixedFloatFunction<I>(float value)) {
                        pending.endpointValues[knot] = value;
                    } else {
                        final int childId = pending.childIds[knot];
                        final Node child = nodesByTemporaryId[childId];
                        pending.endpointValues[knot] = encodeEndpoint(child.id, child.resultSlot);
                        if (--remainingUses[childId] == 0) freeSlots |= 1L << child.resultSlot;
                    }
                }
                final int resultSlot = Long.numberOfTrailingZeros(freeSlots);
                freeSlots &= freeSlots - 1L;
                final Node node = Node.create(id, resultSlot, pending.coordinate, pending.locations, pending.derivatives,
                        pending.endpointValues, pending.childIds != null);
                nodesByTemporaryId[temporaryId] = node;
                executionOrder[id] = node;
            }
            return slotCount * Long.SIZE;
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
     * Execution starts each batch with only the root requested. Classification writes buckets for
     * marked multi-knot nodes.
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
        }
    }
}
