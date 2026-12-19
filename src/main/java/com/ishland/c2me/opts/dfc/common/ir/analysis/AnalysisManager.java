package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.graph.cfg.CFGAccess;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/// Caches one baseline per analysis class. Passes can opt into incremental
/// maintenance with {@link #update}. Stable compression remaps cached results
/// even outside an update. Other untracked edits invalidate all results.
public final class AnalysisManager {
    private final GraphContext context;
    private final IrGraph graph;
    private int revision = -1;
    private Map<Class<? extends Analysis<?>>, Analysis<?>> current = new HashMap<>();
    private Map<Class<? extends Analysis<?>>, Analysis<?>> baseline;
    private AnalysisChanges tracking;

    public AnalysisManager(GraphContext context) {
        this.context = context;
        this.graph = context.getIrGraph();
    }

    private void refresh() {
        if (revision == graph.modCount()) return;
        revision = graph.modCount();
        current = new HashMap<>();
    }

    /// IrGraph delivers its mapping synchronously. Never carry an older cache
    /// past unrelated edits. A tracked batch also has pre-edit facts and work
    /// lists in the old ID space, even if a query has refreshed the live cache.
    public void compressed(int previousRevision, NodeIdMapping mapping) {
        if (tracking != null && !tracking.reset) {
            baseline.values().removeIf(result -> result.invalidatedBy(tracking));
            baseline.replaceAll((_, result) -> result.remap(mapping));
        }
        if (revision != previousRevision) return;
        if (current != baseline) current.replaceAll((_, result) -> result.remap(mapping));
        revision = graph.modCount();
    }

    /// Look up a result for the current graph revision without building it.
    public <A extends Analysis<A>> @Nullable A getCached(Class<A> kind) {
        refresh();
        return kind.cast(current.get(kind));
    }

    /// One baseline result per analysis class. Builders may request other
    /// analyses from this manager, so run them outside a map compute callback.
    public <A extends Analysis<A>> A getOrCompute(Class<A> kind, Function<GraphContext, A> build) {
        final A cached = getCached(kind);
        if (cached != null) return cached;
        final int before = revision;
        final A result = Objects.requireNonNull(build.apply(context));
        if (before != graph.modCount()) {
            throw new IllegalStateException("Analysis modified the graph: " + kind.getName());
        }
        current.put(kind, result);
        return result;
    }

    /// Infer types without rewriting the graph.
    public TypeAnalysis types() {
        return getOrCompute(TypeAnalysis.class, TypeAnalysis::build);
    }

    /// Structural verification can encounter incomplete or malformed operands.
    /// Read established facts when available, otherwise use only declarations.
    public TypeProvider knownTypes() {
        final var types = getCached(TypeAnalysis.class);
        return types != null ? types : id -> graph.getNode(id).initialType();
    }

    /// Maintain previously requested results across one batch of edits. An
    /// unsupported change drops the affected cache until its next request.
    /// Graph edits survive a failed phase, but no partial update is published.
    public void update(Runnable phase) {
        if (tracking != null) {
            phase.run(); // The outer batch already observes these edits.
        } else {
            update(new AnalysisChanges(graph), phase);
        }
    }

    /// A rewriter that also needs live type information must enqueue changed
    /// operands as it works. Compress between rewrites so caller-owned IDs
    /// and iteration cursors are no longer in use.
    public void updateTypes(Consumer<TypeAnalysis.Solver> phase) {
        final var changes = tracking != null ? tracking : new AnalysisChanges(graph);
        final var solver = new TypeAnalysis.Solver(context, types(), changes);
        changes.solvers.add(solver);
        try {
            if (tracking != null) {
                phase.accept(solver);
            } else {
                update(changes, () -> phase.accept(solver));
            }
        } finally {
            changes.solvers.removeLast();
        }
    }

    private void update(AnalysisChanges changes, Runnable phase) {
        refresh();
        final int before = revision;
        final var previous = current;
        baseline = previous;
        tracking = changes;
        try {
            graph.trackChanges(changes, phase);
        } finally {
            tracking = null;
            baseline = null;
            refresh();
        }
        if (before == graph.modCount() || changes.reset) return;

        previous.values().removeIf(result -> result.invalidatedBy(changes));
        // Scheduling edits can matter to other analyses even when there are
        // no dirty values. Pure compression has already called remap().
        if (changes.edited) {
            previous.replaceAll((_, result) -> result.update(context, changes));
            previous.values().removeIf(Objects::isNull);
        }
        current = previous;
    }

    public UniformityAnalysis uniformity() {
        return getOrCompute(UniformityAnalysis.class, UniformityAnalysis::build);
    }

    public InterproceduralUniformityAnalysis interproceduralUniformity() {
        return getOrCompute(InterproceduralUniformityAnalysis.class, InterproceduralUniformityAnalysis::build);
    }

    public KernelDependencyAnalysis kernelDependencies() {
        return getOrCompute(KernelDependencyAnalysis.class, KernelDependencyAnalysis::build);
    }

    public InterproceduralTypeAnalysis interproceduralTypes() {
        return getOrCompute(InterproceduralTypeAnalysis.class, InterproceduralTypeAnalysis::build);
    }

    public <T extends CFGAccess> T cfg(int programIndex, CFGAccess.Status<T> status) {
        return getOrCompute(CFGAnalysis.class, CFGAnalysis::new).get(graph, programIndex, status);
    }
}
