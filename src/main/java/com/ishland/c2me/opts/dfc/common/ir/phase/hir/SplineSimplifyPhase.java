package com.ishland.c2me.opts.dfc.common.ir.phase.hir;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.graph.value.GraphUtil;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.spline.SplineNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.FloatConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.AddFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.MulFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.SubFPNode;

/// Reduce single knots to linear extensions and flat two-knot splines to their shared value.
public class SplineSimplifyPhase extends HIRCanonicalizationPhase {

    private final GraphContext ctx;

    public SplineSimplifyPhase(GraphContext ctx) {
        super(ctx);
        this.ctx = ctx;
    }

    @Override
    public void run() {
        final IrGraph graph = ctx.getIrGraph();
        final int size = graph.nodes().size();
        for (int id = 0; id < size; id++) {
            if (graph.get(id) == null || !(graph.getNode(id) instanceof SplineNode spline)) continue;
            if (spline.size() == 1) {
                rewriteSinglePoint(graph, id, spline);
            } else if (spline.size() == 2 && spline.derivative(0) == 0.0f && spline.derivative(1) == 0.0f) {
                rewriteSameValuePair(graph, id, spline);
            }
        }
        canonicalize();
    }

    private void rewriteSinglePoint(IrGraph graph, int id, SplineNode spline) {
        final int endpoint = spline.hasChild(0) ? IrNode.data(graph, id, 1)
                : graph.addNode(new FloatConstantNode(spline.value(0)));
        if (spline.derivative(0) == 0.0f) {
            transfer(graph, id, endpoint);
            return;
        }

        final var value = graph.getValue();
        final int location = graph.addNode(new FloatConstantNode(spline.location(0)));
        final int sub = graph.addNode(SubFPNode.SUB_F);
        value.appendEdge(IrNode.data(graph, id, 0), sub);
        value.appendEdge(location, sub);

        final int derivative = graph.addNode(new FloatConstantNode(spline.derivative(0)));
        final int mul = graph.addNode(MulFPNode.MUL_F);
        value.appendEdge(derivative, mul);
        value.appendEdge(sub, mul);

        final int add = graph.addNode(AddFPNode.ADD_F);
        value.appendEdge(endpoint, add);
        value.appendEdge(mul, add);

        enqueue(location);
        enqueue(sub);
        enqueue(derivative);
        enqueue(mul);
        transfer(graph, id, add);
    }

    private void rewriteSameValuePair(IrGraph graph, int id, SplineNode spline) {
        final var operands = graph.getValue().getOperands(id);
        if (operands.size() == 1) {
            if (spline.value(0) == spline.value(1)) {
                transfer(graph, id, graph.addNode(new FloatConstantNode(spline.value(0))));
            }
            return;
        }

        final int child = operands.getInt(1);
        if (operands.size() == 3 && child == operands.getInt(2)) {
            transfer(graph, id, child);
            return;
        }
        // A child simplified earlier in this pass may already be a literal.
        if (!(graph.getNode(child) instanceof FloatConstantNode(float literal))) return;
        if (operands.size() == 2) {
            if (literal == spline.value(spline.hasChild(0) ? 1 : 0)) transfer(graph, id, child);
        } else if (graph.getNode(operands.getInt(2)) instanceof FloatConstantNode(float other) && literal == other) {
            transfer(graph, id, child);
        }
    }

    private void transfer(IrGraph graph, int id, int replacement) {
        final var value = graph.getValue();
        final var usages = value.getUsages(id);
        while (!usages.isEmpty()) {
            final int downstream = GraphUtil.getLast(usages);
            enqueue(downstream);
            value.replaceEdge(downstream, id, replacement);
        }
        enqueue(replacement);
        enqueue(id);
    }
}
