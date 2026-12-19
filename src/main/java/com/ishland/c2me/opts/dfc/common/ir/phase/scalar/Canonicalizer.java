package com.ishland.c2me.opts.dfc.common.ir.phase.scalar;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeAnalysis;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.graph.AssociationKind;
import com.ishland.c2me.opts.dfc.common.ir.graph.EdgeAccessor;
import com.ishland.c2me.opts.dfc.common.ir.graph.value.GraphUtil;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelArgumentNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelRootNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.cfg.ConstantPoolNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.cfg.FunctionBeginNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.cfg.ProgramNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.cfg.ReturnNode;
import com.ishland.c2me.opts.dfc.common.ir.type.hir.VolumeType;

import java.util.BitSet;

public class Canonicalizer implements Runnable {

    private final GraphContext context;
    private final BitSet pending = new BitSet();
    private TypeAnalysis.Solver solver;

    public Canonicalizer(GraphContext ctx) {
        this.context = ctx;
    }

    public TypeProvider types() {
        return solver != null ? solver : context.analyses().types();
    }

    public void enqueueAll() {
        pending.set(0, context.getIrGraph().nodes().size());
    }

    public void addToWorkQueue(int node) {
        pending.set(node);
        if (solver != null) solver.enqueue(node);
    }

    private void remove(EdgeAccessor edge, int id) {
        final var operands = edge.getOperands(id);
        while (!operands.isEmpty()) {
            final int operand = GraphUtil.getLast(operands);
            edge.removeEdge(operand, id);
            addToWorkQueue(operand);
        }
    }

    private void deadCodeElim(IrGraph graph, int id) {
        remove(graph.getControl(), id);
        remove(graph.getValue(), id);
        remove(graph.getMemory(), id);
        remove(graph.getAssociation(), id);
        graph.removeNode(id);
    }

    /// Graph boundaries, body roots, HIR volume arguments, and MIR entries and
    /// returns are structural anchors and survive even without usages.
    private static boolean canEliminate(IrGraph graph, int id, IrNode node) {
        return graph.isOrphan(id) && !(node instanceof ProgramNode || node instanceof FunctionBeginNode
                || node instanceof KernelRootNode || node instanceof ReturnNode
                || (node instanceof KernelArgumentNode argument && argument.type() == VolumeType.INSTANCE)
                || node instanceof ConstantPoolNode);
    }

    @Override
    public void run() {
        if (!pending.isEmpty()) context.analyses().updateTypes(this::canonicalize);
    }

    private void canonicalize(TypeAnalysis.Solver solver) {
        this.solver = solver;
        try {
            final var graph = context.getIrGraph();
            while (!pending.isEmpty()) {
                for (int id = pending.nextSetBit(0); id >= 0; id = pending.nextSetBit(id + 1)) {
                    pending.clear(id);
                    final var node = graph.getNode(id);
                    if (node == null) continue;
                    final int revision = graph.modCount();
                    if (canEliminate(graph, id, node)) {
                        deadCodeElim(graph, id);
                    } else if (node.optimize(graph, id, this, context)) {
                        if (canEliminate(graph, id, node)) {
                            deadCodeElim(graph, id);
                        } else {
                            solver.enqueue(id);
                            for (int usage : graph.getValue().getUsages(id)) addToWorkQueue(usage);
                            for (int usage : graph.getMemory().getUsages(id)) addToWorkQueue(usage);
                            for (int usage : graph.getAssociation().getUsages(id)) addToWorkQueue(usage);
                            for (int input : graph.getValue().getOperands(id)) addToWorkQueue(input);
                            for (int input : graph.getMemory().getOperands(id)) addToWorkQueue(input);
                            for (int input : graph.getAssociation().getOperands(id)) addToWorkQueue(input);
                        }
                    }
                    // New operands must have types before the next peephole.
                    if (graph.modCount() != revision) solver.solve(this::typeChanged);
                }
            }
        } finally {
            this.solver = null;
        }
    }

    private void typeChanged(int id) {
        // A user's rewrite may become possible even if its own result range
        // stays unchanged. Deduplicate it against the current rewrite queue.
        pending.set(id);
        final var graph = context.getIrGraph();
        for (int usage : graph.getValue().getUsages(id)) pending.set(usage);
        for (int usage : graph.getMemory().getUsages(id)) pending.set(usage);
        for (int usage : graph.getAssociation().getUsages(id)) {
            if (AssociationKind.propagatesSummary(graph, id, usage)) pending.set(usage);
        }
    }
}
