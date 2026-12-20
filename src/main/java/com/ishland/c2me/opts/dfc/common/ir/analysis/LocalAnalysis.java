package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelArgumentNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import com.ishland.c2me.opts.dfc.common.ir.stamp.ForeignKernelStamp;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// Forward value analysis for a graph or one kernel. S is the fact for one
/// value, including a kernel's return value. F controls its storage layout.
/// The scheduler decides when to evaluate a value and commit the result.
abstract class LocalAnalysis<K extends LocalAnalysis.Binding<S>, S, F extends LocalAnalysis.Facts<S>> {
    interface Binding<S> {
        int descriptor();
        List<S> arguments();
        void validateArgument(KernelNode declaration, int slot);
    }

    /// Clients always address facts by graph ID. Bound tables use compact
    /// positions from the kernel dependency index, preserved by compression.
    abstract static class Facts<S> {
        final @Nullable Kernel kernel;

        Facts(@Nullable Kernel kernel) {
            this.kernel = kernel;
        }

        final int index(int id) {
            return kernel == null ? id : kernel.checkedIndex(id);
        }

        abstract S get(int id);
        abstract void set(int id, S value);
    }

    final IrGraph graph;

    LocalAnalysis(IrGraph graph) {
        this.graph = graph;
    }

    abstract K entry(Kernel kernel);
    abstract F allocate(Kernel kernel, K binding);

    /// A formal may have several argument nodes before GVN or none after DCE.
    final F initialize(Kernel kernel, K binding) {
        final var arguments = binding.arguments();
        if (kernel.descriptor() != binding.descriptor() || arguments.size() != kernel.declaration().parameterTypes().size()) {
            throw new IllegalArgumentException("Invalid binding for kernel " + kernel.descriptor());
        }
        final F facts = allocate(kernel, binding);
        for (int slot = 0; slot < arguments.size(); slot++) {
            binding.validateArgument(kernel.declaration(), slot);
            final S argument = arguments.get(slot);
            for (int id : kernel.arguments(slot)) facts.set(id, argument);
        }
        return facts;
    }

    abstract S evaluate(F facts, int id);

    /// A HIR solve commits each transfer once. Bound formals already have
    /// their values. Graph-wide queries still evaluate the declaration.
    final void evaluateAndStore(F facts, int id) {
        if (facts.kernel != null && graph.getNode(id) instanceof KernelArgumentNode) return;
        facts.set(id, evaluate(facts, id));
    }

    /// Return false when the call can be evaluated without child summaries.
    abstract boolean prepareCall(F facts, int id);
    abstract K bind(F facts, CallSite site, Kernel target);
    abstract void receive(F facts, CallSite site, S summary);
    abstract S foreign(ForeignKernelStamp stamp, K binding);

    final S summary(Kernel kernel, K binding, F facts) {
        final var stamp = kernel.declaration().foreign();
        return stamp == null ? facts.get(kernel.root()) : foreign(stamp, binding);
    }
}
