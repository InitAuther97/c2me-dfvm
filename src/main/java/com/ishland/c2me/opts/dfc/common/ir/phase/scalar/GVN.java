package com.ishland.c2me.opts.dfc.common.ir.phase.scalar;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.LongUtil;
import com.ishland.c2me.opts.dfc.common.ir.graph.AssociationKind;
import com.ishland.c2me.opts.dfc.common.ir.graph.EdgeAccessor;
import com.ishland.c2me.opts.dfc.common.ir.graph.value.GraphUtil;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.phase.HighTierPhase;
import com.ishland.c2me.opts.dfc.common.ir.phase.MidTierPhase;
import it.unimi.dsi.fastutil.ints.*;
import it.unimi.dsi.fastutil.longs.LongArrayList;

import java.util.BitSet;
import java.util.Objects;

public class GVN extends RunCanonicalizerPhase implements IntHash.Strategy, HighTierPhase, MidTierPhase {

    private final IrGraph graph;
    private final Int2IntMap globalMap = new Int2IntOpenCustomHashMap(this);

    public GVN(GraphContext ctx) {
        super(ctx);
        this.graph = ctx.getIrGraph();
        globalMap.defaultReturnValue(-1);
    }

    /// Number definitions before their users. Association operands distinguish
    /// owners, groups, call targets and bodies. A result anchor has a fixed
    /// identity, so we can omit its back edge from the traversal order.
    @Override
    public void run() {
        final IntArrayList postOrder = new IntArrayList();
        final BitSet visited = new BitSet();
        final EdgeAccessor value = graph.getValue();
        final EdgeAccessor memory = graph.getMemory();
        final EdgeAccessor association = graph.getAssociation();
        for (int id = 0; id < graph.nodes().size(); id++) {
            if (graph.getNode(id) != null
                    && value.getOperands(id).isEmpty()
                    && memory.getOperands(id).isEmpty()
                    && association.getOperands(id).isEmpty()) {
                collectPostOrder(id, visited, postOrder);
            }
        }
        // Covers components without a source, e.g. value cycles through phis.
        for (int id = 0; id < graph.nodes().size(); id++) {
            if (graph.getNode(id) != null && !visited.get(id)) {
                collectPostOrder(id, visited, postOrder);
            }
        }
        // Reverse post order of a def->use walk visits definitions first.
        for (int i = postOrder.size() - 1; i >= 0; i--) {
            final int node = postOrder.getInt(i);
            if (graph.getNode(node) == null) continue;
            if (!number(node)) continue;
            // Add to canonicalizer for dead code elimination
            enqueue(node);
        }
    }

    /// Skip result links to avoid cycles through descriptor-owned arguments.
    private void collectPostOrder(int start, BitSet visited, IntArrayList postOrder) {
        final EdgeAccessor value = graph.getValue();
        final EdgeAccessor memory = graph.getMemory();
        final LongArrayList stack = new LongArrayList();
        stack.push(LongUtil.make(start, 0)); // 0 = enter, 1 = leave
        while (!stack.isEmpty()) {
            final long entry = stack.popLong();
            final int node = LongUtil.getLow(entry);
            final int phase = LongUtil.getHigh(entry);
            if (phase == 0) {
                if (visited.get(node)) continue;
                visited.set(node);
                stack.push(LongUtil.make(node, 1));
                pushUsages(value, node, visited, stack);
                pushUsages(memory, node, visited, stack);
                pushUsages(graph.getAssociation(), node, visited, stack);
            } else {
                postOrder.add(node);
            }
        }
    }

    private void pushUsages(EdgeAccessor edges, int node, BitSet visited, LongArrayList stack) {
        final IntList usages = edges.getUsages(node);
        for (int i = usages.size() - 1; i >= 0; i--) {
            final int usage = usages.getInt(i);
            if (visited.get(usage)) continue;
            if (edges == graph.getAssociation()
                    && AssociationKind.of(graph.getNode(node), graph.getNode(usage)) == AssociationKind.RESULT) continue;
            stack.push(LongUtil.make(usage, 0));
        }
    }

    private static void replaceUsages(EdgeAccessor edges, int node, int replacement) {
        final IntList usages = edges.getUsages(node);
        while (!usages.isEmpty()) edges.replaceEdge(GraphUtil.getLast(usages), node, replacement);
    }

    boolean number(int node) {
        final var control = graph.getControl();
        final int replacement = globalMap.putIfAbsent(node, node);
        if (replacement == -1) return false;
        replaceUsages(graph.getValue(), node, replacement);
        replaceUsages(graph.getMemory(), node, replacement);
        replaceUsages(graph.getAssociation(), node, replacement);

        // Carry over scheduling edges without duplicating those the
        // replacement already has (e.g. two roots under the same entry).
        final var scheduling = control.getOperands(node);
        final var replacementScheduling = control.getOperands(replacement);
        for (int j = 0; j < scheduling.size(); j++) {
            final int controlOperand = scheduling.getInt(j);
            if (!replacementScheduling.contains(controlOperand)) {
                control.appendEdge(controlOperand, replacement);
            }
        }
        return true;
    }

    /// Hash strategy for node id
    @Override
    public int hashCode(int e) {
        final var vOps = graph.getValue().getOperands(e);
        final var mOps = graph.getMemory().getOperands(e);
        final var node = graph.getNode(e);
        return Objects.hash(vOps, mOps, graph.getAssociation().getOperands(e), node);
    }

    /// Equality strategy for node id
    @Override
    public boolean equals(int a, int b) {
        if (a == b) return true;
        final var value = graph.getValue();
        final var memory = graph.getMemory();
        final var vOpsA = value.getOperands(a);
        final var vOpsB = value.getOperands(b);
        final var mOpsA = memory.getOperands(a);
        final var mOpsB = memory.getOperands(b);

        final var nodeA = graph.getNode(a);
        final var nodeB = graph.getNode(b);
        return Objects.equals(vOpsA, vOpsB) && Objects.equals(mOpsA, mOpsB) &&
                Objects.equals(graph.getAssociation().getOperands(a), graph.getAssociation().getOperands(b)) &&
                (((nodeA == nodeB) || (nodeA.getClass() == nodeB.getClass())) && nodeA.isEqual(nodeB));
    }
}
