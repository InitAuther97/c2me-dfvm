package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;

import java.util.List;
import java.util.Objects;

/// Read-only view of a type solver's dense node types and call summaries.
/// Both orders survive compression, so only the ID lookup has to change.
final class KernelTypes implements TypeProvider {
    private final Kernel kernel;
    private final IrType[] values;
    private final List<IntegerType> volume;

    KernelTypes(Kernel kernel, IrType[] values, List<IntegerType> volume) {
        this.kernel = kernel;
        this.values = values;
        this.volume = volume;
    }

    KernelTypes remap(Kernel kernel) {
        return new KernelTypes(kernel, values, volume);
    }

    @Override
    public IrType getType(int id) {
        return Objects.requireNonNull(values[kernel.checkedIndex(id)], "Unresolved kernel value");
    }

    @Override
    public IntegerType volumeComponent(int component) {
        return volume.get(component);
    }

    int summaryIndex(int invocation, int slot) {
        return kernel.nodes().size() + kernel.callIndex(invocation, slot);
    }

    @Override
    public IrType callResult(IrGraph graph, int invocation, int slot) {
        return Objects.requireNonNull(values[summaryIndex(invocation, slot)], "Unresolved call result");
    }
}
