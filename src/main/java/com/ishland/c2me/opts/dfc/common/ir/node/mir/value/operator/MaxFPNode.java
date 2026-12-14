package com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.ValueOpNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.DoubleType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.DoubleUtil;
import com.ishland.c2me.opts.dfc.common.ir.type.util.FloatUtil;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

/// Selects the right value only when it is strictly greater than the left value.
public enum MaxFPNode implements ValueOpNode, FPBinaryOp {
    MAX_F, MAX_D;

    @Override
    public IrType initialType() {
        return this == MAX_D ? DoubleType.TOP : FloatType.TOP;
    }

    @Override
    public IrType compute(IrGraph graph, int id, GraphContext ctx) {
        final var operands = graph.getValue().getOperands(id);
        final var first = TypeUtil.getValueType(graph, operands.getInt(0));
        final var second = TypeUtil.getValueType(graph, operands.getInt(1));
        if (!first.isDetermined() || !second.isDetermined()) return initialType();
        final IrType ordered = this == MAX_D
                ? DoubleUtil.max((DoubleType) first, (DoubleType) second)
                : FloatUtil.max((FloatType) first, (FloatType) second);
        // An unordered comparison can leave any numeric value from the first operand.
        return TypeUtil.isKnownNonNaN(graph, operands.getInt(1)) ? ordered : ordered.meet(first);
    }

    @Override
    public boolean optimize(IrGraph graph, int id, Canonicalizer canonicalizer, GraphContext ctx) {
        final var operands = graph.getValue().getOperands(id);
        final int left = operands.getInt(0);
        final int right = operands.getInt(1);
        final var first = TypeUtil.getValueType(graph, left);
        final var second = TypeUtil.getValueType(graph, right);
        final int selected;
        if (TypeUtil.isStrictlyBelow(second, first)) {
            selected = left;
        } else if (TypeUtil.isStrictlyBelow(first, second) && TypeUtil.isKnownNonNaN(graph, left)
                && TypeUtil.isKnownNonNaN(graph, right)) {
            selected = right;
        } else {
            return false;
        }
        IrNode.transferDownstream(graph.getValue(), id, selected, canonicalizer);
        return true;
    }

    @Override
    public void export(IrGraph graph, int id, GraphBuilder builder) {

    }

    @Override
    public int getCost() {
        return 0;
    }

    @Override
    public float evaluate32(float left, float right) {
        return right > left ? right : left;
    }

    @Override
    public double evaluate64(double left, double right) {
        return right > left ? right : left;
    }
}
