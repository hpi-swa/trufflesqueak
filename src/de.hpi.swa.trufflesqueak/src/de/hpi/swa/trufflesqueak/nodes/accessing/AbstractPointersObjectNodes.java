/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.accessing;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Exclusive;
import com.oracle.truffle.api.dsl.Cached.Shared;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateUncached;
import com.oracle.truffle.api.dsl.ReportPolymorphism;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;

import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.AbstractPointersObject;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.model.VariablePointersObject;
import de.hpi.swa.trufflesqueak.model.WeakVariablePointersObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayout;
import de.hpi.swa.trufflesqueak.model.layout.SlotLocation.AbstractSlotLocationAccessorNode;
import de.hpi.swa.trufflesqueak.model.layout.SlotLocation.IllegalWriteException;
import de.hpi.swa.trufflesqueak.nodes.AbstractNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodesFactory.AbstractPointersObjectReadNodeGen;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodesFactory.AbstractPointersObjectWriteNodeGen;
import de.hpi.swa.trufflesqueak.util.MiscUtils;

/**
 * <h3>Objects with obsolete layouts</h3>
 *
 * When the layout of a class evolves, all existing instances keep their (now obsolete) layout. An
 * obsolete layout still describes correctly where the values of its objects are stored, so such
 * objects can be accessed without migrating them. Migrating them is preferable nonetheless, because
 * every additional layout makes accesses polymorphic. Compiled code handles them as follows:
 * <ol>
 * <li><b>Migrate and deoptimize</b> ({@code doReadInvalid}, {@code doWriteInvalid}): the slow path
 * does not merge back into the fast path, so it is free as long as it is not taken. The
 * deoptimization must not invalidate the code, because migrating an object does not change the
 * state of the node. Compiled code is therefore left once per obsolete object, which is fine for
 * the usual case of a few instances created before the layout of their class settled, but not if
 * a layout change makes thousands of live objects obsolete at once. Each obsolete layout
 * therefore has a budget of such deoptimizations.</li>
 * <li><b>Access in place</b> ({@code doReadObsolete}, {@code doWriteObsolete}): once the budget of
 * a layout is exhausted, nodes cache it like a valid layout, which needs neither a boundary call
 * nor a deoptimization. Objects are then only migrated when a value does not fit their layout.</li>
 * <li><b>Migrate behind a boundary</b> ({@code doReadObsoleteGeneric},
 * {@code doWriteObsoleteGeneric}): if a node sees too many different obsolete layouts. This keeps
 * the fast path for valid layouts, but the boundary call kills all memory when it merges back.</li>
 * </ol>
 * Truffle's object model takes a similar approach: reads never look at the validity of a shape, and
 * writes update obsolete shapes behind a boundary without deoptimizing.
 */
public class AbstractPointersObjectNodes {
    @GenerateInline(false)
    @GenerateUncached
    @GenerateCached(true)
    public abstract static class AbstractPointersObjectReadNode extends AbstractNode {

        public static AbstractPointersObjectReadNode getUncached() {
            return AbstractPointersObjectReadNodeGen.getUncached();
        }

        public abstract Object execute(AbstractPointersObject obj, long index);

        public static final Object executeUncached(final AbstractPointersObject obj, final long index) {
            return getUncached().execute(obj, index);
        }

        public abstract long executeLong(AbstractPointersObject obj, long index);

        public abstract ArrayObject executeArray(AbstractPointersObject obj, long index);

        public abstract NativeObject executeNative(AbstractPointersObject obj, long index);

        public abstract PointersObject executePointers(AbstractPointersObject obj, long index);

        public final int executeInt(final AbstractPointersObject obj, final long index) {
            return MiscUtils.toIntExact(executeLong(obj, index));
        }

        @SuppressWarnings("unused")
        @Specialization(guards = {"cachedIndex == index", "object.getLayout() == cachedLayout"}, assumptions = "cachedLayout.getValidAssumption()", limit = "POINTERS_LAYOUT_CACHE_LIMIT")
        protected static final Object doReadCached(final AbstractPointersObject object, final long index,
                        @Cached("index") final long cachedIndex,
                        @Cached("object.getLayout()") final ObjectLayout cachedLayout,
                        @Cached("create(cachedLayout.getLocation(index), true)") final AbstractSlotLocationAccessorNode accessorNode) {
            return accessorNode.executeRead(object);
        }

        @SuppressWarnings("unused")
        @Specialization(guards = {"cachedIndex == index", "object.getLayout() == cachedLayout", "cachedLayout.isObsoleteWithoutDeoptBudget()"}, //
                        limit = "POINTERS_LAYOUT_CACHE_LIMIT", excludeForUncached = true)
        protected static final Object doReadObsolete(final AbstractPointersObject object, final long index,
                        @Cached("index") final long cachedIndex,
                        @Cached("object.getLayout()") final ObjectLayout cachedLayout,
                        @Cached("create(cachedLayout.getLocation(index), true)") final AbstractSlotLocationAccessorNode accessorNode) {
            return accessorNode.executeRead(object);
        }

        @Specialization(guards = {"!layout.isValid()", "layout.hasObsoleteDeoptBudget()"}, excludeForUncached = true)
        protected static final Object doReadInvalid(final AbstractPointersObject object, final long index,
                        @Bind("object.getLayout()") final ObjectLayout layout) {
            final boolean inCompiledCode = CompilerDirectives.inCompiledCode();
            /*
             * Migrate before deoptimizing: with the call in between, Graal cannot combine this
             * deoptimization with the invalidating one of the fall-through behind this
             * specialization (which would invalidate the code for every obsolete object).
             */
            object.updateLayout();
            CompilerDirectives.transferToInterpreter();
            if (inCompiledCode) {
                layout.consumeObsoleteDeoptBudget();
            }
            return doReadGeneric(object, index);
        }

        @Specialization(guards = "!object.getLayout().isValid()", replaces = {"doReadObsolete", "doReadInvalid"}, excludeForUncached = true)
        protected static final Object doReadObsoleteGeneric(final AbstractPointersObject object, final long index) {
            object.updateLayout();
            return doReadGeneric(object, index);
        }

        @TruffleBoundary
        @ReportPolymorphism.Megamorphic
        @Specialization(replaces = {"doReadCached", "doReadObsoleteGeneric"})
        protected static final Object doReadGeneric(final AbstractPointersObject object, final long index) {
            return object.getLayout().getLocation(index).read(object);
        }
    }

    @GenerateInline(false)
    @GenerateUncached
    @GenerateCached(true)
    public abstract static class AbstractPointersObjectWriteNode extends AbstractNode {

        public static AbstractPointersObjectWriteNode getUncached() {
            return AbstractPointersObjectWriteNodeGen.getUncached();
        }

        public abstract void execute(AbstractPointersObject obj, long index, Object value);

        public static final void executeUncached(final AbstractPointersObject obj, final long index, final Object value) {
            getUncached().execute(obj, index, value);
        }

        public final void executeNil(final AbstractPointersObject obj, final long index) {
            execute(obj, index, NilObject.SINGLETON);
        }

        @SuppressWarnings("unused")
        @Specialization(guards = {"cachedIndex == index", "object.getLayout() == cachedLayout"}, assumptions = "cachedLayout.getValidAssumption()", limit = "POINTERS_LAYOUT_CACHE_LIMIT")
        protected static final void doWriteCached(final AbstractPointersObject object, final long index,
                        final Object value,
                        @Cached("index") final long cachedIndex,
                        @Cached("object.getLayout()") final ObjectLayout cachedLayout,
                        @Cached("create(cachedLayout.getLocation(index), false)") final AbstractSlotLocationAccessorNode accessorNode) {
            if (accessorNode.canStore(value)) {
                try {
                    accessorNode.executeWrite(object, value);
                } catch (final IllegalWriteException e) {
                    throw CompilerDirectives.shouldNotReachHere("write must succeed", e);
                }
            } else {
                /*
                 * Update layout in interpreter if it is not stable yet. This will also invalidate
                 * the assumption and therefore this particular instance of the specialization will
                 * be removed from the cache and replaced by an updated version.
                 */
                transferToInterpreterUpdateLocationAndWrite(object, index, value);
            }
        }

        @SuppressWarnings("unused")
        @Specialization(guards = {"cachedIndex == index", "object.getLayout() == cachedLayout", "cachedLayout.isObsoleteWithoutDeoptBudget()"}, //
                        limit = "POINTERS_LAYOUT_CACHE_LIMIT", excludeForUncached = true)
        protected static final void doWriteObsolete(final AbstractPointersObject object, final long index, final Object value,
                        @Bind final Node node,
                        @Cached("index") final long cachedIndex,
                        @Cached("object.getLayout()") final ObjectLayout cachedLayout,
                        @Cached("create(cachedLayout.getLocation(index), false)") final AbstractSlotLocationAccessorNode accessorNode,
                        @Cached final InlinedBranchProfile migrateProfile) {
            if (accessorNode.canStore(value)) {
                try {
                    accessorNode.executeWrite(object, value);
                } catch (final IllegalWriteException e) {
                    throw CompilerDirectives.shouldNotReachHere("write must succeed", e);
                }
            } else {
                /* Migrates the object behind a boundary. Must not deoptimize (budget exhausted). */
                migrateProfile.enter(node);
                doWriteGeneric(object, index, value);
            }
        }

        @Specialization(guards = {"!layout.isValid()", "layout.hasObsoleteDeoptBudget()"}, excludeForUncached = true)
        protected static final void doWriteInvalid(final AbstractPointersObject object, final long index, final Object value,
                        @Bind("object.getLayout()") final ObjectLayout layout) {
            final boolean inCompiledCode = CompilerDirectives.inCompiledCode();
            object.updateLayout(); // before deoptimizing, see doReadInvalid
            CompilerDirectives.transferToInterpreter();
            if (inCompiledCode) {
                layout.consumeObsoleteDeoptBudget();
            }
            doWriteGeneric(object, index, value);
        }

        @Specialization(guards = "!object.getLayout().isValid()", replaces = {"doWriteObsolete", "doWriteInvalid"})
        protected static final void doWriteObsoleteGeneric(final AbstractPointersObject object, final long index, final Object value) {
            object.updateLayout();
            doWriteGeneric(object, index, value);
        }

        @TruffleBoundary
        @ReportPolymorphism.Megamorphic
        @Specialization(replaces = {"doWriteCached", "doWriteObsoleteGeneric"})
        protected static final void doWriteGeneric(final AbstractPointersObject object, final long index, final Object value) {
            try {
                object.getLayout().getLocation(index).write(object, value);
            } catch (final IllegalWriteException e) {
                /*
                 * Although the layout was valid, it is possible that the location cannot store the
                 * value. Generialize location in the interpreter.
                 */
                transferToInterpreterUpdateLocationAndWrite(object, index, value);
            }
        }

        private static void transferToInterpreterUpdateLocationAndWrite(final AbstractPointersObject object, final long index, final Object value) {
            CompilerDirectives.transferToInterpreter();
            object.updateLayout(index, value);
            object.getLayout().getLocation(index).writeMustSucceed(object, value);
        }
    }

    @GenerateInline
    @GenerateUncached
    @GenerateCached(false)
    public abstract static class AbstractPointersObjectInstSizeNode extends AbstractNode {
        public abstract int execute(Node node, AbstractPointersObject obj);

        @Specialization(guards = {"object.getLayout() == cachedLayout"}, assumptions = "cachedLayout.getValidAssumption()", limit = "POINTERS_LAYOUT_CACHE_LIMIT")
        protected static final int doSizeCached(@SuppressWarnings("unused") final AbstractPointersObject object,
                        @Cached("object.getLayout()") final ObjectLayout cachedLayout) {
            return cachedLayout.getInstSize();
        }

        @TruffleBoundary
        @Specialization(guards = "!object.getLayout().isValid()")
        protected static final int doSizeInvalid(final AbstractPointersObject object) {
            object.updateLayout(); // ensure layout is updated
            return doSizeGeneric(object);
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(replaces = {"doSizeCached", "doSizeInvalid"})
        protected static final int doSizeGeneric(final AbstractPointersObject object) {
            return object.getLayout().getInstSize();
        }
    }

    @GenerateInline(false)
    @GenerateUncached
    @GenerateCached
    public abstract static class VariablePointersObjectReadNode extends AbstractNode {

        public abstract Object execute(VariablePointersObject object, long index);

        @Specialization(guards = {"cachedIndex < cachedLayout.getInstSize()", "cachedIndex == index", "object.getLayout() == cachedLayout"}, //
                        assumptions = "cachedLayout.getValidAssumption()", limit = "POINTERS_LAYOUT_CACHE_LIMIT")
        protected static final Object doReadCached(final VariablePointersObject object, @SuppressWarnings("unused") final long index,
                        @Cached("index") final long cachedIndex,
                        @SuppressWarnings("unused") @Cached("object.getLayout()") final ObjectLayout cachedLayout,
                        @Exclusive @Cached final AbstractPointersObjectReadNode readNode) {
            return readNode.execute(object, cachedIndex);
        }

        @TruffleBoundary
        @Specialization(guards = {"index < object.instsize()", "!object.getLayout().isValid()"})
        protected static final Object doReadInvalid(final VariablePointersObject object, final long index,
                        @Shared("readNode") @Cached final AbstractPointersObjectReadNode readNode) {
            object.updateLayout(); // ensure layout is updated
            return doReadGeneric(object, index, readNode);
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(guards = {"index < object.instsize()"}, replaces = {"doReadCached", "doReadInvalid"})
        protected static final Object doReadGeneric(final VariablePointersObject object, final long index,
                        @Shared("readNode") @Cached final AbstractPointersObjectReadNode readNode) {
            return readNode.execute(object, index);
        }

        @Specialization(guards = {"cachedIndex >= cachedLayout.getInstSize()", "cachedIndex == index", "object.getLayout() == cachedLayout"}, //
                        assumptions = "cachedLayout.getValidAssumption()", limit = "POINTERS_VARIABLE_PART_CACHE_LIMIT")
        protected static final Object doReadFromVariablePartCached(final VariablePointersObject object, @SuppressWarnings("unused") final long index,
                        @Cached("index") final long cachedIndex,
                        @Cached("object.getLayout()") final ObjectLayout cachedLayout) {
            return object.getFromVariablePart(cachedIndex - cachedLayout.getInstSize());
        }

        @Specialization(guards = {"index >= object.instsize()", "!object.getLayout().isValid()"})
        protected static final Object doReadFromVariablePartInvalid(final VariablePointersObject object, final long index) {
            object.updateLayout(); // ensure layout is updated
            return doReadFromVariablePartGeneric(object, index);
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(guards = "index >= object.instsize()", replaces = {"doReadFromVariablePartCached", "doReadFromVariablePartInvalid"})
        protected static final Object doReadFromVariablePartGeneric(final VariablePointersObject object, final long index) {
            return object.getFromVariablePart(index - object.instsize());
        }
    }

    @GenerateInline(false)
    @GenerateUncached
    @GenerateCached
    public abstract static class VariablePointersObjectWriteNode extends AbstractNode {

        public abstract void execute(VariablePointersObject object, long index, Object value);

        @Specialization(guards = {"cachedIndex < cachedLayout.getInstSize()", "cachedIndex == index", "object.getLayout() == cachedLayout"}, //
                        assumptions = "cachedLayout.getValidAssumption()", limit = "POINTERS_LAYOUT_CACHE_LIMIT")
        protected static final void doWriteCached(final VariablePointersObject object, @SuppressWarnings("unused") final long index, final Object value,
                        @Cached("index") final long cachedIndex,
                        @SuppressWarnings("unused") @Cached("object.getLayout()") final ObjectLayout cachedLayout,
                        @Exclusive @Cached final AbstractPointersObjectWriteNode writeNode) {
            writeNode.execute(object, cachedIndex, value);
        }

        @TruffleBoundary
        @Specialization(guards = {"index < object.instsize()", "!object.getLayout().isValid()"})
        protected static final void doWriteInvalid(final VariablePointersObject object, final long index, final Object value,
                        @Shared("writeNode") @Cached final AbstractPointersObjectWriteNode writeNode) {
            object.updateLayout(); // ensure layout is updated
            doWriteGeneric(object, index, value, writeNode);
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(guards = {"index < object.instsize()"}, replaces = {"doWriteCached", "doWriteInvalid"})
        protected static final void doWriteGeneric(final VariablePointersObject object, final long index, final Object value,
                        @Shared("writeNode") @Cached final AbstractPointersObjectWriteNode writeNode) {
            writeNode.execute(object, index, value);
        }

        @Specialization(guards = {"cachedIndex >= cachedLayout.getInstSize()", "cachedIndex == index", "object.getLayout() == cachedLayout"}, //
                        assumptions = "cachedLayout.getValidAssumption()", limit = "POINTERS_VARIABLE_PART_CACHE_LIMIT")
        protected static final void doWriteIntoVariablePartCached(final VariablePointersObject object, @SuppressWarnings("unused") final long index, final Object value,
                        @Cached("index") final long cachedIndex,
                        @Cached("object.getLayout()") final ObjectLayout cachedLayout) {
            object.putIntoVariablePart(cachedIndex - cachedLayout.getInstSize(), value);
        }

        @Specialization(guards = {"index >= object.instsize()", "!object.getLayout().isValid()"})
        protected static final void doReadFromVariablePartInvalid(final VariablePointersObject object, final long index, final Object value) {
            object.updateLayout(); // ensure layout is updated
            doWriteIntoVariablePartGeneric(object, index, value);
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(guards = "index >= object.instsize()", replaces = {"doWriteIntoVariablePartCached", "doReadFromVariablePartInvalid"})
        protected static final void doWriteIntoVariablePartGeneric(final VariablePointersObject object, final long index, final Object value) {
            object.putIntoVariablePart(index - object.instsize(), value);
        }
    }

    @GenerateInline(false)
    @GenerateUncached
    @GenerateCached
    public abstract static class WeakVariablePointersObjectReadNode extends AbstractNode {

        public abstract Object execute(WeakVariablePointersObject object, long index);

        @Specialization(guards = {"cachedIndex < cachedLayout.getInstSize()", "cachedIndex == index", "object.getLayout() == cachedLayout"}, //
                        assumptions = "cachedLayout.getValidAssumption()", limit = "POINTERS_LAYOUT_CACHE_LIMIT")
        protected static final Object doReadCached(final WeakVariablePointersObject object, @SuppressWarnings("unused") final long index,
                        @Cached("index") final long cachedIndex,
                        @SuppressWarnings("unused") @Cached("object.getLayout()") final ObjectLayout cachedLayout,
                        @Exclusive @Cached final AbstractPointersObjectReadNode readNode) {
            return readNode.execute(object, cachedIndex);
        }

        @TruffleBoundary
        @Specialization(guards = {"index < object.instsize()", "!object.getLayout().isValid()"})
        protected static final Object doReadInvalid(final WeakVariablePointersObject object, final long index,
                        @Shared("readNode") @Cached final AbstractPointersObjectReadNode readNode) {
            object.updateLayout(); // ensure layout is updated
            return doReadGeneric(object, index, readNode);
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(guards = {"index < object.instsize()"}, replaces = {"doReadCached", "doReadInvalid"})
        protected static final Object doReadGeneric(final WeakVariablePointersObject object, final long index,
                        @Shared("readNode") @Cached final AbstractPointersObjectReadNode readNode) {
            return readNode.execute(object, index);
        }

        @Specialization(guards = {"cachedIndex >= cachedLayout.getInstSize()", "cachedIndex == index", "object.getLayout() == cachedLayout"}, //
                        assumptions = "cachedLayout.getValidAssumption()", limit = "POINTERS_VARIABLE_PART_CACHE_LIMIT")
        protected static final Object doReadFromVariablePartCached(final WeakVariablePointersObject object, @SuppressWarnings("unused") final long index,
                        @Bind final Node node,
                        @Cached("index") final long cachedIndex,
                        @Cached("object.getLayout()") final ObjectLayout cachedLayout,
                        @Exclusive @Cached final InlinedConditionProfile weakRefProfile) {
            return object.getFromWeakVariablePart(node, cachedIndex - cachedLayout.getInstSize(), weakRefProfile);
        }

        @Specialization(guards = {"index >= object.instsize()", "!object.getLayout().isValid()"})
        protected static final Object doReadFromVariablePartInvalid(final WeakVariablePointersObject object, final long index,
                        @Bind final Node node,
                        @Shared("weakRefProfile") @Cached final InlinedConditionProfile weakRefProfile) {
            object.updateLayout(); // ensure layout is updated
            return doReadFromVariablePartGeneric(object, index, node, weakRefProfile);
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(guards = "index >= object.instsize()", replaces = {"doReadFromVariablePartCached", "doReadFromVariablePartInvalid"})
        protected static final Object doReadFromVariablePartGeneric(final WeakVariablePointersObject object, final long index,
                        @Bind final Node node,
                        @Shared("weakRefProfile") @Cached final InlinedConditionProfile weakRefProfile) {
            return object.getFromWeakVariablePart(node, index - object.instsize(), weakRefProfile);
        }
    }

    @GenerateInline(false)
    @GenerateUncached
    @GenerateCached
    public abstract static class WeakVariablePointersObjectWriteNode extends AbstractNode {

        public abstract void execute(WeakVariablePointersObject object, long index, Object value);

        @Specialization(guards = {"cachedIndex < cachedLayout.getInstSize()", "cachedIndex == index", "object.getLayout() == cachedLayout"}, //
                        assumptions = "cachedLayout.getValidAssumption()", limit = "POINTERS_LAYOUT_CACHE_LIMIT")
        protected static final void doWriteCached(final WeakVariablePointersObject object, @SuppressWarnings("unused") final long index, final Object value,
                        @Cached("index") final long cachedIndex,
                        @SuppressWarnings("unused") @Cached("object.getLayout()") final ObjectLayout cachedLayout,
                        @Exclusive @Cached final AbstractPointersObjectWriteNode writeNode) {
            writeNode.execute(object, cachedIndex, value);
        }

        @TruffleBoundary
        @Specialization(guards = {"index < object.instsize()", "!object.getLayout().isValid()"})
        protected static final void doWriteInvalid(final WeakVariablePointersObject object, final long index, final Object value,
                        @Shared("writeNode") @Cached final AbstractPointersObjectWriteNode writeNode) {
            object.updateLayout(); // ensure layout is updated
            doWriteGeneric(object, index, value, writeNode);
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(guards = {"index < object.instsize()"}, replaces = {"doWriteCached", "doWriteInvalid"})
        protected static final void doWriteGeneric(final WeakVariablePointersObject object, final long index, final Object value,
                        @Shared("writeNode") @Cached final AbstractPointersObjectWriteNode writeNode) {
            writeNode.execute(object, index, value);
        }

        @Specialization(guards = {"cachedIndex >= cachedLayout.getInstSize()", "cachedIndex == index", "object.getLayout() == cachedLayout"}, //
                        assumptions = "cachedLayout.getValidAssumption()", limit = "POINTERS_VARIABLE_PART_CACHE_LIMIT")
        protected static final void doWriteIntoVariablePartCached(final WeakVariablePointersObject object, @SuppressWarnings("unused") final long index, final Object value,
                        @Bind final Node node,
                        @Bind final SqueakImageContext image,
                        @Cached("index") final long cachedIndex,
                        @Cached("object.getLayout()") final ObjectLayout cachedLayout,
                        @Exclusive @Cached final InlinedConditionProfile primitiveProfile) {
            object.putIntoWeakVariablePart(node, cachedIndex - cachedLayout.getInstSize(), value, image, primitiveProfile);
        }

        @Specialization(guards = {"index >= object.instsize()", "!object.getLayout().isValid()"})
        protected static final void doWriteIntoVariablePartInvalid(final WeakVariablePointersObject object, final long index, final Object value,
                        @Bind final Node node,
                        @Bind final SqueakImageContext image,
                        @Shared("weakRefProfile") @Cached final InlinedConditionProfile weakRefProfile) {
            object.updateLayout(); // ensure layout is updated
            doWriteIntoVariablePartGeneric(object, index, value, node, image, weakRefProfile);
        }

        @ReportPolymorphism.Megamorphic
        @Specialization(guards = "index >= object.instsize()", replaces = {"doWriteIntoVariablePartCached", "doWriteIntoVariablePartInvalid"})
        protected static final void doWriteIntoVariablePartGeneric(final WeakVariablePointersObject object, final long index, final Object value,
                        @Bind final Node node,
                        @Bind final SqueakImageContext image,
                        @Shared("weakRefProfile") @Cached final InlinedConditionProfile primitiveProfile) {
            object.putIntoWeakVariablePart(node, index - object.instsize(), value, image, primitiveProfile);
        }
    }
}
