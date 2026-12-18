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

public enum MulFPNode implements ValueOpNode, FPBinaryOp {
    MUL_F, MUL_D;

    @Override
    public IrType initialType() {
        return this == MUL_D ? DoubleType.TOP : FloatType.TOP;
    }

    @Override
    public IrType compute(IrGraph graph, int id, TypeProvider types, GraphContext ctx) {
        final var operands = graph.getValue().getOperands(id);
        final var first = TypeUtil.getValueType(types, operands.getInt(0));
        final var second = TypeUtil.getValueType(types, operands.getInt(1));
        if (this == MUL_D) {
            return DoubleUtil.mul((DoubleType) first, (DoubleType) second);
        } else {
            return FloatUtil.mul((FloatType) first, (FloatType) second);
        }
    }

    @Override
    public int simplify(IrGraph graph, int id, int lhs, int rhs, IrType left, IrType right) {
        if (isConstant(left, 1.0)) return rhs;
        if (isConstant(right, 1.0)) return lhs;

        final int input;
        if (isConstant(left, -1.0)) input = rhs;
        else if (isConstant(right, -1.0)) input = lhs;
        else return -1;

        final int negate = graph.addNode(this == MUL_D ? NegateFPNode.NEGATE_D : NegateFPNode.NEGATE_F);
        graph.getValue().appendEdge(input, negate);
        // Preserve any existing MIR scheduling constraints.
        for (int control : graph.getControl().getOperands(id)) {
            graph.getControl().appendEdge(control, negate);
        }
        return negate;
    }

    private boolean isConstant(IrType type, double constant) {
        return switch (type) {
            case FloatType value -> this == MUL_F && value.isConstant() && value.min() == constant;
            case DoubleType value -> this == MUL_D && value.isConstant() && value.min() == constant;
            default -> false;
        };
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
        return left * right;
    }

    @Override
    public double fold64(double left, double right) {
        return left * right;
    }
}
