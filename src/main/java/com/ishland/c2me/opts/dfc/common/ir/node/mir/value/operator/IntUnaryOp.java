package com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator;

import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.IntConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

public interface IntUnaryOp extends IntCommonOp {
    int fold(int input);

    @Override
    default int foldOrSimplify(IrGraph graph, int id, Canonicalizer canonicalizer) {
        final int operand = IrNode.data(graph, id, 0);
        final var input = (IntegerType) TypeUtil.getValueType(canonicalizer.types(), operand);
        if (input.isConstant()) return graph.addNode(new IntConstantNode(fold(input.min())));
        return simplify(graph, operand, input, canonicalizer);
    }

    default int simplify(IrGraph graph, int operand, IntegerType input, Canonicalizer canonicalizer) {
        return -1;
    }
}
