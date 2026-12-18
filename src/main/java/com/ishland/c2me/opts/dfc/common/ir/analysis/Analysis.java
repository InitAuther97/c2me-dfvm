package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import org.jetbrains.annotations.Nullable;

/// One class-keyed result in an {@link AnalysisManager}. Return a new snapshot
/// when facts or node IDs change. Previously published snapshots must stay valid
/// for their original graph revision.
public interface Analysis<A extends Analysis<A>> {

    /// Translate node IDs after stable compression. Return this if unaffected.
    A remap(NodeIdMapping mapping);

    /// Discard results whose structure no longer applies, including before a
    /// compression inside a batch. A deleted CFG block is one example.
    default boolean invalidatedBy(AnalysisChanges changes) {
        return false;
    }

    /// Repair a snapshot after a batch of edits. Return this to preserve it or
    /// null to request a fresh build on the next lookup.
    default @Nullable A update(GraphContext context, AnalysisChanges changes) {
        return null;
    }
}
