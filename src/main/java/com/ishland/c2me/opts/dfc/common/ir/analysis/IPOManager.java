package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;

/// Owns the HIR call graph and all binding caches preserved across compression.
public final class IPOManager implements Analysis<IPOManager> {
    private final GraphContext context;
    private final KernelDependencyAnalysis callGraph;
    private InterproceduralTypeAnalysis types;

    public IPOManager(GraphContext context) {
        this.context = context;
        this.callGraph = KernelDependencyAnalysis.build(context);
    }

    public KernelDependencyAnalysis callGraph() {
        callGraph.checkCurrent();
        return callGraph;
    }

    public InterproceduralTypeAnalysis types() {
        callGraph.checkCurrent();
        if (types == null) types = new InterproceduralTypeAnalysis(context, callGraph);
        return types;
    }

    @Override
    public boolean invalidatedBy(AnalysisChanges changes) {
        return changes.edited;
    }

    @Override
    public void remap(NodeIdMapping mapping) {
        callGraph.remap(mapping);
        if (types != null) types.remapContexts(mapping);
    }
}
