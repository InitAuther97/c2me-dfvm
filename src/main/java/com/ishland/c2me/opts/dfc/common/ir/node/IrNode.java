package com.ishland.c2me.opts.dfc.common.ir.node;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.analysis.UniformityAnalysis;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.EdgeAccessor;
import com.ishland.c2me.opts.dfc.common.ir.graph.value.GraphUtil;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

/// IrNode: node is value based and immutable
/// It is safe to use the same instance over different nodes
///
public interface IrNode {

    /**
     * Compute an initial type for a node
     * @return initial type for a node
     */
    IrType initialType();

    // --- Iterative canonicalization ---

    /**
     * Compute the type for this node, return null if the type does not change.
     * If the returned type equals the original type via {@link IrType#equals(Object)},
     * the type is considered the same.
     * Do not recursively compute or optimize other nodes.
     *
     * @param graph The graph the node resides in
     * @param id    Node's id
     * @param types Read-only types for this analysis context
     * @param ctx   Graph context
     * @return computed type, null if no changes
     * @implNote Read stored types through {@link TypeUtil#getValueType(TypeProvider, int)} or
     * {@link TypeUtil#getMemoryType(TypeProvider, int)}, according to the result consumed. Use
     * {@link TypeProvider#getType} only when the complete type is required.
     */
    IrType compute(IrGraph graph, int id, TypeProvider types, GraphContext ctx);

    /// HIR only. An ordinary value can vary with a formal slot if any of its
    /// inputs can. Kernel boundaries substitute the callee's used slots.
    default boolean computeVariance(IrGraph graph, int id, int slot, UniformityAnalysis variance) {
        for (int input : graph.getValue().getOperands(id)) {
            if (variance.variesWith(input, slot)) return true;
        }
        return false;
    }

    /**
     * Try to peephole at this node and make a better replacement.
     * Do not recursively compute or optimize other nodes.
     *
     * @param graph         The graph the node resides in
     * @param id            Node's id
     * @param canonicalizer supplies the current types and queues additional work
     * @param ctx           graph context, including alias allocation, etc.
     * @return if canonicalizer should add neighbors to work queue
     * @implNote Read stored types through {@link TypeUtil#getValueType(TypeProvider, int)} or
     * {@link TypeUtil#getMemoryType(TypeProvider, int)}, according to the result consumed. Use
     * {@link TypeProvider#getType} only when the complete type is required.
     */
    boolean optimize(IrGraph graph, int id, Canonicalizer canonicalizer, GraphContext ctx);

    // --- Global value numbering ---

    /**
     * Determine if this node equals to that node, given that they share same inputs
     *
     * @param that another node
     * @return if they are identical
     */
    default boolean isEqual(IrNode that) {
        return false;
    }

    /**
     * Compute a hash code with the additional metadata of this node
     * @return an additional hash code
     */
    default int hash() {
        return 0xDEADBABE;
    }

    // --- Graph builder ---

    /**
     * Export a directed graph, filling necessary information
     * @param graph The graph the node resides in
     * @param id this node's id
     * @param builder a graph builder
     */
    void export(IrGraph graph, int id, GraphBuilder builder);

    // --- Global code motion

    int getCost();

    // --- Node Utils ---

    static int control(IrGraph graph, int id) {
        return graph.getControl().getOperands(id).getInt(0);
    }

    static int data(IrGraph graph, int id, int idx) {
        return graph.getValue().getOperands(id).getInt(idx);
    }

    static int memory(IrGraph graph, int id, int idx) {
        return graph.getMemory().getOperands(id).getInt(idx);
    }

    static int association(IrGraph graph, int id, int idx) {
        return graph.getAssociation().getOperands(id).getInt(idx);
    }

    static void transferDownstream(EdgeAccessor edge, int idThis, int idThat, Canonicalizer canonicalizer) {
        final var usages = edge.getUsages(idThis);
        canonicalizer.addToWorkQueue(idThat);
        while (!usages.isEmpty()) {
            final int last = GraphUtil.getLast(usages);
            canonicalizer.addToWorkQueue(last);
            edge.replaceEdge(last, idThis, idThat);
        }
    }
}
