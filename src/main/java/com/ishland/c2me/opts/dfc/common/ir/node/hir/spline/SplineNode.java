package com.ishland.c2me.opts.dfc.common.ir.node.hir.spline;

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
import com.ishland.c2me.opts.dfc.common.ir.type.util.TypeUtil;
import com.ishland.c2me.opts.dfc.common.util.Immutable;

import java.util.Arrays;

/// Value operand 0 is the coordinate. Each NaN in values consumes the next
/// f32 value operand in knot order, even when two knots share a child.
/// The marker is table metadata and never participates in arithmetic.
///
/// The contents of `derivatives`, `locations`, and `values` are immutable
/// after construction. The accessors and [#withFeatures(int)] share these arrays.
/// Writing through any reference would invalidate the node's equality and hash.
///
/// Each bit in `features` records an independent guarantee about the table.
public record SplineNode(
        float @Immutable [] derivatives,
        float @Immutable [] locations,
        float @Immutable [] values,
        int features
) implements HIRNode {

    /// All knot values are inline constants.
    public static final int CONSTANT_TABLE = 1;
    /// A positive stride reproduces every location exactly in f32.
    public static final int UNIFORM_TABLE = 1 << 1;
    /// Every knot derivative is zero.
    public static final int ZERO_DERIVATIVES = 1 << 2;

    public SplineNode(float @Immutable [] derivatives, float @Immutable [] locations, float @Immutable [] values) {
        this(derivatives, locations, values, 0);
    }

    public SplineNode {
        if (values.length == 0 || derivatives.length != values.length || locations.length != values.length) {
            throw new IllegalArgumentException("Spline knot arrays must have the same nonzero length");
        }
        if ((features & ~(CONSTANT_TABLE | UNIFORM_TABLE | ZERO_DERIVATIVES)) != 0) {
            throw new IllegalArgumentException("Unknown spline features: " + features);
        }
        if ((features & UNIFORM_TABLE) != 0 && !hasUniformLocations(locations)) {
            throw new IllegalArgumentException("A uniform spline table requires evenly spaced locations");
        }
        for (int i = 0; i < values.length; i++) {
            if (Float.isNaN(derivatives[i]) || Float.isNaN(locations[i])) {
                throw new IllegalArgumentException("NaN is reserved for child values");
            }
            if ((features & CONSTANT_TABLE) != 0 && Float.isNaN(values[i])) {
                throw new IllegalArgumentException("A constant spline table cannot have children");
            }
            if ((features & ZERO_DERIVATIVES) != 0 && derivatives[i] != 0.0f) {
                throw new IllegalArgumentException("Expected zero spline derivatives");
            }
        }
    }

    public int size() {
        return values.length;
    }

    public float derivative(int index) {
        return derivatives[index];
    }

    public float location(int index) {
        return locations[index];
    }

    public float value(int index) {
        return values[index];
    }

    public boolean hasChild(int index) {
        return Float.isNaN(values[index]);
    }

    /// Returns true when every bit in `mask` is set.
    public boolean hasFeatures(int mask) {
        return (features & mask) == mask;
    }

    public SplineNode withFeatures(int features) {
        return features == this.features ? this : new SplineNode(derivatives, locations, values, features);
    }

    public boolean hasUniformLocations() {
        return hasUniformLocations(locations);
    }

    private static boolean hasUniformLocations(float[] locations) {
        if (locations.length < 2) return false;
        final float origin = locations[0];
        final float step = locations[1] - origin;
        if (!(step > 0.0f) || !Float.isFinite(step)) return false;
        for (int i = 1; i < locations.length; i++) {
            if (Float.floatToIntBits(locations[i] - locations[i - 1]) != Float.floatToIntBits(step)
                    || Float.floatToIntBits(origin + i * step) != Float.floatToIntBits(locations[i])) {
                return false;
            }
        }
        return true;
    }

    /// The caller duplicates the corresponding child edges for marked endpoints.
    public SplineNode extend(boolean left, float min, boolean right, float max) {
        final int start = left ? 1 : 0;
        final int count = start + size() + (right ? 1 : 0);
        final float[] newDerivatives = new float[count];
        final float[] newLocations = new float[count];
        final float[] newValues = new float[count];
        System.arraycopy(derivatives, 0, newDerivatives, start, size());
        System.arraycopy(locations, 0, newLocations, start, size());
        System.arraycopy(values, 0, newValues, start, size());
        if (left) {
            newLocations[0] = min;
            newValues[0] = values[0];
        }
        if (right) {
            newLocations[count - 1] = max;
            newValues[count - 1] = values[size() - 1];
        }
        return new SplineNode(newDerivatives, newLocations, newValues, features & ~UNIFORM_TABLE);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof SplineNode that && features == that.features
                && Arrays.equals(derivatives, that.derivatives)
                && Arrays.equals(locations, that.locations)
                && Arrays.equals(values, that.values);
    }

    @Override
    public int hashCode() {
        int hash = 31 * features + Arrays.hashCode(derivatives);
        hash = 31 * hash + Arrays.hashCode(locations);
        return 31 * hash + Arrays.hashCode(values);
    }

    @Override
    public boolean isEqual(IrNode that) {
        return equals(that);
    }

    @Override
    public int hash() {
        return hashCode();
    }

    @Override
    public void lowerToMid(IrGraph graph, int id, Canonicalizer canonicalizer) {

    }

    @Override
    public IrType initialType() {
        return FloatType.TOP;
    }

    /// Mirrors Vanilla's Spline.Implementation.getRange() in one pass over the knots.
    @Override
    public IrType compute(IrGraph graph, int id, TypeProvider types, GraphContext ctx) {
        final var operands = graph.getValue().getOperands(id);
        if (!(TypeUtil.getValueType(types, operands.getInt(0)) instanceof FloatType coordinate)
                || !coordinate.isDetermined()) return FloatType.TOP;

        int slot = 1;
        float prevMin = values[0], prevMax = values[0];
        if (hasChild(0)) {
            if (!(TypeUtil.getValueType(types, operands.getInt(slot++)) instanceof FloatType child)
                    || !child.isDetermined()) return FloatType.TOP;
            prevMin = child.min();
            prevMax = child.max();
        }

        // Extrapolate from the original knot bounds, even when both ends share one knot.
        float min = prevMin, max = prevMax;
        if (derivatives[0] != 0.0f && coordinate.min() < locations[0]) {
            final float delta = derivatives[0] * (coordinate.min() - locations[0]);
            min = Math.min(min, prevMin + delta);
            max = Math.max(max, prevMax + delta);
        }

        final int last = size() - 1;
        for (int i = 1; i <= last; i++) {
            float knotMin = values[i], knotMax = values[i];
            if (hasChild(i)) {
                if (!(TypeUtil.getValueType(types, operands.getInt(slot++)) instanceof FloatType child)
                        || !child.isDetermined()) return FloatType.TOP;
                knotMin = child.min();
                knotMax = child.max();
            }
            min = Math.min(min, knotMin);
            max = Math.max(max, knotMax);

            // The Hermite correction is weighted by t * (1 - t), at most 1/4.
            if (derivatives[i - 1] != 0.0f || derivatives[i] != 0.0f) {
                final float width = locations[i] - locations[i - 1];
                final float left = derivatives[i - 1] * width;
                final float right = derivatives[i] * width;
                final float minCorrection = Math.min(left - knotMax + prevMin, -right + knotMin - prevMax);
                final float maxCorrection = Math.max(left - knotMin + prevMax, -right + knotMax - prevMin);
                min = Math.min(min, Math.min(prevMin, knotMin) + 0.25f * minCorrection);
                max = Math.max(max, Math.max(prevMax, knotMax) + 0.25f * maxCorrection);
            }
            prevMin = knotMin;
            prevMax = knotMax;
        }

        if (derivatives[last] != 0.0f && coordinate.max() > locations[last]) {
            final float delta = derivatives[last] * (coordinate.max() - locations[last]);
            min = Math.min(min, prevMin + delta);
            max = Math.max(max, prevMax + delta);
        }
        return min <= max ? FloatType.range(min, max) : FloatType.ALL;
    }

    @Override
    public boolean optimize(IrGraph graph, int id, Canonicalizer canonicalizer, GraphContext ctx) {
        final var value = graph.getValue();
        final var operands = value.getOperands(id);
        if (operands.size() == 1) return false;

        // A child may have simplified to a literal since the table was built.
        float[] folded = null;
        boolean hasChildren = false;
        int slot = 1;
        for (int i = 0; i < size(); i++) {
            if (!hasChild(i)) continue;
            if (graph.getNode(operands.getInt(slot++)) instanceof FloatConstantNode(float literal)) {
                if (folded == null) folded = values.clone();
                folded[i] = literal;
            } else {
                hasChildren = true;
            }
        }
        if (folded == null) return false;

        final int foldedFeatures = hasChildren ? features : features | CONSTANT_TABLE;
        final int replacement = graph.addNode(
                new SplineNode(derivatives, locations, folded, foldedFeatures));
        value.appendEdge(operands.getInt(0), replacement);
        for (int i = 1; i < operands.size(); i++) {
            final int child = operands.getInt(i);
            if (!(graph.getNode(child) instanceof FloatConstantNode)) value.appendEdge(child, replacement);
        }
        IrNode.transferDownstream(value, id, replacement, canonicalizer);
        return true;
    }

    @Override
    public void export(IrGraph graph, int id, GraphBuilder builder) {

    }

    @Override
    public int getCost() {
        return 0;
    }
}
