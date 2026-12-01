package com.ishland.c2me.opts.dfc.common.poc;

import com.ishland.c2me.opts.dfc.mixin.accessor.SampleBufferAccessor;
import jdk.incubator.vector.*;
import net.minecraft.util.function.ToFloatFunction;
import net.minecraft.util.math.Spline;
import net.minecraft.util.math.noise.SamplingRegion;
import net.minecraft.world.gen.densityfunction.DensityFunction;
import net.minecraft.world.gen.densityfunction.SplineDensityFunction;
import net.minecraft.world.gen.sampler.PooledSampleBuffer;
import net.minecraft.world.gen.sampler.SampleBuffer;
import net.minecraft.world.gen.sampler.Sampler;
import net.minecraft.world.gen.sampler.SamplingContext;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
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
 * Spline evaluation uses chunks of at most 64 positions. Construction schedules children before
 * parents to minimize peak live spline results. Preparation marks a child for the whole batch as
 * soon as any position selects it. Each marked spline records an 8-bit bucket for every valid
 * position. Buckets 254 and 255 select left and right extrapolation. Evaluation runs each marked
 * spline once per batch and writes its results at the same positions in a reusable 64-float slot.
 * Each spline supports up to 255 locations.
 * The compiled graph supports up to 65,535 nodes and 64 result slots. Endpoint tables store
 * non-NaN constants and quiet NaNs carrying a 16-bit child ID and a 6-bit result slot.
 * Coordinate reads require backing arrays exposed by the SampleBuffer accessor mixin or a
 * cached VarHandle in plain JVM runs. Completed chunks use bulk array copies when output
 * backing storage is available.
 *
 * <p>Compilation snapshots spline tables. Callers can retain a {@link Workspace} for repeated
 * prefilled evaluations. Otherwise, evaluation scratch is local to each call. Scratch is bounded
 * by the chunk size and compiled spline graph rather than the whole region. Batch request flags
 * reset before each batch.
 * Coordinate buffers remain live until {@link #fill} finishes. This class is standalone and
 * does not replace Minecraft's spline sampler or participate in IR lowering.
 */
public final class BatchedSpline implements Sampler {

    public static final int DEFAULT_BATCH_SIZE = Long.SIZE;

    private static final int LEFT_EXTRAPOLATION = 254;
    private static final int RIGHT_EXTRAPOLATION = 255;
    private static final int MAX_LOCATIONS = LEFT_EXTRAPOLATION + 1;
    private static final int NODE_ID_MASK = 0xffff;
    private static final int MAX_NODES = 65_535;
    private static final int MAX_RESULT_SLOTS = 1 << 6;
    private static final int RESULT_SLOT_MASK = MAX_RESULT_SLOTS - 1;
    private static final int QUIET_NAN_BITS = 0x7fc00000;

    private static final VectorSpecies<Float> PREPARE_SPECIES = FloatVector.SPECIES_256;
    private static final VectorSpecies<Integer> PREPARE_INT_SPECIES = IntVector.SPECIES_256;
    private static final MemorySegment INDICES_ALIGNED = Arena.ofAuto().allocate(
            (long) Integer.BYTES * PREPARE_INT_SPECIES.length(),
            (long) Integer.BYTES * PREPARE_SPECIES.length()
    );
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

    @Override
    public void fill(SamplingContext context, SampleBuffer output, SamplingRegion region) {
        if (output.count() != region.getVolume()) {
            throw new IllegalArgumentException("Output size must match the sampling region");
        }
        final int paddedLength = paddedCoordinateLength(output.count(), batchSize);
        try (BatchCoordinates input = new BatchCoordinates(context, region, coordinates, paddedLength)) {
            fillBatch(input, output, new Evaluation(this, Math.min(batchSize, output.count())));
        }
    }

    /**
     * Evaluates already sampled coordinates. For the default batch size, use
     * {@link #paddedCoordinateLength(int)} and fill the extra elements with NaN to avoid input copies.
     * Arrays follow the order in which {@code coordinateCompiler} was called at construction,
     * contain at least {@code output.count()} positions, and must remain unchanged during this call.
     * Use the workspace overload to reuse evaluation scratch between calls.
     */
    public void fillPrefilled(SampleBuffer output, float[][] coordinateInputs) {
        fillPrefilledUnchecked(output, preparePrefilledInputs(output.count(), coordinateInputs), createWorkspace());
    }

    /** Creates caller-owned scratch for this sampler. Do not share a workspace between concurrent calls. */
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
        fillPrefilledUnchecked(output, preparePrefilledInputs(output.count(), coordinateInputs), workspace);
    }

    /** Returns the array length for a NaN-padded coordinate input at the default batch size. */
    public static int paddedCoordinateLength(int count) {
        return paddedCoordinateLength(count, DEFAULT_BATCH_SIZE);
    }

    private static int paddedCoordinateLength(int count, int batchSize) {
        if (count == 0) return 0;
        final int lanes = PREPARE_SPECIES.length();
        final int tailCount = (count - 1) % batchSize + 1;
        // Custom batch sizes can start the last batch at an unaligned index.
        final long lastLoadEnd = (long) count - tailCount + Math.ceilDiv(tailCount, lanes) * lanes;
        return Math.toIntExact(Math.ceilDiv(lastLoadEnd, lanes) * lanes);
    }

    private static float[] padCoordinateTail(float[] values, int count, int paddedLength) {
        if (values.length < paddedLength) values = Arrays.copyOf(values, paddedLength);
        Arrays.fill(values, count, paddedLength, Float.NaN);
        return values;
    }

    private float[][] preparePrefilledInputs(int count, float[][] coordinateInputs) {
        if (coordinateInputs.length != coordinates.length) {
            throw new IllegalArgumentException("Expected " + coordinates.length + " coordinate arrays");
        }
        final int paddedLength = paddedCoordinateLength(count, batchSize);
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
        final int resultOffset = slotOffset(root.resultSlot);
        evaluation.coordinates = input;
        try {
            int base = 0;
            while (base < output.count()) {
                final int count = Math.min(capacity, output.count() - base);
                evaluation.begin(base);
                execute(evaluation, count);
                final float[] values = evaluation.values;
                assert outputElements != null;
                System.arraycopy(values, resultOffset, outputElements, base, count);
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
        return evaluation.values[slotOffset(root.resultSlot)];
    }

    private void execute(Evaluation evaluation, int count) {
        evaluation.markRequested(root.id);
        // Reverse topological order collects every parent's requests before visiting a child.
        for (int i = executionOrder.length - 1; i >= 0; i--) {
            final Node node = executionOrder[i];
            if (evaluation.isRequested(node.id)) node.prepare(evaluation, count);
        }
        // Every selected endpoint result is now scheduled before the parent that loads it.
        for (Node node : executionOrder) {
            if (evaluation.isRequested(node.id)) evaluate(node, evaluation, count);
        }
    }

    private static void prepare(Node node, Evaluation evaluation, int count) {
        final float[] coordinateElements = evaluation.coordinates.array(node.coordinate);
        final int[] gatherIndices = evaluation.gatherIndices;
        final byte[] bucketIds = evaluation.bucketIds;
        final int bucketOffset = node.id * Long.SIZE;
        final int laneCount = PREPARE_INT_SPECIES.length();
        final int loopTrip = Integer.SIZE - Integer.numberOfLeadingZeros(node.lastEndpoint);
        final IntVector firstKnot = IntVector.zero(PREPARE_INT_SPECIES);
        final IntVector lastKnot = IntVector.broadcast(PREPARE_INT_SPECIES, node.lastEndpoint);
        final FloatVector firstLocation = FloatVector.broadcast(PREPARE_SPECIES, node.locations[0]);
        final FloatVector lastLocation = FloatVector.broadcast(PREPARE_SPECIES, node.locations[node.lastEndpoint]);
        final IntVector rightExtrapolation = ByteVector.broadcast(ByteVector.SPECIES_64, (byte) -1)
                .convertShape(VectorOperators.ZERO_EXTEND_B2I, PREPARE_INT_SPECIES, 0)
                .reinterpretAsInts();
        final LongVector accumulator = LongVector.zero(LongVector.SPECIES_256);
        for (int groupBase = 0; groupBase < count; groupBase += laneCount) {
            final FloatVector inputs = FloatVector.fromArray(PREPARE_SPECIES, coordinateElements,
                    evaluation.base + groupBase);

            IntVector left = firstKnot;
            IntVector right = lastKnot;
            for (int i = 0; i < loopTrip; i++) {
                final IntVector middle = left.add(right).add(1).lanewise(VectorOperators.LSHR, 1);
                middle.intoArray(gatherIndices, 0);
                // Every midpoint is a valid knot index, including in padding lanes.
                final FloatVector locations = FloatVector.fromArray(PREPARE_SPECIES, node.locations,
                        0, gatherIndices, 0);
                final VectorMask<Integer> goLeft = inputs.compare(VectorOperators.LT, locations).cast(PREPARE_INT_SPECIES);
                right = right.blend(middle.sub(1), goLeft);
                left = middle.blend(left, goLeft);
            }
            final VectorMask<Integer> belowFirst = inputs.compare(VectorOperators.LT, firstLocation).cast(PREPARE_INT_SPECIES);
            final VectorMask<Integer> belowLast = inputs.compare(VectorOperators.LT, lastLocation).cast(PREPARE_INT_SPECIES);
            // An unordered comparison selects the last knot, as in Minecraft's bisection.
            final IntVector buckets = rightExtrapolation.blend(left.blend(LEFT_EXTRAPOLATION, belowFirst), belowLast);
            final ByteVector bucketBytes = (ByteVector) buckets.convertShape(VectorOperators.I2B, ByteVector.SPECIES_64, 0);
            // Each eight-byte group fits in its node's 64-byte row, including a short batch.
            bucketBytes.intoArray(bucketIds, bucketOffset + groupBase);
        }

        for (int position = 0; position < count; position++) {
            final int bucket = Byte.toUnsignedInt(bucketIds[bucketOffset + position]);
            final int endpoint = extrapolationEndpoint(node, bucket);
            if (endpoint >= 0) {
                markEndpointRequested(evaluation, node.endpointValues[endpoint]);
            } else {
                markEndpointRequested(evaluation, node.endpointValues[bucket]);
                markEndpointRequested(evaluation, node.endpointValues[bucket + 1]);
            }
        }
    }

    private static int extrapolationEndpoint(Node node, int bucket) {
        if (bucket < LEFT_EXTRAPOLATION) return -1;
        return bucket == LEFT_EXTRAPOLATION ? 0 : node.lastEndpoint;
    }

    private static void markEndpointRequested(Evaluation evaluation, float endpoint) {
        final int child = childId(endpoint);
        if (child >= 0) evaluation.markRequested(child);
    }

    private void evaluate(Node node, Evaluation evaluation, int count) {
        final float[] coordinateElements = evaluation.coordinates.array(node.coordinate);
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
        // Callers select real knots, so every NaN here has an assigned child slot.
        final int slot = (Float.floatToRawIntBits(endpoint) >>> Short.SIZE) & RESULT_SLOT_MASK;
        return values[slotOffset(slot) + position];
    }

    private static float outside(Node node, int endpoint, float input, float value) {
        final float derivative = node.derivatives[endpoint];
        // In particular, avoid 0 * infinity or 0 * NaN when the derivative is zero.
        return derivative == 0.0F ? value : value + derivative * (input - node.locations[endpoint]);
    }

    /**
     * Compiled multipoint spline description shared by all evaluations. The location, derivative,
     * and value tables share endpoint indices. The value table holds constants and quiet NaNs
     * encoding child references. The node ID indexes classification scratch. The scheduler
     * assigns the node's result slot during construction.
     */
    private abstract static sealed class Node permits Node8, Node16, NodeMulti {
        private final int id;
        private final int coordinate;
        private final float[] locations;
        private final float[] derivatives;
        private final float[] endpointValues;
        private final int lastEndpoint;
        private int resultSlot;

        private Node(int id, int coordinate, float[] locations, float[] derivatives,
                     float[] endpointValues) {
            this.id = id;
            this.coordinate = coordinate;
            this.locations = locations;
            this.derivatives = derivatives;
            this.endpointValues = endpointValues;
            this.lastEndpoint = locations.length - 1;
        }

        private static Node create(int id, int coordinate, float[] locations, float[] derivatives,
                                   float[] endpointValues) {
            if (locations.length <= 8) {
                return new Node8(id, coordinate, locations, derivatives, endpointValues);
            }
            if (locations.length <= 16) {
                return new Node16(id, coordinate, locations, derivatives, endpointValues);
            }
            return new NodeMulti(id, coordinate, locations, derivatives, endpointValues);
        }

        abstract void prepare(Evaluation evaluation, int count);
    }

    private static final class Node8 extends Node {
        private Node8(int id, int coordinate, float[] locations, float[] derivatives,
                      float[] endpointValues) {
            super(id, coordinate, locations, derivatives, endpointValues);
        }

        @Override
        void prepare(Evaluation evaluation, int count) {
            BatchedSpline.prepare(this, evaluation, count);
        }
    }

    private static final class Node16 extends Node {
        private Node16(int id, int coordinate, float[] locations, float[] derivatives,
                       float[] endpointValues) {
            super(id, coordinate, locations, derivatives, endpointValues);
        }

        @Override
        void prepare(Evaluation evaluation, int count) {
            BatchedSpline.prepare(this, evaluation, count);
        }
    }

    private static final class NodeMulti extends Node {
        private NodeMulti(int id, int coordinate, float[] locations, float[] derivatives,
                          float[] endpointValues) {
            super(id, coordinate, locations, derivatives, endpointValues);
        }

        @Override
        void prepare(Evaluation evaluation, int count) {
            BatchedSpline.prepare(this, evaluation, count);
        }
    }

    /**
     * Construction-only state that deduplicates splines and coordinate functions, snapshots knot
     * tables, and numbers each node after its children.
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
                    if (count > MAX_LOCATIONS) {
                        throw new IllegalArgumentException("Spline exceeds " + MAX_LOCATIONS + " locations");
                    }
                    final float[] endpointValues = new float[count];
                    for (int i = 0; i < count; i++) {
                        final Spline<I> value = values.get(i);
                        if (value instanceof Spline.FixedFloatFunction<I>(float value1)) {
                            endpointValues[i] = value1;
                        } else {
                            // The scheduler fills in the slot after assigning the child.
                            endpointValues[i] = encodeEndpoint(compile(value).id, 0);
                        }
                    }
                    final int id = compiledNodes.size();
                    if (id >= MAX_NODES) {
                        throw new IllegalArgumentException("Spline exceeds " + MAX_NODES + " compiled nodes");
                    }
                    node = Node.create(id, coordinateIndex, locations.clone(), derivatives.clone(), endpointValues);
                }
            }
            nodes.put(spline, node);
            compiledNodes.add(node);
            return node;
        }
    }

    /**
     * Supplies padded coordinate-function arrays by coordinate ID. Elements are addressed by
     * full-region point index (base + n).
     */
    @FunctionalInterface
    private interface Coordinates {
        float[] array(int coordinate);
    }

    /** Holds the prepared coordinate arrays for one fillPrefilled call. */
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
        private final int paddedLength;
        private final Sampler[] samplers;
        private final PooledSampleBuffer[] buffers;
        private final float[][] elements;

        private BatchCoordinates(SamplingContext context, SamplingRegion region, Sampler[] samplers, int paddedLength) {
            this.context = context;
            this.region = region;
            this.paddedLength = paddedLength;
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
                values = padCoordinateTail(values, region.getVolume(), paddedLength);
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
     * in a padded vector-width array for reuse by preparation, evaluation, and different spline nodes.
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
                values = new float[PREPARE_SPECIES.length()];
                values[0] = samplers[coordinate].sample(context, x, y, z);
                Arrays.fill(values, 1, values.length, Float.NaN);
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

        private Workspace(BatchedSpline owner, int[] gatherIndices) {
            this.owner = owner;
            evaluation = new Evaluation(owner, owner.batchSize, gatherIndices);
        }
    }

    /**
     * Execution context shared by both passes. Each node has a batch request flag and a 64-byte row
     * of bucket IDs. Only live numerical results occupy the reusable slots in values.
     * Advancing a batch resets the flags. Both passes write every valid position for marked nodes.
     */
    private static final class Evaluation {
        private Coordinates coordinates;
        private final int capacity;
        private final int[] requested;
        private final byte[] bucketIds;
        private final int[] gatherIndices;
        private final float[] values;
        private int base;

        private Evaluation(BatchedSpline owner, int capacity) {
            this(owner, capacity, new int[PREPARE_INT_SPECIES.length()]);
        }

        private Evaluation(BatchedSpline owner, int capacity, int[] gatherIndices) {
            this.capacity = capacity;
            final int nodeCount = owner.executionOrder.length;
            this.requested = new int[Math.ceilDiv(nodeCount, Integer.SIZE)];
            this.bucketIds = new byte[Math.multiplyExact(nodeCount, Long.SIZE)];
            this.gatherIndices = gatherIndices;
            this.values = new float[owner.resultStorageLength];
        }

        private void begin(int base) {
            this.base = base;
            Arrays.fill(requested, 0);
        }

        // An int shift uses the low five bits of the node ID within each word.
        private void markRequested(int nodeId) {
            requested[nodeId >>> 5] |= 1 << nodeId;
        }

        private boolean isRequested(int nodeId) {
            return (requested[nodeId >>> 5] & (1 << nodeId)) != 0;
        }
    }
}
