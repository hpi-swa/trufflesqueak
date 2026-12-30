/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.primitives.impl;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.List;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Exclusive;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateNodeFactory;
import com.oracle.truffle.api.dsl.ImportStatic;
import com.oracle.truffle.api.dsl.NodeFactory;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;
import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.image.SqueakImageWriter;
import de.hpi.swa.trufflesqueak.io.SqueakDisplay;
import de.hpi.swa.trufflesqueak.io.SqueakIOConstants;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.ContextObject;
import de.hpi.swa.trufflesqueak.model.FloatObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.model.VariablePointersObject;
import de.hpi.swa.trufflesqueak.model.WeakVariablePointersObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.CHARACTER_SCANNER;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.FORM;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.POINT;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.SPECIAL_OBJECT;
import de.hpi.swa.trufflesqueak.nodes.AbstractNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectInstSizeNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectReadNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.VariablePointersObjectReadNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.VariablePointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.WeakVariablePointersObjectReadNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.WeakVariablePointersObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectReadNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectSizeNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.ArrayObjectNodes.ArrayObjectWriteNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveFactoryHolder;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.AbstractPrimitiveNode.AbstractPrimitiveWithFrameNode;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive0WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive1WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive2WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive3WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive4WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive6WithFallback;
import de.hpi.swa.trufflesqueak.nodes.primitives.SqueakPrimitive;
import de.hpi.swa.trufflesqueak.util.FrameAccess;
import de.hpi.swa.trufflesqueak.util.UnsafeUtils;

public final class IOPrimitives extends AbstractPrimitiveFactoryHolder {

    /* primitiveMousePoint (#90) no longer in use, support dropped in TruffleSqueak. */

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 91)
    protected abstract static class PrimTestDisplayDepthNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        protected final boolean doTest(@SuppressWarnings("unused") final Object receiver, final long depth) {
            if (getContext().getDisplay() != null) {
                // TODO: support all depths ({1, 2, 4, 8, 16, 32} and negative values)?
                return BooleanObject.wrap(depth == 32);
            } else {
                return BooleanObject.wrap(depth % 2 == 0);
            }
        }
    }

    /* primitiveSetDisplayMode (#92) no longer in use, support dropped in TruffleSqueak. */

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 93)
    protected abstract static class PrimInputSemaphoreNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        protected final Object doSet(final Object receiver, final long semaIndex) {
            final SqueakDisplay display = getContext().getDisplay();
            if (display != null) {
                display.setInputSemaphoreIndex((int) semaIndex);
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @ImportStatic(SqueakIOConstants.class)
    @SqueakPrimitive(indices = 94)
    protected abstract static class PrimGetNextEventNode extends AbstractPrimitiveNode implements Primitive1WithFallback {

        @Specialization(guards = "arraySizeNode.execute(node, targetArray) == EVENT_SIZE", limit = "1")
        protected final PointersObject doGetNext(final PointersObject eventSensor, final ArrayObject targetArray,
                        @SuppressWarnings("unused") @Bind final Node node,
                        @SuppressWarnings("unused") @Cached final ArrayObjectSizeNode arraySizeNode) {
            final SqueakDisplay display = getContext().getDisplay();
            if (display != null) {
                final long[] event = display.getNextEvent();
                targetArray.setStorage(event != null ? event : new long[SqueakIOConstants.EVENT_SIZE]);
            } else {
                targetArray.setStorage(new long[SqueakIOConstants.EVENT_SIZE]);
            }
            return eventSensor;
        }
    }

    /** Primitive 96 (primitiveCopyBits) not in use anymore. */

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 97)
    protected abstract static class PrimSnapshotNode extends AbstractPrimitiveWithFrameNode implements Primitive0WithFallback {

        @Specialization
        protected static final boolean doSnapshot(final VirtualFrame frame, @SuppressWarnings("unused") final PointersObject receiver,
                        @Bind final SqueakImageContext image) {
            writeImage(image, FrameAccess.getOrCreateContextWithFrame(frame));
            /* Return false to signal that the image is not resuming. */
            return BooleanObject.FALSE;
        }

        @TruffleBoundary
        private static void writeImage(final SqueakImageContext image, final ContextObject thisContext) {
            /* Ensure all forwarded objects are removed. */
            image.objectGraphUtils.unfollow();
            /* Push true on stack for saved snapshot. */
            thisContext.push(BooleanObject.TRUE);
            final boolean success;
            try {
                success = SqueakImageWriter.write(image, thisContext);
            } finally {
                /* Pop true again. */
                thisContext.pop();
            }
            if (!success) {
                /* The image raises an error if the primitive fails. */
                throw PrimitiveFailed.GENERIC_ERROR;
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 98)
    protected abstract static class PrimStoreImageSegmentNode extends AbstractPrimitiveNode implements Primitive3WithFallback {

        @SuppressWarnings("unused")
        @Specialization(guards = "segmentWordArray.isIntType()")
        protected static final Object doStore(final Object receiver, final ArrayObject rootsArray, final NativeObject segmentWordArray, final ArrayObject outPointerArray) {
            /*
             * TODO: implement primitive. In the meantime, pretend this primitive succeeds so that
             * some tests (e.g. BitmapStreamTests) run quickly.
             */
            throw PrimitiveFailed.GENERIC_ERROR;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 99)
    protected abstract static class PrimLoadImageSegmentNode extends AbstractPrimitiveNode implements Primitive2WithFallback {

        @SuppressWarnings("unused")
        @Specialization(guards = "segmentWordArray.isIntType()")
        protected static final ArrayObject doLoad(final Object receiver, final NativeObject segmentWordArray, final ArrayObject outPointerArray) {
            /*
             * TODO: implement primitive. In the meantime, pretend this primitive succeeds so that
             * some tests (e.g. BitmapStreamTests) run quickly.
             */
            throw PrimitiveFailed.GENERIC_ERROR;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 101)
    protected abstract static class PrimBeCursor1Node extends AbstractPrimitiveNode implements Primitive0WithFallback {
        @Specialization
        protected final PointersObject doCursor(final PointersObject receiver,
                        @Cached final AbstractPointersObjectReadNode cursorReadNode,
                        @Cached final AbstractPointersObjectReadNode offsetReadNode) {
            final SqueakDisplay display = getContext().getDisplay();
            if (display != null) {
                final PointersObject offset = receiver.getFormOffset(cursorReadNode);
                final int offsetX = Math.abs(offsetReadNode.executeInt(offset, POINT.X));
                final int offsetY = Math.abs(offsetReadNode.executeInt(offset, POINT.Y));
                display.setCursor(receiver.getFormBits(cursorReadNode), null, receiver.getFormWidth(cursorReadNode), receiver.getFormHeight(cursorReadNode),
                                receiver.getFormDepth(cursorReadNode), offsetX, offsetY);
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 101)
    protected abstract static class PrimBeCursor2Node extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        protected final PointersObject doCursor(final PointersObject receiver, final PointersObject maskObject,
                        @Bind final Node node,
                        @Cached final AbstractPointersObjectReadNode cursorReadNode,
                        @Cached final AbstractPointersObjectReadNode offsetReadNode,
                        @Cached final InlinedConditionProfile depthProfile) {
            final SqueakDisplay display = getContext().getDisplay();
            if (display != null) {
                final int[] words = receiver.getFormBits(cursorReadNode);
                final int depth = receiver.getFormDepth(cursorReadNode);
                final int height = receiver.getFormHeight(cursorReadNode);
                final int width = receiver.getFormWidth(cursorReadNode);
                final PointersObject offset = receiver.getFormOffset(cursorReadNode);
                final int offsetX = Math.abs(offsetReadNode.executeInt(offset, POINT.X));
                final int offsetY = Math.abs(offsetReadNode.executeInt(offset, POINT.Y));
                final int[] mask;
                if (depthProfile.profile(node, depth == 1)) {
                    mask = cursorReadNode.executeNative(maskObject, FORM.BITS).getIntStorage();
                } else {
                    mask = null;
                }
                display.setCursor(words, mask, width, height, depth, offsetX, offsetY);
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 102)
    protected abstract static class PrimBeDisplayNode extends AbstractPrimitiveNode implements Primitive0WithFallback {

        @Specialization(guards = {"receiver.size() >= 4"})
        protected final boolean doDisplay(final PointersObject receiver) {
            final SqueakImageContext image = getContext();
            final SqueakDisplay display = image.getDisplay();
            if (display != null) {
                image.setSpecialObject(SPECIAL_OBJECT.THE_DISPLAY, receiver);
                display.open(receiver);
                return BooleanObject.TRUE;
            } else {
                return BooleanObject.FALSE;
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 103)
    protected abstract static class PrimScanCharactersNode extends AbstractPrimitiveNode implements Primitive6WithFallback {
        private static final long END_OF_RUN = 257 - 1;
        private static final long CROSSED_X = 258 - 1;

        @Specialization(guards = {"startIndex > 0", "stopIndex > 0", "sourceString.isByteType()", "stopIndex <= sourceString.getByteLength()", "receiver.size() >= 4",
                        "arraySizeNode.execute(node, stops) >= 258", "hasCorrectSlots(pointersReadNode, arraySizeNode, node, receiver)"}, limit = "1")
        protected static final Object doScan(final PointersObject receiver, final long startIndex, final long stopIndex, final NativeObject sourceString, final long rightX,
                        final ArrayObject stops, final long kernData,
                        @Bind final Node node,
                        @Cached final AbstractPointersObjectReadNode pointersReadNode,
                        @Cached final AbstractPointersObjectWriteNode pointersWriteNode,
                        @Cached final ArrayObjectSizeNode arraySizeNode,
                        @Cached final ArrayObjectReadNode arrayReadNode) {
            final ArrayObject scanXTable = pointersReadNode.executeArray(receiver, CHARACTER_SCANNER.XTABLE);
            final ArrayObject scanMap = pointersReadNode.executeArray(receiver, CHARACTER_SCANNER.MAP);

            final int maxGlyph = arraySizeNode.execute(node, scanXTable) - 2;
            long scanDestX = pointersReadNode.executeLong(receiver, CHARACTER_SCANNER.DEST_X);
            long scanLastIndex = startIndex;
            while (scanLastIndex <= stopIndex) {
                final long ascii = sourceString.getByte(scanLastIndex - 1) & 0xFF;
                final Object stopReason = arrayReadNode.execute(node, stops, ascii);
                if (stopReason != NilObject.SINGLETON) {
                    storeStateInReceiver(pointersWriteNode, receiver, scanDestX, scanLastIndex);
                    return stopReason;
                }
                if (!(arrayReadNode.execute(node, scanMap, ascii) instanceof final Long glyphIndex) || glyphIndex < 0 || glyphIndex > maxGlyph) {
                    throw PrimitiveFailed.throwBadIndexInInterpreter();
                }
                if (!(arrayReadNode.execute(node, scanXTable, glyphIndex) instanceof final Long sourceX1) ||
                                !(arrayReadNode.execute(node, scanXTable, glyphIndex + 1) instanceof final Long sourceX2)) {
                    throw PrimitiveFailed.throwBadIndexInInterpreter();
                }
                final long nextDestX = scanDestX + sourceX2 - sourceX1;
                if (nextDestX > rightX) {
                    storeStateInReceiver(pointersWriteNode, receiver, scanDestX, scanLastIndex);
                    return arrayReadNode.execute(node, stops, CROSSED_X);
                }
                scanDestX = nextDestX + kernData;
                if (nextDestX < 0 || scanDestX < 0) {
                    throw PrimitiveFailed.andTransferToInterpreter();
                }
                scanLastIndex++;
            }
            storeStateInReceiver(pointersWriteNode, receiver, scanDestX, stopIndex);
            return arrayReadNode.execute(node, stops, END_OF_RUN);
        }

        private static void storeStateInReceiver(final AbstractPointersObjectWriteNode writeNode, final PointersObject receiver, final long scanDestX,
                        final long scanLastIndex) {
            writeNode.execute(receiver, CHARACTER_SCANNER.DEST_X, scanDestX);
            writeNode.execute(receiver, CHARACTER_SCANNER.LAST_INDEX, scanLastIndex);
        }

        protected static final boolean hasCorrectSlots(final AbstractPointersObjectReadNode readNode, final ArrayObjectSizeNode arraySizeNode, final Node inlineTarget, final PointersObject receiver) {
            return readNode.execute(receiver, CHARACTER_SCANNER.DEST_X) instanceof final Long scanDestX && scanDestX >= 0 &&
                            readNode.execute(receiver, CHARACTER_SCANNER.LAST_INDEX) instanceof Long &&
                            readNode.execute(receiver, CHARACTER_SCANNER.XTABLE) instanceof ArrayObject &&
                            readNode.execute(receiver, CHARACTER_SCANNER.MAP) instanceof final ArrayObject scanMap && arraySizeNode.execute(inlineTarget, scanMap) == 256;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 105)
    protected abstract static class PrimStringReplaceNode extends AbstractPrimitiveNode implements Primitive4WithFallback {
        @Specialization
        protected static final NativeObject doNative(final NativeObject rcvr, final long start, final long stop, final Object repl, final long replStart,
                        @Bind final Node node,
                        @Cached final NativeObjectReplaceNode replaceNode) {
            replaceNode.execute(node, rcvr, start, stop, repl, replStart);
            return rcvr;
        }

        @Specialization
        protected static final ArrayObject doArray(final ArrayObject rcvr, final long start, final long stop, final Object repl, final long replStart,
                        @Bind final Node node,
                        @Cached final ArrayObjectReplaceNode replaceNode) {
            replaceNode.execute(node, rcvr, start, stop, repl, replStart);
            return rcvr;
        }

        @Specialization
        protected static final PointersObject doPointers(final PointersObject rcvr, final long start, final long stop, final Object repl, final long replStart,
                        @Bind final Node node,
                        @Cached final PointersObjectReplaceNode replaceNode) {
            replaceNode.execute(node, rcvr, start, stop, repl, replStart);
            return rcvr;
        }

        @Specialization
        protected static final VariablePointersObject doPointers(final VariablePointersObject rcvr, final long start, final long stop, final Object repl, final long replStart,
                        @Bind final Node node,
                        @Cached final VariablePointersObjectReplaceNode replaceNode) {
            replaceNode.execute(node, rcvr, start, stop, repl, replStart);
            return rcvr;
        }

        @Specialization
        protected static final WeakVariablePointersObject doWeakPointers(final WeakVariablePointersObject rcvr, final long start, final long stop, final Object repl, final long replStart,
                        @Bind final Node node,
                        @Cached final WeakPointersObjectReplaceNode replaceNode) {
            replaceNode.execute(node, rcvr, start, stop, repl, replStart);
            return rcvr;
        }

        @Specialization
        protected static final CompiledCodeObject doMethod(final CompiledCodeObject rcvr, final long start, final long stop, final CompiledCodeObject repl, final long replStart,
                        @Bind final Node node,
                        @Exclusive @Cached final InlinedBranchProfile errorProfile) {
            if (!inBounds(rcvr.instsize(), rcvr.size(), start, stop, repl.instsize(), repl.size(), replStart) || replStart - 1 > repl.size()) {
                errorProfile.enter(node);
                throw PrimitiveFailed.BAD_INDEX;
            }
            if (start <= stop) {
                final int rcvrOffset = rcvr.getBytecodeOffset();
                final int replOffset = repl.getBytecodeOffset();
                if (start <= rcvrOffset || replStart <= replOffset) {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
                rcvr.copyBytesFrom(repl, (int) (replStart - 1 - replOffset), (int) (start - 1 - rcvrOffset), (int) (1 + stop - start));
            }
            return rcvr;
        }

        /* FloatObject specialization used by Cuis 5.0. */
        @SuppressWarnings("unused")
        @Specialization(guards = {"repl.isIntType()"})
        protected static final FloatObject doFloat(final FloatObject rcvr, final long start, final long stop, final NativeObject repl, final long replStart,
                        @Bind final Node node,
                        @Exclusive @Cached final InlinedBranchProfile errorProfile) {
            if (!inBounds(rcvr.instsize(), rcvr.size(), start, stop, repl.instsize(), repl.getIntLength(), replStart)) {
                errorProfile.enter(node);
                throw PrimitiveFailed.GENERIC_ERROR;
            }
            // Native int storage keeps the low word first, while FloatObject exposes the high word first.
            final long replFirstIndex = replStart - 1;
            final long replLastIndex = replFirstIndex + (stop - start);
            if (start <= 1 && stop >= 1) {
                rcvr.setHigh(Integer.toUnsignedLong(repl.getInt(replLastIndex)));
            }
            if (start <= 2 && stop >= 2) {
                rcvr.setLow(Integer.toUnsignedLong(repl.getInt(replFirstIndex)));
            }
            return rcvr;
        }

        private static boolean inBounds(final int arrayLength, final long start, final long stop, final int replLength, final long replStart) {
            // Subtract the source start from its capacity instead of adding it to the copy range.
            return start >= 1 && start - 1 <= stop && stop <= arrayLength && replStart >= 1 && stop - start <= replLength - replStart;
        }

        private static boolean inBounds(final int arrayInstSize, final int arrayLength, final long start, final long stop, final int replInstSize, final int replLength, final long replStart) {
            return inBounds(arrayLength - arrayInstSize, start, stop, replLength - replInstSize, replStart);
        }

        @GenerateInline
        @GenerateCached(false)
        protected abstract static class ArrayObjectReplaceNode extends AbstractNode {

            protected abstract void execute(Node node, ArrayObject rcvr, long start, long stop, Object repl, long replStart);

            @SuppressWarnings("unused")
            @Specialization(guards = {"rcvr.isEmptyType()", "repl.isEmptyType()"})
            protected static final void doEmptyArrays(final Node node, final ArrayObject rcvr, final long start, final long stop, final ArrayObject repl, final long replStart,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                if (!inBounds(rcvr.getEmptyLength(), start, stop, repl.getEmptyLength(), replStart)) {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
                // Nothing to do.
            }

            /*
             * Fresh Arrays use the empty strategy. Instead of storing element-wise, which transitions
             * the receiver on the first store and then checks each element, allocate a storage of the
             * right type and copy the elements at once.
             */
            @Specialization(guards = {"rcvr.isEmptyType()", "repl.isBooleanType()"})
            protected static final void doEmptyArrayAndBooleans(final Node node, final ArrayObject rcvr, final long start, final long stop, final ArrayObject repl, final long replStart,
                            @Exclusive @Cached final InlinedConditionProfile isFullCopyProfile,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                final int length = rcvr.getEmptyLength();
                final byte[] source = repl.getBooleanStorage();
                if (!inBounds(length, start, stop, source.length, replStart)) {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
                final int count = (int) (1 + stop - start);
                if (isFullCopyProfile.profile(node, count == length)) {
                    if (length > 0) {
                        rcvr.setStorage(Arrays.copyOfRange(source, (int) replStart - 1, (int) replStart - 1 + length));
                    }
                } else if (count > 0) {
                    final byte[] storage = new byte[length];
                    System.arraycopy(source, (int) replStart - 1, storage, (int) start - 1, count);
                    rcvr.setStorage(storage);
                }
            }

            @Specialization(guards = {"rcvr.isEmptyType()", "repl.isCharType()"})
            protected static final void doEmptyArrayAndChars(final Node node, final ArrayObject rcvr, final long start, final long stop, final ArrayObject repl, final long replStart,
                            @Exclusive @Cached final InlinedConditionProfile isFullCopyProfile,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                final int length = rcvr.getEmptyLength();
                final char[] source = repl.getCharStorage();
                if (!inBounds(length, start, stop, source.length, replStart)) {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
                final int count = (int) (1 + stop - start);
                if (isFullCopyProfile.profile(node, count == length)) {
                    if (length > 0) {
                        rcvr.setStorage(Arrays.copyOfRange(source, (int) replStart - 1, (int) replStart - 1 + length));
                    }
                } else if (count > 0) {
                    final char[] storage = new char[length];
                    Arrays.fill(storage, 0, (int) start - 1, ArrayObject.CHAR_NIL_TAG);
                    Arrays.fill(storage, (int) stop, length, ArrayObject.CHAR_NIL_TAG);
                    System.arraycopy(source, (int) replStart - 1, storage, (int) start - 1, count);
                    rcvr.setStorage(storage);
                }
            }

            @Specialization(guards = {"rcvr.isEmptyType()", "repl.isLongType()"})
            protected static final void doEmptyArrayAndLongs(final Node node, final ArrayObject rcvr, final long start, final long stop, final ArrayObject repl, final long replStart,
                            @Exclusive @Cached final InlinedConditionProfile isFullCopyProfile,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                final int length = rcvr.getEmptyLength();
                final long[] source = repl.getLongStorage();
                if (!inBounds(length, start, stop, source.length, replStart)) {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
                final int count = (int) (1 + stop - start);
                if (isFullCopyProfile.profile(node, count == length)) {
                    if (length > 0) {
                        rcvr.setStorage(Arrays.copyOfRange(source, (int) replStart - 1, (int) replStart - 1 + length));
                    }
                } else if (count > 0) {
                    final long[] storage = new long[length];
                    Arrays.fill(storage, 0, (int) start - 1, ArrayObject.LONG_NIL_TAG);
                    Arrays.fill(storage, (int) stop, length, ArrayObject.LONG_NIL_TAG);
                    System.arraycopy(source, (int) replStart - 1, storage, (int) start - 1, count);
                    rcvr.setStorage(storage);
                }
            }

            @Specialization(guards = {"rcvr.isEmptyType()", "repl.isDoubleType()"})
            protected static final void doEmptyArrayAndDoubles(final Node node, final ArrayObject rcvr, final long start, final long stop, final ArrayObject repl, final long replStart,
                            @Exclusive @Cached final InlinedConditionProfile isFullCopyProfile,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                final int length = rcvr.getEmptyLength();
                final double[] source = repl.getDoubleStorage();
                if (!inBounds(length, start, stop, source.length, replStart)) {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
                final int count = (int) (1 + stop - start);
                if (isFullCopyProfile.profile(node, count == length)) {
                    if (length > 0) {
                        rcvr.setStorage(Arrays.copyOfRange(source, (int) replStart - 1, (int) replStart - 1 + length));
                    }
                } else if (count > 0) {
                    final double[] storage = new double[length];
                    Arrays.fill(storage, 0, (int) start - 1, ArrayObject.DOUBLE_NIL_TAG);
                    Arrays.fill(storage, (int) stop, length, ArrayObject.DOUBLE_NIL_TAG);
                    System.arraycopy(source, (int) replStart - 1, storage, (int) start - 1, count);
                    rcvr.setStorage(storage);
                }
            }

            @Specialization(guards = {"rcvr.isEmptyType()", "repl.isObjectType()"})
            protected static final void doEmptyArrayAndObjects(final Node node, final ArrayObject rcvr, final long start, final long stop, final ArrayObject repl, final long replStart,
                            @Exclusive @Cached final InlinedConditionProfile isFullCopyProfile,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                final int length = rcvr.getEmptyLength();
                final Object[] source = repl.getObjectStorage();
                if (!inBounds(length, start, stop, source.length, replStart)) {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
                final int count = (int) (1 + stop - start);
                if (isFullCopyProfile.profile(node, count == length)) {
                    if (length > 0) {
                        rcvr.setStorage(Arrays.copyOfRange(source, (int) replStart - 1, (int) replStart - 1 + length));
                    }
                } else if (count > 0) {
                    final Object[] storage = new Object[length];
                    Arrays.fill(storage, 0, (int) start - 1, NilObject.SINGLETON);
                    Arrays.fill(storage, (int) stop, length, NilObject.SINGLETON);
                    System.arraycopy(source, (int) replStart - 1, storage, (int) start - 1, count);
                    rcvr.setStorage(storage);
                }
            }

            @Specialization(guards = {"rcvr.isBooleanType()", "repl.isBooleanType()"})
            protected static final void doArraysOfBooleans(final Node node, final ArrayObject rcvr, final long start, final long stop, final ArrayObject repl, final long replStart,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                if (inBounds(rcvr.getBooleanLength(), start, stop, repl.getBooleanLength(), replStart)) {
                    UnsafeUtils.copyBytes(repl.getBooleanStorage(), replStart - 1, rcvr.getBooleanStorage(), start - 1, 1 + stop - start);
                } else {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
            }

            @Specialization(guards = {"rcvr.isCharType()", "repl.isCharType()"})
            protected static final void doArraysOfChars(final Node node, final ArrayObject rcvr, final long start, final long stop, final ArrayObject repl, final long replStart,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                if (inBounds(rcvr.getCharLength(), start, stop, repl.getCharLength(), replStart)) {
                    UnsafeUtils.copyChars(repl.getCharStorage(), replStart - 1, rcvr.getCharStorage(), start - 1, 1 + stop - start);
                } else {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
            }

            @Specialization(guards = {"rcvr.isLongType()", "repl.isLongType()"})
            protected static final void doArraysOfLongs(final Node node, final ArrayObject rcvr, final long start, final long stop, final ArrayObject repl, final long replStart,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                if (inBounds(rcvr.getLongLength(), start, stop, repl.getLongLength(), replStart)) {
                    UnsafeUtils.copyLongs(repl.getLongStorage(), replStart - 1, rcvr.getLongStorage(), start - 1, 1 + stop - start);
                } else {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
            }

            @Specialization(guards = {"rcvr.isDoubleType()", "repl.isDoubleType()"})
            protected static final void doArraysOfDoubles(final Node node, final ArrayObject rcvr, final long start, final long stop, final ArrayObject repl, final long replStart,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                if (inBounds(rcvr.getDoubleLength(), start, stop, repl.getDoubleLength(), replStart)) {
                    UnsafeUtils.copyDoubles(repl.getDoubleStorage(), replStart - 1, rcvr.getDoubleStorage(), start - 1, 1 + stop - start);
                } else {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
            }

            @Specialization(guards = {"rcvr.isObjectType()", "repl.isObjectType()"})
            protected static final void doArraysOfObjects(final Node node, final ArrayObject rcvr, final long start, final long stop, final ArrayObject repl, final long replStart,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                if (inBounds(rcvr.getObjectLength(), start, stop, repl.getObjectLength(), replStart)) {
                    System.arraycopy(repl.getObjectStorage(), (int) replStart - 1, rcvr.getObjectStorage(), (int) start - 1, (int) (1 + stop - start));
                } else {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
            }

            @Specialization(guards = {"!rcvr.hasSameStorageType(repl)"})
            protected static final void doArraysWithDifferenStorageTypes(final Node node, final ArrayObject rcvr, final long start, final long stop, final ArrayObject repl, final long replStart,
                            @Exclusive @Cached final ArrayObjectSizeNode sizeNode,
                            @Exclusive @Cached final ArrayObjectSizeNode replSizeNode,
                            @Cached final ArrayObjectReadNode readNode,
                            @Exclusive @Cached final ArrayObjectWriteNode writeNode,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                if (!inBounds(sizeNode.execute(node, rcvr), start, stop, replSizeNode.execute(node, repl), replStart)) {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
                final long repOff = replStart - start;
                for (long i = start - 1; i < stop; i++) {
                    writeNode.execute(node, rcvr, i, readNode.execute(node, repl, repOff + i));
                }
            }

            @Specialization
            protected static final void doArrayObjectPointers(final Node node, final ArrayObject rcvr, final long start, final long stop, final VariablePointersObject repl, final long replStart,
                            @Exclusive @Cached final ArrayObjectSizeNode sizeNode,
                            @Cached final VariablePointersObjectReadNode readNode,
                            @Exclusive @Cached final ArrayObjectWriteNode writeNode,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                final int replInstSize = repl.instsize();
                if (!inBounds(rcvr.instsize(), sizeNode.execute(node, rcvr), start, stop, replInstSize, repl.size(), replStart)) {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
                final long repOff = replInstSize + replStart - start;
                for (long i = start - 1; i < stop; i++) {
                    writeNode.execute(node, rcvr, i, readNode.execute(repl, repOff + i));
                }
            }

            @Specialization
            protected static final void doArrayObjectWeakPointers(final Node node, final ArrayObject rcvr, final long start, final long stop, final WeakVariablePointersObject repl,
                            final long replStart,
                            @Exclusive @Cached final ArrayObjectSizeNode sizeNode,
                            @Cached final WeakVariablePointersObjectReadNode readNode,
                            @Exclusive @Cached final ArrayObjectWriteNode writeNode,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                final int replInstSize = repl.instsize();
                if (!inBounds(rcvr.instsize(), sizeNode.execute(node, rcvr), start, stop, replInstSize, repl.size(), replStart)) {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
                final long repOff = replInstSize + replStart - start;
                for (long i = start - 1; i < stop; i++) {
                    writeNode.execute(node, rcvr, i, readNode.execute(repl, repOff + i));
                }
            }

            @SuppressWarnings("unused")
            @Fallback
            protected static final void doFail(final Node node, final ArrayObject rcvr, final long start, final long stop, final Object repl, final long replStart) {
                throw PrimitiveFailed.GENERIC_ERROR;
            }
        }

        @GenerateInline
        @GenerateCached(false)
        protected abstract static class NativeObjectReplaceNode extends AbstractNode {
            protected abstract void execute(Node node, NativeObject rcvr, long start, long stop, Object repl, long replStart);

            @Specialization(guards = {"rcvr.isByteType()", "repl.isByteType()"})
            protected static final void doNativeBytes(final Node node, final NativeObject rcvr, final long start, final long stop, final NativeObject repl, final long replStart,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                if (inBounds(rcvr.getByteLength(), start, stop, repl.getByteLength(), replStart)) {
                    UnsafeUtils.copyBytes(repl.getByteStorage(), replStart - 1, rcvr.getByteStorage(), start - 1, 1 + stop - start);
                } else {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
            }

            @Specialization(guards = {"rcvr.isShortType()", "repl.isShortType()"})
            protected static final void doNativeShorts(final Node node, final NativeObject rcvr, final long start, final long stop, final NativeObject repl, final long replStart,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                if (inBounds(rcvr.getShortLength(), start, stop, repl.getShortLength(), replStart)) {
                    UnsafeUtils.copyShorts(repl.getShortStorage(), replStart - 1, rcvr.getShortStorage(), start - 1, 1 + stop - start);
                } else {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
            }

            @Specialization(guards = {"rcvr.isIntType()", "repl.isIntType()"})
            protected static final void doNativeInts(final Node node, final NativeObject rcvr, final long start, final long stop, final NativeObject repl, final long replStart,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                if (inBounds(rcvr.getIntLength(), start, stop, repl.getIntLength(), replStart)) {
                    UnsafeUtils.copyInts(repl.getIntStorage(), replStart - 1, rcvr.getIntStorage(), start - 1, 1 + stop - start);
                } else {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
            }

            @Specialization(guards = {"rcvr.isLongType()", "repl.isLongType()"})
            protected static final void doNativeLongs(final Node node, final NativeObject rcvr, final long start, final long stop, final NativeObject repl, final long replStart,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                if (inBounds(rcvr.getLongLength(), start, stop, repl.getLongLength(), replStart)) {
                    UnsafeUtils.copyLongs(repl.getLongStorage(), replStart - 1, rcvr.getLongStorage(), start - 1, 1 + stop - start);
                } else {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
            }

            @SuppressWarnings("unused")
            @Fallback
            protected static final void doFail(final NativeObject rcvr, final long start, final long stop, final Object repl, final long replStart) {
                throw PrimitiveFailed.GENERIC_ERROR;
            }
        }

        @GenerateInline
        @GenerateCached(false)
        protected abstract static class PointersObjectReplaceNode extends AbstractNode {
            protected abstract void execute(Node node, PointersObject rcvr, long start, long stop, Object repl, long replStart);

            @Specialization
            protected static final void doPointers(final Node node, final PointersObject rcvr, final long start, final long stop, final VariablePointersObject repl, final long replStart,
                            @Exclusive @Cached final AbstractPointersObjectInstSizeNode rcvrSizeNode,
                            @Exclusive @Cached final AbstractPointersObjectInstSizeNode replSizeNode,
                            @Cached final AbstractPointersObjectReadNode readNode,
                            @Exclusive @Cached final AbstractPointersObjectWriteNode writeNode,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                final int rcvrSize = rcvrSizeNode.execute(node, rcvr);
                final int replSize = replSizeNode.execute(node, repl);
                if (inBounds(rcvrSize, rcvrSize, start, stop, replSize, replSize, replStart)) {
                    final long repOff = replStart - start;
                    for (long i = start - 1; i < stop; i++) {
                        writeNode.execute(rcvr, i, readNode.execute(repl, repOff + i));
                    }
                } else {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
            }

            @Specialization
            protected static final void doPointersArray(final Node node, final PointersObject rcvr, final long start, final long stop, final ArrayObject repl, final long replStart,
                            @Exclusive @Cached final AbstractPointersObjectInstSizeNode rcvrSizeNode,
                            @Cached final ArrayObjectSizeNode sizeNode,
                            @Cached final ArrayObjectReadNode readNode,
                            @Exclusive @Cached final AbstractPointersObjectWriteNode writeNode,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                final int rcvrSize = rcvrSizeNode.execute(node, rcvr);
                if (!inBounds(rcvrSize, rcvrSize, start, stop, repl.instsize(), sizeNode.execute(node, repl), replStart)) {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
                final long repOff = replStart - start;
                for (long i = start - 1; i < stop; i++) {
                    writeNode.execute(rcvr, i, readNode.execute(node, repl, repOff + i));
                }
            }

            @SuppressWarnings("unused")
            @Fallback
            protected static final void doFail(final PointersObject rcvr, final long start, final long stop, final Object repl, final long replStart) {
                throw PrimitiveFailed.GENERIC_ERROR;
            }
        }

        @GenerateInline
        @GenerateCached(false)
        protected abstract static class VariablePointersObjectReplaceNode extends AbstractNode {
            protected abstract void execute(Node node, VariablePointersObject rcvr, long start, long stop, Object repl, long replStart);

            @Specialization
            protected static final void doVariablePointers(final Node node, final VariablePointersObject rcvr, final long start, final long stop, final VariablePointersObject repl,
                            final long replStart,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                if (!inBounds(rcvr.getVariablePartSize(), start, stop, repl.getVariablePartSize(), replStart)) {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
                System.arraycopy(repl.getVariablePart(), (int) (replStart - 1), rcvr.getVariablePart(), (int) (start - 1), (int) (1 + stop - start));
            }

            @Specialization
            protected static final void doVariablePointersArray(final Node node, final VariablePointersObject rcvr, final long start, final long stop, final ArrayObject repl, final long replStart,
                            @Exclusive @Cached final AbstractPointersObjectInstSizeNode rcvrInstSizeNode,
                            @Cached final ArrayObjectSizeNode sizeNode,
                            @Cached final ArrayObjectReadNode readNode,
                            @Exclusive @Cached final VariablePointersObjectWriteNode writeNode,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                final int rcvrInstSize = rcvrInstSizeNode.execute(node, rcvr);
                if (!inBounds(rcvrInstSize, rcvrInstSize + rcvr.getVariablePartSize(), start, stop, repl.instsize(), sizeNode.execute(node, repl), replStart)) {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
                final long repOff = replStart - start;
                for (long i = start - 1; i < stop; i++) {
                    writeNode.execute(rcvr, rcvrInstSize + i, readNode.execute(node, repl, repOff + i));
                }
            }

            @SuppressWarnings("unused")
            @Fallback
            protected static final void doFail(final VariablePointersObject rcvr, final long start, final long stop, final Object repl, final long replStart) {
                throw PrimitiveFailed.GENERIC_ERROR;
            }
        }

        @GenerateInline
        @GenerateCached(false)
        protected abstract static class WeakPointersObjectReplaceNode extends AbstractNode {
            protected abstract void execute(Node node, WeakVariablePointersObject rcvr, long start, long stop, Object repl, long replStart);

            @Specialization
            protected static final void doWeakPointers(final Node node, final WeakVariablePointersObject rcvr, final long start, final long stop, final WeakVariablePointersObject repl,
                            final long replStart,
                            @Exclusive @Cached final AbstractPointersObjectInstSizeNode rcvrInstSizeNode,
                            @Exclusive @Cached final AbstractPointersObjectInstSizeNode replInstSizeNode,
                            @Cached final WeakVariablePointersObjectReadNode readNode,
                            @Exclusive @Cached final WeakVariablePointersObjectWriteNode writeNode,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                final int rcvrInstSize = rcvrInstSizeNode.execute(node, rcvr);
                final int replInstSize = replInstSizeNode.execute(node, repl);
                if (!inBounds(rcvrInstSize, rcvrInstSize + rcvr.getVariablePartSize(), start, stop, replInstSize, replInstSize + repl.getVariablePartSize(), replStart)) {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
                final long repOff = replInstSize + replStart - start;
                for (long i = start - 1; i < stop; i++) {
                    writeNode.execute(rcvr, rcvrInstSize + i, readNode.execute(repl, repOff + i));
                }
            }

            @Specialization
            protected static final void doWeakPointersArray(final Node node, final WeakVariablePointersObject rcvr, final long start, final long stop, final ArrayObject repl, final long replStart,
                            @Exclusive @Cached final AbstractPointersObjectInstSizeNode rcvrInstSizeNode,
                            @Cached final ArrayObjectSizeNode sizeNode,
                            @Cached final ArrayObjectReadNode readNode,
                            @Exclusive @Cached final WeakVariablePointersObjectWriteNode writeNode,
                            @Exclusive @Cached final InlinedBranchProfile errorProfile) {
                final int rcvrInstSize = rcvrInstSizeNode.execute(node, rcvr);
                if (!inBounds(rcvrInstSize, rcvrInstSize + rcvr.getVariablePartSize(), start, stop, repl.instsize(), sizeNode.execute(node, repl), replStart)) {
                    errorProfile.enter(node);
                    throw PrimitiveFailed.BAD_INDEX;
                }
                final long repOff = replStart - start;
                for (long i = start - 1; i < stop; i++) {
                    writeNode.execute(rcvr, rcvrInstSize + i, readNode.execute(node, repl, repOff + i));
                }
            }

            @SuppressWarnings("unused")
            @Fallback
            protected static final void doFail(final WeakVariablePointersObject rcvr, final long start, final long stop, final Object repl, final long replStart) {
                throw PrimitiveFailed.GENERIC_ERROR;
            }
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 106)
    public abstract static class PrimScreenSizeNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final Object doScreenSize(@SuppressWarnings("unused") final Object receiver,
                        @Bind final SqueakImageContext image,
                        @Cached final AbstractPointersObjectWriteNode writeNode) {
            final long x;
            final long y;
            final SqueakDisplay display = image.getDisplay();
            if (display != null && display.isVisible()) {
                x = display.getWindowWidth();
                y = display.getWindowHeight();
            } else {
                x = image.flags.getScreenWidth();
                y = image.flags.getScreenHeight();
            }
            return image.asPoint(writeNode, x, y);
        }
    }

    /* primitiveMouseButtons (#107) no longer in use, support dropped in TruffleSqueak. */

    /* primitiveKbd(Next|Peek) (#108|#109) no longer in use, support dropped in TruffleSqueak. */

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 126)
    protected abstract static class PrimDeferDisplayUpdatesNode extends AbstractPrimitiveNode implements Primitive1WithFallback {
        @Specialization
        protected final Object doDefer(final Object receiver, final boolean flag) {
            final SqueakDisplay display = getContext().getDisplay();
            if (display != null) {
                display.setDeferUpdates(flag);
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 127)
    protected abstract static class PrimShowDisplayRectNode extends AbstractPrimitiveNode implements Primitive4WithFallback {
        @Specialization
        protected final PointersObject doShow(final PointersObject receiver, final long left, final long right, final long top, final long bottom) {
            final SqueakDisplay display = getContext().getDisplay();
            if (display != null) {
                display.updateDisplay((int) left, (int) top, (int) right, (int) bottom);
            }
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 133)
    protected abstract static class PrimSetInterruptKeyNode extends AbstractPrimitiveNode implements Primitive1WithFallback {

        @Specialization
        protected static final Object set(final Object receiver, @SuppressWarnings("unused") final long keycode) {
            // TODO: interrupt key is obsolete in image, but maybe still needed in the vm?
            return receiver;
        }
    }

    @GenerateNodeFactory
    @SqueakPrimitive(indices = 140)
    protected abstract static class PrimBeepNode extends AbstractPrimitiveNode implements Primitive0 {
        @Specialization
        protected static final Object doBeep(final Object receiver,
                        @Bind final SqueakImageContext image) {
            printBeepCharacter(image);
            return receiver;
        }

        @TruffleBoundary
        private static void printBeepCharacter(final SqueakImageContext image) {
            final OutputStream out = image.env.out();
            try {
                out.write((char) 7);
                out.flush();
            } catch (IOException e) {
                throw PrimitiveFailed.andTransferToInterpreterWithError(e);
            }
        }
    }

    @Override
    public List<NodeFactory<? extends AbstractPrimitiveNode>> getFactories() {
        return IOPrimitivesFactory.getFactories();
    }
}
