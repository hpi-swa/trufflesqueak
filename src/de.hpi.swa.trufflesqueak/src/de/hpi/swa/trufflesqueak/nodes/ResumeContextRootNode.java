/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.frame.MaterializedFrame;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.RootNode;
import com.oracle.truffle.api.profiles.IntValueProfile;

import de.hpi.swa.trufflesqueak.exceptions.ProcessSwitch;
import de.hpi.swa.trufflesqueak.exceptions.Returns.CannotReturnToTarget;
import de.hpi.swa.trufflesqueak.exceptions.Returns.NonLocalReturn;
import de.hpi.swa.trufflesqueak.exceptions.Returns.NonVirtualReturn;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.ContextObject;
import de.hpi.swa.trufflesqueak.util.FrameAccess;

/**
 * Resumes a {@link ContextObject} at its current instruction pointer. The context to resume is
 * passed as a call argument (see {@link FrameAccess#newResumeArguments(ContextObject)}), so that
 * this node only holds on to static, per-code data. There is one call target per code object, see
 * {@link CompiledCodeObject#getResumptionCallTarget()}.
 */
public final class ResumeContextRootNode extends AbstractRootNode {
    private final IntValueProfile instructionPointerProfile = IntValueProfile.createIdentityProfile();
    private final IntValueProfile stackPointerProfile = IntValueProfile.createIdentityProfile();

    public ResumeContextRootNode(final SqueakImageContext image, final CompiledCodeObject code) {
        super(image, code);
    }

    public ResumeContextRootNode(final ResumeContextRootNode original) {
        super(original);
    }

    @Override
    public Object execute(final VirtualFrame frame) {
        final ContextObject context = FrameAccess.getResumedContext(frame);
        assert !context.isDead() : "Terminated contexts cannot be resumed";
        assert context.getMethodOrBlock() == getCode() : "Context resumed with call target of different code object";
        /*
         * Make it so ObjectGraphUtils can find the active context when executing strictly within
         * the active context.
         */
        FrameAccess.setContext(frame, context);
        /*
         * The frame of this Context is on the Truffle stack again. See
         * ContextObject#isPotentiallyActiveOnTruffleStack and
         * AbstractInterpreterNode#ensureContextReceiverIsNotActive.
         */
        context.markAsPotentiallyActiveOnTruffleStack();
        context.clearModifiedSender();
        final int pc = instructionPointerProfile.profile(context.getInstructionPointerForBytecodeLoop());
        final int sp = stackPointerProfile.profile(context.getStackPointer());
        final MaterializedFrame truffleFrame = context.getTruffleFrame();
        /* Resolve any forwarding pointers installed while this Context was suspended off the stack. */
        if (SqueakImageContext.get(this).objectGraphUtils.isUnfollowNeeded()) {
            FrameAccess.resolveForwardingPointers(truffleFrame);
        }
        try {
            if (CompilerDirectives.isPartialEvaluationConstant(pc) && CompilerDirectives.isPartialEvaluationConstant(sp)) {
                return interpreterNode.execute(truffleFrame, pc, sp);
            } else {
                return interpretBytecodeWithBoundary(truffleFrame, pc, sp);
            }
        } catch (final NonLocalReturn | NonVirtualReturn | ProcessSwitch | CannotReturnToTarget e) {
            /*
             * The frame leaves the Truffle stack, its context continues on the heap. Unlike in
             * StartContextRootNode, the context already exists here, so a non-local return from or
             * through this frame can be covered as well.
             */
            context.markAsInactiveOnTruffleStack();
            throw e;
        }
    }

    /*
     * Resumed contexts regularly complete with a non-local return or a process switch. Do not
     * speculate that this call never throws, which would invalidate the code on the first one.
     */
    @TruffleBoundary(transferToInterpreterOnException = false)
    private Object interpretBytecodeWithBoundary(final MaterializedFrame truffleFrame, final int pc, final int sp) {
        return interpreterNode.execute(truffleFrame, pc, sp);
    }

    @Override
    protected boolean isInstrumentable() {
        return false;
    }

    @Override
    protected RootNode cloneUninitialized() {
        return new ResumeContextRootNode(this);
    }

    @Override
    public String toString() {
        CompilerAsserts.neverPartOfCompilation();
        return getCode() + " (resume)";
    }
}
