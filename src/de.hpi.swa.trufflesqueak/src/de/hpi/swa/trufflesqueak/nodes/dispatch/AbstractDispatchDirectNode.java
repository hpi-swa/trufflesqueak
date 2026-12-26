/*
 * Copyright (c) 2025-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2025-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.dispatch;

import java.util.Arrays;

import com.oracle.truffle.api.Assumption;
import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.nodes.ExplodeLoop;

import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.nodes.AbstractNode;

/**
 * Calls one resolved dispatch target (a method, a primitive with its fallback method, a
 * {@code doesNotUnderstand:}/{@code cannotInterpret:} method, or an object as method). When used
 * by an {@link AbstractSendNode}, it also holds the receiver classes of the send site that
 * resolve to this target.
 */
abstract class AbstractDispatchDirectNode extends AbstractNode {
    @CompilationFinal(dimensions = 1) private final Assumption[] assumptions;

    /* State managed by AbstractSendNode. */
    @CompilationFinal(dimensions = 1) private ClassEntry[] classEntries = ClassEntry.NONE;
    /**
     * Identifies the target: the method for {@link DispatchTarget#isMethod() method targets},
     * otherwise this node (which never equals a lookup result).
     */
    @CompilationFinal private Object targetKey;
    @CompilationFinal private DispatchTarget target;

    AbstractDispatchDirectNode(final Assumption[] assumptions) {
        this.assumptions = assumptions;
    }

    public final Assumption[] getAssumptions() {
        return assumptions;
    }

    final void initializeTarget(final DispatchTarget newTarget) {
        CompilerAsserts.neverPartOfCompilation();
        assert target == null;
        target = newTarget;
        targetKey = newTarget.isMethod() ? newTarget.method() : this;
    }

    final DispatchTarget getTarget() {
        return target;
    }

    final Object getTargetKey() {
        return targetKey;
    }

    final boolean isTargetValid() {
        return Assumption.isValidAssumption(assumptions);
    }

    /**
     * Returns true if the receiver's class is cached and resolves to this target. Outdated class
     * entries are kept until they are replaced, so that they remain visible in compiled code.
     */
    @ExplodeLoop
    final boolean matchesClass(final Object receiver) {
        for (final ClassEntry entry : classEntries) {
            if (entry.guard.check(receiver)) {
                /* Classes are disjoint: if the entry is no longer valid, no other entry matches. */
                return entry.assumption.isValid();
            }
        }
        return false;
    }

    final boolean hasValidClasses() {
        for (final ClassEntry entry : classEntries) {
            if (entry.assumption.isValid()) {
                return true;
            }
        }
        return false;
    }

    final int getNumClasses() {
        return classEntries.length;
    }

    final ClassEntry[] getClassEntries() {
        return classEntries;
    }

    final void addClassEntry(final ClassEntry entry) {
        CompilerAsserts.neverPartOfCompilation();
        final ClassEntry[] newEntries = Arrays.copyOf(classEntries, classEntries.length + 1);
        newEntries[classEntries.length] = entry;
        classEntries = newEntries;
    }

    final void clearClassEntries() {
        CompilerAsserts.neverPartOfCompilation();
        classEntries = ClassEntry.NONE;
    }

    final void replaceClassEntry(final ClassEntry oldEntry, final ClassEntry newEntry) {
        CompilerAsserts.neverPartOfCompilation();
        final ClassEntry[] newEntries = classEntries.clone();
        for (int i = 0; i < newEntries.length; i++) {
            if (newEntries[i] == oldEntry) {
                newEntries[i] = newEntry;
            }
        }
        classEntries = newEntries;
    }

    final void removeClassEntry(final ClassEntry oldEntry) {
        CompilerAsserts.neverPartOfCompilation();
        final ClassEntry[] newEntries = new ClassEntry[classEntries.length - 1];
        int i = 0;
        for (final ClassEntry entry : classEntries) {
            if (entry != oldEntry) {
                newEntries[i++] = entry;
            }
        }
        classEntries = newEntries;
    }

    /** Takes over the (outdated) class entries of the node that this node replaces. */
    final void adoptClassEntries(final AbstractDispatchDirectNode oldNode) {
        CompilerAsserts.neverPartOfCompilation();
        classEntries = oldNode.classEntries;
        for (final ClassEntry entry : classEntries) {
            entry.node = this;
        }
    }

    /** A receiver class of a send site together with the assumptions its lookup depends on. */
    static final class ClassEntry {
        static final ClassEntry[] NONE = new ClassEntry[0];

        final LookupClassGuard guard;
        final ClassObject classObject;
        /** The assumption that the lookup in the class still has the same result. */
        final Assumption assumption;
        /** The node of the target that the class resolves to (only read in the interpreter). */
        AbstractDispatchDirectNode node;

        ClassEntry(final LookupClassGuard guard, final ClassObject classObject, final Assumption assumption, final AbstractDispatchDirectNode node) {
            this.guard = guard;
            this.classObject = classObject;
            this.assumption = assumption;
            this.node = node;
        }
    }
}
