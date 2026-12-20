package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.analysis.InterproceduralAnalysis.Context;
import com.ishland.c2me.opts.dfc.common.ir.analysis.InterproceduralAnalysis.Snapshot;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;
import com.ishland.c2me.opts.dfc.common.ir.graph.EdgeAccessor;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.PostOrderCollector;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

/// One nonrecursive HIR solve. K identifies an input binding, S is the
/// summary needed by callers, and R holds the optional per-body facts.
final class InterproceduralDriver<K extends Context<K>, S, R> {

    /// One instance per binding. The driver owns both worklists and all
    /// dependency counts. The analysis owns its compact fact storage.
    interface Local<K, S, R> {
        /// Called once per value after its operands and requested summaries settle.
        void evaluate(int id);

        /// Prepare storage or local inputs before binding any branch. Return
        /// false to evaluate the call locally without requesting any summaries.
        boolean prepareCall(int id, int slots);
        K bind(CallSite site, Kernel target);
        void receive(CallSite site, S summary);

        S summary();
        R snapshot(S summary, Map<CallSite, K> callees);
    }

    private final IrGraph graph;
    private final KernelDependencyAnalysis dependencies;
    private final BiFunction<Kernel, K, Local<K, S, R>> create;
    private final Map<K, S> completed = new HashMap<>();
    private final Map<K, Task> active = new HashMap<>();
    private final ArrayDeque<Task> ready = new ArrayDeque<>();
    private final Map<K, R> results = new HashMap<>();

    InterproceduralDriver(IrGraph graph, KernelDependencyAnalysis dependencies, BiFunction<Kernel, K, Local<K, S, R>> create) {
        this.graph = graph;
        this.dependencies = dependencies;
        this.create = create;
    }

    Snapshot<K, R> solve(Function<Kernel, K> initial) {
        final var entries = new Int2ObjectOpenHashMap<K>(dependencies.entries().size());
        for (int id : dependencies.entries()) entries.put(id, initial.apply(dependencies.kernel(id)));
        return solve(entries);
    }

    Snapshot<K, R> solve(K entry) {
        return solve(Int2ObjectMaps.singleton(entry.descriptor(), entry));
    }

    private Snapshot<K, R> solve(Int2ObjectMap<K> entries) {
        for (K entry : entries.values()) request(entry, _ -> {}, true);
        drain();
        return new Snapshot<>(entries, results);
    }

    /// Verification seeds all live expressions under their own declarations.
    /// A one-off query can instead start at a single expression. Only the
    /// root's facts and completed callee summaries are needed in either case.
    void solveGraph(Local<K, S, R> local, int root) {
        final Task query = new Task(local, root);
        query.schedule();
        drain();
        if (query.outstanding != 0) throw new IllegalStateException("Unresolved graph dependencies");
    }

    private void request(K key, Consumer<S> receive, boolean retain) {
        final S summary = completed.get(key);
        if (summary != null) {
            receive.accept(summary);
            return;
        }
        final Task task = active.computeIfAbsent(key, k -> {
            final Task created = new Task(k, dependencies.kernel(k.descriptor()), retain);
            created.schedule();
            return created;
        });
        task.waiting.add(receive);
    }

    private void drain() {
        while (!ready.isEmpty()) {
            final Task task = ready.removeFirst();
            // Stay queued while running. A synchronous cache hit can make
            // more local values ready without scheduling the same task twice.
            while (!task.values.isEmpty()) task.visit(task.values.popInt());
            task.queued = false;
            if (task.outstanding != 0 || task.key == null) continue;
            final S summary = task.local.summary();
            active.remove(task.key);
            completed.put(task.key, summary);
            if (task.retain) results.put(task.key, task.local.snapshot(summary, task.callees));
            for (Consumer<S> receive : task.waiting) receive.accept(summary);
        }
        if (!active.isEmpty()) throw new IllegalStateException("Unresolved context dependencies");
    }

    private final class Task {
        private final @Nullable K key;
        private final @Nullable Kernel kernel;
        private final Local<K, S, R> local;
        private final boolean retain;
        private final Map<CallSite, K> callees;
        private final List<Consumer<S>> waiting = new ArrayList<>();
        private final IntArrayList values = new IntArrayList();
        // Count value inputs first, then pending callee summaries at a call.
        private final int[] remaining;
        private int outstanding;
        private boolean queued;

        private Task(K key, Kernel kernel, boolean retain) {
            this.key = key;
            this.kernel = kernel;
            this.retain = retain;
            local = create.apply(kernel, key);
            callees = retain && !kernel.calls().isEmpty() ? new HashMap<>() : Map.of();
            remaining = new int[kernel.nodes().size()];
            for (int id : kernel.nodes()) initialize(id);
        }

        private Task(Local<K, S, R> local, int root) {
            key = null;
            kernel = null;
            this.local = local;
            retain = false;
            callees = Map.of();
            remaining = new int[graph.nodes().size()];
            if (root < 0) {
                for (int id = 0; id < remaining.length; id++) {
                    if (graph.getNode(id) != null) initialize(id);
                }
            } else {
                final var inputs = new IntArrayList();
                PostOrderCollector.populatePostOrder(EdgeAccessor.reversedImmutable(graph.getValue()), root, -1, inputs);
                for (int id : inputs) initialize(id);
            }
        }

        private void schedule() {
            if (!queued) {
                ready.addLast(this);
                queued = true;
            }
        }

        private int index(int id) {
            return kernel == null ? id : kernel.index(id);
        }

        private void initialize(int id) {
            final int count = graph.getValue().getOperands(id).size();
            remaining[index(id)] = count;
            if (count == 0) values.add(id);
            outstanding++;
        }

        private void visit(int id) {
            if (!CallSite.isCall(graph.getNode(id))) {
                publish(id);
                return;
            }
            // Generic verification also sees calls outside any kernel root.
            final var targets = graph.getAssociation().getOperands(id);
            final int slots = targets.size();
            if (!local.prepareCall(id, slots) || slots == 0) {
                publish(id);
                return;
            }
            final int index = index(id);
            remaining[index] = slots;
            for (int slot = 0; slot < slots; slot++) {
                final CallSite site = kernel == null ? new CallSite(-1, id, slot, targets.getInt(slot))
                        : kernel.callsAt(id).get(slot);
                final K child = local.bind(site, dependencies.kernel(site.callee()));
                if (retain) callees.put(site, child);
                request(child, summary -> {
                    local.receive(site, summary);
                    if (--remaining[index] == 0) {
                        publish(id);
                        schedule();
                    }
                }, retain);
            }
        }

        private void publish(int id) {
            local.evaluate(id);
            outstanding--;
            for (int usage : graph.getValue().getUsages(id)) {
                final int index = index(usage);
                if (index >= 0 && remaining[index] > 0 && --remaining[index] == 0) values.add(usage);
            }
        }
    }
}
