package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Results for all bindings reached from the requested launches. Only stable
/// compression may change their node IDs. Keys remain immutable.
public abstract class InterproceduralAnalysis<K extends InterproceduralAnalysis.Context<K>, S, R> {

    /// The descriptor and the analysis-specific facts bound to its formals.
    public interface Context<K> {
        int descriptor();
        K remap(NodeIdMapping mapping);
    }

    /// Optional validation for contexts with one input per formal slot.
    /// Validate unused slots too, even after their last argument node is gone.
    public interface ArgumentContext<K> extends Context<K> {
        List<?> arguments();
        void validateArgument(KernelNode declaration, int slot);

        default void validate(Kernel kernel) {
            final int count = kernel.declaration().parameterTypes().size();
            if (kernel.descriptor() != descriptor() || arguments().size() != count) {
                throw new IllegalArgumentException("Invalid binding for kernel " + kernel.descriptor());
            }
            for (int slot = 0; slot < count; slot++) validateArgument(kernel.declaration(), slot);
        }
    }

    /// A binding and its local result. Distinct call slots can reuse a child.
    public static final class Result<K, S, R> {
        private K binding;
        private final S summary;
        private final R snapshot;
        private final Map<CallSite, K> callees;

        Result(K binding, S summary, R snapshot, Map<CallSite, K> callees) {
            this.binding = binding;
            this.summary = summary;
            this.snapshot = snapshot;
            this.callees = callees.isEmpty() ? Map.of() : new HashMap<>(callees);
        }

        public K binding() {
            return binding;
        }

        public S summary() {
            return summary;
        }

        public R snapshot() {
            return snapshot;
        }

        public Map<CallSite, K> callees() {
            return Collections.unmodifiableMap(callees);
        }

        private void remap(NodeIdMapping mapping, Map<K, K> keys, KernelDependencyAnalysis graph) {
            binding = keys.get(binding);
            if (callees.isEmpty()) return;
            final var old = new HashMap<>(callees);
            callees.clear();
            old.forEach((site, child) -> callees.put(graph.translatedSite(mapping, site), keys.get(child)));
        }
    }

    private final KernelDependencyAnalysis callGraph;
    private final Set<K> entries;
    private final Map<K, Result<K, S, R>> completed;

    InterproceduralAnalysis(KernelDependencyAnalysis callGraph, Set<K> entries, Map<K, Result<K, S, R>> completed) {
        this.callGraph = callGraph;
        this.entries = new HashSet<>(entries);
        this.completed = new HashMap<>(completed);
        callGraph.track(this);
    }

    public final KernelDependencyAnalysis callGraph() {
        return callGraph;
    }

    /// Explicit requests, including multiple bindings of the same descriptor.
    public final Set<K> entries() {
        return Collections.unmodifiableSet(entries);
    }

    public final Result<K, S, R> entry(int descriptor) {
        K found = null;
        for (K key : entries) {
            if (key.descriptor() != descriptor) continue;
            if (found != null) throw new IllegalArgumentException("Multiple bindings for entry " + descriptor);
            found = key;
        }
        if (found == null) throw new IllegalArgumentException("Not an entry kernel: " + descriptor);
        return completed.get(found);
    }

    public final Map<K, Result<K, S, R>> contexts() {
        return Collections.unmodifiableMap(completed);
    }

    public final boolean invalidatedBy(AnalysisChanges changes) {
        return changes.edited;
    }

    /// The call graph remaps all its views together, including speculative
    /// results that share the graph but are outside the manager's cache.
    public final void remap(NodeIdMapping mapping) {
        callGraph.remap(mapping);
    }

    /// Rebuild hash indices around immutable keys. The solver snapshots
    /// already refer to the same kernels and retain their dense indices.
    final void remapContexts(NodeIdMapping mapping) {
        final var keys = new HashMap<K, K>();
        for (K key : completed.keySet()) keys.put(key, key.remap(mapping));
        final var roots = Set.copyOf(entries);
        entries.clear();
        for (K entry : roots) entries.add(keys.get(entry));
        final var results = List.copyOf(completed.values());
        completed.clear();
        for (var result : results) {
            result.remap(mapping, keys, callGraph);
            completed.put(result.binding(), result);
        }
    }

    @FunctionalInterface
    interface Factory<K, S, R, A> {
        A create(KernelDependencyAnalysis callGraph, Set<K> entries, Map<K, Result<K, S, R>> completed);
    }
}
