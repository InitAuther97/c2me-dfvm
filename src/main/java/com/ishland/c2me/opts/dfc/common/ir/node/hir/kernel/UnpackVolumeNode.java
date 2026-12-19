package com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.MarkerHIRNode;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.IntegerType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

/// Extracts one i32 component from its single volume value operand.
/// The enum order matches the component order of {@link PackedVolumeNode}.
public enum UnpackVolumeNode implements MarkerHIRNode {

    ORIGIN_X, ORIGIN_Y, ORIGIN_Z,
    SIZE_X, SIZE_Y, SIZE_Z,
    STRIDE_X, STRIDE_Y, STRIDE_Z;

    @Override
    public IrType initialType() {
        return IntegerType.BOT;
    }

    @Override
    public IrType compute(IrGraph graph, int id, TypeProvider types, GraphContext ctx) {
        final int volume = IrNode.data(graph, id, 0);
        if (graph.getNode(volume) == PackedVolumeNode.PACK) {
            final IrType type = TypeUtil.getValueType(types, IrNode.data(graph, volume, ordinal()));
            if (type instanceof IntegerType) return type;
        }
        return types.volumeComponent(ordinal());
    }
}
