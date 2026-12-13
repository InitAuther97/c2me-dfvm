package com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.ValueOpNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

/// Computes the f32 absolute value with Math.abs semantics.
public enum AbsFPNode implements ValueOpNode, FPUnaryOp {
    ABS_F;

    @Override
    public IrType initialType() {
        return FloatType.TOP;
    }

    @Override
    public IrType compute(IrGraph graph, int id, GraphContext ctx) {
        final var input = (FloatType) TypeUtil.getValueType(graph, IrNode.data(graph, id, 0));
        if (!input.isDetermined()) return FloatType.TOP;

        final float first = evaluate32(input.min());
        final float last = evaluate32(input.max());
        final float min = input.min() <= 0.0F && input.max() >= 0.0F ? 0.0F : Math.min(first, last);
        return FloatType.range(min, Math.max(first, last));
    }

    @Override
    public boolean optimize(IrGraph graph, int id, Canonicalizer canonicalizer, GraphContext ctx) {
        return false;
    }

    @Override
    public void export(IrGraph graph, int id, GraphBuilder builder) {
    }

    @Override
    public int getCost() {
        return 0;
    }

    @Override
    public float evaluate32(float input) {
        return Math.abs(input);
    }

    @Override
    public double evaluate64(double input) {
        return Math.abs(input);
    }
}
