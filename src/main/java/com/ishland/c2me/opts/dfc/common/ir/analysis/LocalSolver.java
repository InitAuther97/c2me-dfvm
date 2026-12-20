package com.ishland.c2me.opts.dfc.common.ir.analysis;

import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.CallSite;
import com.ishland.c2me.opts.dfc.common.ir.analysis.KernelDependencyAnalysis.Kernel;

/// One solver per binding. Construction supplies its inputs. The driver
/// schedules operations and delivers summaries without accessing storage.
/// K identifies a launch, S is the caller-visible summary, and R is the
/// read-only result retained for later passes.
interface LocalSolver<K, S, R> {
    /// Evaluate and commit one value once all requested inputs are ready.
    void evaluate(int id);

    /// Return false to evaluate a call without asking for child summaries.
    boolean prepareCall(int id);
    K bind(CallSite site, Kernel target);
    void receive(CallSite site, S summary);

    /// Only bound kernels publish a summary. Verification can discard a
    /// finished child immediately after receiving it.
    S summary();

    /// Terminal operation. The solver may transfer ownership of its storage.
    R snapshot();
}
