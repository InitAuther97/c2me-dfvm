package com.ishland.c2me.opts.dfc.common.ir.analysis;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/// Schedules local solves on an acyclic call graph. Each key has at most one
/// live task. Publishing a result wakes its callers without running them on
/// the callee's stack.
abstract class ContextWorklist<K, R> {
    private final Map<K, R> completed = new HashMap<>();
    private final Map<K, Task> active = new HashMap<>();
    private final ArrayDeque<Task> ready = new ArrayDeque<>();

    abstract Task create(K key);

    abstract class Task {
        final K key;
        private final List<Consumer<R>> waiting = new ArrayList<>();
        private boolean queued;

        Task(K key) {
            this.key = key;
        }

        /// Return null if more summaries are needed to finish the solve.
        abstract @Nullable R advance();

        final void schedule() {
            if (!queued) {
                ready.addLast(this);
                queued = true;
            }
        }
    }

    final void request(K key, Consumer<R> receive) {
        final R result = completed.get(key);
        if (result != null) {
            receive.accept(result);
            return;
        }
        final Task task = active.computeIfAbsent(key, k -> {
            final Task created = create(k);
            created.schedule();
            return created;
        });
        task.waiting.add(receive);
    }

    final Map<K, R> solve(Iterable<K> entries) {
        run(entries);
        return Map.copyOf(completed);
    }

    /// Run to completion without exporting the intermediate summaries.
    final void run(Iterable<K> entries) {
        for (K entry : entries) request(entry, _ -> {});
        while (!ready.isEmpty()) {
            final Task task = ready.removeFirst();
            task.queued = false;
            final R result = task.advance();
            if (result == null) continue;
            active.remove(task.key);
            completed.put(task.key, result);
            for (Consumer<R> receive : task.waiting) receive.accept(result);
        }
        if (!active.isEmpty()) throw new IllegalStateException("Unresolved context dependencies");
    }
}
