package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import org.jetbrains.annotations.Nullable;

/// One class-keyed result in an {@link AnalysisManager}. Stable compression
/// remaps results in place. Ordinary updates preserve snapshots except for
/// explicitly mutable analyses such as {@link UniformityAnalysis}.
public interface Analysis<A extends Analysis<A>> {

    /// Translate node IDs in place. Shared results must apply each mapping once.
    void remap(NodeIdMapping mapping);

    /// Discard results whose structure no longer applies, including before a
    /// compression inside a batch. A deleted CFG block is one example.
    default boolean invalidatedBy(AnalysisChanges changes) {
        return false;
    }

    /// Return a new snapshot, this if unaffected or updated in place, or
    /// null to request a fresh build on the next lookup.
    default @Nullable A update(GraphContext context, AnalysisChanges changes) {
        return null;
    }
}
