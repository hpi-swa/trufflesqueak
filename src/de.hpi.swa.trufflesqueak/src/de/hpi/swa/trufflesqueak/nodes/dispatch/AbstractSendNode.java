/*
 * Copyright (c) 2026-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.dispatch;

import java.util.Arrays;
import java.util.concurrent.locks.Lock;

import com.oracle.truffle.api.Assumption;
import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.HostCompilerDirectives;

import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.nodes.CacheLimits;
import de.hpi.swa.trufflesqueak.nodes.dispatch.AbstractDispatchDirectNode.ClassEntry;

/**
 * Inline cache of a send site. In Smalltalk, a send site typically sees many more receiver classes
 * than methods. The cache is therefore keyed on the resolved {@link DispatchTarget}: there is one
 * direct dispatch node (and thus one direct call or primitive node) per target, and each of them
 * has a list of receiver classes that resolve to it. A new receiver class for a known target only
 * adds a class check.
 *
 * <p>
 * The cache has three states:
 * <ol>
 * <li><b>Class lookup</b>: all receiver classes are cached, a send is a series of class checks
 * followed by a direct call.</li>
 * <li><b>Megamorphic lookup</b> (more than {@link CacheLimits#SEND_CLASS_CACHE_LIMIT} classes): no
 * classes are cached anymore. Every receiver is looked up in the global method cache and the result
 * is compared against the cached targets, so that the call is still direct. All receiver classes
 * cost the same, independent of the order in which the send site saw them.</li>
 * <li><b>Megamorphic call</b> (more than {@link CacheLimits#SEND_TARGET_CACHE_LIMIT} targets): no
 * targets are cached anymore, all sends use an indirect call. Again, all sends cost the same,
 * independent of the order in which the send site saw their targets.</li>
 * </ol>
 * Lookup results that are not cached as targets of the megamorphic lookup (lookup failures, objects
 * as methods, methods with an unexpected number of arguments) use the indirect call as well.
 *
 * <p>
 * Subclasses implement {@code execute} for a specific number of arguments, with one path for the
 * interpreter ({@link #findDirectNodeInInterpreter}) and one for compiled code. In the latter, the
 * loops over the direct dispatch nodes must be part of the same method as the call, so that the
 * nodes are constants during partial evaluation.
 */
public abstract class AbstractSendNode extends AbstractDispatchNode {
    private static final AbstractDispatchDirectNode[] NO_NODES = new AbstractDispatchDirectNode[0];

    @Children protected AbstractDispatchDirectNode[] directNodes = NO_NODES;
    /**
     * The class entries of {@link #directNodes} for the interpreter: {@code null} if there are
     * none, the {@link ClassEntry} if there is exactly one (most send sites), otherwise a
     * {@code ClassEntry[]}. Only read in the interpreter.
     */
    private Object interpreterCache;
    @CompilationFinal protected boolean megamorphicLookup;
    /** All sends use the megamorphic call node, there are no direct dispatch nodes. */
    @CompilationFinal protected boolean megamorphicCall;
    /** The megamorphic call node exists and is used for lookup results that are not cached. */
    @CompilationFinal protected boolean megamorphicFallback;
    /** Whether a method with an unexpected number of arguments is a primitive failure (perform). */
    protected final boolean canPrimFail;

    AbstractSendNode(final NativeObject selector, final boolean canPrimFail) {
        super(selector);
        this.canPrimFail = canPrimFail;
    }

    /**
     * The number of arguments of the send, or {@link DispatchTarget#ANY_NUM_ARGS}.
     */
    protected abstract int getNumArgs();

    protected abstract AbstractDispatchDirectNode createDirectNode(Assumption[] assumptions, DispatchTarget target);

    /** Creates the node(s) needed for megamorphic calls. */
    protected abstract void createMegamorphicCallNode();

    /**
     * Finds the direct dispatch node for the receiver. With several cached classes, the interpreter
     * determines the receiver's class once and compares it against all of them, which is cheaper
     * there than checking one class guard after the other.
     *
     * @return the node, or {@code null} if the slow path must be taken
     */
    protected final AbstractDispatchDirectNode findDirectNodeInInterpreter(final Object receiver) {
        final Object cache = interpreterCache;
        if (cache instanceof final ClassEntry entry) {
            /* Comparing classes was measured to be slightly faster here than the class guard. */
            return entry.classObject == lookupClass(receiver) && entry.assumption.isValid() ? entry.node : null;
        } else if (cache != null) {
            final ClassEntry[] entries = (ClassEntry[]) cache;
            final ClassObject receiverClass = lookupClass(receiver);
            for (final ClassEntry entry : entries) {
                if (entry.classObject == receiverClass) {
                    return entry.assumption.isValid() ? entry.node : null;
                }
            }
            return null;
        } else if (megamorphicLookup && !megamorphicCall) {
            return findDirectNodeByLookup(lookupClass(receiver));
        }
        /* Nothing is cached, or all sends use the megamorphic call: the slow path looks up. */
        return null;
    }

    @HostCompilerDirectives.InliningCutoff
    private AbstractDispatchDirectNode findDirectNodeByLookup(final ClassObject receiverClass) {
        final Object lookupResult = lookupMethod(receiverClass);
        for (final AbstractDispatchDirectNode node : directNodes) {
            if (node.getTargetKey() == lookupResult) {
                return node.isTargetValid() ? node : null;
            }
        }
        return null;
    }

    /** Returns the receiver's class, without profiling the type of the receiver. */
    protected final ClassObject lookupClass(final Object receiver) {
        return LookupClassGuard.lookupClass(this, receiver);
    }

    /** Looks up the selector in the global method cache. */
    protected final Object lookupMethod(final ClassObject receiverClass) {
        return getContext().lookup(receiverClass, selector);
    }

    /**
     * Adds the receiver's class and, if necessary, its target to the cache.
     *
     * <p>
     * Whenever compiled code deoptimizes in this node, the cache must change in a way that changes
     * the compiled code, and it must never return to an earlier form. Otherwise, the same code is
     * compiled again and deoptimizes again (a deopt cycle). The cache therefore only grows until
     * it is megamorphic: classes and targets are not removed, outdated ones are replaced in place.
     * If compiled code finds an outdated class or target, which happens at send sites whose classes
     * or methods change frequently, the corresponding lookup becomes megamorphic and no longer
     * deoptimizes.
     *
     * @param fromCompiledCode whether compiled code deoptimized to get here
     * @return the node to dispatch with, or {@code null} if the megamorphic call node must be used
     */
    protected final AbstractDispatchDirectNode specialize(final Object receiver, final boolean fromCompiledCode) {
        CompilerAsserts.neverPartOfCompilation();
        final Lock lock = getLock();
        lock.lock();
        try {
            final LookupClassGuard guard = LookupClassGuard.create(receiver);
            final ClassObject receiverClass = guard.getSqueakClassInternal(this);
            final ClassEntry outdatedEntry = megamorphicLookup ? null : findClassEntry(receiverClass);
            if (outdatedEntry != null && outdatedEntry.assumption.isValid()) {
                return outdatedEntry.node; // added in the meantime
            }
            final Object lookupResult = receiverClass.lookupInMethodDictSlow(selector);
            final DispatchTarget target = DispatchTarget.resolve(selector, receiverClass, lookupResult, getNumArgs(), canPrimFail);
            if (megamorphicLookup) {
                return specializeMegamorphicLookup(target, fromCompiledCode);
            }
            final boolean canAddClass = outdatedEntry != null || countClasses() < CacheLimits.SEND_CLASS_CACHE_LIMIT;
            final AbstractDispatchDirectNode node = canAddClass && !(outdatedEntry != null && fromCompiledCode) ? findOrCreateDirectNode(target, outdatedEntry) : null;
            if (node == null) {
                /*
                 * Too many classes or targets, or compiled code found an outdated class. The
                 * megamorphic lookup is a new form of the cache, whatever happened before.
                 */
                enterMegamorphicLookup();
                return specializeMegamorphicLookup(target, false);
            }
            final ClassEntry entry = new ClassEntry(guard, receiverClass, DispatchUtils.createLookupAssumption(receiverClass, lookupResult, selector, target), node);
            if (outdatedEntry != null) {
                replaceClassEntry(outdatedEntry, entry);
            } else {
                node.addClassEntry(entry);
            }
            return node;
        } finally {
            updateInterpreterCache();
            lock.unlock();
        }
    }

    /**
     * Returns the node for the target of a send site that caches classes. The node is created, or
     * replaces an outdated node, if necessary.
     *
     * @return the node, or {@code null} if there is no room for it
     */
    private AbstractDispatchDirectNode findOrCreateDirectNode(final DispatchTarget target, final ClassEntry outdatedEntry) {
        for (int i = 0; i < directNodes.length; i++) {
            final AbstractDispatchDirectNode node = directNodes[i];
            if (node.getTarget().isSameAs(target)) {
                return node.isTargetValid() ? node : replaceDirectNode(i, target);
            }
        }
        if (outdatedEntry != null && (!outdatedEntry.node.isTargetValid() || !outdatedEntry.node.hasValidClasses())) {
            /* The target of the class is no longer used: the new target takes the place of the old. */
            return replaceDirectNode(indexOf(outdatedEntry.node), target);
        }
        for (int i = 0; i < directNodes.length; i++) {
            final AbstractDispatchDirectNode node = directNodes[i];
            if (node.getNumClasses() == 0) {
                /* A target that no class resolves to anymore (e.g., a removed or overridden method). */
                return replaceDirectNode(i, target);
            }
        }
        return directNodes.length < CacheLimits.SEND_TARGET_CACHE_LIMIT ? appendDirectNode(target) : null;
    }

    /**
     * Returns the node for the target of a send site with megamorphic lookup, where targets are
     * found by comparing the lookup result.
     *
     * @param fromCompiledCode whether compiled code with megamorphic lookup deoptimized to get here
     * @return the node, or {@code null} if the megamorphic call node must be used
     */
    private AbstractDispatchDirectNode specializeMegamorphicLookup(final DispatchTarget target, final boolean fromCompiledCode) {
        if (megamorphicCall) {
            return null;
        }
        if (!target.isMethod()) {
            /* Lookup failures, objects as methods, and wrong numbers of arguments are not cached. */
            enterMegamorphicFallback();
            return null;
        }
        int outdatedIndex = -1;
        boolean sameTargetIsOutdated = false;
        for (int i = 0; i < directNodes.length; i++) {
            final AbstractDispatchDirectNode node = directNodes[i];
            final boolean isSameTarget = node.getTarget().isSameAs(target);
            if (node.isTargetValid()) {
                if (isSameTarget) {
                    return node; // added in the meantime
                }
            } else if (isSameTarget) {
                outdatedIndex = i;
                sameTargetIsOutdated = true;
            } else if (outdatedIndex < 0) {
                outdatedIndex = i;
            }
        }
        if (outdatedIndex >= 0 && !fromCompiledCode) {
            return replaceDirectNode(outdatedIndex, target);
        }
        /*
         * After a deoptimization, an outdated target is not replaced: that would leave the form
         * of the cache unchanged, and the next change of a method would deoptimize the same
         * compiled code again. A new target is added instead, until the cache is full. If the
         * outdated target is the same method (its call target was invalidated in place), a new
         * node would be a second one for that method, and the lookups stop at the first one.
         */
        if (directNodes.length < CacheLimits.SEND_TARGET_CACHE_LIMIT && !sameTargetIsOutdated) {
            return appendDirectNode(target);
        }
        enterMegamorphicCall();
        return null;
    }

    /**
     * Returns true if a send with the given lookup result uses the megamorphic call node. Only
     * methods with the expected number of arguments are cached as targets of the megamorphic
     * lookup (see {@link DispatchTarget#resolve}).
     */
    protected final boolean usesMegamorphicCall(final Object lookupResult) {
        if (megamorphicCall) {
            return true;
        } else if (megamorphicFallback) {
            return !(lookupResult instanceof final CompiledCodeObject method && (getNumArgs() == DispatchTarget.ANY_NUM_ARGS || method.getNumArgs() == getNumArgs()));
        } else {
            return false;
        }
    }

    private ClassEntry findClassEntry(final ClassObject receiverClass) {
        for (final AbstractDispatchDirectNode node : directNodes) {
            for (final ClassEntry entry : node.getClassEntries()) {
                if (entry.classObject == receiverClass) {
                    return entry;
                }
            }
        }
        return null;
    }

    private AbstractDispatchDirectNode createDirectNode(final DispatchTarget target) {
        final AbstractDispatchDirectNode node = createDirectNode(target.createTargetAssumptions(), target);
        node.initializeTarget(target);
        return node;
    }

    private int indexOf(final AbstractDispatchDirectNode node) {
        for (int i = 0; i < directNodes.length; i++) {
            if (directNodes[i] == node) {
                return i;
            }
        }
        throw CompilerDirectives.shouldNotReachHere();
    }

    private AbstractDispatchDirectNode appendDirectNode(final DispatchTarget target) {
        final AbstractDispatchDirectNode node = createDirectNode(target);
        final AbstractDispatchDirectNode[] newNodes = Arrays.copyOf(directNodes, directNodes.length + 1);
        newNodes[directNodes.length] = node;
        directNodes = insert(newNodes);
        return node;
    }

    /** Replaces an outdated node. Its class entries are outdated as well and stay with it. */
    private AbstractDispatchDirectNode replaceDirectNode(final int index, final DispatchTarget target) {
        final AbstractDispatchDirectNode oldNode = directNodes[index];
        final AbstractDispatchDirectNode node = createDirectNode(target);
        node.adoptClassEntries(oldNode);
        final AbstractDispatchDirectNode[] newNodes = directNodes.clone();
        newNodes[index] = node;
        directNodes = insert(newNodes);
        return node;
    }

    private static void replaceClassEntry(final ClassEntry oldEntry, final ClassEntry newEntry) {
        /* The old entry may have moved to a replacement of its node. */
        if (oldEntry.node == newEntry.node) {
            oldEntry.node.replaceClassEntry(oldEntry, newEntry);
        } else {
            oldEntry.node.removeClassEntry(oldEntry);
            newEntry.node.addClassEntry(newEntry);
        }
    }

    private void updateInterpreterCache() {
        final int numClasses = megamorphicLookup ? 0 : countClasses();
        if (numClasses > 1) {
            if (directNodes.length == 1) {
                interpreterCache = directNodes[0].getClassEntries(); // never modified in place
            } else {
                final ClassEntry[] entries = new ClassEntry[numClasses];
                int i = 0;
                for (final AbstractDispatchDirectNode node : directNodes) {
                    for (final ClassEntry entry : node.getClassEntries()) {
                        entries[i++] = entry;
                    }
                }
                interpreterCache = entries;
            }
        } else if (numClasses == 1) {
            for (final AbstractDispatchDirectNode node : directNodes) {
                if (node.getNumClasses() == 1) {
                    interpreterCache = node.getClassEntries()[0];
                }
            }
        } else {
            interpreterCache = null;
        }
    }

    /**
     * For tests, which only run in the interpreter: specializes for the receiver like compiled
     * code that deoptimized in this node.
     */
    public final void specializeLikeCompiledCode(final Object receiver) {
        specialize(receiver, true);
    }

    /** Returns the number of receiver classes in the cache. */
    public final int getNumCachedClasses() {
        return countClasses();
    }

    /** Returns the number of targets in the cache. */
    public final int getNumCachedTargets() {
        return directNodes.length;
    }

    /** Returns the number of cached receiver classes whose lookup is no longer valid. */
    public final int getNumOutdatedClasses() {
        int count = 0;
        for (final AbstractDispatchDirectNode node : directNodes) {
            for (final ClassEntry entry : node.getClassEntries()) {
                if (!entry.assumption.isValid()) {
                    count++;
                }
            }
        }
        return count;
    }

    /** Returns the number of cached targets that are no longer valid. */
    public final int getNumOutdatedTargets() {
        int count = 0;
        for (final AbstractDispatchDirectNode node : directNodes) {
            if (!node.isTargetValid()) {
                count++;
            }
        }
        return count;
    }

    /** Returns true if this send site has not dispatched to any target yet. */
    public final boolean hasNoTargets() {
        return directNodes.length == 0 && !megamorphicCall;
    }

    public final boolean isMegamorphicLookup() {
        return megamorphicLookup;
    }

    public final boolean isMegamorphicCall() {
        return megamorphicCall;
    }

    public final NativeObject getSelector() {
        return selector;
    }

    /**
     * Switches to the megamorphic lookup. Classes are no longer cached, and only valid targets that
     * the lookup can find (methods) are kept.
     */
    private void enterMegamorphicLookup() {
        if (!megamorphicLookup) {
            int numKept = 0;
            for (final AbstractDispatchDirectNode node : directNodes) {
                if (node.getTarget().isMethod() && node.isTargetValid()) {
                    numKept++;
                }
            }
            final AbstractDispatchDirectNode[] newNodes = new AbstractDispatchDirectNode[numKept];
            int i = 0;
            for (final AbstractDispatchDirectNode node : directNodes) {
                if (node.getTarget().isMethod() && node.isTargetValid()) {
                    node.clearClassEntries();
                    newNodes[i++] = node;
                }
            }
            directNodes = insert(newNodes);
            megamorphicLookup = true;
            reportPolymorphicSpecialize();
        }
    }

    private void enterMegamorphicFallback() {
        if (!megamorphicFallback) {
            createMegamorphicCallNode();
            megamorphicFallback = true;
        }
    }

    /**
     * Switches to megamorphic calls. Targets are no longer cached, so that all sends of this site
     * cost the same.
     */
    private void enterMegamorphicCall() {
        if (!megamorphicCall) {
            enterMegamorphicFallback();
            directNodes = NO_NODES;
            megamorphicCall = true;
            reportPolymorphicSpecialize();
        }
    }

    private int countClasses() {
        int count = 0;
        for (final AbstractDispatchDirectNode node : directNodes) {
            count += node.getNumClasses();
        }
        return count;
    }
}
