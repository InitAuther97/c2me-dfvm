package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.graph.AssociationKind;
import com.ishland.c2me.opts.dfc.common.ir.graph.EdgeAccessor;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.graph.PostOrderCollector;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelArgumentNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelCallNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.ints.IntLists;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;

/// Call DAG of a complete HIR graph. Each reachable invocation belongs to
/// its caller's body. A shared expression can belong to several bodies.
public final class KernelDependencyAnalysis implements Analysis<KernelDependencyAnalysis> {

    /// The association slot distinguishes repeated references to one callee.
    public record CallSite(int caller, int invocation, int slot, int callee) {
        public static boolean isCall(IrNode node) {
            return node instanceof KernelCallNode;
        }

        public static int parameterSlot(IrNode node, int operand) {
            return ((KernelCallNode) node).parameterSlot(operand);
        }

        CallSite remap(NodeIdMapping mapping) {
            final int from = mapping.map(caller);
            final int id = mapping.map(invocation);
            final int to = mapping.map(callee);
            return from == caller && id == invocation && to == callee ? this : new CallSite(from, id, slot, to);
        }
    }

    public static final class Kernel {
        private int descriptor;
        private final KernelNode declaration;
        private int group;
        private int root;
        private final List<IntArrayList> arguments;
        private final IntArrayList nodes;
        private final IntList nodeView;
        private final Int2IntOpenHashMap indices;
        private final List<CallSite> calls;
        private final List<CallSite> callView;
        private final Int2ObjectOpenHashMap<CallRange> sites = new Int2ObjectOpenHashMap<>();

        /// Slots for one invocation are contiguous in the kernel's call list.
        private record CallRange(int first, List<CallSite> slots) {
        }

        private Kernel(int descriptor, KernelNode declaration, int group, int root,
                       List<IntArrayList> arguments, IntArrayList nodes, List<CallSite> calls) {
            this.descriptor = descriptor;
            this.declaration = declaration;
            this.group = group;
            this.root = root;
            this.arguments = arguments;
            this.nodes = nodes;
            this.nodeView = IntLists.unmodifiable(nodes);
            this.calls = calls;
            this.callView = Collections.unmodifiableList(calls);
            indices = new Int2IntOpenHashMap(nodes.size());
            indices.defaultReturnValue(-1);
            indexBody();
        }

        private void indexBody() {
            indices.clear();
            sites.clear();
            for (int i = 0; i < nodes.size(); i++) indices.put(nodes.getInt(i), i);
            for (int first = 0; first < calls.size();) {
                final int id = calls.get(first).invocation();
                int end = first + 1;
                while (end < calls.size() && calls.get(end).invocation() == id) end++;
                sites.put(id, new CallRange(first, callView.subList(first, end)));
                first = end;
            }
        }

        public int descriptor() {
            return descriptor;
        }

        public KernelNode declaration() {
            return declaration;
        }

        public int group() {
            return group;
        }

        /// Foreign kernels have no body and return -1.
        public int root() {
            return root;
        }

        /// An unused slot can be absent after DCE or duplicated before GVN.
        public IntList arguments(int slot) {
            return IntLists.unmodifiable(arguments.get(slot));
        }

        /// Local definitions precede their users. Includes owned arguments
        /// even if the result does not use them.
        public IntList nodes() {
            return nodeView;
        }

        public boolean contains(int id) {
            return indices.containsKey(id);
        }

        int index(int id) {
            return indices.get(id);
        }

        int checkedIndex(int id) {
            final int index = index(id);
            if (index < 0) throw new IllegalArgumentException("Node " + id + " is outside kernel " + descriptor);
            return index;
        }

        public List<CallSite> calls() {
            return callView;
        }

        public List<CallSite> callsAt(int invocation) {
            final CallRange range = sites.get(invocation);
            return range == null ? List.of() : range.slots();
        }

        /// Stable across compression, including repeated targets of a selection.
        int callIndex(int invocation, int slot) {
            final CallRange range = sites.get(invocation);
            if (range == null) throw new IllegalArgumentException("Unknown invocation " + invocation);
            return range.first() + Objects.checkIndex(slot, range.slots().size());
        }

        private void remap(NodeIdMapping mapping) {
            descriptor = mapping.map(descriptor);
            group = mapping.map(group);
            if (root >= 0) root = mapping.map(root);
            for (IntArrayList ids : arguments) translate(ids, mapping);
            translate(nodes, mapping);
            // CallSite records also serve as map keys. Replace them in their
            // stable slots so existing views of the call list stay valid.
            for (int i = 0; i < calls.size(); i++) calls.set(i, calls.get(i).remap(mapping));
            indexBody();
        }
    }

    private final Int2ObjectOpenHashMap<Kernel> kernels;
    private final Int2ObjectOpenHashMap<List<CallSite>> callers = new Int2ObjectOpenHashMap<>();
    private final IntArrayList descriptors;
    private final IntArrayList order;
    private final IntArrayList entries = new IntArrayList();
    // Explicit driver sessions can publish results outside the manager's
    // cache. Keep their indices in sync without extending their lifetimes.
    private final Set<InterproceduralAnalysis<?, ?, ?>> dependents = Collections.newSetFromMap(new WeakHashMap<>());

    private KernelDependencyAnalysis(Int2ObjectOpenHashMap<Kernel> kernels, IntArrayList descriptors) {
        this.descriptors = descriptors;
        this.kernels = kernels;
        for (int id : descriptors) {
            for (CallSite site : kernel(id).calls()) {
                callers.computeIfAbsent(site.callee(), ignored -> new ArrayList<>()).add(site);
            }
        }
        for (int id : descriptors) {
            final KernelNode node = kernel(id).declaration();
            if (!node.isForeign() && (node.exportId() != null || callers(id).isEmpty())) entries.add(id);
        }
        order = topologicalOrder(descriptors);
    }

    void track(InterproceduralAnalysis<?, ?, ?> result) {
        dependents.add(result);
    }

    public static KernelDependencyAnalysis build(GraphContext context) {
        return build(context.getIrGraph());
    }

    static KernelDependencyAnalysis build(IrGraph graph) {
        if (graph.countPrograms() != 0) throw new IllegalArgumentException("Kernel analysis requires HIR");
        final var kernels = new Int2ObjectOpenHashMap<Kernel>();
        final var descriptors = new IntArrayList();
        for (int id = 0; id < graph.nodes().size(); id++) {
            if (!(graph.getNode(id) instanceof KernelNode declaration)) continue;
            descriptors.add(id);
            kernels.put(id, collect(graph, id, declaration));
        }
        return new KernelDependencyAnalysis(kernels, descriptors);
    }

    private static Kernel collect(IrGraph graph, int descriptor, KernelNode declaration) {
        final int group = IrNode.association(graph, descriptor, KernelNode.GROUP_SLOT);
        final int root = declaration.isForeign() ? -1 : IrNode.association(graph, descriptor, KernelNode.RESULT_SLOT);
        final var formals = new ArrayList<IntArrayList>();
        for (int slot = 0; slot < declaration.parameterTypes().size(); slot++) formals.add(new IntArrayList());
        final var nodes = new IntArrayList();
        final var calls = new ArrayList<CallSite>();
        if (root >= 0) {
            PostOrderCollector.populatePostOrder(EdgeAccessor.reversedImmutable(graph.getValue()), root, -1, nodes);
        }
        final var seen = new IntOpenHashSet(nodes);
        for (int usage : graph.getAssociation().getUsages(descriptor)) {
            if (graph.getNode(usage) instanceof KernelArgumentNode argument) {
                formals.get(argument.slot()).add(usage);
                if (seen.add(usage)) nodes.add(usage);
            }
        }
        for (int id : nodes) {
            final IrNode node = graph.getNode(id);
            if (node instanceof KernelArgumentNode && IrNode.association(graph, id, 0) != descriptor) {
                throw new IllegalArgumentException("Argument " + id + " escapes its kernel");
            }
            final var links = graph.getAssociation().getOperands(id);
            for (int slot = 0; slot < links.size(); slot++) {
                final int from = links.getInt(slot);
                if (AssociationKind.of(graph.getNode(from), node) == AssociationKind.CALLEE) {
                    calls.add(new CallSite(descriptor, id, slot, from));
                }
            }
        }
        return new Kernel(descriptor, declaration, group, root, formals, nodes, calls);
    }

    private IntArrayList topologicalOrder(IntList descriptors) {
        final var remaining = new Int2IntOpenHashMap();
        final var ready = new IntArrayList();
        for (int id : descriptors) {
            final int count = callers(id).size();
            if (count == 0) ready.add(id);
            else remaining.put(id, count);
        }
        for (int i = 0; i < ready.size(); i++) {
            for (CallSite call : kernel(ready.getInt(i)).calls()) {
                if (remaining.addTo(call.callee(), -1) == 1) ready.add(call.callee());
            }
        }
        if (ready.size() != descriptors.size()) throw new IllegalArgumentException("Recursive HIR invocation");
        return ready;
    }

    public Kernel kernel(int descriptor) {
        final Kernel kernel = kernels.get(descriptor);
        if (kernel == null) throw new IllegalArgumentException("Unknown kernel " + descriptor);
        return kernel;
    }

    public List<CallSite> callers(int descriptor) {
        final var sites = callers.get(descriptor);
        return sites == null ? List.of() : Collections.unmodifiableList(sites);
    }

    /// Exported bodies and anonymous bodies without incoming calls.
    public IntList entries() {
        return IntLists.unmodifiable(entries);
    }

    /// Iterate backwards to visit callees first.
    public IntList callerFirst() {
        return IntLists.unmodifiable(order);
    }

    @Override
    public boolean invalidatedBy(AnalysisChanges changes) {
        return changes.edited;
    }

    @Override
    public void remap(NodeIdMapping mapping) {
        if (!mapping.markRemapped(this)) return;
        // Descriptors are in ascending ID order. No translated key can
        // displace a kernel that has yet to be visited.
        for (int old : descriptors) {
            final Kernel kernel = kernel(old);
            kernel.remap(mapping);
            if (old != kernel.descriptor()) {
                kernels.remove(old);
                kernels.put(kernel.descriptor(), kernel);
                final var incoming = callers.remove(old);
                if (incoming != null) callers.put(kernel.descriptor(), incoming);
            }
        }
        translate(descriptors, mapping);
        translate(order, mapping);
        translate(entries, mapping);
        for (var incoming : callers.values()) {
            for (int i = 0; i < incoming.size(); i++) {
                incoming.set(i, translatedSite(mapping, incoming.get(i)));
            }
        }
        for (var result : dependents) result.remapContexts(mapping);
    }

    /// Reuse the translated site in reverse edges and binding maps.
    CallSite translatedSite(NodeIdMapping mapping, CallSite old) {
        return kernel(mapping.map(old.caller())).callsAt(mapping.map(old.invocation())).get(old.slot());
    }

    private static void translate(IntArrayList ids, NodeIdMapping mapping) {
        for (int i = 0; i < ids.size(); i++) ids.set(i, mapping.map(ids.getInt(i)));
    }
}
