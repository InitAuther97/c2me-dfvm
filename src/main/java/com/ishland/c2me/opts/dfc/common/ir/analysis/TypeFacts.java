package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/// Graph tables use graph IDs. Bound tables hold dense node types followed
/// by one summary per call slot. Both are read through the same provider.
final class TypeFacts extends LocalAnalysis.Facts<IrType> implements TypeProvider {
    final IrType[] values;
    private final List<IntegerType> volume;

    TypeFacts(IrType[] values) {
        this(null, values, List.of());
    }

    TypeFacts(Kernel kernel, KernelTypeContext binding) {
        this(kernel, new IrType[kernel.nodes().size() + kernel.calls().size()], binding.volume());
    }

    private TypeFacts(@Nullable Kernel kernel, IrType[] values, List<IntegerType> volume) {
        super(kernel);
        this.values = values;
        this.volume = volume;
    }

    TypeFacts remap(Kernel kernel) {
        return new TypeFacts(kernel, values, volume);
    }

    @Override
    IrType get(int id) {
        return values[index(id)];
    }

    @Override
    void set(int id, IrType type) {
        values[index(id)] = type;
    }

    @Override
    public IrType getType(int id) {
        final IrType type = get(id);
        return kernel == null ? type : Objects.requireNonNull(type, "Unresolved kernel value");
    }

    @Override
    public IntegerType volumeComponent(int component) {
        return kernel == null ? TypeProvider.super.volumeComponent(component) : volume.get(component);
    }

    private int summaryIndex(int invocation, int slot) {
        if (kernel == null) throw new IllegalStateException("Call summaries require a kernel");
        return kernel.nodes().size() + kernel.callIndex(invocation, slot);
    }

    @Override
    public IrType callResult(IrGraph graph, int invocation, int slot) {
        if (kernel == null) return TypeProvider.super.callResult(graph, invocation, slot);
        return Objects.requireNonNull(values[summaryIndex(invocation, slot)], "Unresolved call result");
    }

    void receive(CallSite site, IrType summary) {
        values[summaryIndex(site.invocation(), site.slot())] = summary;
    }
}
