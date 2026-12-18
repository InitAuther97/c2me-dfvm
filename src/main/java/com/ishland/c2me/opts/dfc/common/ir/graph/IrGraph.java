package com.ishland.c2me.opts.dfc.common.ir.graph;

import com.ishland.c2me.opts.dfc.common.ir.LongUtil;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.cfg.FunctionBeginNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.cfg.ReturnNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.ConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.function.FunctionNode;
import com.ishland.flowsched.util.Assertions;
import it.unimi.dsi.fastutil.ints.*;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.objects.ReferenceArrayList;
import it.unimi.dsi.fastutil.objects.ReferenceLists;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;

public class IrGraph {

    private final ReferenceArrayList<IrNode> nodes = new ReferenceArrayList<>();
    private final List<IrNode> view = ReferenceLists.unmodifiable(nodes);
    private final IntArrayList availableIds = new IntArrayList();

    private final EdgeList control = new EdgeList();
    private final EdgeList value   = new EdgeList();
    private final EdgeList memory  = new EdgeList();

    private final LongArrayList programs; // high: end (32bit) | begin (32bit)

    private int size, modCount;
    private ChangeListener listener;
    private final CompressionListener compressionListener;
    private int constantPool = -1;

    @FunctionalInterface
    public interface CompressionListener {
        void compressed(int previousRevision, NodeIdMapping mapping);
    }

    public IrGraph() {
        this((_, _) -> {});
    }

    public IrGraph(CompressionListener compressionListener) {
        this.compressionListener = Objects.requireNonNull(compressionListener);
        programs = new LongArrayList();
    }

    protected IrGraph(IrGraph graph) {
        this(); // A copy has independent IDs and observers.
        this.nodes.addAll(graph.nodes);
        this.availableIds.addAll(graph.availableIds);
        this.control.copyFrom(graph.control);
        this.value.copyFrom(graph.value);
        this.memory.copyFrom(graph.memory);
        this.programs.addAll(graph.programs);
        this.size = graph.size;
        this.modCount = 0;
        this.constantPool = graph.constantPool;
    }

    /// Observes structural edits only for the duration of a transformation.
    public interface ChangeListener {
        void nodeChanged(int id, IrNode before, IrNode after);
        void operandChanged(EdgeAccessor edges, int target);
        void invalidateAll();
        default void compressed(NodeIdMapping mapping) {
            invalidateAll();
        }
    }

    public void trackChanges(ChangeListener listener, Runnable transformation) {
        if (this.listener != null) throw new IllegalStateException("Nested graph change tracking");
        this.listener = Objects.requireNonNull(listener);
        try {
            value.trackTargets(listener);
            memory.trackTargets(listener);
            control.trackTargets(listener);
            transformation.run();
        } finally {
            value.trackTargets(null);
            memory.trackTargets(null);
            control.trackTargets(null);
            this.listener = null;
        }
    }

    /// Sets the pool that every constant node consumes through a memory
    /// operand.
    public void setConstantPool(int constantPool) {
        this.constantPool = constantPool;
        modCount++;
        if (listener != null) listener.invalidateAll();
    }

    /// Registers an executable MIR function. HIR value DAGs use kernel roots
    /// and do not participate in this table.
    public void defineProgram(int begin, int end) {
        Assertions.assertTrue(
                getNode(begin) instanceof FunctionBeginNode && getNode(end) == ReturnNode.RET);
        final int idx = LongUtil.findByLow(programs.elements(), begin, 0, programs.size());
        Assertions.assertTrue(idx < 0, "Program starts with %d already exists", begin);
        final int realIdx = ~idx;
        programs.add(realIdx, LongUtil.make(begin, end));
        modCount++;
        if (listener != null) listener.invalidateAll();
    }

    public int getProgramEnd(int begin) {
        final int idx = LongUtil.findByLow(programs.elements(), begin, 0, programs.size());
        Assertions.assertTrue(idx >= 0, "Program starts with %d not found", begin);
        return LongUtil.getHigh(programs.getLong(idx));
    }

    public int countPrograms() {
        return programs.size();
    }

    public long getProgramAt(int i) {
        return programs.getLong(i);
    }

    /// Deleted IDs remain empty until compression.
    public IrNode getNode(int id) {
        return nodes.get(id);
    }

    public int addNode(IrNode node) {
        final int id = allocate(Objects.requireNonNull(node));
        if (listener != null) listener.nodeChanged(id, null, node);
        if (constantPool != -1 && isPooledConstant(node)) {
            memory.appendEdge(constantPool, id);
        }
        return id;
    }

    /// Whether {@code node} must consume the constant pool through a memory
    /// operand, keeping it reachable from the program start.
    static boolean isPooledConstant(IrNode node) {
        return node instanceof ConstantNode
                || node instanceof KernelNode
                || node instanceof FunctionNode;
    }

    private int allocate(IrNode item) {
        // Reuse empty edge storage, while keeping node IDs stable until compression.
        final int id = nodes.size();
        nodes.add(item);
        control.allocate();
        value.allocate();
        memory.allocate();
        if (!availableIds.isEmpty()) {
            final int prev = availableIds.popInt();
            control.recycle(prev, id);
            value.recycle(prev, id);
            memory.recycle(prev, id);
        }
        this.size++;
        this.modCount++;
        return id;
    }

    public void removeNode(int id) {
        if (id < 0 || id >= nodes.size() || nodes.get(id) == null) {
            throw new NoSuchElementException("node to remove");
        }
        if (!isOrphan(id)) {
            throw new IllegalStateException("Attempt to delete live node");
        }
        final var previous = nodes.set(id, null);
        if (listener != null) listener.nodeChanged(id, previous, null);
        availableIds.add(id);
        this.size--;
        this.modCount++;
    }

    public void replaceNode(int id, IrNode node) {
        if (nodes.get(id) == null) throw new NoSuchElementException("Deleted node " + id);
        final var previous = nodes.set(id, Objects.requireNonNull(node));
        this.modCount++;
        if (listener != null) listener.nodeChanged(id, previous, node);
    }

    public EdgeAccessor getControl() {
        return control;
    }

    public EdgeAccessor getValue() {
        return value;
    }

    public EdgeAccessor getMemory() {
        return memory;
    }

    public List<IrNode> nodes() {
        return view;
    }

    public int size() {
        return size;
    }

    /// Structural revision including mutations made through edge accessors.
    public int modCount() {
        return modCount + control.modCount() + value.modCount() + memory.modCount();
    }

    private NodeIdMapping compactNodes() {
        final int[] ids = new int[nodes.size()];
        int next = 0;
        for (int old = 0; old < ids.length; old++) {
            final IrNode node = nodes.get(old);
            if (node == null) {
                ids[old] = -1;
            } else {
                ids[old] = next;
                if (next != old) nodes.set(next, node);
                next++;
            }
        }
        availableIds.clear();
        nodes.removeElements(size, nodes.size());
        nodes.trim();
        return new NodeIdMapping(ids, size);
    }

    public boolean isOrphan(int id) {
        return control.isOrphan(id) && memory.isOrphan(id) && value.isOrphan(id);
    }

    /// Remove holes without changing the relative ID order of surviving nodes.
    /// For live a < b, newId(a) < newId(b). Program order, basic block indices,
    /// and operand and usage ordering are preserved. Discard old node IDs.
    public void compress() {
        final int size = this.size;
        if (size == this.nodes.size()) {
            this.control.purge();
            this.value.purge();
            this.memory.purge();
            return;
        }
        final int previousRevision = modCount();
        final NodeIdMapping mapping = compactNodes();
        if (constantPool != -1) constantPool = mapping.map(constantPool);
        for (int i = 0; i < programs.size(); i++) {
            programs.set(i, mapping.mapPair(programs.getLong(i)));
        }
        final IntList ids = mapping.asList();
        control.compressGraph(ids, size);
        value.compressGraph(ids, size);
        memory.compressGraph(ids, size);
        modCount++;
        if (listener != null) listener.compressed(mapping);
        compressionListener.compressed(previousRevision, mapping);
    }
}
