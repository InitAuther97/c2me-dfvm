package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// Read-only HIR type specialization. No fact learned for a particular call
/// is installed on a shared descriptor or published as a graph-wide type.
public final class InterproceduralTypeAnalysis implements Analysis<InterproceduralTypeAnalysis> {
    private final Int2ObjectMap<KernelTypeContext> entries;
    private final Map<KernelTypeContext, Result> contexts;

    private InterproceduralTypeAnalysis(Int2ObjectMap<KernelTypeContext> entries, Map<KernelTypeContext, Result> contexts) {
        this.entries = Int2ObjectMaps.unmodifiable(entries);
        this.contexts = Map.copyOf(contexts);
    }

    /// Start each exported or anonymous entry with its declared signature.
    public static InterproceduralTypeAnalysis build(GraphContext context) {
        final var dependencies = context.analyses().kernelDependencies();
        final var entries = new Int2ObjectOpenHashMap<KernelTypeContext>(dependencies.entries().size());
        for (int descriptor : dependencies.entries()) {
            final var declaration = dependencies.kernel(descriptor).declaration();
            entries.put(descriptor, new KernelTypeContext(descriptor, declaration.parameterTypes()));
        }
        return new InterproceduralTypeAnalysis(entries, new Driver(context).solve(entries.values()));
    }

    /// Speculate on one launch independently of the manager's cached entries.
    public static InterproceduralTypeAnalysis build(GraphContext context, KernelTypeContext entry) {
        return new InterproceduralTypeAnalysis(Int2ObjectMaps.singleton(entry.descriptor(), entry),
                new Driver(context).solve(List.of(entry)));
    }

    public Result entry(int descriptor) {
        final KernelTypeContext key = entries.get(descriptor);
        if (key == null) throw new IllegalArgumentException("Not an entry kernel: " + descriptor);
        return contexts.get(key);
    }

    public Map<KernelTypeContext, Result> contexts() {
        return contexts;
    }

    private static Int2ObjectMap<IrType[]> newSummaries(int count) {
        return count == 0 ? Int2ObjectMaps.emptyMap() : new Int2ObjectOpenHashMap<>(count);
    }

    @Override
    public boolean invalidatedBy(AnalysisChanges changes) {
        return changes.edited;
    }

    @Override
    public InterproceduralTypeAnalysis remap(NodeIdMapping mapping) {
        final var roots = new Int2ObjectOpenHashMap<KernelTypeContext>(entries.size());
        for (KernelTypeContext entry : entries.values()) {
            final var translated = entry.remap(mapping);
            roots.put(translated.descriptor(), translated);
        }
        final var compact = new HashMap<KernelTypeContext, Result>();
        final var kernels = new Int2ObjectOpenHashMap<KernelDependencyAnalysis.Kernel>();
        contexts.forEach((key, result) -> {
            final var kernel = kernels.computeIfAbsent(key.descriptor(), _ -> result.kernel.remap(mapping));
            final var translated = result.remap(mapping, kernel);
            compact.put(translated.context(), translated);
        });
        return new InterproceduralTypeAnalysis(roots, compact);
    }

    /// Compact per-body storage. Callers still query facts using graph IDs.
    public static final class Result implements TypeProvider {
        private final KernelDependencyAnalysis.Kernel kernel;
        private final KernelTypeContext context;
        private final IrType[] types;
        private final IrType returnType;
        private final Map<CallSite, KernelTypeContext> callees;
        private final Int2ObjectMap<IrType[]> summaries;

        private Result(KernelDependencyAnalysis.Kernel kernel, KernelTypeContext context,
                       IrType[] types, IrType returnType, Map<CallSite, KernelTypeContext> callees,
                       Int2ObjectMap<IrType[]> summaries) {
            this.kernel = kernel;
            this.context = context;
            this.types = types;
            this.returnType = returnType;
            this.callees = Map.copyOf(callees);
            this.summaries = summaries.isEmpty() ? Int2ObjectMaps.emptyMap() : Int2ObjectMaps.unmodifiable(summaries);
        }

        public KernelTypeContext context() {
            return context;
        }

        public IrType returnType() {
            return returnType;
        }

        /// Distinct call sites may refer to the same cached context.
        public Map<CallSite, KernelTypeContext> callees() {
            return callees;
        }

        @Override
        public IrType getType(int id) {
            final int index = kernel.index(id);
            if (index < 0) throw new IllegalArgumentException("Node " + id + " is outside kernel " + context.descriptor());
            return types[index];
        }

        @Override
        public IrType callResult(IrGraph graph, int invocation, int slot) {
            return summaries.get(invocation)[slot];
        }

        @Override
        public IntegerType volumeComponent(int component) {
            return context.volume().get(component);
        }

        private Result remap(NodeIdMapping mapping, KernelDependencyAnalysis.Kernel compact) {
            final var links = new HashMap<CallSite, KernelTypeContext>();
            callees.forEach((site, key) -> links.put(site.remap(mapping), key.remap(mapping)));
            final var calls = newSummaries(summaries.size());
            for (var entry : Int2ObjectMaps.fastIterable(summaries)) {
                calls.put(mapping.map(entry.getIntKey()), entry.getValue());
            }
            // The translated kernel preserves its dense local numbering.
            return new Result(compact, context.remap(mapping), types, returnType, links, calls);
        }
    }

    private static final class Driver extends ContextWorklist<KernelTypeContext, Result> {
        private final GraphContext context;
        private final KernelDependencyAnalysis dependencies;

        private Driver(GraphContext context) {
            this.context = context;
            dependencies = context.analyses().kernelDependencies();
        }

        @Override
        Task create(KernelTypeContext key) {
            return new Solve(key);
        }

        private final class Solve extends Task implements TypeAnalysis.Environment {
            private final KernelDependencyAnalysis.Kernel kernel;
            private final TypeAnalysis.Solver solver;
            private final Map<CallSite, KernelTypeContext> callees = new HashMap<>();
            private final Int2ObjectMap<IrType[]> summaries;
            private int blocked;

            private Solve(KernelTypeContext key) {
                super(key);
                kernel = dependencies.kernel(key.descriptor());
                summaries = newSummaries(kernel.invocationCount());
                final var parameters = kernel.declaration().parameterTypes();
                if (parameters.size() != key.arguments().size()) throw new IllegalArgumentException("Wrong kernel arity");
                for (int i = 0; i < parameters.size(); i++) {
                    if (!parameters.get(i).isSimilar(argument(i))) {
                        throw new IllegalArgumentException("Wrong type for kernel " + key.descriptor() + " slot " + i);
                    }
                }
                solver = new TypeAnalysis.Solver(context, this);
            }

            @Override
            public KernelDependencyAnalysis.Kernel kernel() {
                return kernel;
            }

            @Override
            public IrType argument(int slot) {
                return key.arguments().get(slot);
            }

            @Override
            public IntegerType volumeComponent(int component) {
                return key.volume().get(component);
            }

            @Override
            public IrType callResult(int invocation, int slot) {
                return Objects.requireNonNull(summaries.get(invocation)[slot]);
            }

            @Override
            public boolean prepare(int invocation, TypeProvider types) {
                final var sites = kernel.callsAt(invocation);
                if (sites.isEmpty() || summaries.containsKey(invocation)) return true;
                final IrGraph graph = context.getIrGraph();
                final var call = new PendingCall(invocation, sites.size());
                for (var site : sites) {
                    final var inputs = KernelTypeContext.bind(graph, types, site);
                    callees.put(site, inputs);
                    request(inputs, result -> call.receive(site.slot(), result.returnType()));
                }
                // All summaries can be ready immediately on a cache hit.
                if (call.remaining == 0) return true;
                blocked++;
                call.waiting = true;
                return false;
            }

            @Override
            @Nullable Result advance() {
                solver.solve();
                if (blocked != 0) return null;
                final var foreign = kernel.declaration().foreign();
                final IrType result = foreign != null ? foreign.computeType(this::argument) : solver.getType(kernel.root());
                return new Result(kernel, key, solver.completedBody(), result, callees, summaries);
            }

            private final class PendingCall {
                private final int invocation;
                private final IrType[] results;
                private int remaining;
                private boolean waiting;

                private PendingCall(int invocation, int slots) {
                    this.invocation = invocation;
                    results = new IrType[slots];
                    remaining = slots;
                }

                private void receive(int slot, IrType type) {
                    results[slot] = type;
                    if (--remaining != 0) return;
                    summaries.put(invocation, results);
                    if (waiting) {
                        blocked--;
                        solver.enqueue(invocation);
                        schedule();
                    }
                }
            }
        }
    }
}
