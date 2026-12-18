package com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator;

import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.DoubleType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

public interface FPBinaryOp extends FPCommonOp {
    float fold32(float left, float right);
    double fold64(double left, double right);

    @Override
    default int foldOrSimplify(IrGraph graph, int id, Canonicalizer canonicalizer) {
        final var operands = graph.getValue().getOperands(id);
        final int lhs = operands.getInt(0);
        final int rhs = operands.getInt(1);
        final IrType left = TypeUtil.getValueType(canonicalizer.types(), lhs);
        final IrType right = TypeUtil.getValueType(canonicalizer.types(), rhs);
        if (left instanceof FloatType a && right instanceof FloatType b && a.isConstant() && b.isConstant()) {
            return foldedConstant(graph, id, fold32(a.min(), b.min()));
        }
        if (left instanceof DoubleType a && right instanceof DoubleType b && a.isConstant() && b.isConstant()) {
            return foldedConstant(graph, id, fold64(a.min(), b.min()));
        }
        return simplify(graph, id, lhs, rhs, left, right);
    }

    default int simplify(IrGraph graph, int id, int lhs, int rhs, IrType left, IrType right) {
        return -1;
    }
}
