package com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.ValueOpNode;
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
    public IrType compute(IrGraph graph, int id, TypeProvider types, GraphContext ctx) {
        final var operands = graph.getValue().getOperands(id);
        final var first = TypeUtil.getValueType(types, operands.getInt(0));
        final var second = TypeUtil.getValueType(types, operands.getInt(1));
        if (!first.isDetermined() || !second.isDetermined()) return initialType();
        return this == MAX_D
                ? DoubleUtil.max((DoubleType) first, (DoubleType) second)
                : FloatUtil.max((FloatType) first, (FloatType) second);
    }

    @Override
    public int simplify(IrGraph graph, int id, int lhs, int rhs, IrType left, IrType right) {
        if (TypeUtil.isStrictlyBelow(left, right)) return rhs;
        if (TypeUtil.isStrictlyBelow(right, left)) return lhs;
        return -1;
    }

    @Override
    public void export(IrGraph graph, int id, GraphBuilder builder) {

    }

    @Override
    public int getCost() {
        return 0;
    }

    @Override
    public float fold32(float left, float right) {
        return right > left ? right : left;
    }

    @Override
    public double fold64(double left, double right) {
        return right > left ? right : left;
    }
}
