package com.ishland.c2me.opts.dfc.common.ir.phase.hir;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.CacheNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.FindFirstNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.InterpolatedNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelInvokeNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.cfg.ConstantPoolNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.memory.LoadNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.HighTierPhase;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;

import java.util.BitSet;

/// Removes CacheNodes whose saved computation costs at most a MIR load.
/// Each value or caller-side metadata expression is counted once. Nested caches
/// are existing load boundaries and contribute no saved work. Kernel invocations
/// are charged as loads from materialized fills, without entering callee bodies.
/// Predicate scans use a fixed search cost.
public class CacheAdjustmentPhase implements HighTierPhase {

    private static final int LOAD_COST = LoadNode.LOAD.getCost();
    private static final int SEARCH_COST = 64;

    private final GraphContext ctx;

    public CacheAdjustmentPhase(GraphContext ctx) {
        this.ctx = ctx;
    }

    @Override
    public void run() {
        final IrGraph graph = ctx.getIrGraph();
        // Removing a nested cache exposes its input's cost to enclosing caches.
        while (true) {
            int cache = -1;
            for (int id = 0; id < graph.nodes().size(); id++) {
                if (graph.get(id) == null || !(graph.getNode(id) instanceof CacheNode)) continue;
                final IntList operands = graph.getValue().getOperands(id);
                if (operands.size() != 1) {
                    throw new IllegalStateException(
                            "Cache node " + id + " must have exactly one input, got " + operands);
                }
                if (savedComputationCost(graph, operands.getInt(0)) <= LOAD_COST) {
                    cache = id;
                    break;
                }
            }
            if (cache == -1) return;
            CacheEliminationPhase.eliminate(graph, cache);
        }
    }

    /// Only the comparison to LOAD_COST matters, so stop once it is exceeded.
    private static int savedComputationCost(IrGraph graph, int start) {
        final BitSet visited = new BitSet();
        final IntArrayList stack = new IntArrayList();
        int cost = 0;
        stack.push(start);
        while (!stack.isEmpty()) {
            final int id = stack.popInt();
            if (visited.get(id)) continue;
            visited.set(id);
            final IrNode node = graph.getNode(id);
            if (node instanceof CacheNode || node instanceof KernelNode || node instanceof ConstantPoolNode) continue;
            cost += switch (node) {
                case KernelInvokeNode ignored -> LOAD_COST;
                case InterpolatedNode interpolated -> 8 * LOAD_COST + interpolated.getCost();
                case FindFirstNode ignored -> SEARCH_COST;
                default -> node.getCost();
            };
            if (cost > LOAD_COST) return cost;
            stack.addAll(graph.getValue().getOperands(id));
            stack.addAll(graph.getMemory().getOperands(id));
        }
        return cost;
    }
}
