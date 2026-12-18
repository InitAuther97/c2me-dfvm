package com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator;

import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.IntConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

public interface IntBinaryOp extends IntCommonOp {
    int fold(int left, int right);

    @Override
    default int foldOrSimplify(IrGraph graph, int id, Canonicalizer canonicalizer) {
        final var operands = graph.getValue().getOperands(id);
        final int lhs = operands.getInt(0);
        final int rhs = operands.getInt(1);
        final var left = (IntegerType) TypeUtil.getValueType(canonicalizer.types(), lhs);
        final var right = (IntegerType) TypeUtil.getValueType(canonicalizer.types(), rhs);
        if (left.isConstant() && right.isConstant()) {
            // Range inference may widen on overflow even when the wrapped result is exact.
            return graph.addNode(new IntConstantNode(fold(left.min(), right.min())));
        }
        return simplify(graph, lhs, rhs, left, right, canonicalizer);
    }

    default int simplify(IrGraph graph, int lhs, int rhs, IntegerType left, IntegerType right, Canonicalizer canonicalizer) {
        return -1;
    }
}
