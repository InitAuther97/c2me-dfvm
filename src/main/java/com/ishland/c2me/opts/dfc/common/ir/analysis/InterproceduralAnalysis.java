package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/// Immutable results for the entry launches and all distinct bindings reached
/// from them. Each concrete analysis has its own class key in the manager.
public abstract class InterproceduralAnalysis<K extends InterproceduralAnalysis.Context<K>,
        R extends InterproceduralAnalysis.Result<K, R>> {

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

    /// One solved body. Repeated call sites may refer to the same context.
    public abstract static class Result<K, R> {
        final Kernel kernel;
        private final K context;
        private final Map<CallSite, K> callees;

        Result(Kernel kernel, K context, Map<CallSite, K> callees) {
            this.kernel = kernel;
            this.context = context;
            this.callees = Map.copyOf(callees);
        }

        public final K context() {
            return context;
        }

        public final Map<CallSite, K> callees() {
            return callees;
        }

        /// Dense local indices survive compression. Translate any extra graph
        /// IDs held by this analysis and reuse the remaining local storage.
        abstract R remap(NodeIdMapping mapping, Kernel kernel, K context, Map<CallSite, K> callees);
    }

    record Snapshot<K, R>(Int2ObjectMap<K> entries, Map<K, R> contexts) {
        Snapshot {
            entries = Int2ObjectMaps.unmodifiable(entries);
            contexts = Map.copyOf(contexts);
        }
    }

    private final Snapshot<K, R> snapshot;

    InterproceduralAnalysis(Snapshot<K, R> snapshot) {
        this.snapshot = snapshot;
    }

    public final R entry(int descriptor) {
        final K key = snapshot.entries().get(descriptor);
        if (key == null) throw new IllegalArgumentException("Not an entry kernel: " + descriptor);
        return snapshot.contexts().get(key);
    }

    public final Map<K, R> contexts() {
        return snapshot.contexts();
    }

    public final boolean invalidatedBy(AnalysisChanges changes) {
        return changes.edited;
    }

    final Snapshot<K, R> remapContexts(NodeIdMapping mapping) {
        final var entries = new Int2ObjectOpenHashMap<K>(snapshot.entries().size());
        final var kernels = new Int2ObjectOpenHashMap<Kernel>();
        final var keys = new HashMap<K, K>();
        for (K key : contexts().keySet()) keys.put(key, key.remap(mapping));
        for (K entry : snapshot.entries().values()) {
            final K translated = keys.get(entry);
            entries.put(translated.descriptor(), translated);
        }
        final var compact = new HashMap<K, R>();
        contexts().forEach((key, result) -> {
            final Kernel kernel = kernels.computeIfAbsent(key.descriptor(), _ -> result.kernel.remap(mapping));
            final K translated = keys.get(key);
            final var links = new HashMap<CallSite, K>();
            result.callees().forEach((site, child) -> links.put(site.remap(mapping), keys.get(child)));
            compact.put(translated, result.remap(mapping, kernel, translated, links));
        });
        return new Snapshot<>(entries, compact);
    }
}
