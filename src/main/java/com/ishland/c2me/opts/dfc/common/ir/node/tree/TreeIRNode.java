package com.ishland.c2me.opts.dfc.common.ir.node.tree;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;

/// A node mirroring one node of a vanilla {@code DensityFunction} tree: the
/// tree shape is preserved, children are value operand ids and scalar
/// parameters are copied verbatim. Every tree node produces an f32.
///
/// These nodes are retained for now. The planned density-function frontend
/// constructs HIR directly rather than passing through this representation.
public interface TreeIRNode extends IrNode {

    /// Retained placeholder hook; direct density-function lowering does not use it.
    default void lowerToHigh(IrGraph graph, int id, Canonicalizer canonicalizer) {
        // Legacy tree lowering remains unimplemented.
    }

    @Override
    default IrType initialType() {
        return FloatType.TOP;
    }

    @Override
    default IrType compute(IrGraph graph, int id, GraphContext ctx) {
        return null;
    }

    @Override
    default boolean optimize(IrGraph graph, int id, Canonicalizer canonicalizer, GraphContext ctx) {
        return false;
    }

    @Override
    default boolean isEqual(IrNode that) {
        return equals(that);
    }

    @Override
    default int hash() {
        return hashCode();
    }

    @Override
    default void export(IrGraph graph, int id, GraphBuilder builder) {
    }

    /// The estimated cost of evaluating this node once for a single element,
    /// excluding the cost of its operands. One unit is roughly one cheap
    /// scalar operation; divisions, transcendentals and noise sampling are
    /// proportionally higher.
    @Override
    int getCost();
}