package com.ishland.c2me.opts.dfc.common.ir.node.mir.cfg;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.BranchType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.ControlType;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;

/// Starts one arm of an {@link IfBranchNode}. Its only control operand is
/// that IfBranchNode, occupying usage slot 0 for {@link #TRUE} and slot 1
/// for {@link #FALSE}.
public enum BranchBeginNode implements BeginBlockNode {
    TRUE((byte) 0b01), FALSE((byte) 0b10);

    private final byte bit;

    BranchBeginNode(byte bit) {
        this.bit = bit;
    }

    public byte getBit() {
        return bit;
    }

    @Override
    public IrType initialType() {
        return ControlType.CONTROL;
    }

    @Override
    public IrType compute(IrGraph graph, int id, TypeProvider types, GraphContext ctx) {
        final int node = IrNode.control(graph, id);
        final var type = (BranchType) types.getType(node);
        return (type.getBranch() & this.bit) == 0 ? ControlType.DEAD_CONTROL : ControlType.CONTROL;
    }

    @Override
    public boolean optimize(IrGraph graph, int id, Canonicalizer canonicalizer, GraphContext ctx) {
        // IfBegin is only a marker node, nothing we need to do
        // The update is propagated to If when we're eliminated
        return false;
    }

    @Override
    public void export(IrGraph graph, int id, GraphBuilder builder) {

    }
}
