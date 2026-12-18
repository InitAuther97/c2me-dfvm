package com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.DoubleConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.FloatConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.IntConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.DoubleType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

public interface CommonOp extends IrNode {
    default boolean isSame(IrNode node) {
        return node == this;
    }

    @Override
    default boolean optimize(IrGraph graph, int id, Canonicalizer canonicalizer, GraphContext ctx) {
        int replacement = foldOrSimplify(graph, id, canonicalizer);
        if (replacement == -1) {
            // A range can prove a constant result even for variable inputs, e.g. x % 1.
            replacement = switch (TypeUtil.getValueType(canonicalizer.types(), id)) {
                case IntegerType type when type.isConstant() -> graph.addNode(new IntConstantNode(type.min()));
                case FloatType type when type.isConstant() -> graph.addNode(new FloatConstantNode(type.min()));
                case DoubleType type when type.isConstant() -> graph.addNode(new DoubleConstantNode(type.min()));
                default -> -1;
            };
            if (replacement == -1) return false;
        }
        IrNode.transferDownstream(graph.getValue(), id, replacement, canonicalizer);
        return true;
    }

    /// Returns a replacement node ID, or -1 if the operands allow no rewrite.
    int foldOrSimplify(IrGraph graph, int id, Canonicalizer canonicalizer);
}
