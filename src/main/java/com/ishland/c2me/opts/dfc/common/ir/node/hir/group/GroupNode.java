package com.ishland.c2me.opts.dfc.common.ir.node.hir.group;

import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import com.ishland.c2me.opts.dfc.common.ir.node.IrNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.MarkerHIRNode;
import com.ishland.c2me.opts.dfc.common.ir.node.hir.kernel.KernelNode;

/// Identity boundary for related kernels. Distinct graph positions never
/// merge under GVN, even when they use the same enum instance.
public enum GroupNode implements MarkerHIRNode {
    TAG;

    /// Returns the exported descriptor id in this group, or -1 if absent.
    public static int findExport(IrGraph graph, int group, String exportId) {
        if (!(graph.getNode(group) instanceof GroupNode)) {
            throw new IllegalArgumentException("Expected a kernel group at " + group);
        }
        for (int id : graph.getAssociation().getUsages(group)) {
            if (graph.getNode(id) instanceof KernelNode kernel && exportId.equals(kernel.exportId())) {
                return id;
            }
        }
        return -1;
    }

    @Override
    public boolean isEqual(IrNode that) {
        return false;
    }
}
