package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.graph.cfg.CFGAccess;

/// Cache the most detailed CFG requested for each MIR program. Program indices
/// stay stable across compression. Only the node IDs inside a CFG can move.
final class CFGAnalysis implements Analysis<CFGAnalysis> {
    private final CFGAccess[] programs;

    CFGAnalysis(GraphContext context) {
        programs = new CFGAccess[context.getIrGraph().countPrograms()];
    }

    <T extends CFGAccess> T get(IrGraph graph, int programIndex, CFGAccess.Status<T> status) {
        final var previous = programs[programIndex];
        if (previous != null && previous.isAtLeast(status)) return status.cast(previous);
        final T result = CFGAccess.build(graph, programIndex, previous, status);
        programs[programIndex] = result;
        return result;
    }

    @Override
    public void remap(NodeIdMapping mapping) {
        for (CFGAccess program : programs) {
            if (program != null) program.remap(mapping);
        }
    }

    @Override
    public boolean invalidatedBy(AnalysisChanges changes) {
        return changes.controlFlowChanged();
    }

    @Override
    public CFGAnalysis update(GraphContext context, AnalysisChanges changes) {
        return this;
    }
}
