package com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel;

import com.ishland.c2me.opts.dfc.common.ir.analysis.UniformityAnalysis;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.HIRNode;

/// A HIR operation referencing one or more callees in association order.
public interface KernelCallNode extends HIRNode {
    /// Negative slots denote operands used by the call itself.
    default int parameterSlot(int operand) {
        return operand;
    }

    @Override
    default boolean computeVariance(IrGraph graph, int id, int slot, UniformityAnalysis variance) {
        final var operands = graph.getValue().getOperands(id);
        final var targets = graph.getAssociation().getOperands(id);
        for (int i = 0; i < operands.size(); i++) {
            if (!variance.variesWith(operands.getInt(i), slot)) continue;
            final int formal = parameterSlot(i);
            if (formal < 0) return true;
            for (int target : targets) {
                if (variance.variesWith(target, formal)) return true;
            }
        }
        return false;
    }
}
