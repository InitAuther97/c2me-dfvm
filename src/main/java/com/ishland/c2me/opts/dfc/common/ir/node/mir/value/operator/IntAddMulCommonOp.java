package com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator;

import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.ValueOpNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.IntConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

public interface IntAddMulCommonOp extends IntBinaryOp {
    int getUnitForOp();

    @Override
    default int simplify(IrGraph graph, int lhs, int rhs, IntegerType left, IntegerType right, Canonicalizer canonicalizer) {
        // Build replacements without changing either input expression. The
        // canonicalizer removes the old nodes once their last use disappears.
        if (left.isConstant() || right.isConstant()) {
            final int value = left.isConstant() ? rhs : lhs;
            final int constant = left.isConstant() ? left.min() : right.min();
            if (constant == getUnitForOp()) return value;
            if (this == MulINode.MUL_I && constant == 0) return graph.addNode(new IntConstantNode(0));
            final int folded = foldPartialConstant(graph, canonicalizer.types(), value, constant);
            if (folded != -1) return folded;
            // Keep a lone constant on the right.
            return left.isConstant() ? binary(graph, this, rhs, lhs) : -1;
        }
        if (this == AddINode.ADD_I && lhs == rhs) {
            return binary(graph, MulINode.MUL_I, lhs, graph.addNode(new IntConstantNode(2)));
        }
        if (!isSame(graph.getNode(rhs))) return -1;
        if (!isSame(graph.getNode(lhs))) {
            // a op (b op c) -> (b op c) op a
            return binary(graph, this, rhs, lhs);
        }
        // Avoid expanding a shared right subtree, including x * x.
        final var edges = graph.getValue();
        if (edges.getUsages(rhs).size() != 1) return -1;
        // (a op b) op (c op d) -> ((a op b) op c) op d
        final var inputs = edges.getOperands(rhs);
        final int inner = binary(graph, this, lhs, inputs.getInt(0));
        canonicalizer.addToWorkQueue(inner);
        return binary(graph, this, inner, inputs.getInt(1));
    }

    private int foldPartialConstant(IrGraph graph, TypeProvider types, int nested, int constant) {
        if (!isSame(graph.getNode(nested))) return -1;
        // (x op c1) op c2 -> x op (c1 op c2). The inner operation may
        // still have its constant on the left when only the parent is queued.
        final var inputs = graph.getValue().getOperands(nested);
        for (int i = 0; i < 2; i++) {
            final var type = (IntegerType) TypeUtil.getValueType(types, inputs.getInt(i));
            if (!type.isConstant()) continue;
            final int value = inputs.getInt(1 - i);
            final int combined = fold(type.min(), constant);
            return combined == getUnitForOp() ? value
                    : binary(graph, this, value, graph.addNode(new IntConstantNode(combined)));
        }
        return -1;
    }

    private static int binary(IrGraph graph, ValueOpNode operation, int lhs, int rhs) {
        final int node = graph.addNode(operation);
        graph.getValue().appendEdge(lhs, node);
        graph.getValue().appendEdge(rhs, node);
        return node;
    }
}
