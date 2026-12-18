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
    private int constantPool = -1;

    public IrGraph() {
        programs = new LongArrayList();
    }

    protected IrGraph(IrGraph graph) {
        this.nodes.addAll(graph.nodes);
        this.availableIds.addAll(graph.availableIds);
        this.control.copyFrom(graph.control);
        this.value.copyFrom(graph.value);
        this.memory.copyFrom(graph.memory);
        this.programs = graph.programs.clone();
        this.size = graph.size;
        this.modCount = 0;
        this.constantPool = graph.constantPool;
    }

    /// Sets the pool that every constant node consumes through a memory
    /// operand.
    public void setConstantPool(int constantPool) {
        this.constantPool = constantPool;
        modCount++;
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
        nodes.set(id, null);
        availableIds.add(id);
        this.size--;
        this.modCount++;
    }

    public void replaceNode(int id, IrNode node) {
        if (nodes.get(id) == null) throw new NoSuchElementException("Deleted node " + id);
        this.nodes.set(id, Objects.requireNonNull(node));
        this.modCount++;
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

    private void compressAndCreateMapping(IntList mapping) {
        // Every time a node is deleted, decrease delta by 1
        // The final list is the index mapping before and after cleaning
        int delta = 0;
        for (int i = 0; i < nodes.size(); i++) {
            final IrNode node = nodes.get(i);
            if (node != null) {
                // Put corresponding delta
                mapping.add(i + delta);
                nodes.set(i + delta, node);
                continue;
            }
            --delta;
            mapping.add(-1); // Use invalid value
        }
        this.availableIds.clear();
        nodes.removeElements(this.size, nodes.size());
        nodes.trim();
    }

    public boolean isOrphan(int id) {
        return control.isOrphan(id) && memory.isOrphan(id) && value.isOrphan(id);
    }

    public void compress() {
        final int size = this.size;
        if (size == this.nodes.size()) {
            this.control.purge();
            this.value.purge();
            this.memory.purge();
            return;
        }
        // Create an id mapping
        final var mapping = new IntArrayList(nodes.size());
        compressAndCreateMapping(mapping);
        if (constantPool != -1) constantPool = mapping.getInt(constantPool);
        for (int i = 0; i < programs.size(); i++) {
            final long entry = programs.getLong(i);
            final int originalBegin = LongUtil.getLow(entry);
            final int originalEnd = LongUtil.getHigh(entry);
            final int newBegin = mapping.getInt(originalBegin);
            final int newEnd = mapping.getInt(originalEnd);
            programs.set(i, LongUtil.make(newBegin, newEnd));
        }
        final var immutable = IntLists.unmodifiable(mapping);
        this.control.compress(immutable, size);
        this.value.compress(immutable, size);
        this.memory.compress(immutable, size);
        this.modCount++;
    }
}
