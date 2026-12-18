package com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.ValueOpNode;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.DoubleType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

/// Unary floating-point signum, matching Math.signum including signed zero and NaN results.
public enum SigNumFPNode implements ValueOpNode, FPUnaryOp {
    SIGNUM_F, SIGNUM_D;

    @Override
    public IrType initialType() {
        return this == SIGNUM_D ? DoubleType.TOP : FloatType.TOP;
    }

    @Override
    public IrType compute(IrGraph graph, int id, TypeProvider types, GraphContext ctx) {
        final var operands = graph.getValue().getOperands(id);
        final var input = TypeUtil.getValueType(types, operands.getInt(0));
        if (!input.isDetermined()) return initialType();
        if (this == SIGNUM_D) {
            final var type = (DoubleType) input;
            return DoubleType.range(fold64(type.min()), fold64(type.max()));
        } else {
            final var type = (FloatType) input;
            return FloatType.range(fold32(type.min()), fold32(type.max()));
        }
    }

    @Override
    public void export(IrGraph graph, int id, GraphBuilder builder) {
    }

    @Override
    public int getCost() {
        return 0;
    }

    @Override
    public float fold32(float input) {
        return Math.signum(input);
    }

    @Override
    public double fold64(double input) {
        return Math.signum(input);
    }
}
