package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.graph.AssociationKind;
import com.ishland.c2me.opts.dfc.common.ir.graph.EdgeAccessor;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.graph.PostOrderCollector;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.FindFirstNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.InterpolatedNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.IntervalSelectNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelArgumentNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelInvokeNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntImmutableList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/// Call DAG of a complete HIR graph. Each reachable invocation belongs to
/// its caller's body. A shared expression can belong to several bodies.
public final class KernelDependencyAnalysis implements Analysis<KernelDependencyAnalysis> {

    /// The association slot distinguishes repeated references to one callee.
    public record CallSite(int caller, int invocation, int slot, int callee) {
        public static boolean isCall(IrNode node) {
            return node instanceof KernelInvokeNode || node instanceof InterpolatedNode
                    || node instanceof IntervalSelectNode || node instanceof FindFirstNode;
        }

        /// A negative slot denotes an input consumed by the caller itself.
        /// Search synthesizes the missing offset from the bounds and step.
        public static int parameterSlot(IrNode node, int operand) {
            if (node instanceof IntervalSelectNode) return operand - 1;
            if (node instanceof FindFirstNode search && operand != FindFirstNode.VOLUME_SLOT) {
                if (operand < FindFirstNode.FIRST_OFFSET_SLOT) return -1;
                final int offset = operand - FindFirstNode.FIRST_OFFSET_SLOT;
                return offset < search.ordinal() ? offset + 1 : offset + 2;
            }
            return operand;
        }

        CallSite remap(NodeIdMapping mapping) {
            return new CallSite(mapping.map(caller), mapping.map(invocation), slot, mapping.map(callee));
        }
    }

    public static final class Kernel {
        private final int descriptor;
        private final KernelNode declaration;
        private final int group;
        private final int root;
        private final List<IntList> arguments;
        private final IntList nodes;
        private final Int2IntOpenHashMap indices;
        private final List<CallSite> calls;
        private final Int2ObjectOpenHashMap<CallRange> sites = new Int2ObjectOpenHashMap<>();

        /// Slots for one invocation are contiguous in the kernel's call list.
        private record CallRange(int first, List<CallSite> slots) {
        }

        private Kernel(int descriptor, KernelNode declaration, int group, int root,
                       List<IntList> arguments, IntList nodes, List<CallSite> calls) {
            this.descriptor = descriptor;
            this.declaration = declaration;
            this.group = group;
            this.root = root;
            this.arguments = arguments;
            this.nodes = nodes;
            this.calls = calls;
            indices = new Int2IntOpenHashMap(nodes.size());
            indices.defaultReturnValue(-1);
            for (int i = 0; i < nodes.size(); i++) indices.put(nodes.getInt(i), i);
            for (int first = 0; first < calls.size();) {
                final int id = calls.get(first).invocation();
                int end = first + 1;
                while (end < calls.size() && calls.get(end).invocation() == id) end++;
                sites.put(id, new CallRange(first, calls.subList(first, end)));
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
            return arguments.get(slot);
        }

        /// Local definitions precede their users. Includes owned arguments
        /// even if the result does not use them.
        public IntList nodes() {
            return nodes;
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
            return calls;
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

        Kernel remap(NodeIdMapping mapping) {
            return new Kernel(mapping.map(descriptor), declaration, mapping.map(group),
                    root < 0 ? -1 : mapping.map(root),
                    arguments.stream().map(ids -> translate(ids, mapping)).toList(),
                    translate(nodes, mapping), calls.stream().map(site -> site.remap(mapping)).toList());
        }
    }

    private final Int2ObjectOpenHashMap<Kernel> kernels;
    private final Int2ObjectOpenHashMap<List<CallSite>> callers = new Int2ObjectOpenHashMap<>();
    private final IntList descriptors;
    private final IntList order;
    private final IntList entries;

    private KernelDependencyAnalysis(Int2ObjectOpenHashMap<Kernel> kernels, IntList descriptors, @Nullable IntList previousOrder) {
        this.kernels = kernels;
        this.descriptors = descriptors;
        for (int id : descriptors) {
            for (CallSite site : kernel(id).calls()) {
                callers.computeIfAbsent(site.callee(), ignored -> new ArrayList<>()).add(site);
            }
        }
        freezeSites(callers);
        final IntArrayList entries = new IntArrayList();
        for (int id : descriptors) {
            final KernelNode node = kernel(id).declaration();
            if (!node.isForeign() && (node.exportId() != null || callers(id).isEmpty())) entries.add(id);
        }
        this.entries = new IntImmutableList(entries);
        this.order = previousOrder != null ? previousOrder : topologicalOrder(descriptors);
    }

    private static void freezeSites(Int2ObjectOpenHashMap<List<CallSite>> index) {
        final var entries = index.int2ObjectEntrySet().fastIterator();
        while (entries.hasNext()) {
            final var entry = entries.next();
            entry.setValue(List.copyOf(entry.getValue()));
        }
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
        return new KernelDependencyAnalysis(kernels, descriptors, null);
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
        return new Kernel(descriptor, declaration, group, root,
                formals.stream().<IntList>map(IntImmutableList::new).toList(),
                new IntImmutableList(nodes), List.copyOf(calls));
    }

    private IntList topologicalOrder(IntList descriptors) {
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
        return new IntImmutableList(ready);
    }

    public Kernel kernel(int descriptor) {
        final Kernel kernel = kernels.get(descriptor);
        if (kernel == null) throw new IllegalArgumentException("Unknown kernel " + descriptor);
        return kernel;
    }

    public List<CallSite> callers(int descriptor) {
        return callers.getOrDefault(descriptor, List.of());
    }

    /// Exported bodies and anonymous bodies without incoming calls.
    public IntList entries() {
        return entries;
    }

    /// Iterate backwards to visit callees first.
    public IntList callerFirst() {
        return order;
    }

    @Override
    public boolean invalidatedBy(AnalysisChanges changes) {
        return changes.edited;
    }

    @Override
    public KernelDependencyAnalysis remap(NodeIdMapping mapping) {
        final var compact = new Int2ObjectOpenHashMap<Kernel>();
        for (int id : order) compact.put(mapping.map(id), kernel(id).remap(mapping));
        return new KernelDependencyAnalysis(compact, translate(descriptors, mapping), translate(order, mapping));
    }

    private static IntList translate(IntList source, NodeIdMapping mapping) {
        final int[] ids = source.toIntArray();
        for (int i = 0; i < ids.length; i++) ids[i] = mapping.map(ids[i]);
        return new IntImmutableList(ids);
    }
}
