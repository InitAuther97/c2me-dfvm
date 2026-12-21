package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// Solves requested HIR bindings on demand. Calls suspend until their child
/// summary is available. Completed results are shared across all requests.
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
        private final KernelDependencyAnalysis callGraph;
        private K binding;
        private final S summary;
        private final R snapshot;
        private final Map<CallSite, K> callees;

        private Result(KernelDependencyAnalysis callGraph, K binding, S summary, R snapshot, Map<CallSite, K> callees) {
            this.callGraph = callGraph;
            this.binding = binding;
            this.summary = summary;
            this.snapshot = snapshot;
            this.callees = callees;
        }

        public K binding() {
            callGraph.checkCurrent();
            return binding;
        }

        public S summary() {
            callGraph.checkCurrent();
            return summary;
        }

        public R snapshot() {
            callGraph.checkCurrent();
            return snapshot;
        }

        public Map<CallSite, K> callees() {
            callGraph.checkCurrent();
            return Collections.unmodifiableMap(callees);
        }

        private void remap(NodeIdMapping mapping, Map<K, K> keys) {
            binding = keys.get(binding);
            if (callees.isEmpty()) return;
            final var old = new HashMap<>(callees);
            callees.clear();
            old.forEach((site, child) -> callees.put(callGraph.translatedSite(mapping, site), keys.get(child)));
        }
    }

    private final KernelDependencyAnalysis callGraph;
    private final Set<K> entries = new HashSet<>();
    private final Map<K, Result<K, S, R>> completed = new HashMap<>();

    InterproceduralAnalysis(KernelDependencyAnalysis callGraph) {
        this.callGraph = callGraph;
    }

    abstract K initial(Kernel kernel);
    abstract LocalSolver<K, S, R> createSolver(Kernel kernel, K binding);

    public final KernelDependencyAnalysis callGraph() {
        callGraph.checkCurrent();
        return callGraph;
    }

    /// Explicit requests, including multiple bindings of the same descriptor.
    public final Set<K> entries() {
        callGraph.checkCurrent();
        return Collections.unmodifiableSet(entries);
    }

    public final Map<K, Result<K, S, R>> contexts() {
        callGraph.checkCurrent();
        return Collections.unmodifiableMap(completed);
    }

    /// Request the declared signature even if other bindings were solved first.
    public final Result<K, S, R> entry(int descriptor) {
        return analyze(initial(callGraph.kernel(descriptor)));
    }

    public final void analyzeEntries() {
        for (int id : callGraph.entries()) entry(id);
    }

    /// Solve a single launch and its transitive callees. The call graph
    /// rejects recursion, so a missing child can always finish before its parent.
    public final Result<K, S, R> analyze(K binding) {
        callGraph.checkCurrent();
        if (!completed.containsKey(binding)) {
            final var stack = new ArrayDeque<Frame>();
            stack.push(new Frame(binding));
            while (!stack.isEmpty()) {
                final Frame frame = stack.peek();
                final K child = frame.advance();
                if (child != null) {
                    stack.push(new Frame(child));
                } else {
                    final S summary = Objects.requireNonNull(frame.solver.summary(), "Missing kernel summary");
                    completed.put(frame.key, new Result<>(callGraph, frame.key, summary, frame.solver.snapshot(), frame.callees));
                    stack.pop();
                }
            }
            callGraph.checkCurrent();
        }
        entries.add(binding);
        return completed.get(binding);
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
            result.remap(mapping, keys);
            completed.put(result.binding(), result);
        }
    }

    private final class Frame {
        private final K key;
        private final Kernel kernel;
        private final LocalSolver<K, S, R> solver;
        private final Map<CallSite, K> callees;
        private int node;
        private int slot = -1;

        private Frame(K key) {
            this.key = key;
            kernel = callGraph.kernel(key.descriptor());
            solver = createSolver(kernel, key);
            callees = kernel.calls().isEmpty() ? Map.of() : new HashMap<>();
        }

        /// Stop at the first uncached child. Keep its slot and binding so
        /// resumption never repeats preparation, binding, or earlier transfers.
        private @Nullable K advance() {
            while (node < kernel.nodes().size()) {
                final int id = kernel.nodes().getInt(node);
                final var sites = kernel.callsAt(id);
                if (slot < 0) slot = !sites.isEmpty() && solver.prepareCall(id) ? 0 : sites.size();
                while (slot < sites.size()) {
                    final CallSite site = sites.get(slot);
                    final K child = callees.computeIfAbsent(site, s -> solver.bind(s, callGraph.kernel(s.callee())));
                    final var result = completed.get(child);
                    if (result == null) return child;
                    solver.receive(site, result.summary());
                    slot++;
                }
                solver.evaluate(id);
                node++;
                slot = -1;
            }
            return null;
        }
    }
}
