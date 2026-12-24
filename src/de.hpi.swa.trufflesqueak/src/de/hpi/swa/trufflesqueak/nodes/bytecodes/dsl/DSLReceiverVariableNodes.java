/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.bytecodes.dsl;

import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateUncached;
import com.oracle.truffle.api.dsl.ImportStatic;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.Node;

import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayout;
import de.hpi.swa.trufflesqueak.model.layout.SlotLocation;
import de.hpi.swa.trufflesqueak.nodes.AbstractNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.SqueakObjectAtPut0Node;

/**
 * Stores of unboxed values into instance variables of the receiver. The location of a variable is
 * cached per layout and written directly.
 *
 * <p>
 * These caches are not part of the specializations of the operation on purpose: an operation with
 * an unboxed operand must be quickened again when its operand starts to produce boxed values, and
 * the generated code only does that for specializations without guards on cached values.
 * </p>
 */
public final class DSLReceiverVariableNodes {
    private DSLReceiverVariableNodes() {
    }

    @GenerateInline
    @GenerateCached(false)
    @GenerateUncached
    @ImportStatic(DSLSendNodes.class)
    public abstract static class WriteLongNode extends AbstractNode {
        public abstract void execute(Node node, Object receiver, int index, long value);

        @Specialization(guards = {"receiver.getLayout() == cachedLayout",
                        "location.isLong()"}, assumptions = "cachedLayout.getValidAssumption()", limit = "POINTERS_LAYOUT_LIMIT", excludeForUncached = true)
        static void doCached(final PointersObject receiver, @SuppressWarnings("unused") final int index, final long value,
                        @SuppressWarnings("unused") @Cached("receiver.getLayout()") final ObjectLayout cachedLayout,
                        @SuppressWarnings("unused") @Cached("cachedLayout.getLocation(index)") final SlotLocation location,
                        @Cached("location.isExtension()") final boolean isExtension,
                        @Cached("location.getAddressOrOffset()") final long addressOrOffset,
                        @Cached("location.getUsedMask()") final int usedMask) {
            SlotLocation.writeLong(receiver, isExtension, addressOrOffset, usedMask, value);
        }

        /* Does not replace doCached: the first store into a variable changes the layout. */
        @Specialization
        static void doGeneric(final Node node, final Object receiver, final int index, final long value,
                        @Cached final SqueakObjectAtPut0Node atPut0Node) {
            atPut0Node.execute(node, receiver, index, value);
        }
    }

    @GenerateInline
    @GenerateCached(false)
    @GenerateUncached
    @ImportStatic(DSLSendNodes.class)
    public abstract static class WriteDoubleNode extends AbstractNode {
        public abstract void execute(Node node, Object receiver, int index, double value);

        @Specialization(guards = {"receiver.getLayout() == cachedLayout",
                        "location.isDouble()"}, assumptions = "cachedLayout.getValidAssumption()", limit = "POINTERS_LAYOUT_LIMIT", excludeForUncached = true)
        static void doCached(final PointersObject receiver, @SuppressWarnings("unused") final int index, final double value,
                        @SuppressWarnings("unused") @Cached("receiver.getLayout()") final ObjectLayout cachedLayout,
                        @SuppressWarnings("unused") @Cached("cachedLayout.getLocation(index)") final SlotLocation location,
                        @Cached("location.isExtension()") final boolean isExtension,
                        @Cached("location.getAddressOrOffset()") final long addressOrOffset,
                        @Cached("location.getUsedMask()") final int usedMask) {
            SlotLocation.writeDouble(receiver, isExtension, addressOrOffset, usedMask, value);
        }

        @Specialization
        static void doGeneric(final Node node, final Object receiver, final int index, final double value,
                        @Cached final SqueakObjectAtPut0Node atPut0Node) {
            atPut0Node.execute(node, receiver, index, value);
        }
    }

    @GenerateInline
    @GenerateCached(false)
    @GenerateUncached
    @ImportStatic(DSLSendNodes.class)
    public abstract static class WriteBooleanNode extends AbstractNode {
        public abstract void execute(Node node, Object receiver, int index, boolean value);

        @Specialization(guards = {"receiver.getLayout() == cachedLayout",
                        "location.isBool()"}, assumptions = "cachedLayout.getValidAssumption()", limit = "POINTERS_LAYOUT_LIMIT", excludeForUncached = true)
        static void doCached(final PointersObject receiver, @SuppressWarnings("unused") final int index, final boolean value,
                        @SuppressWarnings("unused") @Cached("receiver.getLayout()") final ObjectLayout cachedLayout,
                        @SuppressWarnings("unused") @Cached("cachedLayout.getLocation(index)") final SlotLocation location,
                        @Cached("location.isExtension()") final boolean isExtension,
                        @Cached("location.getAddressOrOffset()") final long addressOrOffset,
                        @Cached("location.getUsedMask()") final int usedMask) {
            SlotLocation.writeBoolean(receiver, isExtension, addressOrOffset, usedMask, value);
        }

        @Specialization
        static void doGeneric(final Node node, final Object receiver, final int index, final boolean value,
                        @Cached final SqueakObjectAtPut0Node atPut0Node) {
            atPut0Node.execute(node, receiver, index, value);
        }
    }
}
