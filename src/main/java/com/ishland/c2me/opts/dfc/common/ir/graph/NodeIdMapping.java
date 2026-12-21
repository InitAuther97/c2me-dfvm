package com.ishland.c2me.opts.dfc.common.ir.graph;

import com.ishland.c2me.opts.dfc.common.ir.LongUtil;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.ints.IntLists;

import java.util.Arrays;
import java.util.BitSet;
import java.util.IdentityHashMap;

/// Stable compression of the old ID space. Deleted positions map to -1.
/// Surviving positions map to consecutive IDs in strictly increasing order.
public final class NodeIdMapping {
    private final int[] ids;
    private final IdentityHashMap<Object, Boolean> visited = new IdentityHashMap<>();

    NodeIdMapping(int[] ids) {
        this.ids = ids;
    }

    IntList asList() {
        return IntLists.unmodifiable(IntArrayList.wrap(ids));
    }

    public int map(int oldId) {
        return ids[oldId];
    }

    /// Shared objects can be reached from several analyses or a live solver.
    /// Mark by identity before applying this compression's mapping.
    public boolean markRemapped(Object target) {
        return visited.put(target, Boolean.TRUE) == null;
    }

    /// Both halves are node IDs, as in a program or basic block.
    public long mapPair(long pair) {
        return LongUtil.make(map(LongUtil.getLow(pair)), map(LongUtil.getHigh(pair)));
    }

    /// A snapshot taken before a batch may cover only a prefix of the old IDs.
    /// Its survivors still form a prefix, followed by nodes added in the batch.
    public int remapInPlace(Object[] source, int length) {
        int count = 0;
        for (int old = 0; old < length; old++) {
            final int id = ids[old];
            if (id < 0) continue;
            if (id != old) source[id] = source[old];
            count++;
        }
        Arrays.fill(source, count, length, null);
        return count;
    }

    /// No surviving bit moves to a higher index, so a forward scan is safe.
    public void remapInPlace(BitSet bits) {
        for (int old = bits.nextSetBit(0); old >= 0; old = bits.nextSetBit(old + 1)) {
            final int id = ids[old];
            if (id == old) continue;
            bits.clear(old);
            if (id >= 0) bits.set(id);
        }
    }
}
