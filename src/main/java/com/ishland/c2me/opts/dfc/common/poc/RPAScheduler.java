package com.ishland.c2me.opts.dfc.common.poc;

import com.ishland.flowsched.util.Assertions;

import java.math.BigInteger;
import java.util.*;

/// Exact register minimization for a DAG of single-result operations.
/// Input: operands\[i\] is a bitset containing its operand j as a set bit (j < i)
/// Note: a better estimate of input order may speed up the scheduler.
///
/// Reference: [Ghassan Shobaki, Maxim Shawabkeh, and Najm Eldeen Abu Rmaileh. 2013.
/// Preallocation instruction scheduling with register pressure minimization using a combinatorial optimization approach.
/// ACM Trans. Archit. Code Optim. 10, 3, Article 14 (September 2013), 31 pages.](https://doi.org/10.1145/2512432)
public class RPAScheduler {
    // "next" is the already scheduled suffix, in forward execution order.
    private record State(BigInteger remaining, BigInteger live, int peak, int node, State next) {}

    private static State schedule(BigInteger[] operands, BigInteger outputs) {
        int n = operands.length;
        BigInteger[] users = new BigInteger[n];
        Arrays.fill(users, BigInteger.ZERO);
        for (int v = 0; v < n; v++) {
            BigInteger inputs = operands[v];
            while (inputs.signum() != 0) {
                int input = inputs.getLowestSetBit();
                users[input] = users[input].setBit(v);
                inputs = inputs.clearBit(input);
            }
        }
        for (int v = 0; v < n; v++) {
            if (users[v].signum() == 0) outputs = outputs.setBit(v);
        }

        BigInteger all = BigInteger.ONE.shiftLeft(n).subtract(BigInteger.ONE);
        State end = new State(all, outputs, outputs.bitCount(), -1, null);
        var queue = new PriorityQueue<>(Comparator.comparingInt(State::peak)
                .thenComparing(State::remaining));
        var bestPeak = new HashMap<BigInteger, Integer>();
        bestPeak.put(all, end.peak);
        queue.add(end);
        while (!queue.isEmpty()) {
            State suffix = queue.remove();
            if (suffix.peak > bestPeak.get(suffix.remaining)) continue;
            if (suffix.remaining.signum() == 0) return suffix;

            // Prepend a node only after all its users have entered the suffix.
            for (int v = 0; v < n; v++) {
                if (!suffix.remaining.testBit(v) || suffix.remaining.and(users[v]).signum() != 0) {
                    continue;
                }
                BigInteger remaining = suffix.remaining.clearBit(v);
                BigInteger live = suffix.live.clearBit(v).or(operands[v]);
                int peak = Math.max(suffix.peak, live.bitCount());
                // Equal remaining sets have equal live sets and legal next choices.
                if (peak < bestPeak.getOrDefault(remaining, Integer.MAX_VALUE)) {
                    bestPeak.put(remaining, peak);
                    queue.add(new State(remaining, live, peak, v, suffix));
                }
            }
        }
        throw new IllegalArgumentException("Graph contains a cycle");
    }

    /// Public interface of scheduler.
    /// scheduling\[idx\] is the i-th instruction to execute.
    /// Returns the peak number of live registers in the emitted schedule.
    public static int schedule(BigInteger[] operands, int result, int[] scheduling) {
        Assertions.assertTrue(operands.length == scheduling.length && result < scheduling.length && result >= 0);
        var state = schedule(operands, BigInteger.ZERO.setBit(result));
        final int peak = state.peak;
        for (int i = 0; i < scheduling.length; i++, state = state.next)
            scheduling[i] = state.node;
        return peak;
    }
}
