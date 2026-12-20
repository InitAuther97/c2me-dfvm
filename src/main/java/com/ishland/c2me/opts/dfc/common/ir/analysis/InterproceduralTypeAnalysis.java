package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelArgumentNode;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

import java.util.Map;
import java.util.Objects;

/// Read-only HIR type specialization. Each binding keeps its own types and
/// call summaries, leaving the shared descriptor's generic type intact.
public final class InterproceduralTypeAnalysis
        extends InterproceduralAnalysis<KernelTypeContext, InterproceduralTypeAnalysis.Result>
        implements Analysis<InterproceduralTypeAnalysis> {

    private InterproceduralTypeAnalysis(Snapshot<KernelTypeContext, Result> snapshot) {
        super(snapshot);
    }

    private static InterproceduralDriver<KernelTypeContext, IrType, Result> driver(GraphContext context) {
        return new InterproceduralDriver<>(context.getIrGraph(), context.analyses().kernelDependencies(),
                (kernel, key) -> new Local(context, kernel, key));
    }

    /// Start each exported or anonymous entry with its declared signature.
    public static InterproceduralTypeAnalysis build(GraphContext context) {
        return new InterproceduralTypeAnalysis(driver(context).solve(kernel ->
                new KernelTypeContext(kernel.descriptor(), kernel.declaration().parameterTypes())));
    }

    /// Speculate on one launch independently of the manager's cached entries.
    public static InterproceduralTypeAnalysis build(GraphContext context, KernelTypeContext entry) {
        return new InterproceduralTypeAnalysis(driver(context).solve(entry));
    }

    @Override
    public InterproceduralTypeAnalysis remap(NodeIdMapping mapping) {
        return new InterproceduralTypeAnalysis(remapContexts(mapping));
    }

    private static Int2ObjectMap<IrType[]> newSummaries(int count) {
        return count == 0 ? Int2ObjectMaps.emptyMap() : new Int2ObjectOpenHashMap<>(count);
    }

    public static final class Result extends InterproceduralAnalysis.Result<KernelTypeContext, Result> implements TypeProvider {
        private final IrType[] types;
        private final IrType returnType;
        private final Int2ObjectMap<IrType[]> summaries;

        private Result(Kernel kernel, KernelTypeContext key, Map<CallSite, KernelTypeContext> callees,
                       IrType[] types, IrType returnType, Int2ObjectMap<IrType[]> summaries) {
            super(kernel, key, callees);
            this.types = types;
            this.returnType = returnType;
            this.summaries = summaries;
        }

        public IrType returnType() {
            return returnType;
        }

        @Override
        public IrType getType(int id) {
            return types[index(id)];
        }

        @Override
        public IrType callResult(IrGraph graph, int invocation, int slot) {
            return summaries.get(invocation)[slot];
        }

        @Override
        public IntegerType volumeComponent(int component) {
            return context().volume().get(component);
        }

        @Override
        Result remap(NodeIdMapping mapping, Kernel kernel, KernelTypeContext key, Map<CallSite, KernelTypeContext> callees) {
            final var calls = newSummaries(summaries.size());
            for (var entry : Int2ObjectMaps.fastIterable(summaries)) {
                calls.put(mapping.map(entry.getIntKey()), entry.getValue());
            }
            return new Result(kernel, key, callees, types, returnType, calls);
        }
    }

    private static final class Local implements InterproceduralDriver.Local<KernelTypeContext, IrType, Result>, TypeProvider {
        private final GraphContext context;
        private final Kernel kernel;
        private final KernelTypeContext key;
        private final IrType[] types;
        private final Int2ObjectMap<IrType[]> summaries;

        private Local(GraphContext context, Kernel kernel, KernelTypeContext key) {
            this.context = context;
            this.kernel = kernel;
            this.key = key;
            types = new IrType[kernel.nodes().size()];
            summaries = newSummaries(kernel.invocationCount());
            final var parameters = kernel.declaration().parameterTypes();
            if (parameters.size() != key.arguments().size()) throw new IllegalArgumentException("Wrong kernel arity");
            for (int i = 0; i < parameters.size(); i++) {
                if (!parameters.get(i).isSimilar(key.arguments().get(i))) {
                    throw new IllegalArgumentException("Wrong type for kernel " + key.descriptor() + " slot " + i);
                }
            }
        }

        @Override
        public IrType getType(int id) {
            return Objects.requireNonNull(types[kernel.index(id)], "Unresolved kernel value");
        }

        @Override
        public IntegerType volumeComponent(int component) {
            return key.volume().get(component);
        }

        @Override
        public IrType callResult(IrGraph graph, int invocation, int slot) {
            return Objects.requireNonNull(summaries.get(invocation)[slot]);
        }

        @Override
        public void evaluate(int id) {
            final var node = context.getIrGraph().getNode(id);
            final IrType next = TypeAnalysis.transfer(context, this, id);
            types[kernel.index(id)] = next != null ? next : node instanceof KernelArgumentNode argument
                    ? key.arguments().get(argument.slot()) : node.initialType();
        }

        @Override
        public boolean prepareCall(int id, int slots) {
            if (TypeAnalysis.hasUnknownOperand(context.getIrGraph(), this, id)) return false;
            summaries.put(id, new IrType[slots]);
            return true;
        }

        @Override
        public KernelTypeContext bind(CallSite site, Kernel target) {
            return KernelTypeContext.bind(context.getIrGraph(), this, site);
        }

        @Override
        public void receive(CallSite site, IrType summary) {
            summaries.get(site.invocation())[site.slot()] = summary;
        }

        @Override
        public IrType summary() {
            final var foreign = kernel.declaration().foreign();
            return foreign != null ? foreign.computeType(key.arguments()::get) : getType(kernel.root());
        }

        @Override
        public Result snapshot(IrType summary, Map<CallSite, KernelTypeContext> callees) {
            return new Result(kernel, key, callees, types, summary, summaries);
        }
    }
}
