/*
 * Copyright (c) 2017-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.model;

import java.util.ArrayList;

import org.graalvm.collections.UnmodifiableEconomicMap;

import com.oracle.truffle.api.Assumption;
import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Idempotent;
import com.oracle.truffle.api.utilities.CyclicAssumption;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.exceptions.SqueakExceptions.SqueakException;
import de.hpi.swa.trufflesqueak.image.SqueakImageChunk;
import de.hpi.swa.trufflesqueak.image.SqueakImageConstants;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.image.SqueakImageReader;
import de.hpi.swa.trufflesqueak.image.SqueakImageWriter;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayout;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.CLASS;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.CLASS_DESCRIPTION;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.CLASS_TRAIT;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.CONTEXT;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.METACLASS;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.METHOD_DICT;
import de.hpi.swa.trufflesqueak.nodes.accessing.AbstractPointersObjectNodes.AbstractPointersObjectReadNode;
import de.hpi.swa.trufflesqueak.nodes.dispatch.LookupClassGuard;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;
import de.hpi.swa.trufflesqueak.util.DependentAssumptions;
import de.hpi.swa.trufflesqueak.util.LogUtils;
import de.hpi.swa.trufflesqueak.util.ObjectGraphUtils.ObjectTracer;

/*
 * Represents all subclasses of ClassDescription (Class, Metaclass, TraitBehavior, ...).
 */
@SuppressWarnings("static-method")
public final class ClassObject extends AbstractSqueakObjectWithClassAndHash {
    private final SqueakImageContext image;
    @CompilationFinal private boolean instancesAreClasses;

    private ClassObject superclass;
    @CompilationFinal private VariablePointersObject methodDict;
    @CompilationFinal private long format = -1;
    private Object[] pointers;

    @CompilationFinal private CyclicAssumption classHierarchyAndMethodDictStable;
    @CompilationFinal private ObjectLayout layout;
    /* Shared by all send sites that cache this class, created lazily. */
    private LookupClassGuard lookupClassGuard;
    /* Lookup assumptions whose lookup went through this class (see SqueakImageContext#getLookupAssumption). */
    private DependentAssumptions dependentLookupAssumptions;

    public ClassObject(final SqueakImageContext image) {
        super();
        this.image = image;
    }

    public ClassObject(final SqueakImageChunk chunk) {
        super(chunk);
        this.image = chunk.getImage();
    }

    public ClassObject(final ClassObject original) {
        super((AbstractSqueakObjectWithClassAndHash) original);
        image = original.image;
        instancesAreClasses = original.instancesAreClasses;
        superclass = original.getSuperclassOrNull();
        final VariablePointersObject originalMethodDict = original.getMethodDict();
        methodDict = originalMethodDict != null ? new VariablePointersObject(originalMethodDict) : null;
        format = original.format;
        // FIXME: should clone the pointers themselves, too
        pointers = original.pointers.clone();
    }

    public ClassObject(final SqueakImageContext image, final ClassObject classObject, final int size) {
        super(classObject);
        this.image = image;
        pointers = ArrayUtils.withAll(Math.max(size - CLASS_DESCRIPTION.INLINE_POINTERS, 0), NilObject.SINGLETON);
        /* Instances of Metaclass and of its subclasses (e.g., TraitedMetaclass in Pharo) are metaclasses. */
        instancesAreClasses = classObject.includesBehavior(image.metaClass);
        // `size - CLASS_DESCRIPTION.SIZE` is negative when instantiating "Behavior".
    }

    public SqueakImageContext getImage() {
        return image;
    }

    /* Used by TruffleSqueakTest and TruffleSqueakUtilities. */
    public boolean hasLayout() {
        return layout != null;
    }

    /**
     * Layouts are created on demand: for the first pointers instance, or when an allocation
     * primitive caches this class (classes of non-pointers objects get an empty layout then). The
     * assumption of the layout guards all code that folded the format or the layout of this class.
     */
    public ObjectLayout getLayout() {
        if (CompilerDirectives.injectBranchProbability(CompilerDirectives.SLOWPATH_PROBABILITY, layout == null)) {
            /*
             * Only invalidate code that folded this class. Uncached allocations see many classes,
             * and the first instance of each must not invalidate them.
             */
            if (CompilerDirectives.isPartialEvaluationConstant(this)) {
                CompilerDirectives.transferToInterpreterAndInvalidate();
            }
            initializeLayout();
        }
        assert layout.isValid() : "A ClassObject's layout should not be invalid when requested";
        return layout;
    }

    @TruffleBoundary
    private void initializeLayout() {
        assert format >= 0 : this + " needs a format before it can have a layout";
        layout = new ObjectLayout(getBasicInstanceSize());
    }

    public void updateLayout(final ObjectLayout newLayout) {
        assert layout == null || !layout.isValid() : "Old layout not invalidated";
        layout = newLayout;
    }

    @Override
    public String toString() {
        return getClassName();
    }

    @TruffleBoundary
    public String getClassName() {
        if (!isNotForwarded()) {
            return "forward to " + getForwardingPointer().toString();
        }
        if (image.isMetaClass(getSqueakClass())) {
            if (pointers[METACLASS.THIS_CLASS - CLASS_DESCRIPTION.INLINE_POINTERS] instanceof final ClassObject classInstance && classInstance.hasClassName() &&
                            classInstance.pointers[CLASS.NAME] instanceof final NativeObject metaClassName) {
                return metaClassName.asStringUnsafe() + " class";
            } else {
                return "Unknown metaclass";
            }
        } else if (isAClassTrait()) {
            final ClassObject traitInstance = (ClassObject) pointers[CLASS_TRAIT.BASE_TRAIT - CLASS_DESCRIPTION.INLINE_POINTERS];
            if (traitInstance.hasClassName() && traitInstance.pointers[CLASS.NAME] instanceof final NativeObject traitClassName) {
                return traitClassName.asStringUnsafe() + " classTrait";
            } else {
                return "Unknown classTrait";
            }
        } else if (hasClassName() && pointers[CLASS.NAME] instanceof final NativeObject className) {
            // this also works for traits, since TRAIT.NAME == CLASS.NAME
            return className.asStringUnsafe();
        } else {
            return "Unknown behavior";
        }
    }

    /** Instances of Behavior and ClassDescription are too small to have a name. */
    private boolean hasClassName() {
        return pointers != null && pointers.length > CLASS.NAME;
    }

    private boolean isAClassTrait() {
        if (pointers == null || pointers.length <= CLASS_TRAIT.BASE_TRAIT - CLASS_DESCRIPTION.INLINE_POINTERS) {
            return false;
        }
        final Object traitInstance = pointers[CLASS_TRAIT.BASE_TRAIT - CLASS_DESCRIPTION.INLINE_POINTERS];
        return traitInstance instanceof final ClassObject t && this != t.getSqueakClass() && t.getSqueakClass().getClassName().equals("Trait");
    }

    public boolean isBits() {
        return getInstanceSpecification() >= 7;
    }

    public boolean isBytes() {
        return getInstanceSpecification() >= 16;
    }

    public boolean isCompiledMethodClassType() {
        return getInstanceSpecification() >= 24;
    }

    public boolean isEphemeronClassType() {
        return getInstanceSpecification() == 5;
    }

    public boolean isImmediateClassType() {
        return getInstanceSpecification() == 7;
    }

    public boolean isIndexableWithInstVars() {
        return getInstanceSpecification() == 3;
    }

    public boolean isIndexableWithNoInstVars() {
        return getInstanceSpecification() == 2;
    }

    public boolean isNonIndexableWithInstVars() {
        return getInstanceSpecification() == 1;
    }

    public boolean isLongs() {
        return getInstanceSpecification() == 9;
    }

    public boolean isShorts() {
        return getInstanceSpecification() == 12;
    }

    public boolean isVariable() {
        final int instSpec = getInstanceSpecification();
        return instSpec >= 2 && (instSpec <= 4 || instSpec >= 9);
    }

    public boolean isWeak() {
        return getInstanceSpecification() == 4;
    }

    public boolean isWords() {
        return getInstanceSpecification() == 10;
    }

    public boolean isZeroSized() {
        return getInstanceSpecification() == 0;
    }

    public void setInstancesAreClasses() {
        if (!instancesAreClasses) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            instancesAreClasses = true;
        }
    }

    public boolean instancesAreClasses() {
        return instancesAreClasses;
    }

    public boolean isBlockClosureClass() {
        CompilerAsserts.neverPartOfCompilation();
        return this == image.blockClosureClass;
    }

    public boolean isCompiledMethodClass() {
        CompilerAsserts.neverPartOfCompilation();
        /* Includes subclasses of CompiledMethod (e.g., FFICompiledMethod in Pharo). */
        return includesBehavior(image.compiledMethodClass);
    }

    public boolean includesBehavior(final ClassObject squeakClass) {
        ClassObject current = this;
        while (current != null) {
            if (current == squeakClass) {
                return true;
            }
            current = current.getSuperclassOrNull();
        }
        return false;
    }

    public boolean includesExternalFunctionBehavior(final SqueakImageContext theImage) {
        return includesBehavior(theImage.getExternalFunctionClassOrNull());
    }

    /**
     * {@link ClassObject}s are filled in at an earlier stage in
     * {@link SqueakImageReader#fillInClassObjects}.
     */
    @Override
    public void fillin(final SqueakImageChunk chunk) {
        if (methodDict == null) {
            if (needsSqueakHash() && chunk.getHash() != 0) {
                setSqueakHash(chunk.getHash());
            }
            superclass = (ClassObject) NilObject.nilToNull(chunk.getPointer(CLASS_DESCRIPTION.SUPERCLASS));
            methodDict = (VariablePointersObject) NilObject.nilToNull(chunk.getPointer(CLASS_DESCRIPTION.METHOD_DICT));
            format = (long) chunk.getPointer(CLASS_DESCRIPTION.FORMAT);
            pointers = chunk.getPointers(CLASS_DESCRIPTION.INLINE_POINTERS);
        }
    }

    /* see SpurMemoryManager>>#ensureBehaviorHash: */
    public void ensureBehaviorHash() {
        if (CompilerDirectives.injectBranchProbability(CompilerDirectives.SLOWPATH_PROBABILITY, getSqueakHashInt() == SqueakImageConstants.FREE_OBJECT_CLASS_INDEX_PUN)) {
            /* This happens only once for a class and should thus happen on the slow path. */
            enterIntoClassTable();
        }
    }

    @TruffleBoundary
    private void enterIntoClassTable() {
        image.enterIntoClassTable(this);
    }

    public ClassObject withEnsuredBehaviorHash() {
        CompilerAsserts.neverPartOfCompilation();
        ensureBehaviorHash();
        return this;
    }

    /**
     * Instantiates this class (see primitive 70). Folds to a single allocation if this class is a
     * partial evaluation constant. Such callers must depend on the assumption of
     * {@link #getLayout()}.
     */
    public AbstractSqueakObjectWithHash newInstance() {
        if (CompilerDirectives.isPartialEvaluationConstant(this)) {
            return newInstanceOfAnyFormat(0);
        }
        /* Compiled code for unknown classes only inlines the most common cases. */
        final int instSpec = getInstanceSpecification();
        if (instSpec == 1 && !instancesAreClasses) {
            return new PointersObject(this, getLayout());
        } else if (instSpec == 0) {
            return new EmptyObject(this);
        } else {
            return newInstanceOfAnyFormatBoundary(0);
        }
    }

    /**
     * Instantiates this class with the given number of indexable fields (see primitive 71). Folds to
     * a single allocation if this class is a partial evaluation constant. Such callers must depend
     * on the assumption of {@link #getLayout()}.
     */
    public AbstractSqueakObjectWithHash newInstance(final int extraSize) {
        if (CompilerDirectives.isPartialEvaluationConstant(this)) {
            return newInstanceOfAnyFormat(extraSize);
        }
        /* Compiled code for unknown classes only inlines the most common cases. */
        final int instSpec = getInstanceSpecification();
        if (instSpec == 2) {
            return ArrayObject.createEmptyStrategy(this, extraSize);
        } else if (instSpec == 16) {
            return NativeObject.newNativeBytes(this, extraSize);
        } else if (instSpec == 10 && !image.isFloatClass(this)) {
            return NativeObject.newNativeInts(this, extraSize);
        } else {
            return newInstanceOfAnyFormatBoundary(extraSize);
        }
    }

    @TruffleBoundary
    private AbstractSqueakObjectWithHash newInstanceOfAnyFormatBoundary(final int extraSize) {
        return newInstanceOfAnyFormat(extraSize);
    }

    private AbstractSqueakObjectWithHash newInstanceOfAnyFormat(final int extraSize) {
        final int instSpec = getInstanceSpecification();
        switch (instSpec) {
            case 0: // zero-sized
                return new EmptyObject(this);
            case 1: // non-indexable with inst vars
                assert extraSize == 0;
                if (instancesAreClasses) {
                    assert !image.isMetaClass(this) || getBasicInstanceSize() == METACLASS.INST_SIZE;
                    return new ClassObject(image, this, getBasicInstanceSize());
                } else {
                    assert !image.isMetaClass(this) : "Metaclass must be marked as instantiating classes";
                    return new PointersObject(this, getLayout());
                }
            case 2: // indexable with no inst vars
                assert getBasicInstanceSize() == 0;
                return ArrayObject.createEmptyStrategy(this, extraSize);
            case 3: // indexable with inst vars
                if (image.isMethodContextClass(this)) {
                    assert getBasicInstanceSize() == CONTEXT.INST_SIZE;
                    return new ContextObject(extraSize);
                } else if (image.isBlockClosureClass(this)) {
                    return new BlockClosureObject(true, extraSize);
                } else if (image.isFullBlockClosureClass(this)) {
                    return new BlockClosureObject(false, extraSize);
                } else {
                    return new VariablePointersObject(this, getLayout(), extraSize);
                }
            case 4: // weak
                return new WeakVariablePointersObject(this, getLayout(), extraSize);
            case 5: // ephemeron
                assert extraSize == 0;
                return new EphemeronObject(image, this, getLayout());
            case 9: // 64-bit indexable
                assert getBasicInstanceSize() == 0;
                return NativeObject.newNativeLongs(this, extraSize);
            case 10: // 32-bit indexable
                if (image.isFloatClass(this)) {
                    if (extraSize != 2) {
                        throw PrimitiveFailed.throwBadReceiverInInterpreter();
                    }
                    return new FloatObject();
                } else {
                    assert getBasicInstanceSize() == 0;
                    return NativeObject.newNativeInts(this, extraSize);
                }
            case 12: // 16-bit indexable
                assert getBasicInstanceSize() == 0;
                return NativeObject.newNativeShorts(this, extraSize);
            default:
                if (16 <= instSpec && instSpec < 24) { // 8-bit indexable
                    assert getBasicInstanceSize() == 0;
                    return NativeObject.newNativeBytes(this, extraSize);
                } else {
                    /*
                     * Immediate classes, unused formats, and compiled methods, which are created
                     * with primitive 79.
                     */
                    throw PrimitiveFailed.throwBadReceiverInInterpreter();
                }
        }
    }

    public void setFormat(final long format) {
        if (this.format == format) {
            return; // nothing to do
        }
        final int oldBasicInstanceSize = getBasicInstanceSize();
        this.format = format;
        final ObjectLayout currentLayout = layout;
        if (currentLayout != null) {
            final int newBasicInstanceSize = getBasicInstanceSize();
            if (oldBasicInstanceSize != newBasicInstanceSize) {
                currentLayout.getValidAssumption().invalidate("new format");
                updateLayout(new ObjectLayout(newBasicInstanceSize));
            } else {
                /* Existing instances keep their layout, code that folded the format does not. */
                currentLayout.renewValidAssumption("new format");
            }
        }
    }

    @Override
    public int instsize() {
        /* Classes have no indexable fields; their size depends on their metaclass. */
        return size();
    }

    @Override
    public int size() {
        return CLASS_DESCRIPTION.INLINE_POINTERS + pointers.length;
    }

    public static boolean isSuperclassIndex(final long index) {
        return index == CLASS_DESCRIPTION.SUPERCLASS;
    }

    public static boolean isMethodDictIndex(final long index) {
        return index == CLASS_DESCRIPTION.METHOD_DICT;
    }

    public static boolean isFormatIndex(final long index) {
        return index == CLASS_DESCRIPTION.FORMAT;
    }

    public static boolean isOtherIndex(final long index) {
        return index >= CLASS_DESCRIPTION.INLINE_POINTERS;
    }

    public AbstractSqueakObject getSuperclass() {
        return NilObject.nullToNil(getSuperclassOrNull());
    }

    /**
     * Answers the superclass. A become operation can leave a forwarded object in the superclass
     * slot, which is replaced here by the object it was forwarded to. Without this, walks along the
     * superclass chain (lookups, inheritance checks, dispatch assumptions) continue with outdated
     * class objects.
     */
    public ClassObject getSuperclassOrNull() {
        assert assertNotForwarded();
        if (superclass != null && !superclass.isNotForwarded()) {
            CompilerDirectives.transferToInterpreter();
            setSuperclass((ClassObject) superclass.getForwardingPointer());
        }
        return superclass;
    }

    public ClassObject getResolvedSuperclass() {
        final ClassObject resolvedSuperclass = getSuperclassOrNull();
        assert resolvedSuperclass != null;
        return resolvedSuperclass;
    }

    public AbstractSqueakObject getMethodDictOrNil() {
        return NilObject.nullToNil(getMethodDict());
    }

    /** Answers the method dictionary and replaces it first if it was forwarded. */
    public VariablePointersObject getMethodDict() {
        assert assertNotForwarded();
        if (methodDict != null && !methodDict.isNotForwarded()) {
            CompilerDirectives.transferToInterpreter();
            setMethodDict((VariablePointersObject) methodDict.getForwardingPointer());
        }
        return methodDict;
    }

    private VariablePointersObject getResolvedMethodDict() {
        return getMethodDict();
    }

    public Object getOtherPointer(final int index) {
        return pointers[index - CLASS_DESCRIPTION.INLINE_POINTERS];
    }

    public void setOtherPointer(final int index, final Object value) {
        pointers[index - CLASS_DESCRIPTION.INLINE_POINTERS] = value;
    }

    public Object[] getOtherPointers() {
        return pointers;
    }

    public void setOtherPointers(final Object[] pointers) {
        this.pointers = pointers;
    }

    public long getFormat() {
        return format;
    }

    public void setSuperclass(final ClassObject superclass) {
        assert superclass == null || superclass.assertNotForwarded();
        invalidateClassHierarchyAndMethodDictStableAssumption("new superclass");
        this.superclass = superclass;
        /*
         * TODO: Instead of a full global flush, this should be refined to only flush entries in
         * image.methodCache where the entry's class is `this` class or a subclass of `this` class.
         */
        image.flushMethodCache();
    }

    public void setMethodDict(final VariablePointersObject methodDict) {
        assert methodDict == null || methodDict.assertNotForwarded();
        invalidateClassHierarchyAndMethodDictStableAssumption("new method dict");
        this.methodDict = methodDict;
        /*
         * TODO: Instead of a full global flush, this should be refined to only flush entries in
         * image.methodCache where the entry's class is `this` class or a subclass of `this` class.
         */
        image.flushMethodCache();
    }

    /**
     * Performs a full method lookup up the class hierarchy. See Interpreter#lookupMethodInClass:.
     * <p>
     * This method handles the core Smalltalk lookup semantics. It can return:
     * <ul>
     * <li>A {@link CompiledCodeObject} for a standard method.</li>
     * <li>An arbitrary {@link Object} for Object-As-Method (run:with:in:) semantics.</li>
     * <li>{@code null} if a structural dispatch failure occurs (either the selector is not found,
     * or a nil method dictionary is encountered).</li>
     * </ul>
     * <p>
     * Callers encountering a {@code null} result should use {@link #resolveDispatchFailure} to
     * determine the appropriate fallback method (e.g., #doesNotUnderstand: or #cannotInterpret:).
     *
     * @param selector The message selector to look up.
     * @return The result of the lookup (method or object), or {@code null} if dispatch fails.
     */

    @TruffleBoundary
    public Object lookupInMethodDictSlow(final NativeObject selector) {
        final int selectorHash = selector.getSqueakHashInt();
        ClassObject lookupClass = this;
        while (lookupClass != null) {
            assert lookupClass.assertNotForwarded();
            if (lookupClass.methodDict == null) {
                /*
                 * "MethodDict pointer is nil (hopefully due a swapped out stub) -- raise exception
                 * #cannotInterpret:."
                 */
                return null;
            }
            final Object result = lookupMethodInDictionary(lookupClass.getResolvedMethodDict(), selector, selectorHash);
            if (result != null) {
                return result;
            }
            if (lookupClass.superclass == null) {
                break;
            }
            /* The superclass may have been forwarded by a become operation. */
            lookupClass = lookupClass.getResolvedSuperclass();
        }
        assert !selector.isDoesNotUnderstand(image) : "Could not find does not understand method";
        return null; /* Signals a doesNotUnderstand. */
    }

    /** See Interpreter#lookupMethodInDictionary:. */
    private static Object lookupMethodInDictionary(final VariablePointersObject methodDictionary, final NativeObject messageSelector, final int messageSelectorHash) {
        final Object[] methodDictSelectors = methodDictionary.getVariablePart();
        /* MethodDictionary always has a power-of-two size */
        assert methodDictSelectors.length > 0 && (methodDictSelectors.length & (methodDictSelectors.length - 1)) == 0;
        final int sizeMask = methodDictSelectors.length - 1;
        int index = messageSelectorHash & sizeMask;
        /*
         * "It is assumed that there are some nils in this dictionary, and search will stop when one
         * is encountered."
         */
        for (int j = 0; j <= sizeMask; j++) {
            final Object nextSelector = methodDictSelectors[index];
            if (nextSelector == NilObject.SINGLETON) {
                return null;
            } else if (nextSelector == messageSelector) {
                final Object[] methodDictValues = AbstractPointersObjectReadNode.getUncached().executeArray(methodDictionary, METHOD_DICT.VALUES).getObjectStorage();
                final Object method = methodDictValues[index];
                if (method instanceof final AbstractSqueakObjectWithClassAndHash o && !o.isNotForwarded()) {
                    return methodDictValues[index] = o.getForwardingPointer();
                }
                return method;
            }
            index = ++index & sizeMask;
        }
        return null;
    }

    /**
     * The result of resolving a failed lookup (see {@link #resolveDispatchFailure}).
     *
     * @param fallbackMethod the {@code doesNotUnderstand:} or {@code cannotInterpret:} method to
     *            call, or the method of a DNU shortcut
     * @param lookupClasses the classes in which the lookup passes started, one per {@code Message}
     *            to create: the first one is for the original message, each further one for a
     *            {@code cannotInterpret:} message that wraps the previous message. {@code null}
     *            for a DNU shortcut, which is called with the arguments of the send followed by
     *            the selector instead of a {@code Message}.
     */
    public record DispatchFailureResult(CompiledCodeObject fallbackMethod, ClassObject[] lookupClasses) {
        /** The arity to resolve a failure for if DNU shortcuts must not be used. */
        public static final int NO_SHORTCUTS = -1;

        public DispatchFailureResult {
            assert fallbackMethod != null : "Fallback method must not be null";
            assert lookupClasses == null
                            ? fallbackMethod.getNumArgs() >= 1 && fallbackMethod.getNumArgs() <= SqueakImageContext.MAX_DNU_SHORTCUT_ARITY + 1
                            : fallbackMethod.getNumArgs() == 1 : "Fallback method with unexpected number of arguments, got " + fallbackMethod.getNumArgs();
            assert lookupClasses == null || lookupClasses.length >= 1;
        }

        @Idempotent
        public boolean isShortcut() {
            return lookupClasses == null;
        }
    }

    /**
     * Resolves the fallback method for a failed dispatch (either DNU or CI). See
     * Interpreter#lookupMethodInClass:.
     * <p>
     * A lookup pass that runs into a nil method dictionary continues with a lookup of
     * {@code cannotInterpret:} in the superclass of the class with the nil method dictionary. That
     * pass can run into another nil method dictionary, and so on. Each failed pass wraps the
     * message in a {@code Message} whose lookup class is the class the pass started in. If
     * {@code cannotInterpret:} is not found, the last pass ends with {@code doesNotUnderstand:}.
     * <p>
     * If the image configured DNU shortcuts and no method dictionary is nil, the method of the
     * shortcut selector for {@code arity} is called instead of {@code doesNotUnderstand:}, without
     * creating a {@code Message}.
     *
     * @param originalSelector The selector that failed (used for error context).
     * @return The fallback method and the lookup classes of the messages to create.
     * @throws SqueakException if the fallback method cannot be found (fatal VM error).
     */
    @TruffleBoundary
    public DispatchFailureResult resolveDispatchFailure(final NativeObject originalSelector) {
        return resolveDispatchFailure(originalSelector, DispatchFailureResult.NO_SHORTCUTS);
    }

    /** Resolves a failed lookup, allowing a DNU shortcut for {@code arity} if applicable. */
    @TruffleBoundary
    public DispatchFailureResult resolveDispatchFailure(final NativeObject originalSelector, final int arity) {
        CompilerAsserts.neverPartOfCompilation();
        final ClassObject nilDictClass = findFirstNilMethodDictClass();
        return nilDictClass == null ? resolveDNU(originalSelector, arity) : resolveCannotInterpret(nilDictClass);
    }

    private ClassObject findFirstNilMethodDictClass() {
        ClassObject current = this;
        while (current != null) {
            if (current.getMethodDict() == null) {
                return current;
            }
            current = current.getSuperclassOrNull();
        }
        return null;
    }

    private DispatchFailureResult resolveDNU(final NativeObject originalSelector, final int arity) {
        if (originalSelector == image.doesNotUnderstand) {
            throw SqueakException.create("Fatal dispatch error: Recursive #doesNotUnderstand: in", this);
        }
        final CompiledCodeObject shortcutMethod = lookupDNUShortcut(arity, true);
        if (shortcutMethod != null) {
            return new DispatchFailureResult(shortcutMethod, null);
        }
        final CompiledCodeObject dnuMethod = lookupMethodInMethodDictSlow(image.doesNotUnderstand);
        if (dnuMethod != null && dnuMethod.getNumArgs() == 1) {
            return new DispatchFailureResult(dnuMethod, new ClassObject[]{this});
        }
        throw SqueakException.create("Fatal dispatch error: #doesNotUnderstand: not found in", this);
    }

    /**
     * Returns a bitmask of arities {@code 0..MAX_DNU_SHORTCUT_ARITY} for which this class has a
     * usable DNU shortcut, or {@code 0} if none apply (including when a method dictionary is nil).
     */
    public int getDNUShortcutArityMask() {
        CompilerAsserts.neverPartOfCompilation();
        if (!image.hasDNUShortcuts() || findFirstNilMethodDictClass() != null) {
            return 0;
        }
        int mask = 0;
        for (int arity = 0; arity <= SqueakImageContext.MAX_DNU_SHORTCUT_ARITY; arity++) {
            if (lookupDNUShortcut(arity, false) != null) {
                mask |= 1 << arity;
            }
        }
        return mask;
    }

    private CompiledCodeObject lookupDNUShortcut(final int arity, final boolean logWarning) {
        final NativeObject shortcutSelector = image.getDNUShortcutSelector(arity);
        if (shortcutSelector == null) {
            return null;
        }
        if (lookupInMethodDictSlow(shortcutSelector) instanceof final CompiledCodeObject shortcutMethod) {
            if (shortcutMethod.getNumArgs() == arity + 1) {
                return shortcutMethod;
            }
            image.recordRejectedDNUShortcutMethod(shortcutMethod);
            if (logWarning) {
                LogUtils.DEBUG.warning("Ignoring misconfigured DNU shortcut " + shortcutSelector +
                                ": expected " + (arity + 1) + " arguments, but got " + shortcutMethod.getNumArgs());
            }
        }
        return null;
    }

    private DispatchFailureResult resolveCannotInterpret(final ClassObject firstNilDictClass) {
        final ArrayList<ClassObject> lookupClasses = new ArrayList<>();
        lookupClasses.add(this);

        // Each pass looks up #cannotInterpret: starting in the superclass of the class with the
        // nil method dictionary that ended the previous pass.
        ClassObject passStartClass = firstNilDictClass.getSuperclassOrNull();
        ClassObject searchClass = passStartClass;
        final NativeObject ciSelector = image.cannotInterpretSelector;
        final int ciSelectorHash = ciSelector.getSqueakHashInt();
        CompiledCodeObject fallbackMethod = null;

        while (searchClass != null) {
            final VariablePointersObject searchMethodDict = searchClass.getMethodDict();
            if (searchMethodDict == null) {
                lookupClasses.add(passStartClass);
                passStartClass = searchClass.getSuperclassOrNull();
                searchClass = passStartClass;
            } else {
                final Object result = lookupMethodInDictionary(searchMethodDict, ciSelector, ciSelectorHash);
                if (result != null) {
                    if (result instanceof final CompiledCodeObject ciMethod && ciMethod.getNumArgs() == 1) {
                        fallbackMethod = ciMethod;
                        break;
                    }
                    throw SqueakException.create("Fatal dispatch error: invalid #cannotInterpret: in", searchClass);
                }
                searchClass = searchClass.getSuperclassOrNull();
            }
        }

        // #cannotInterpret: not found: the last pass ends with #doesNotUnderstand:, which is looked
        // up in the class the pass started in.
        if (fallbackMethod == null && passStartClass != null) {
            lookupClasses.add(passStartClass);
            final CompiledCodeObject dnuMethod = passStartClass.lookupMethodInMethodDictSlow(image.doesNotUnderstand);
            if (dnuMethod != null && dnuMethod.getNumArgs() == 1) {
                fallbackMethod = dnuMethod;
            }
        }

        if (fallbackMethod != null) {
            return new DispatchFailureResult(fallbackMethod, lookupClasses.toArray(new ClassObject[0]));
        }
        throw SqueakException.create("Fatal dispatch error: neither #cannotInterpret: nor #doesNotUnderstand: found in superclass chain of", this);
    }

    /**
     * A strict convenience wrapper around {@link #lookupInMethodDictSlow(NativeObject)} that only
     * returns compiled methods.
     * <p>
     * This acts as a safe filter. It returns {@code null} if the underlying lookup results in a
     * structural failure (such as #doesNotUnderstand: or #cannotInterpret:) OR if the lookup
     * resolves to a non-method object (Object-As-Method).
     *
     * @param selector The message selector to look up.
     * @return The compiled method, or {@code null} if not found or not a method.
     */
    public CompiledCodeObject lookupMethodInMethodDictSlow(final NativeObject selector) {
        final Object result = lookupInMethodDictSlow(selector);
        if (result instanceof CompiledCodeObject compiledCode) {
            return compiledCode;
        }
        return null;
    }

    public int getBasicInstanceSize() {
        return (int) (format & 0xffff);
    }

    public int getInstanceSpecification() {
        return (int) (format >> 16 & 0x1f);
    }

    public boolean pointsTo(final Object thang) {
        if (getSuperclassOrNull() == thang) {
            return true;
        }
        if (getMethodDict() == thang) {
            return true;
        }
        if (thang instanceof final Long l && format == l) {
            return true;
        }
        return ArrayUtils.contains(pointers, thang);
    }

    public void become(final ClassObject other) {
        becomeOtherClass(other);

        final boolean otherInstancesAreClasses = image.isMetaClass(other.getSqueakClass());
        if (instancesAreClasses != otherInstancesAreClasses) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            instancesAreClasses = otherInstancesAreClasses;
        }

        final ClassObject otherSuperclass = other.getSuperclassOrNull();
        final VariablePointersObject otherMethodDict = other.getMethodDict();
        final long otherFormat = other.format;
        final Object[] otherPointers = other.pointers;

        other.setSuperclass(getSuperclassOrNull());
        other.setMethodDict(getMethodDict());
        other.setFormat(format);
        other.setOtherPointers(pointers);

        setSuperclass(otherSuperclass);
        setMethodDict(otherMethodDict);
        setFormat(otherFormat);
        setOtherPointers(otherPointers);
    }

    private CyclicAssumption classHierarchyAndMethodDictStable() {
        if (classHierarchyAndMethodDictStable == null) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            classHierarchyAndMethodDictStable = new CyclicAssumption("Class hierarchy stability");
        }
        return classHierarchyAndMethodDictStable;
    }

    public Assumption getClassHierarchyAndMethodDictStable() {
        return classHierarchyAndMethodDictStable().getAssumption();
    }

    private void invalidateClassHierarchyAndMethodDictStableAssumption(final String reason) {
        if (classHierarchyAndMethodDictStable != null) {
            classHierarchyAndMethodDictStable.invalidate(reason);
        }
        if (dependentLookupAssumptions != null) {
            dependentLookupAssumptions.invalidateAll(reason);
            dependentLookupAssumptions = null;
        }
    }

    /**
     * Registers an assumption that must be invalidated when the superclass or the method
     * dictionary of this class changes.
     */
    public void addDependentLookupAssumption(final Assumption assumption) {
        if (dependentLookupAssumptions == null) {
            dependentLookupAssumptions = new DependentAssumptions(64);
        }
        dependentLookupAssumptions.add(assumption);
    }

    public LookupClassGuard getLookupClassGuard() {
        CompilerAsserts.neverPartOfCompilation();
        if (lookupClassGuard == null) {
            lookupClassGuard = LookupClassGuard.createForClass(this);
        }
        return lookupClassGuard;
    }

    @Override
    public void forwardTo(final AbstractSqueakObjectWithClassAndHash pointer) {
        super.forwardTo(pointer);
        invalidateClassHierarchyAndMethodDictStableAssumption("forwarded");
        if (layout != null) {
            layout.renewValidAssumption("forwarded");
        }
    }

    @Override
    public void pointersBecomeOneWay(final UnmodifiableEconomicMap<Object, Object> fromToMap) {
        super.pointersBecomeOneWay(fromToMap);
        final ClassObject currentSuperclass = getSuperclassOrNull();
        if (currentSuperclass != null) {
            final Object replacement = fromToMap.get(currentSuperclass);
            if (replacement != null) {
                setSuperclass((ClassObject) replacement);
            }
            assert superclass.assertNotForwarded();
        }
        final VariablePointersObject currentMethodDict = getMethodDict();
        if (currentMethodDict != null) {
            final Object replacement = fromToMap.get(currentMethodDict);
            if (replacement != null) {
                assert replacement != currentMethodDict;
                setMethodDict((VariablePointersObject) replacement);
            }
            assert methodDict.assertNotForwarded();
        }
        ArrayUtils.replaceAll(pointers, fromToMap);
    }

    @Override
    public void tracePointers(final ObjectTracer tracer) {
        super.tracePointers(tracer);
        tracer.addIfUnmarked(getSuperclassOrNull());
        tracer.addIfUnmarked(getMethodDict());
        tracer.addAllIfUnmarked(pointers);
    }

    @Override
    public void trace(final SqueakImageWriter writer) {
        super.trace(writer);
        writer.traceIfNecessary(getSuperclassOrNull());
        writer.traceIfNecessary(getMethodDict());
        writer.traceAllIfNecessary(pointers);
    }

    @Override
    public void write(final SqueakImageWriter writer) {
        if (!writeHeader(writer)) {
            throw SqueakException.create("ClassObject must have slots:", this);
        }
        writer.writeObject(getSuperclass());
        writer.writeObject(getMethodDictOrNil());
        writer.writeSmallInteger(format);
        writer.writeObjects(getOtherPointers());
    }
}
