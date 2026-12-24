/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.interrupts;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Level;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;

import de.hpi.swa.trufflesqueak.exceptions.SqueakExceptions.SqueakException;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.util.LogUtils;
import de.hpi.swa.trufflesqueak.util.MiscUtils;

public final class CheckForInterruptsState {
    private static final String CHECK_FOR_INTERRUPTS_THREAD_NAME = "TruffleSqueakCheckForInterrupts";

    private static final int DEFAULT_INTERRUPT_CHECK_NANOS = 2_000_000;

    /**
     * Support for safely accessing the `shouldTrigger` flag across threads. We use a VarHandle with
     * opaque access (rather than a standard `volatile` boolean) to guarantee memory visibility
     * between the background interrupt thread and the main interpreter thread. This prevents the
     * Graal compiler from improperly loop-hoisting the read during JIT compilation, while
     * explicitly avoiding the performance penalty of full hardware memory barriers on weakly
     * ordered architectures like ARM64.
     */
    private static final VarHandle SHOULD_TRIGGER;
    static {
        try {
            SHOULD_TRIGGER = MethodHandles.lookup().findVarHandle(CheckForInterruptsState.class, "shouldTrigger", boolean.class);
        } catch (NoSuchFieldException | IllegalAccessException e) {
            throw CompilerDirectives.shouldNotReachHere("Unable to find a VarHandle for shouldTrigger", e);
        }
    }

    private final SqueakImageContext image;
    private final ConcurrentLinkedDeque<Integer> semaphoresToSignal = new ConcurrentLinkedDeque<>();

    /**
     * `interruptCheckNanos` is the interval between updates to 'shouldTrigger'. This controls the
     * timing accuracy of Smalltalk Delays.
     */
    private long interruptCheckNanos = DEFAULT_INTERRUPT_CHECK_NANOS;

    private boolean isActive = true;
    private volatile long nextWakeupTick;
    private volatile boolean interruptPending;
    private volatile boolean hasPendingFinalizations;
    @SuppressWarnings("unused") private boolean shouldTrigger;

    private static final long SHUTDOWN_TIMEOUT_MILLIS = 1_000;
    private Thread thread;
    private volatile Throwable failure;
    private volatile Thread vmThread;

    public CheckForInterruptsState(final SqueakImageContext image) {
        this.image = image;
        if (image.options.disableInterruptHandler()) {
            LogUtils.INTERRUPTS.info("Interrupt handler disabled...");
        }
    }

    @TruffleBoundary
    public void start() {
        if (image.options.disableInterruptHandler() || thread != null) {
            return;
        }
        thread = new CheckForInterruptsThread();
        thread.start();
    }

    final class CheckForInterruptsThread extends Thread {
        CheckForInterruptsThread() {
            super(CHECK_FOR_INTERRUPTS_THREAD_NAME);
            setDaemon(true);
        }

        @Override
        public void run() {
            try {
                while (!Thread.interrupted()) {
                    /*
                     * Check for wake up interrupts, cleared weak references, and socket events;
                     * all other interrupt sources signal immediately.
                     */
                    if (nextWakeUpTickTrigger()) {
                        SHOULD_TRIGGER.setOpaque(CheckForInterruptsState.this, true);
                        wakeupVM();
                    }
                    /*
                     * The Java GC clears weak references at any time, not only when the image asks for
                     * a collection. Drain the queue (otherwise it retains every cleared reference) and
                     * let the image finalize, as OpenSmalltalkVM does after each of its collections.
                     */
                    if (drainWeakPointersQueue()) {
                        setPendingFinalizations();
                    }
                    image.squeakSocketContext.pollEvents(interruptCheckNanos, CheckForInterruptsState.this);
                }
            } catch (final Throwable t) {
                /*
                 * Do not exit the JVM, which may belong to an embedder. Only the creator of a context
                 * can cancel it, so let the VM thread fail with this error at its next interrupt check.
                 */
                LogUtils.severe("CheckForInterruptsThread failed", t);
                failure = t;
                SHOULD_TRIGGER.setOpaque(CheckForInterruptsState.this, true);
                wakeupVM();
            }
        }
    }

    @TruffleBoundary
    public void shutdown() {
        if (thread != null) {
            thread.interrupt();
            /* Wait for the thread, which polls in short intervals, before the context closes its sockets. */
            try {
                thread.join(SHUTDOWN_TIMEOUT_MILLIS);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            thread = null;
        }
    }

    /* Relinquish Processor Primitive Helper */

    public void setVMThread(final Thread thread) {
        this.vmThread = thread;
    }

    private void wakeupVM() {
        // If vmThread is null, this is a no-op. If vmThread is parked, this will unpark it.
        // If vmThread is not parked, this simply sets a bit in vmThread for examination.
        // All execution overhead is paid by the caller and not vmThread.
        LockSupport.unpark(vmThread);
    }

    /* Interrupt check interval */

    public long getInterruptCheckMilliseconds() {
        return interruptCheckNanos / 1_000_000;
    }

    public void setInterruptCheckMilliseconds(final long milliseconds) {
        interruptCheckNanos = Math.max(DEFAULT_INTERRUPT_CHECK_NANOS, milliseconds * 1_000_000);
    }

    /* Interrupt trigger state */

    public boolean shouldSkip() {
        if (!isActive) {
            return true;
        }
        /*
         * The flag is set at most once per interrupt check interval. Without the probability, the
         * compiler assumes that every other check triggers and leaves the compiled code, which
         * halves the frequency of all code after the check (e.g., of the calls to inline).
         */
        if (CompilerDirectives.injectBranchProbability(CompilerDirectives.SLOWPATH_PROBABILITY, (boolean) SHOULD_TRIGGER.getOpaque(this))) {
            clearShouldTrigger();
            return false;
        } else {
            return true;
        }
    }

    @TruffleBoundary
    private void clearShouldTrigger() {
        SHOULD_TRIGGER.setOpaque(this, false);
        if (failure != null) {
            throw SqueakException.create("The thread that polls timers and sockets failed:", failure);
        }
    }

    /* Enable / disable interrupts */

    public boolean deactivate() {
        final boolean wasActive = isActive;
        isActive = false;
        return wasActive;
    }

    public void reactivate(final boolean wasActive) {
        isActive = wasActive;
    }

    /* User interrupt */

    public boolean tryInterruptPending() {
        if (interruptPending) {
            LogUtils.INTERRUPTS.fine("User interrupt");
            interruptPending = false; // reset
            return true;
        } else {
            return false;
        }
    }

    public void setInterruptPending() {
        interruptPending = true;
        SHOULD_TRIGGER.setOpaque(this, true);
        wakeupVM();
    }

    /* Timer interrupt */

    private boolean nextWakeUpTickTrigger() {
        if (nextWakeupTick != 0) {
            final long time = MiscUtils.currentTimeMillis();
            if (time >= nextWakeupTick) {
                if (LogUtils.INTERRUPTS.isLoggable(Level.FINER)) {
                    logReachedNextWakeupTick(nextWakeupTick);
                }
                return true;
            }
        }
        return false;
    }

    public boolean tryWakeUpTickTrigger() {
        if (nextWakeUpTickTrigger()) {
            LogUtils.INTERRUPTS.fine("Timer interrupt");
            nextWakeupTick = 0; // reset
            return true;
        } else {
            return false;
        }
    }

    public void setNextWakeupTick(final long msTime) {
        if (LogUtils.INTERRUPTS.isLoggable(Level.FINER)) {
            logNextWakeupTickChange(nextWakeupTick, msTime);
        }
        nextWakeupTick = msTime;
    }

    @TruffleBoundary
    private static void logReachedNextWakeupTick(final long currentNextWakeupTick) {
        LogUtils.INTERRUPTS.finer("Reached nextWakeupTick: " + currentNextWakeupTick);
    }

    @TruffleBoundary
    private static void logNextWakeupTickChange(final long currentNextWakeupTick, final long msTime) {
        if (currentNextWakeupTick != 0) {
            LogUtils.INTERRUPTS.finer((msTime != 0 ? "Changing nextWakeupTick to " + msTime + " from " : "Resetting nextWakeupTick from ") + currentNextWakeupTick);
        } else {
            LogUtils.INTERRUPTS.finer(msTime != 0 ? "Setting nextWakeupTick to " + msTime : "Resetting nextWakeupTick when it was already 0");
        }
    }

    /* Finalization interrupt */

    public boolean tryPendingFinalizations() {
        if (hasPendingFinalizations) {
            LogUtils.INTERRUPTS.fine("Finalization interrupt");
            hasPendingFinalizations = false;
            return true;
        } else {
            return false;
        }
    }

    public void setPendingFinalizations() {
        hasPendingFinalizations = true;
        SHOULD_TRIGGER.setOpaque(this, true);
        wakeupVM();
    }

    /* Semaphore interrupts */

    private boolean hasSemaphoresToSignal() {
        return !semaphoresToSignal.isEmpty();
    }

    public boolean trySemaphoresToSignal() {
        if (hasSemaphoresToSignal()) {
            LogUtils.INTERRUPTS.fine("Semaphore interrupt");
            return true;
        } else {
            return false;
        }
    }

    public Integer nextSemaphoreToSignal() {
        return semaphoresToSignal.pollFirst();
    }

    @TruffleBoundary
    public void signalSemaphoreWithIndex(final int index) {
        semaphoresToSignal.addLast(index);
        SHOULD_TRIGGER.setOpaque(this, true);
        wakeupVM();
    }

    /*
     * TESTING
     */

    public void clear() {
        nextWakeupTick = 0;
        interruptPending = false;
        hasPendingFinalizations = false;
        drainWeakPointersQueue();
        semaphoresToSignal.clear();
        clearShouldTrigger();
    }

    public void reset() {
        CompilerAsserts.neverPartOfCompilation("Resetting interrupt handler only supported for testing purposes");
        isActive = true;
        shutdown();
        clear();
    }

    /** Removes all cleared weak references from the queue and reports whether there were any. */
    public boolean drainWeakPointersQueue() {
        int count = 0;
        while (image.weakPointersQueue.poll() != null) {
            count++;
        }
        if (LogUtils.GC_IS_LOGGABLE_FINE && count > 0) {
            LogUtils.GC.log(Level.FINE, "Number of garbage collected WeakPointersObjects: {0}", count);
        }
        return count > 0;
    }
}
