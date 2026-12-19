package com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.HIRNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.type.FormalType;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

/// Root of a pure HIR value DAG. Value operand 0 is the kernel's result.
/// The result association points from this root to its {@link KernelNode}.
/// Separate associations to START and END keep the body reachable.
/// Implicit short-circuits in the body become control flow during MIR lowering.
public enum KernelRootNode implements HIRNode {

    ROOT;

    /// Attach the body after the descriptor's pool and group. The caller
    /// supplies value operand 0 once the body has been constructed.
    public static int create(GraphContext context, int descriptor) {
        final var graph = context.getIrGraph();
        final int root = graph.addNode(ROOT);
        final var links = graph.getAssociation();
        links.appendEdge(root, descriptor);
        links.appendEdge(context.getProgramStart(), root);
        links.appendEdge(root, context.getProgramEnd());
        return root;
    }

    /// Find the result association independently of usage order.
    public static int descriptor(IrGraph graph, int root) {
        for (int usage : graph.getAssociation().getUsages(root)) {
            if (graph.getNode(usage) instanceof KernelNode) return usage;
        }
        throw new IllegalStateException("Kernel root " + root + " has no descriptor");
    }

    @Override
    public void lowerToMid(IrGraph graph, int id, Canonicalizer canonicalizer) {
    }

    @Override
    public IrType initialType() {
        return FormalType.TOP;
    }

    @Override
    public IrType compute(IrGraph graph, int id, TypeProvider types, GraphContext ctx) {
        return TypeUtil.getValueType(types, IrNode.data(graph, id, 0));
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
}
