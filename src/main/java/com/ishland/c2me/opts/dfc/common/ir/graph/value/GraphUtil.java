package com.ishland.c2me.opts.dfc.common.ir.graph.value;

import com.ishland.c2me.opts.dfc.common.ir.graph.AssociationKind;
import com.ishland.c2me.opts.dfc.common.ir.graph.IrGraph;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;

import java.util.function.IntConsumer;

public class GraphUtil {
    public static int getLast(IntList list) {
        return list.getInt(list.size() - 1);
    }

    /// Visit all live HIR nodes after value operands and summary associations.
    /// Ownership edges are metadata. Return false if a cycle prevents completion.
    public static boolean visitHirInOrder(IrGraph graph, IntConsumer visit) {
        final int[] remaining = new int[graph.nodes().size()];
        final IntArrayList ready = new IntArrayList();
        for (int id = 0; id < remaining.length; id++) {
            if (graph.getNode(id) == null) continue;
            remaining[id] = graph.getValue().getOperands(id).size();
            for (int input : graph.getAssociation().getOperands(id)) {
                if (AssociationKind.propagatesSummary(graph, input, id)) remaining[id]++;
            }
            if (remaining[id] == 0) ready.add(id);
        }
        int processed = 0;
        while (!ready.isEmpty()) {
            final int id = ready.popInt();
            visit.accept(id);
            processed++;
            for (int usage : graph.getValue().getUsages(id)) {
                if (--remaining[usage] == 0) ready.add(usage);
            }
            for (int usage : graph.getAssociation().getUsages(id)) {
                if (AssociationKind.propagatesSummary(graph, id, usage) && --remaining[usage] == 0) ready.add(usage);
            }
        }
        return processed == graph.size();
    }
}
