package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;
import com.ishland.c2me.opts.dfc.common.ir.graph.NodeIdMapping;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.FindFirstNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;
import it.unimi.dsi.fastutil.ints.IntImmutableList;
import it.unimi.dsi.fastutil.ints.IntList;

import java.util.function.IntUnaryOperator;

/// Axis masks for the ordered parameters of a single kernel. Uniform
/// parameters, including the packed volume, always have mask zero.
public record KernelUniformityContext(int descriptor, IntList arguments)
        implements InterproceduralAnalysis.Context<KernelUniformityContext>, LocalAnalysis.Binding<Integer> {
    public KernelUniformityContext {
        if (!(arguments instanceof IntImmutableList)) arguments = new IntImmutableList(arguments);
        for (int mask : arguments) {
            if ((mask & ~UniformityAnalysis.ALL_AXES) != 0) throw new IllegalArgumentException("Invalid axis mask " + mask);
        }
    }

    public static KernelUniformityContext of(Kernel kernel, IntUnaryOperator argumentAxes) {
        final var declaration = kernel.declaration();
        final int[] masks = new int[declaration.parameterTypes().size()];
        for (int slot = declaration.uniformArgumentCount(); slot < masks.length; slot++) {
            masks[slot] = argumentAxes.applyAsInt(slot);
        }
        return new KernelUniformityContext(kernel.descriptor(), new IntImmutableList(masks));
    }

    @Override
    public void validateArgument(KernelNode declaration, int slot) {
        if (slot < declaration.uniformArgumentCount() && arguments.getInt(slot) != 0) {
            throw new IllegalArgumentException("Varying uniform argument " + slot);
        }
    }

    static KernelUniformityContext bind(Kernel target, IrNode operation, IntList operands, IntUnaryOperator axes, int localAxes) {
        final var declaration = target.declaration();
        final int[] masks = new int[declaration.parameterTypes().size()];
        for (int i = 0; i < operands.size(); i++) {
            final int slot = CallSite.parameterSlot(operation, i);
            // Verification also queries this analysis before checking arity.
            if (slot >= declaration.uniformArgumentCount() && slot < masks.length) {
                masks[slot] = axes.applyAsInt(operands.getInt(i));
            }
        }
        if (operation instanceof FindFirstNode search) {
            // A descending scan starts at the line's upper bound. The probe
            // can inherit those axes but contributes no new outer axis.
            final int probe = 1 + search.ordinal();
            if (probe >= declaration.uniformArgumentCount() && probe < masks.length) masks[probe] = localAxes;
        }
        return new KernelUniformityContext(target.descriptor(), new IntImmutableList(masks));
    }

    @Override
    public KernelUniformityContext remap(NodeIdMapping mapping) {
        return new KernelUniformityContext(mapping.map(descriptor), arguments);
    }
}
