package com.ishland.c2me.opts.dfc.common.ir.graph;

import com.ishland.c2me.opts.dfc.common.ir.LongUtil;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.ints.IntLists;

import java.util.BitSet;
import java.util.function.IntFunction;

/// Stable compression of the old ID space. Deleted positions map to -1.
/// Surviving positions map to consecutive IDs in strictly increasing order.
public final class NodeIdMapping {
    private final int[] ids;
    private final int size;

    NodeIdMapping(int[] ids, int size) {
        this.ids = ids;
        this.size = size;
    }

    IntList asList() {
        return IntLists.unmodifiable(IntArrayList.wrap(ids));
    }

    public int map(int oldId) {
        return ids[oldId];
    }

    /// Both halves are node IDs, as in a program or basic block.
    public long mapPair(long pair) {
        return LongUtil.make(map(LongUtil.getLow(pair)), map(LongUtil.getHigh(pair)));
    }

    /// A snapshot taken before a batch may cover only a prefix of the old IDs.
    /// Its survivors still form a prefix, followed by nodes added in the batch.
    public <T> T[] remap(T[] source, IntFunction<T[]> allocate) {
        int length = size;
        if (source.length < ids.length) {
            int last = source.length - 1;
            while (last >= 0 && ids[last] < 0) last--;
            length = last < 0 ? 0 : ids[last] + 1;
        }
        if (length == source.length) return source;
        final T[] result = allocate.apply(length);
        for (int old = 0; old < source.length; old++) {
            final int id = ids[old];
            if (id >= 0) result[id] = source[old];
        }
        return result;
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
