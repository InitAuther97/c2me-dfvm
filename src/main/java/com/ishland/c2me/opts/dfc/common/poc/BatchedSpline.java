package com.ishland.c2me.opts.dfc.common.poc;

import com.ishland.c2me.opts.dfc.mixin.accessor.SampleBufferAccessor;
import net.minecraft.util.function.ToFloatFunction;
import net.minecraft.util.math.Interval;
import net.minecraft.util.math.Spline;
import net.minecraft.world.gen.sampler.SampleBuffer;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Compiles Minecraft splines into a fixed schedule for the native AVX2 evaluator.
 * The root must be a {@link Spline.Implementation}. Constant endpoints are inlined.
 * A node has at most 256 knots and reserves bucket 255 if it can extrapolate left.
 * A program has at most 64 nodes and 64 reusable result slots.
 */
public final class BatchedSpline {

    private static final int MAX_LOCATIONS = 1 << Byte.SIZE;
    private static final int MAX_NODES = Long.SIZE;
    private static final int MAX_RESULT_SLOTS = 1 << 6;
    private static final int QUIET_NAN_BITS = 0x7fc00000;
    private static final int LANES = 8;
    private static final int VECTOR_ALIGNMENT = LANES * Float.BYTES;

    /** Number of vector groups in the default batch. */
    public static final int DEFAULT_BATCH_SIZE = Long.SIZE / LANES;

    private final NativeProgram program;
    private final int coordinateCount;
    private final int batchCapacity;

    /** Reports each coordinate in the order used by the prefilled input arrays. */
    public <I extends ToFloatFunction<?>> BatchedSpline(Spline<I> spline, Consumer<? super I> coordinateConsumer) {
        this(spline, coordinateConsumer, DEFAULT_BATCH_SIZE);
    }

    /**
     * @param batchCount number of eight-lane vector groups per batch, from 1 to 8
     */
    public <I extends ToFloatFunction<?>> BatchedSpline(
            Spline<I> spline, Consumer<? super I> coordinateConsumer, int batchCount) {
        if (batchCount <= 0 || batchCount > DEFAULT_BATCH_SIZE) {
            throw new IllegalArgumentException("Vector group count must be between 1 and " + DEFAULT_BATCH_SIZE);
        }
        final Builder<I> builder = new Builder<>(Objects.requireNonNull(coordinateConsumer));
        final int rootId = builder.compile(Objects.requireNonNull(spline));
        final Node[] executionOrder = new Node[builder.compiledNodes.size()];
        final int slotCount = builder.schedule(rootId, executionOrder);
        this.program = NativeProgram.create(executionOrder, slotCount);
        this.coordinateCount = builder.coordinateIndices.size();
        this.batchCapacity = batchCount * LANES;
    }

    private static float encodeEndpoint(int id, int slot) {
        return Float.intBitsToFloat(QUIET_NAN_BITS | (slot << Short.SIZE) | id);
    }

    /**
     * Evaluates a snapshot of the supplied coordinates. Arrays follow their construction order
     * and contain at least {@code output.count()} positions. Samples must be non-NaN and their declared
     * ranges must cover any input below the first knot.
     */
    public void fillPrefilled(SampleBuffer output, float[][] coordinateInputs) {
        fillPrefilled(output, coordinateInputs, createWorkspace());
    }

    /** Creates caller-owned input staging storage for repeated fills. */
    public Workspace createWorkspace() {
        return new Workspace(this);
    }

    public void fillPrefilled(SampleBuffer output, float[][] coordinateInputs, Workspace workspace) {
        if (workspace.owner != this) {
            throw new IllegalArgumentException("Workspace belongs to a different spline");
        }
        final int count = output.count();
        final MemorySegment outputElements = outputSegment(output, count);
        workspace.ensureCapacity(count);
        copyCoordinates(count, coordinateInputs, workspace.coordinates);
        fill(count, outputElements, workspace, null);
    }

    /**
     * Copies coordinates once and binds an output for repeated fills.
     * The returned operation borrows the output array and writes it on each invocation.
     */
    public Runnable prepareFill(SampleBuffer output, float[][] coordinateInputs) {
        return prepareFill(output, coordinateInputs, false);
    }

    /** Compiles a Clang kernel for this spline before returning the prepared operation. */
    public Runnable prepareSpecializedFill(SampleBuffer output, float[][] coordinateInputs) {
        return prepareFill(output, coordinateInputs, true);
    }

    private Runnable prepareFill(SampleBuffer output, float[][] coordinateInputs, boolean specialize) {
        final int count = output.count();
        final MemorySegment outputElements = outputSegment(output, count);
        final Workspace workspace = createWorkspace();
        workspace.ensureCapacity(count);
        copyCoordinates(count, coordinateInputs, workspace.coordinates);
        final MethodHandle kernel = specialize && count != 0 ? program.specialize(batchCapacity) : null;
        return () -> fill(count, outputElements, workspace, kernel);
    }

    public static int paddedCoordinateLength(int count) {
        return Math.multiplyExact(Math.ceilDiv(count, LANES), LANES);
    }

    private void fill(int count, MemorySegment output, Workspace workspace, MethodHandle kernel) {
        if (count == 0) return;
        program.fill(batchCapacity, workspace.coordinates, count, workspace.output, kernel);
        MemorySegment.copy(workspace.output, 0, output, 0, (long) count * Float.BYTES);
    }

    private static MemorySegment outputSegment(SampleBuffer output, int count) {
        final float[] elements = ((SampleBufferAccessor) output).c2me$dfc$getElements();
        Objects.checkFromIndexSize(0, count, elements.length);
        return MemorySegment.ofArray(elements);
    }

    private void copyCoordinates(int count, float[][] inputs, MemorySegment target) {
        if (inputs.length != coordinateCount) {
            throw new IllegalArgumentException("Expected " + coordinateCount + " coordinate arrays");
        }
        final int stride = paddedCoordinateLength(count);
        for (int coordinate = 0; coordinate < inputs.length; coordinate++) {
            final float[] values = inputs[coordinate];
            if (values == null || values.length < count) {
                throw new IllegalArgumentException("Coordinate " + coordinate + " does not cover the output");
            }
            if (count == 0) continue;
            final long offset = (long) coordinate * stride * Float.BYTES;
            MemorySegment.copy(values, 0, target, ValueLayout.JAVA_FLOAT, offset, count);
            for (int position = count; position < stride; position++) {
                target.setAtIndex(ValueLayout.JAVA_FLOAT, (long) coordinate * stride + position, Float.NaN);
            }
        }
    }

    private record Node(int id, int resultSlot, int coordinate, float[] locations, float[] derivatives,
                        float[] endpointValues, boolean hasChildren) {}

    /** Native descriptors and knot tables are shared by every fill of one compiled spline. */
    private record NativeProgram(MemorySegment nodes, MemorySegment tables, int nodeCount,
                                 int bucketCount, int slotCount, long prepareMask) {
        // Six uint32_t fields in struct spline_node in batched_spline.c.
        private static final int COORDINATE = 0;
        private static final int KNOT_COUNT = 1;
        private static final int RESULT_SLOT = 2;
        private static final int TABLE_OFFSET = 3;
        private static final int HAS_CHILDREN = 4;
        private static final int BUCKET_ROW = 5;
        private static final int NODE_FIELDS = 6;

        private static NativeProgram create(Node[] executionOrder, int slotCount) {
            final Arena arena = Arena.ofAuto();
            final MemorySegment nodes = arena.allocate(ValueLayout.JAVA_INT, (long) executionOrder.length * NODE_FIELDS);
            int tableElements = 0;
            for (Node node : executionOrder) {
                tableElements += 3 * paddedCoordinateLength(node.locations.length);
            }
            final MemorySegment tables = arena.allocate((long) tableElements * Float.BYTES, VECTOR_ALIGNMENT);
            int tableOffset = 0;
            int bucketCount = 0;
            long prepareMask = 0L;
            for (Node node : executionOrder) {
                final int count = node.locations.length;
                final int stride = paddedCoordinateLength(count);
                final int field = node.id * NODE_FIELDS;
                nodes.setAtIndex(ValueLayout.JAVA_INT, field + COORDINATE, node.coordinate);
                nodes.setAtIndex(ValueLayout.JAVA_INT, field + KNOT_COUNT, count);
                nodes.setAtIndex(ValueLayout.JAVA_INT, field + RESULT_SLOT, node.resultSlot);
                nodes.setAtIndex(ValueLayout.JAVA_INT, field + TABLE_OFFSET, tableOffset);
                nodes.setAtIndex(ValueLayout.JAVA_INT, field + HAS_CHILDREN, node.hasChildren ? 1 : 0);
                if (node.hasChildren) {
                    prepareMask |= 1L << node.id;
                    if (count > 1) {
                        nodes.setAtIndex(ValueLayout.JAVA_INT, field + BUCKET_ROW, bucketCount++);
                    }
                }

                MemorySegment.copy(node.locations, 0, tables, ValueLayout.JAVA_FLOAT, (long) tableOffset * Float.BYTES, count);
                MemorySegment.copy(node.derivatives, 0, tables, ValueLayout.JAVA_FLOAT,
                        (long) (tableOffset + stride) * Float.BYTES, count);
                MemorySegment.copy(node.endpointValues, 0, tables, ValueLayout.JAVA_FLOAT,
                        (tableOffset + 2L * stride) * Float.BYTES, count);
                tableOffset += 3 * stride;
            }
            return new NativeProgram(nodes.asReadOnly(), tables.asReadOnly(), executionOrder.length,
                    bucketCount, slotCount, prepareMask);
        }

        private MethodHandle specialize(int batchCapacity) {
            final StringBuilder source = new StringBuilder("""
                    #include "batched_spline_kernel.h"

                    _Alignas(32) static const float tables[] = {
                    """);
            for (int i = 0; i < tables.byteSize() / Float.BYTES; i++) {
                if (i % LANES == 0) source.append("    ");
                source.append(cFloat(tables.getAtIndex(ValueLayout.JAVA_FLOAT, i))).append(',');
                source.append(i % LANES == LANES - 1 ? '\n' : ' ');
            }
            source.append("};\n\n");

            final String mask = cBits(prepareMask);
            source.append(cFormat("""
                    __attribute__((visibility("default")))
                    void c2me_batched_spline_specialized(const float *coordinates, uint32_t sample_count, float *output) {
                        const size_t coordinate_stride = padded_count(sample_count);
                    %s
                        _Alignas(32) float results[%d * RESULT_STRIDE];
                        for (size_t base = 0; base < sample_count; base += %d) {
                            const size_t remaining = sample_count - base;
                            const size_t lanes = padded_count(remaining < %d ? remaining : %d);
                            uint64_t requested = %s;
                            uint64_t pending = requested & %s;
                            while (pending) {
                                const unsigned id = 63u - (unsigned)__builtin_clzll(pending);
                                switch (id) {
                    """, bucketCount == 0 ? "" : cFormat("    uint8_t buckets[%d];", bucketCount * batchCapacity),
                    slotCount, batchCapacity,
                    batchCapacity, batchCapacity, cBits(1L << (nodeCount - 1)), mask));
            appendPrepareCases(source, batchCapacity);
            source.append(cFormat("""
                                    default: __builtin_unreachable();
                                    }
                                    pending = requested & %s & ((UINT64_C(1) << id) - 1);
                                }
                                while (requested) {
                                    const unsigned id = (unsigned)__builtin_ctzll(requested);
                                    requested &= requested - 1;
                                    switch (id) {
                    """, mask));
            appendEvaluateCases(source, batchCapacity);
            source.append("""
                                    default: __builtin_unreachable();
                                    }
                                }
                            }
                        }
                    """);
            return BatchedSplineSpecializer.compile(source.toString(), Native.LINKER);
        }

        private void appendPrepareCases(StringBuilder source, int batchCapacity) {
            for (int id = 0; id < nodeCount; id++) {
                if ((prepareMask & (1L << id)) == 0) continue;
                final int knots = nodeField(id, KNOT_COUNT);
                final int location = nodeField(id, TABLE_OFFSET);
                final int endpoint = location + 2 * paddedCoordinateLength(knots);
                final String request;
                if (knots == 1) {
                    final int child = Float.floatToRawIntBits(tables.getAtIndex(ValueLayout.JAVA_FLOAT, endpoint))
                            & (MAX_NODES - 1);
                    request = cBits(1L << child);
                } else {
                    request = cFormat("prepare_knots(%d, tables + %d, tables + %d, %s, buckets + %d, lanes, %d, %d)",
                            knots, location, endpoint, inputAt(id), nodeField(id, BUCKET_ROW) * batchCapacity,
                            tableVectors(knots), searchSteps(knots));
                }
                source.append(cFormat("                case %d: requested |= %s; break;\n", id, request));
            }
        }

        private void appendEvaluateCases(StringBuilder source, int batchCapacity) {
            for (int id = 0; id < nodeCount; id++) {
                final int knots = nodeField(id, KNOT_COUNT);
                final int location = nodeField(id, TABLE_OFFSET);
                final int stride = paddedCoordinateLength(knots);
                final boolean hasChildren = (prepareMask & (1L << id)) != 0;
                final String output = id == nodeCount - 1 ? "output + base"
                        : cFormat("results + %d * RESULT_STRIDE", nodeField(id, RESULT_SLOT));
                final String evaluate;
                if (knots == 1) {
                    evaluate = cFormat("evaluate_one_knot(%s, tables[%d], tables[%d], tables[%d], %s, results, %s, lanes)",
                            hasChildren, location, location + stride, location + 2 * stride, inputAt(id), output);
                } else {
                    final String row = hasChildren ? cFormat("buckets + %d", nodeField(id, BUCKET_ROW) * batchCapacity) : "NULL";
                    evaluate = cFormat("evaluate_knots(%d, tables + %d, tables + %d, tables + %d, %s, %s, results, %s, lanes, %s, %d, %d)",
                            knots, location, location + stride, location + 2 * stride, inputAt(id), row, output,
                            hasChildren, hasChildren ? 0 : tableVectors(knots), hasChildren ? 0 : searchSteps(knots));
                }
                source.append(cFormat("                case %d: %s; break;\n", id, evaluate));
            }
        }

        private int nodeField(int id, int field) {
            return nodes.getAtIndex(ValueLayout.JAVA_INT, (long) id * NODE_FIELDS + field);
        }

        private String inputAt(int id) {
            return cFormat("coordinates + %d * coordinate_stride + base", nodeField(id, COORDINATE));
        }

        private static int tableVectors(int knots) {
            if (knots <= LANES) return 1;
            if (knots <= 2 * LANES) return 2;
            return 0;
        }

        private static int searchSteps(int knots) {
            return Integer.SIZE - Integer.numberOfLeadingZeros(knots - 1);
        }

        private static String cBits(long value) {
            return "UINT64_C(0x" + Long.toHexString(value) + ")";
        }

        private static String cFloat(float value) {
            if (Float.isNaN(value)) {
                // Clang supplies the quiet bit and takes the remaining bits from this payload.
                final int payload = Float.floatToRawIntBits(value) & 0x003f_ffff;
                return "__builtin_nanf(\"0x" + Integer.toHexString(payload) + "\")";
            }
            if (value == Float.POSITIVE_INFINITY) return "INFINITY";
            if (value == Float.NEGATIVE_INFINITY) return "-INFINITY";
            return Float.toHexString(value) + "f";
        }

        private static String cFormat(String format, Object... args) {
            return String.format(Locale.ROOT, format, args);
        }

        private void fill(int batchCapacity, MemorySegment coordinates, int count, MemorySegment output,
                          MethodHandle kernel) {
            final MethodHandle generic = kernel == null ? Native.FILL : null;
            try {
                if (kernel == null) {
                    generic.invokeExact(nodes, tables, nodeCount, bucketCount, slotCount, batchCapacity, prepareMask,
                            coordinates, count, output);
                } else {
                    kernel.invokeExact(coordinates, count, output);
                }
            } catch (Throwable cause) {
                throw new AssertionError("Native spline fill failed", cause);
            }
        }
    }

    private static final class Native {
        private static final String LIBRARY = "/native/linux-x86_64/libc2me_batched_spline.so";
        private static final Linker LINKER = Linker.nativeLinker();
        private static final MethodHandle FILL = load();

        private static MethodHandle load() {
            final String architecture = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
            if (!System.getProperty("os.name").equalsIgnoreCase("Linux")
                    || !(architecture.equals("amd64") || architecture.equals("x86_64"))) {
                throw new UnsupportedOperationException("BatchedSpline requires Linux x86-64-v3");
            }
            final SymbolLookup library;
            try (InputStream resource = BatchedSpline.class.getResourceAsStream(LIBRARY)) {
                if (resource == null) {
                    throw new IllegalStateException("Missing " + LIBRARY + ". Build the native resources with Gradle.");
                }
                final Path path = Files.createTempFile("c2me-batched-spline-", ".so");
                path.toFile().deleteOnExit();
                Files.copy(resource, path, StandardCopyOption.REPLACE_EXISTING);
                library = SymbolLookup.libraryLookup(path, Arena.global());
            } catch (IOException cause) {
                throw new UncheckedIOException("Could not load the native spline library", cause);
            }

            final MethodHandle supported = LINKER.downcallHandle(
                    library.findOrThrow("c2me_batched_spline_supported"),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT));
            final int cpuSupported;
            try {
                cpuSupported = (int) supported.invokeExact();
            } catch (Throwable cause) {
                throw new AssertionError("Could not check the native spline CPU target", cause);
            }
            if (cpuSupported == 0) {
                throw new UnsupportedOperationException("BatchedSpline requires an x86-64-v3 CPU");
            }

            return LINKER.downcallHandle(library.findOrThrow("c2me_batched_spline_fill"),
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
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
                    if (count == 0 || locations.length != count || derivatives.length != count) {
                        throw new IllegalArgumentException("Spline locations, derivatives, and values must describe the same knots");
                    }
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
                    yield new PendingNode<>(coordinateIndex, locations.clone(), derivatives.clone(),
                            values, childIds, inputs, new float[count]);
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
                        if (Float.isNaN(value)) {
                            throw new IllegalArgumentException("Spline constant endpoints must be non-NaN");
                        }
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
                final Node node = new Node(id, resultSlot, pending.coordinate, pending.locations, pending.derivatives,
                        pending.endpointValues, pending.childIds != null);
                nodesByTemporaryId[temporaryId] = node;
                executionOrder[id] = node;
            }
            return slotCount;
        }
    }

    /** Caller-owned native staging for one spline. Use from one thread at a time. */
    public static final class Workspace {
        private final BatchedSpline owner;
        private MemorySegment coordinates = MemorySegment.NULL;
        private MemorySegment output = MemorySegment.NULL;

        private Workspace(BatchedSpline owner) {
            this.owner = owner;
        }

        private void ensureCapacity(int count) {
            final long bytesPerCoordinate = (long) paddedCoordinateLength(count) * Float.BYTES;
            if (output.byteSize() < bytesPerCoordinate) {
                final Arena arena = Arena.ofAuto();
                final MemorySegment newCoordinates = arena.allocate(bytesPerCoordinate * owner.coordinateCount,
                        VECTOR_ALIGNMENT);
                output = arena.allocate(bytesPerCoordinate, VECTOR_ALIGNMENT);
                coordinates = newCoordinates;
            }
        }
    }
}
