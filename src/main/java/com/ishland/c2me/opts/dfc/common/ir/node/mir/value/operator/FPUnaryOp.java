package com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator;

import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.DoubleType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

public interface FPUnaryOp extends FPCommonOp {
    float fold32(float input);
    double fold64(double input);

    @Override
    default int foldOrSimplify(IrGraph graph, int id, Canonicalizer canonicalizer) {
        final int operand = IrNode.data(graph, id, 0);
        final IrType input = TypeUtil.getValueType(canonicalizer.types(), operand);
        return switch (input) {
            case FloatType type when type.isConstant() -> foldedConstant(graph, id, fold32(type.min()));
            case DoubleType type when type.isConstant() -> foldedConstant(graph, id, fold64(type.min()));
            default -> simplify(graph, operand, input, canonicalizer);
        };
    }

    default int simplify(IrGraph graph, int operand, IrType input, Canonicalizer canonicalizer) {
        return -1;
    }
}
