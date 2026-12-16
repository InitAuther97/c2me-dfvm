package com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator;

import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.DoubleConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.FloatConstantNode;
import com.ishland.c2me.opts.dfc.common.util.Logging;

public interface FPCommonOp extends CommonOp {
    // Only a proven constant result can trigger this diagnostic. Range endpoints
    // may produce NaN without proving that any actual input does.
    default int foldedConstant(IrGraph graph, int id, float value) {
        if (Float.isNaN(value)) {
            logNaN(id);
            value = 0.0F;
        }
        return graph.addNode(new FloatConstantNode(value));
    }

    default int foldedConstant(IrGraph graph, int id, double value) {
        if (Double.isNaN(value)) {
            logNaN(id);
            value = 0.0;
        }
        return graph.addNode(new DoubleConstantNode(value));
    }

    private void logNaN(int id) {
        Logging.logger().error("Constant folding {} node {} produced NaN. Folding result to zero.", this, id);
    }
}
