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
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

/// Interpolates the f32 kernel at association operand 0. Value operands are
/// [packed child volume, block X, block Y, block Z]. The block position is
/// absolute. Corner invocations take offsets relative to the child origin.
public record InterpolatedNode(int cellSizeXz, int cellSizeY) implements HIRNode {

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
        final IrType input = TypeUtil.getValueType(types, IrNode.association(graph, id, 0));
        return input.isDetermined() ? input : FloatType.TOP;
    }

    @Override
    public void lowerToMid(IrGraph graph, int id, Canonicalizer canonicalizer) {
        throw new IllegalStateException("InterpolatedNode " + id + " must be expanded by InterpolationExpansionPhase before MIR lowering");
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
        return 7 * LerpNode.LERP.getCost();
    }
}
