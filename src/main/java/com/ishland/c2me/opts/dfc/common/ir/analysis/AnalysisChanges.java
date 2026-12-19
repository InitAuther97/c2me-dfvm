package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.graph.EdgeAccessor;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelRootNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.PathSelectionNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.ProxyNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.cfg.ControlNode;

import java.util.ArrayList;
import java.util.BitSet;

/// Coalesces edits by their consumer ID while a pass is running. An analysis
/// can decline an update independently of the other cached results.
public final class AnalysisChanges implements IrGraph.ChangeListener {
    private final IrGraph graph;
    private final BitSet dirty = new BitSet();
    private final BitSet replaced = new BitSet();
    private boolean controlFlow;
    private boolean kernelLayout;
    boolean edited;
    boolean reset;
    final ArrayList<TypeAnalysis.Solver> solvers = new ArrayList<>();

    AnalysisChanges(IrGraph graph) {
        this.graph = graph;
    }

    public boolean controlFlowChanged() {
        return controlFlow;
    }

    public boolean kernelLayoutChanged() {
        return kernelLayout;
    }

    /// The next affected ID at or beyond fromIndex, or -1 if none remain.
    /// A deleted node has an empty graph position until compression.
    public int nextDirtyNode(int fromIndex) {
        return dirty.nextSetBit(fromIndex);
    }

    public boolean wasReplaced(int id) {
        return replaced.get(id);
    }

    BitSet copyDirtyNodes() {
        return (BitSet) dirty.clone();
    }

    @Override
    public void nodeChanged(int id, IrNode before, IrNode after) {
        edited = true;
        dirty.set(id);
        if (before != null && after != null) replaced.set(id);
        if (before instanceof ControlNode || after instanceof ControlNode) controlFlow = true;
        if (before instanceof KernelNode || after instanceof KernelNode
                || before instanceof KernelRootNode || after instanceof KernelRootNode) kernelLayout = true;
    }

    @Override
    public void operandChanged(EdgeAccessor edges, int target) {
        edited = true;
        final IrNode node = graph.getNode(target);
        if (edges == graph.getControl()) {
            if (node instanceof ControlNode) controlFlow = true;
            // Ordinary scheduling edges affect neither the CFG nor the value's
            // type. Phis and proxies can depend on their control anchor.
            else if (!(node instanceof PathSelectionNode || node instanceof ProxyNode)) return;
        }
        if (edges == graph.getAssociation() && (node instanceof KernelNode || node instanceof KernelRootNode)) {
            kernelLayout = true;
        }
        dirty.set(target);
    }

    @Override
    public void compressed(NodeIdMapping mapping) {
        mapping.remapInPlace(dirty);
        mapping.remapInPlace(replaced);
        for (var solver : solvers) solver.remap(mapping);
    }

    @Override
    public void invalidateAll() {
        reset = true;
    }
}
