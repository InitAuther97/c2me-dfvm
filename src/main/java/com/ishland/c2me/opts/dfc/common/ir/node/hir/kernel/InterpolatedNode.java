package com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.HIRNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.value.LerpNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;

/// Interpolates the f32 kernel at association operand 0. Value operands are
/// [packed child volume, block X, block Y, block Z]. The block position is
/// absolute. Keep one call site through scheduling. All eight corners
/// read the same child fill at offsets relative to its origin.
public record InterpolatedNode(int cellSizeXz, int cellSizeY) implements HIRNode {

    public static final int CORNER_COUNT = 8;

    public InterpolatedNode {
        if (cellSizeXz <= 0 || cellSizeY <= 0) {
            throw new IllegalArgumentException("Interpolation cell sizes must be positive");
        }
    }

    @Override
    public IrType initialType() {
        return FloatType.TOP;
    }

    @Override
    public IrType compute(IrGraph graph, int id, TypeProvider types, GraphContext ctx) {
        // Match InterpolatedDensityFunction.getRange() as the callee type stabilizes.
        final IrType input = types.callResult(graph, id, 0);
        return input.isDetermined() ? input : FloatType.TOP;
    }

    @Override
    public void lowerToMid(IrGraph graph, int id, Canonicalizer canonicalizer) {
        // TODO: use the planned child buffer and layout to emit corner loads and fill arithmetic.
        throw new IllegalStateException("InterpolatedNode " + id + " requires a scheduled child result buffer");
    }

    @Override
    public boolean optimize(IrGraph graph, int id, Canonicalizer canonicalizer, GraphContext ctx) {
        return false;
    }

    @Override
    public boolean isEqual(IrNode that) {
        return equals(that);
    }

    @Override
    public int hash() {
        return hashCode();
    }

    @Override
    public void export(IrGraph graph, int id, GraphBuilder builder) {
    }

    @Override
    public int getCost() {
        // Arithmetic estimate only. The consumer pays for corner loads separately.
        return (CORNER_COUNT - 1) * LerpNode.LERP.getCost();
    }
}
