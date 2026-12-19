package com.ishland.c2me.opts.dfc.common.ir.graph;

import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.group.GroupNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.FindFirstNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.InterpolatedNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.IntervalSelectNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelArgumentNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelInvokeNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelRootNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.cfg.ConstantPoolNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.cfg.FunctionBeginNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.cfg.ProgramNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.cfg.ReturnNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.function.FunctionArgumentNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.function.FunctionNode;
import org.jetbrains.annotations.Nullable;

/// Structural links have no execution order. Endpoint classes identify the
/// role without a second, parallel list of tags. Operand order still matters,
/// particularly for repeated branch targets in an IntervalSelectNode.
public enum AssociationKind {
    CONSTANT_POOL, GROUP, OWNER, BOUNDARY, RESULT, CALLEE;

    /// Only these links carry facts between bodies and their callers.
    public static boolean propagatesSummary(IrGraph graph, int from, int to) {
        final AssociationKind kind = of(graph.getNode(from), graph.getNode(to));
        return kind == RESULT || kind == CALLEE;
    }

    /// Returns null for an invalid pair of endpoints.
    public static @Nullable AssociationKind of(IrNode from, IrNode to) {
        if (from instanceof ConstantPoolNode && IrGraph.isPooledConstant(to)) return CONSTANT_POOL;
        if (from instanceof GroupNode && to instanceof KernelNode) return GROUP;
        if (from == ProgramNode.START && to instanceof KernelRootNode
                || from instanceof KernelRootNode && to == ProgramNode.END) return BOUNDARY;
        if (from instanceof KernelRootNode && to instanceof KernelNode
                || from instanceof ReturnNode && to instanceof FunctionNode) return RESULT;
        if (from instanceof FunctionNode && (to instanceof FunctionBeginNode || to instanceof FunctionArgumentNode)) {
            return OWNER;
        }
        if (from instanceof KernelNode) {
            if (to instanceof KernelArgumentNode) return OWNER;
            if (to instanceof KernelInvokeNode || to instanceof InterpolatedNode
                    || to instanceof FindFirstNode || to instanceof IntervalSelectNode) return CALLEE;
        }
        return null;
    }
}
