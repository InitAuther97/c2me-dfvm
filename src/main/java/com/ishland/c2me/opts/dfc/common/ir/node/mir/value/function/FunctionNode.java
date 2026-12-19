package com.ishland.c2me.opts.dfc.common.ir.node.mir.value.function;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.MIRNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.FormalType;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

import java.util.Objects;

/// The descriptor of a function: declares the function's name and the
/// assumed return value type (FormalType.TOP by default), used as this
/// node's initial type. The actual
/// return type follows the value fed into the associated return node.
/// Association operands are [constantPool, return]. The descriptor owns
/// the entry and arguments through outgoing associations.
public record FunctionNode(
        String name,
        IrType returnType
) implements MIRNode {

    public static final int RESULT_SLOT = 1;

    public FunctionNode(String name) {
        this(name, FormalType.TOP);
    }

    @Override
    public IrType initialType() {
        return returnType;
    }

    @Override
    public IrType compute(IrGraph graph, int id, TypeProvider types, GraphContext ctx) {
        final var links = graph.getAssociation().getOperands(id);
        if (links.size() <= RESULT_SLOT) return null;
        final int ret = links.getInt(RESULT_SLOT);
        final var returned = graph.getValue().getOperands(ret);
        if (returned.isEmpty()) return returnType;
        return TypeUtil.getValueType(types, returned.getInt(0));
    }

    @Override
    public boolean optimize(IrGraph graph, int id, Canonicalizer canonicalizer, GraphContext ctx) {
        return false;
    }

    @Override
    public boolean isEqual(IrNode that) {
        return that instanceof FunctionNode(String n, IrType t) && Objects.equals(name, n) && Objects.equals(returnType, t);
    }

    @Override
    public int hash() {
        return hashCode();
    }

    @Override
    public void export(IrGraph graph, int id, GraphBuilder builder) {
    }

    @Override
    public int getCost() {
        return 0;
    }
}
