package com.ishland.c2me.opts.dfc.common.ir.analysis;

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
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/// Schedule a forward local analysis over the HIR call DAG. One analysis
/// supplies the transfer rules for all tasks. Each task owns its facts.
final class InterproceduralDriver<K extends LocalAnalysis.Binding<S>, S, F extends LocalAnalysis.Facts<S>> {
    @FunctionalInterface
    interface Publisher<K, S, F, R> {
        R snapshot(Kernel kernel, K key, F facts, S summary, Map<CallSite, K> callees);
    }

    private final IrGraph graph;
    private final KernelDependencyAnalysis dependencies;
    private final LocalAnalysis<K, S, F> analysis;
    private final Map<K, S> completed = new HashMap<>();
    private final Map<K, Task> active = new HashMap<>();
    private final ArrayDeque<Task> ready = new ArrayDeque<>();

    InterproceduralDriver(KernelDependencyAnalysis dependencies, LocalAnalysis<K, S, F> analysis) {
        this.graph = analysis.graph;
        this.dependencies = dependencies;
        this.analysis = analysis;
    }

    /// A null entry requests all exported and anonymous entries.
    <R> Snapshot<K, R> solve(@Nullable K entry, Publisher<K, S, F, R> publisher) {
        final Int2ObjectMap<K> entries;
        if (entry == null) {
            entries = new Int2ObjectOpenHashMap<>(dependencies.entries().size());
            for (int id : dependencies.entries()) entries.put(id, analysis.entry(dependencies.kernel(id)));
        } else {
            entries = Int2ObjectMaps.singleton(entry.descriptor(), entry);
        }
        for (K key : entries.values()) request(key, _ -> {}, true);
        return new Snapshot<>(entries, drain(publisher));
    }

    /// Verify every live expression or solve the dependencies of one root.
    /// Only the requested facts and the callee summaries need to survive.
    F solveGraph(F facts, int root) {
        final Task query = new Task(facts, root);
        query.schedule();
        drain(null);
        if (query.outstanding != 0) throw new IllegalStateException("Unresolved graph dependencies");
        return facts;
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

    private <R> Map<K, R> drain(@Nullable Publisher<K, S, F, R> publisher) {
        final Map<K, R> results = publisher == null ? Map.of() : new HashMap<>();
        while (!ready.isEmpty()) {
            final Task task = ready.removeFirst();
            // Stay queued while running. A synchronous cache hit can make
            // more local values ready without scheduling the same task twice.
            while (!task.values.isEmpty()) task.visit(task.values.popInt());
            task.queued = false;
            if (task.outstanding != 0 || task.key == null) continue;
            final Kernel kernel = Objects.requireNonNull(task.facts.kernel);
            final S summary = Objects.requireNonNull(analysis.summary(kernel, task.key, task.facts), "Missing kernel summary");
            active.remove(task.key);
            completed.put(task.key, summary);
            if (publisher != null) {
                results.put(task.key, publisher.snapshot(kernel, task.key, task.facts, summary, task.callees));
            }
            for (Consumer<S> receive : task.waiting) receive.accept(summary);
        }
        if (!active.isEmpty()) throw new IllegalStateException("Unresolved context dependencies");
        // A later solve must publish its own snapshots, even for a key seen
        // during a previous summary-only query.
        completed.clear();
        return results;
    }

    private final class Task {
        private final @Nullable K key;
        private final F facts;
        private final boolean retain;
        private final Map<CallSite, K> callees;
        private final List<Consumer<S>> waiting = new ArrayList<>();
        private final IntArrayList values = new IntArrayList();
        // Count value inputs first, then pending callee summaries at a call.
        private final int[] remaining;
        private int outstanding;
        private boolean queued;

        private Task(@NotNull K key, Kernel kernel, boolean retain) {
            this.key = key;
            this.retain = retain;
            facts = analysis.initialize(kernel, key);
            callees = retain && !kernel.calls().isEmpty() ? new HashMap<>() : Map.of();
            remaining = new int[kernel.nodes().size()];
            for (int id : kernel.nodes()) initialize(id);
        }

        private Task(F facts, int root) {
            key = null;
            this.facts = facts;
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
            return facts.kernel == null ? id : facts.kernel.index(id);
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
            if (!analysis.prepareCall(facts, id) || slots == 0) {
                publish(id);
                return;
            }
            final int index = index(id);
            remaining[index] = slots;
            final var kernel = facts.kernel;
            for (int slot = 0; slot < slots; slot++) {
                final CallSite site = kernel == null ? new CallSite(-1, id, slot, targets.getInt(slot))
                        : kernel.callsAt(id).get(slot);
                final K child = analysis.bind(facts, site, dependencies.kernel(site.callee()));
                if (retain) callees.put(site, child);
                request(child, summary -> {
                    analysis.receive(facts, site, summary);
                    if (--remaining[index] == 0) {
                        publish(id);
                        schedule();
                    }
                }, retain);
            }
        }

        private void publish(int id) {
            analysis.evaluateAndStore(facts, id);
            outstanding--;
            for (int usage : graph.getValue().getUsages(id)) {
                final int index = index(usage);
                if (index >= 0 && remaining[index] > 0 && --remaining[index] == 0) values.add(usage);
            }
        }
    }
}
