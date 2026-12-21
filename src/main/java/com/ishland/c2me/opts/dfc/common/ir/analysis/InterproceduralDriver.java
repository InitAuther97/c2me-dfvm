package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.InterproceduralAnalysis.Context;
import com.ishland.c2me.opts.dfc.common.ir.analysis.InterproceduralAnalysis.Result;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;

/// A session on one HIR call DAG. Each distinct binding runs once, even
/// across separate requests. Finish before editing or compressing the graph.
public final class InterproceduralDriver<K extends Context<K>, S, R, A extends InterproceduralAnalysis<K, S, R>> {
    private final IrGraph graph;
    private final int revision;
    private final KernelDependencyAnalysis callGraph;
    private final Function<Kernel, K> initial;
    private final BiFunction<Kernel, K, LocalSolver<K, S, R>> create;
    private final InterproceduralAnalysis.Factory<K, S, R, A> publish;
    private final Set<K> entries = new HashSet<>();
    private final Map<K, Result<K, S, R>> completed = new HashMap<>();
    private boolean finished;

    InterproceduralDriver(GraphContext context, Function<Kernel, K> initial,
                          BiFunction<Kernel, K, LocalSolver<K, S, R>> create,
                          InterproceduralAnalysis.Factory<K, S, R, A> publish) {
        graph = context.getIrGraph();
        revision = graph.modCount();
        callGraph = context.analyses().kernelDependencies();
        this.initial = initial;
        this.create = create;
        this.publish = publish;
    }

    private void checkActive() {
        if (finished) throw new IllegalStateException("Analysis session already finished");
        if (revision != graph.modCount()) throw new IllegalStateException("HIR changed during analysis");
    }

    /// Request all exported and anonymous entries under their declared signatures.
    public void analyzeEntries() {
        checkActive();
        for (int id : callGraph.entries()) analyze(initial.apply(callGraph.kernel(id)));
    }

    /// Solve a single launch and its transitive callees. The call graph
    /// rejects recursion, so a missing child can always finish before its parent.
    public Result<K, S, R> analyze(K binding) {
        checkActive();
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
                    completed.put(frame.key, new Result<>(frame.key, summary, frame.solver.snapshot(), frame.callees));
                    stack.pop();
                }
            }
            checkActive();
        }
        entries.add(binding);
        return completed.get(binding);
    }

    /// Publish all requested roots and cached descendants together with the
    /// structural call graph. No mutable solver survives publication.
    public A finish() {
        checkActive();
        final A result = publish.create(callGraph, entries, completed);
        finished = true;
        completed.clear();
        entries.clear();
        return result;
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
            solver = create.apply(kernel, key);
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
