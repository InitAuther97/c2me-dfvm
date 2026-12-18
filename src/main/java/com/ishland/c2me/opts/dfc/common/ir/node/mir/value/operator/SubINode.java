package com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.IntUtil;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

public enum SubINode implements IntBinaryOp {
    SUB_I;

    @Override
    public IrType initialType() {
        return IntegerType.TOP;
    }

    @Override
    public IrType compute(IrGraph graph, int id, TypeProvider types, GraphContext ctx) {
        final var operands = graph.getValue().getOperands(id);
        final var left = (IntegerType) TypeUtil.getValueType(types, operands.getInt(0));
        final var right = (IntegerType) TypeUtil.getValueType(types, operands.getInt(1));
        return IntUtil.sub(left, right);
    }

    @Override
    public int simplify(IrGraph graph, int lhs, int rhs, IntegerType left, IntegerType right, Canonicalizer canonicalizer) {
        return right.isConstant() && right.min() == 0 ? lhs : -1;
    }

    @Override
    public void export(IrGraph graph, int id, GraphBuilder builder) {

    }

    @Override
    public int fold(int left, int right) {
        return left - right;
    }

    @Override
    public int getCost() {
        return 1;
    }
}
