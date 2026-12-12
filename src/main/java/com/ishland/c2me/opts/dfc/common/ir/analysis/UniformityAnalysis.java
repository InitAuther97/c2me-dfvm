package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelArgumentNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;

import java.util.BitSet;

/// Classifies HIR nodes by whether they can vary between work items in a launch.
/// Arguments outside the owner's uniform prefix seed variation, which propagates
/// through value and memory dependencies. The result is a snapshot. Rebuild it
/// after changing dependencies, kernel signatures, or node IDs.
public final class UniformityAnalysis {

    private final BitSet varying;

    private UniformityAnalysis(BitSet varying) {
        this.varying = varying;
    }

    /// Builds the analysis for a HIR graph with kernel argument ownership wired.
    public static UniformityAnalysis build(IrGraph graph) {
        final BitSet varying = new BitSet();
        final IntArrayList pending = new IntArrayList();
        final var nodes = graph.nodes();
        for (int id = 0; id < nodes.size(); id++) {
            final var state = nodes.get(id);
            if (state == null || !(state.node() instanceof KernelArgumentNode argument)) continue;

            final KernelNode owner = (KernelNode) graph.getNode(IrNode.memory(graph, id, 0));
            if (argument.slot() >= owner.uniformArgumentCount()) {
                varying.set(id);
                pending.add(id);
            }
        }

        while (!pending.isEmpty()) {
            final int id = pending.popInt();
            markVaryingUsages(graph.getValue().getUsages(id), varying, pending);
            markVaryingUsages(graph.getMemory().getUsages(id), varying, pending);
        }
        return new UniformityAnalysis(varying);
    }

    private static void markVaryingUsages(IntList usages, BitSet varying, IntArrayList pending) {
        for (int usage : usages) {
            if (varying.get(usage)) continue;
            varying.set(usage);
            pending.add(usage);
        }
    }

    /// Returns whether a node ID from the analyzed graph is uniform within a launch.
    public boolean isUniform(int id) {
        return !varying.get(id);
    }
}
