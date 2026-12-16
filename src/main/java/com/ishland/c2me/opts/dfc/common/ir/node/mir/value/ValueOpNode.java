package com.ishland.c2me.opts.dfc.common.ir.node.mir.value;

import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.MIRNode;
import com.ishland.c2me.opts.dfc.common.ir.type.FormalType;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;
import com.ishland.c2me.opts.dfc.common.util.Logging;

/// A ValueOpNode represents a value that can be computed.
/// The computation is bound to its upstream cfg nodes.
/// A node can have multiple cfg nodes, which means they
/// may be emitted multiple times.
public interface ValueOpNode extends MIRNode {
    static IrType verifyValue(IrType type) {
        type = TypeUtil.getValueType(type);
        if (type == FormalType.BOT) {
            final var error = new IllegalStateException("ValueNode produces FormalType.BOT");
            Logging.logger().error("ValueNode produces FormalType.BOT! Please check the IR graph.", error);
            throw error;
        }
        if (!type.isDetermined()) {
            final var error = new IllegalStateException("ValueNode produces non-determined type");
            Logging.logger().error("ValueNode produces non-determined type! Please check the IR graph.", error);
            throw error;
        }
        return type;
    }

    @Override
    default boolean isEqual(IrNode that) {
        return that == this;
    }

    default boolean isPure(IrGraph graph, int id) {
        return true;
    }
}
