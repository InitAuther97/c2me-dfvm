package com.ishland.c2me.opts.dfc.common.ir.node.hir.value;

import com.ishland.c2me.opts.dfc.common.ir.CompileFeature;
import com.ishland.c2me.opts.dfc.common.ir.GraphContext;
import com.ishland.c2me.opts.dfc.common.ir.analysis.TypeProvider;
import com.ishland.c2me.opts.dfc.common.ir.export.GraphBuilder;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.HIRNode;
import com.ishland.c2me.opts.dfc.common.ir.node.mir.value.constant.FloatConstantNode;
import com.ishland.c2me.opts.dfc.common.ir.phase.scalar.Canonicalizer;
import com.ishland.c2me.opts.dfc.common.ir.type.IrType;
import com.ishland.c2me.opts.dfc.common.ir.type.mir.FloatType;
import com.ishland.c2me.opts.dfc.common.ir.type.util.FloatUtil;
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;

/// Linearly interpolates between two f32 values: value operands are
/// `[alpha, start, end]` and the result is
/// `start + alpha * (end - start)`.
///
/// {@link #LERP_EXACT} evaluates only `start` when `alpha == 0.0F` and only
/// `end` when `alpha == 1.0F`, matching vanilla's single-point lerp sampler.
/// It can use {@link #LERP} when the alpha range excludes both endpoints.
public enum LerpNode implements HIRNode {

    LERP(false),
    LERP_EXACT(true);

    /// Whether alpha zero and one select a single operand exactly.
    private final boolean exact;

    LerpNode(boolean exact) {
        this.exact = exact;
    }

    public boolean isExact() {
        return exact;
    }

    @Override
    public void lowerToMid(IrGraph graph, int id, Canonicalizer canonicalizer) {
        // TODO: LERP_EXACT branches on alpha before evaluating either endpoint.
        // The remaining path expands into SubFPNode / MulFPNode / AddFPNode.
    }

    @Override
    public IrType initialType() {
        return FloatType.TOP;
    }

    @Override
    public IrType compute(IrGraph graph, int id, TypeProvider types, GraphContext ctx) {
        final var alpha = TypeUtil.getValueType(types, IrNode.data(graph, id, 0));
        final var start = TypeUtil.getValueType(types, IrNode.data(graph, id, 1));
        final var end = TypeUtil.getValueType(types, IrNode.data(graph, id, 2));
        if (!alpha.isDetermined() || !start.isDetermined() || !end.isDetermined()) return FloatType.TOP;
        return FloatUtil.lerp((FloatType) alpha, (FloatType) start, (FloatType) end);
    }

    @Override
    public boolean optimize(IrGraph graph, int id, Canonicalizer canonicalizer, GraphContext ctx) {
        final int start = IrNode.data(graph, id, 1);
        final int end = IrNode.data(graph, id, 2);
        if (sameValue(graph, start, end) && canCollapseEqualEndpoints(graph, id, start, canonicalizer.types(), ctx)) {
            IrNode.transferDownstream(graph.getValue(), id, start, canonicalizer);
            return true;
        }
        if (!exact) {
            return false;
        }
        final int alpha = IrNode.data(graph, id, 0);
        if (graph.getNode(alpha) instanceof FloatConstantNode(float value) && (value == 0.0f || value == 1.0f)) {
            IrNode.transferDownstream(graph.getValue(), id, value == 0.0f ? start : end, canonicalizer);
            return true;
        }
        if (maySelectEndpoint(TypeUtil.getValueType(canonicalizer.types(), alpha))) {
            return false;
        }
        graph.replaceNode(id, LERP);
        return true;
    }

    private static boolean sameValue(IrGraph graph, int first, int second) {
        if (first == second) return true;
        return graph.getNode(first) instanceof FloatConstantNode(float constant)
                && graph.getNode(second) instanceof FloatConstantNode(float constant1)
                && Float.floatToIntBits(constant) == Float.floatToIntBits(constant1);
    }

    private boolean canCollapseEqualEndpoints(IrGraph graph, int id, int start, TypeProvider types, GraphContext ctx) {
        if (ctx.isFeatureEnabled(CompileFeature.UNSAFE_MATH)) return true;
        if (!(TypeUtil.getValueType(types, IrNode.data(graph, id, 0)) instanceof FloatType alpha)
                || !alpha.isDetermined()) {
            return false;
        }
        if (exact && alpha.isConstant() && alpha.min() == 1.0f) return true;
        if (!Float.isFinite(alpha.min()) || !Float.isFinite(alpha.max())) return false;
        if (!(TypeUtil.getValueType(types, start) instanceof FloatType value)
                || !value.isDetermined()
                || !Float.isFinite(value.min()) || !Float.isFinite(value.max())) {
            return false;
        }
        // Equal finite endpoints subtract to +0. A possible -0 endpoint needs
        // a negative alpha to keep the product, and thus the final sum, negative zero.
        if (value.min() > 0.0f || value.max() < 0.0f || alpha.max() < 0.0f) return true;
        return graph.getNode(start) instanceof FloatConstantNode constant
                && Float.floatToRawIntBits(constant.constant()) == 0;
    }

    /// Whether the alpha range allows zero or one.
    private static boolean maySelectEndpoint(IrType type) {
        if (!(type instanceof FloatType alpha) || !alpha.isDetermined()) {
            return true;
        }
        return (alpha.min() <= 0.0f && alpha.max() >= 0.0f)
                || (alpha.min() <= 1.0f && alpha.max() >= 1.0f);
    }

    @Override
    public boolean isEqual(IrNode that) {
        return that == this;
    }

    @Override
    public void export(IrGraph graph, int id, GraphBuilder builder) {
    }

    @Override
    public int getCost() {
        return 3;
    }
}
