package com.ishland.c2me.opts.dfc.common.ir.phase.hir;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.graph.EdgeAccessor;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.CacheNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.group.GroupNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelRootNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.volume.VolumeNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.cfg.ConstantPoolNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.HighTierPhase;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;

import java.util.BitSet;

/// Eliminates CacheNodes reached by exactly one kernel body root in their group.
/// Group ownership follows root -> descriptor -> volume transformations -> group.
/// Repeated uses within one body count once. Caller-side invocation metadata is
/// included, but callee bodies and descriptor ownership edges are not followed.
///
/// A marker shared by several groups is retained if any group has multiple
/// reaching roots. Removing markers does not change their inputs' reachability,
/// so all decisions can be made before rewiring the graph.
public class CacheEliminationPhase implements HighTierPhase {

    private final GraphContext ctx;

    public CacheEliminationPhase(GraphContext ctx) {
        this.ctx = ctx;
    }

    @Override
    public void run() {
        final IrGraph graph = ctx.getIrGraph();
        final Int2ObjectMap<IntArrayList> rootsByGroup = new Int2ObjectOpenHashMap<>();
        for (int id = 0; id < graph.nodes().size(); id++) {
            if (graph.get(id) != null && graph.getNode(id) instanceof KernelRootNode) {
                rootsByGroup.computeIfAbsent(groupOfRoot(graph, id), ignored -> new IntArrayList()).add(id);
            }
        }

        final BitSet singleRoot = new BitSet();
        final BitSet shared = new BitSet();
        for (IntArrayList roots : rootsByGroup.values()) {
            final int[] reachingRoots = new int[graph.nodes().size()];
            for (int root : roots) {
                final BitSet reachable = new BitSet();
                traverse(graph, IrNode.data(graph, root, 0), reachable);
                for (int id = reachable.nextSetBit(0); id >= 0; id = reachable.nextSetBit(id + 1)) {
                    if (graph.getNode(id) instanceof CacheNode) reachingRoots[id]++;
                }
            }
            for (int id = 0; id < reachingRoots.length; id++) {
                if (reachingRoots[id] == 1) singleRoot.set(id);
                if (reachingRoots[id] > 1) shared.set(id);
            }
        }
        singleRoot.andNot(shared);
        for (int id = singleRoot.nextSetBit(0); id >= 0; id = singleRoot.nextSetBit(id + 1)) {
            eliminate(graph, id);
        }
    }

    /// The input is expected to satisfy the verified HIR ownership/DAG contracts.
    private static int groupOfRoot(IrGraph graph, int root) {
        final int descriptor = IrNode.memory(graph, root, 0);
        int volume = IrNode.memory(graph, descriptor, 1);
        while (graph.getNode(volume) instanceof VolumeNode) {
            volume = IrNode.memory(graph, volume, 0);
        }
        if (!(graph.getNode(volume) instanceof GroupNode)) {
            throw new IllegalStateException("Kernel root " + root + " has no group-owned volume");
        }
        return volume;
    }

    /// Follow value expressions and runtime metadata without entering callees.
    private static void traverse(IrGraph graph, int start, BitSet reachable) {
        final IntArrayList stack = new IntArrayList();
        stack.push(start);
        while (!stack.isEmpty()) {
            final int id = stack.popInt();
            if (reachable.get(id)) continue;
            reachable.set(id);
            final IrNode node = graph.getNode(id);
            if (node instanceof KernelNode || node instanceof ConstantPoolNode) continue;
            stack.addAll(graph.getValue().getOperands(id));
            stack.addAll(graph.getMemory().getOperands(id));
        }
    }

    /// Shared with adjustment: remove only the annotation, preserving its input DAG.
    static void eliminate(IrGraph graph, int cache) {
        final EdgeAccessor value = graph.getValue();
        final IntList operands = value.getOperands(cache);
        if (operands.size() != 1) {
            throw new IllegalStateException(
                    "Cache node " + cache + " must have exactly one input, got " + operands);
        }
        if (!graph.getMemory().getOperands(cache).isEmpty() || !graph.getMemory().getUsages(cache).isEmpty()
                || !graph.getControl().getOperands(cache).isEmpty() || !graph.getControl().getUsages(cache).isEmpty()) {
            throw new IllegalStateException("Cache node " + cache + " must not have memory or control edges");
        }
        final int input = operands.getInt(0);
        final IntList usages = value.getUsages(cache);
        while (!usages.isEmpty()) {
            final int user = usages.getInt(usages.size() - 1);
            value.replaceEdge(user, cache, input);
        }
        value.removeEdge(input, cache);
        graph.removeNode(cache);
    }
}