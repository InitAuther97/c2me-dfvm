package com.ishland.c2me.opts.dfc.common.ir.phase.hir;

import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.InterpolatedNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelInvokeNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.UnpackVolumeNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.value.LerpNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.FloatConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.IntConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.AddINode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.DivFPNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.FPConvertNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.ModINode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.operator.SubINode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;

/// Expands interpolation within HIR, after analyses that need the compact
/// operation and before {@link HighTierLowering}. The X/Y/Z lerp order can
/// round differently from Vanilla's repeated f32 additions along Y.
public final class InterpolationExpansionPhase extends HIRCanonicalizationPhase {
    private final IrGraph graph;

    public InterpolationExpansionPhase(GraphContext ctx) {
        super(ctx);
        this.graph = ctx.getIrGraph();
    }

    @Override
    public void run() {
        final int size = graph.nodes().size();
        for (int id = 0; id < size; id++) {
            final var state = graph.get(id);
            if (state != null && state.node() instanceof InterpolatedNode interpolated) {
                expand(id, interpolated);
            }
        }
        canonicalize();
    }

    private void expand(int id, InterpolatedNode interpolated) {
        final var args = graph.getValue().getOperands(id);
        final var expansion = new Expansion(graph, canonicalizer, IrNode.memory(graph, id, 0), args.getInt(0));
        final Axis x = expansion.axis(args.getInt(1), UnpackVolumeNode.ORIGIN_X, interpolated.cellSizeXz());
        final Axis y = expansion.axis(args.getInt(2), UnpackVolumeNode.ORIGIN_Y, interpolated.cellSizeY());
        final Axis z = expansion.axis(args.getInt(3), UnpackVolumeNode.ORIGIN_Z, interpolated.cellSizeXz());
        final int lower = expansion.plane(x, y, z.lower());
        final int upper = expansion.plane(x, y, z.upper());
        final int result = expansion.add(LerpNode.LERP, z.alpha(), lower, upper);
        IrNode.transferDownstream(graph.getValue(), id, result, canonicalizer);
        canonicalizer.addToWorkQueue(id);
    }

    private record Axis(int lower, int upper, int alpha) {
    }

    private record Expansion(IrGraph graph, Canonicalizer canonicalizer, int callee, int volume) {
        private Axis axis(int position, UnpackVolumeNode component, int cellSize) {
            final int origin = IrNode.data(graph, volume, component.ordinal());
            final int size = add(new IntConstantNode(cellSize));
            final int inCell = add(ModINode.MOD_FLOOR, position, size);
            final int lower = add(SubINode.SUB_I, add(SubINode.SUB_I, position, inCell), origin);
            final int upper = add(AddINode.ADD_I, lower, size);
            final int alpha = add(DivFPNode.DIV_F, add(FPConvertNode.I2F, inCell), add(new FloatConstantNode(cellSize)));
            return new Axis(lower, upper, alpha);
        }

        private int plane(Axis x, Axis y, int z) {
            final int lower = add(LerpNode.LERP, x.alpha(), corner(x.lower(), y.lower(), z), corner(x.upper(), y.lower(), z));
            final int upper = add(LerpNode.LERP, x.alpha(), corner(x.lower(), y.upper(), z), corner(x.upper(), y.upper(), z));
            return add(LerpNode.LERP, y.alpha(), lower, upper);
        }

        private int corner(int x, int y, int z) {
            final int invoke = add(KernelInvokeNode.INVOKE, volume, x, y, z);
            graph.getMemory().appendEdge(callee, invoke);
            return invoke;
        }

        private int add(IrNode node, int... operands) {
            final int id = graph.addNode(node);
            for (int operand : operands) graph.getValue().appendEdge(operand, id);
            canonicalizer.addToWorkQueue(id);
            return id;
        }
    }
}
