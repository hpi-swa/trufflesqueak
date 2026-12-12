/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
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
 * <li><b>Megamorphic lookup</b> (more than {@link CacheLimits#SEND_CLASS_CACHE_LIMIT} classes): the
 * cached classes remain as fast path, other receivers are looked up in the global method cache.
 * The result is compared against the cached targets, so that the call is still direct.</li>
 * <li><b>Megamorphic call</b> (more than {@link CacheLimits#SEND_TARGET_CACHE_LIMIT} targets): sends
 * that miss the cached targets use an indirect call.</li>
 * </ol>
 *
 * <p>
 * Subclasses implement {@code execute} for a specific number of arguments, with one path for the
 * interpreter ({@link #findDirectNodeInInterpreter}) and one for compiled code. In the latter, the
 * loops over the direct dispatch nodes must be part of the same method as the call, so that the
 * nodes are constants during partial evaluation.
 */
abstract class AbstractSendNode extends AbstractDispatchNode {
    private static final AbstractDispatchDirectNode[] NO_NODES = new AbstractDispatchDirectNode[0];

    @Children protected AbstractDispatchDirectNode[] directNodes = NO_NODES;
    /**
     * The class entries of {@link #directNodes} for the interpreter: {@code null} if there are
     * none, the {@link ClassEntry} if there is exactly one (most send sites), otherwise a
     * {@code ClassEntry[]}. Only read in the interpreter.
     */
    private Object interpreterCache;
    @CompilationFinal protected boolean megamorphicLookup;
    @CompilationFinal protected boolean megamorphicCall;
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
            if (megamorphicLookup) {
                return findDirectNodeByLookup(receiverClass);
            }
        }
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
     * it is megamorphic: classes and targets are never removed, outdated ones are replaced in
     * place. If compiled code finds an outdated class or target, which happens at send sites whose
     * classes or methods change frequently, the corresponding lookup becomes megamorphic and no
     * longer deoptimizes.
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
            final ClassEntry outdatedEntry = findClassEntry(receiverClass);
            if (outdatedEntry != null && outdatedEntry.assumption.isValid()) {
                return outdatedEntry.node; // added in the meantime
            }
            final Object lookupResult = receiverClass.lookupInMethodDictSlow(selector);
            final DispatchTarget target = DispatchTarget.resolve(selector, receiverClass, lookupResult, getNumArgs(), canPrimFail);
            if (megamorphicCall) {
                /* Compiled code no longer deoptimizes here, anything can be updated. */
                return updateMegamorphic(guard, receiverClass, lookupResult, target, outdatedEntry);
            }
            if (outdatedEntry != null && fromCompiledCode) {
                enterMegamorphicLookup();
            }
            final boolean canAddClass = outdatedEntry != null || countClasses() < CacheLimits.SEND_CLASS_CACHE_LIMIT;
            final AbstractDispatchDirectNode node = findOrCreateDirectNode(target, outdatedEntry, canAddClass, fromCompiledCode);
            if (node == null) {
                enterMegamorphicLookup();
                enterMegamorphicCall();
                return null;
            }
            if (outdatedEntry != null) {
                replaceClassEntry(outdatedEntry, new ClassEntry(guard, receiverClass, DispatchUtils.createLookupAssumption(receiverClass, lookupResult, selector, target), node));
            } else if (canAddClass) {
                node.addClassEntry(new ClassEntry(guard, receiverClass, DispatchUtils.createLookupAssumption(receiverClass, lookupResult, selector, target), node));
            } else {
                enterMegamorphicLookup();
                if (!target.isMethod()) {
                    enterMegamorphicCall();
                    return null;
                }
            }
            return node;
        } finally {
            updateInterpreterCache();
            lock.unlock();
        }
    }

    /**
     * Returns the node for the target, which is created or replaces an outdated node if
     * necessary.
     *
     * @return the node, or {@code null} if there is no room for it
     */
    private AbstractDispatchDirectNode findOrCreateDirectNode(final DispatchTarget target, final ClassEntry outdatedEntry, final boolean canAddClass, final boolean fromCompiledCode) {
        for (int i = 0; i < directNodes.length; i++) {
            final AbstractDispatchDirectNode node = directNodes[i];
            if (node.getTarget().isSameAs(target)) {
                return node.isTargetValid() ? node : replaceOutdatedDirectNode(i, target, fromCompiledCode);
            }
        }
        if (outdatedEntry != null && !outdatedEntry.node.isTargetValid()) {
            /* The method of the class was replaced: the new target takes the place of the old. */
            return replaceOutdatedDirectNode(indexOf(outdatedEntry.node), target, fromCompiledCode);
        }
        /* Targets without class entries are found via lookup, which requires a method. */
        if (!canAddClass && !target.isMethod()) {
            return null;
        }
        for (int i = 0; i < directNodes.length; i++) {
            final AbstractDispatchDirectNode node = directNodes[i];
            if (!node.isTargetValid() && node.getNumClasses() == 0) {
                /*
                 * An outdated target that no class resolves to anymore (for example, a removed
                 * method). Without class entries, it is only part of compiled code for the
                 * megamorphic lookup.
                 */
                return megamorphicLookup ? replaceOutdatedDirectNode(i, target, fromCompiledCode) : replaceDirectNode(i, target);
            }
        }
        return directNodes.length < CacheLimits.SEND_TARGET_CACHE_LIMIT ? appendDirectNode(target) : null;
    }

    private AbstractDispatchDirectNode replaceOutdatedDirectNode(final int index, final DispatchTarget target, final boolean fromCompiledCode) {
        final AbstractDispatchDirectNode node = replaceDirectNode(index, target);
        if (fromCompiledCode) {
            /*
             * The cache has the same form as before. Compiled code must not deoptimize for the
             * next change of the method again.
             */
            enterMegamorphicLookup();
            enterMegamorphicCall();
        }
        return node;
    }

    /**
     * Updates the cache of a send site with megamorphic calls for a receiver that missed it, if
     * that can help: the class of the receiver has an outdated entry, or there is room for its
     * method (or an outdated target that it can replace).
     *
     * @return the node to dispatch with, or {@code null} if the megamorphic call node must be used
     */
    protected final AbstractDispatchDirectNode specializeMegamorphicCall(final Object receiver) {
        CompilerAsserts.neverPartOfCompilation();
        final ClassObject receiverClass = lookupClass(receiver);
        if (findClassEntry(receiverClass) != null || hasRoomForTarget() && isMethodWithExpectedNumArgs(lookupMethod(receiverClass))) {
            return specialize(receiver, false);
        } else {
            return null;
        }
    }

    private boolean hasRoomForTarget() {
        if (directNodes.length < CacheLimits.SEND_TARGET_CACHE_LIMIT) {
            return true;
        }
        for (final AbstractDispatchDirectNode node : directNodes) {
            if (!node.isTargetValid()) {
                return true;
            }
        }
        return false;
    }

    /** Only methods get a target without a class entry (see {@link DispatchTarget#resolve}). */
    private boolean isMethodWithExpectedNumArgs(final Object lookupResult) {
        return lookupResult instanceof final CompiledCodeObject method && (getNumArgs() == DispatchTarget.ANY_NUM_ARGS || method.getNumArgs() == getNumArgs());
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

    /**
     * Updates the cache of a send site with megamorphic calls. Compiled code no longer
     * deoptimizes at such a site, so outdated classes and targets can be replaced or removed
     * freely.
     */
    private AbstractDispatchDirectNode updateMegamorphic(final LookupClassGuard guard, final ClassObject receiverClass, final Object lookupResult, final DispatchTarget target,
                    final ClassEntry outdatedEntry) {
        AbstractDispatchDirectNode node = null;
        int outdatedNodeIndex = -1;
        for (int i = 0; i < directNodes.length; i++) {
            if (!directNodes[i].isTargetValid()) {
                outdatedNodeIndex = i;
            }
            if (directNodes[i].getTarget().isSameAs(target)) {
                node = directNodes[i].isTargetValid() ? directNodes[i] : replaceDirectNode(i, target);
                break;
            }
        }
        if (node == null) {
            if (!target.isMethod() && outdatedEntry == null) {
                return null; // only reachable through a class entry
            } else if (outdatedNodeIndex >= 0) {
                node = replaceDirectNode(outdatedNodeIndex, target);
            } else if (directNodes.length < CacheLimits.SEND_TARGET_CACHE_LIMIT) {
                node = appendDirectNode(target);
            } else {
                if (outdatedEntry != null) {
                    /* No room for the new target of the class: do not find its old entry again. */
                    outdatedEntry.node.removeClassEntry(outdatedEntry);
                }
                return null;
            }
        }
        if (outdatedEntry != null) {
            replaceClassEntry(outdatedEntry, new ClassEntry(guard, receiverClass, DispatchUtils.createLookupAssumption(receiverClass, lookupResult, selector, target), node));
        }
        return node;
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
        final int numClasses = countClasses();
        if (megamorphicLookup || numClasses > 1) {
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

    public final boolean isMegamorphicLookup() {
        return megamorphicLookup;
    }

    public final boolean isMegamorphicCall() {
        return megamorphicCall;
    }

    public final NativeObject getSelector() {
        return selector;
    }

    private void enterMegamorphicLookup() {
        if (!megamorphicLookup) {
            megamorphicLookup = true;
            reportPolymorphicSpecialize();
        }
    }

    private void enterMegamorphicCall() {
        if (!megamorphicCall) {
            createMegamorphicCallNode();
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
