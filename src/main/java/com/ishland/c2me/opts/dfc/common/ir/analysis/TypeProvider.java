package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelInvokeNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

/// Read the complete type of a graph position, including both results of a load.
/// Use TypeUtil to project the component consumed by an operand.
@FunctionalInterface
public interface TypeProvider {
    IrType getType(int id);

    /// The baseline uses the descriptor's summary. Scoped solves supply a
    /// separate result for each call and association slot.
    default IrType callResult(IrGraph graph, int invocation, int slot) {
        final int callee = IrNode.association(graph, invocation, slot);
        final var descriptor = (KernelNode) graph.getNode(callee);
        if (descriptor.foreign() != null && graph.getNode(invocation) instanceof KernelInvokeNode) {
            final var arguments = graph.getValue().getOperands(invocation);
            return descriptor.foreign().computeType(i -> TypeUtil.getValueType(this, arguments.getInt(i)));
        }
        return TypeUtil.getValueType(this, callee);
    }

    /// Components of a volume formal are unknown without a launch binding.
    default IntegerType volumeComponent(int component) {
        return IntegerType.BOT;
    }
}
