/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.util;

import java.lang.reflect.Method;
import java.util.concurrent.ThreadLocalRandom;

import org.graalvm.collections.Equivalence;
import org.graalvm.nativeimage.ImageSingletons;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleOptions;

import de.hpi.swa.trufflesqueak.image.SqueakImageConstants;
import de.hpi.swa.trufflesqueak.model.AbstractSqueakObjectWithHash;
import sun.misc.Unsafe;

/**
 * Stores the Squeak identity hash and the two marking bits of an
 * {@link AbstractSqueakObjectWithHash} in the header of the Java object, so that Squeak objects do
 * not need a field for them.
 *
 * <p>
 * The Squeak hash (22 bits) lives in the low bits of the identity hash code that the VM keeps in
 * the object header. The VM may store an identity hash code of its own at any time (for example
 * when the compiler hashes a constant). This is fine: its low 22 bits then become the Squeak hash,
 * just as the Squeak hash used to be derived from {@link System#identityHashCode(Object)}. The
 * two marking bits (flags) must never be touched by the VM, so their location depends on the VM:
 *
 * <pre>
 * HotSpot (JDK 24/25, no compact object headers), 64-bit mark word:
 *   [63] valid mark [62] mark | [61:42] unused | [41:11] identity hash | [10:0] VM
 *   The VM only preserves the unused bits across full GCs if the object has an identity hash, so
 *   a Squeak hash is installed together with the first flag.
 *
 * Native Image with the hash in the header (G1), 64-bit header word:
 *   [63:37] hub | [36:6] identity hash | [5:0] VM
 *   There are no unused bits. The flags are the top two bits of the identity hash, and the hash
 *   generator of the VM is substituted to leave them zero (see ObjectHeaderSubstitutions).
 *   {@link System#identityHashCode(Object)} of a Squeak object therefore changes with its flags,
 *   use {@link Object#hashCode()} instead. A Squeak hash is installed together with the first
 *   flag, so that the hash code of a flagged object is never zero.
 *
 * Native Image without a hash in the header (Serial GC): an int field is injected.
 *   [30] valid mark [29] mark | [21:0] Squeak hash
 * </pre>
 *
 * Accesses to the object header cannot be escape analyzed, so state that compiled code reads from
 * freshly allocated objects must not be stored here (see the forwarding pointers in
 * AbstractSqueakObjectWithClassAndHash and the flags of ContextObject).
 *
 * <p>
 * Squeak objects must never be used as monitors: an inflated monitor displaces the mark word on
 * HotSpot.
 */
public final class ObjectHeaderUtils {
    private static final Unsafe UNSAFE = UnsafeUtils.getUnsafe();

    private static final int SQUEAK_HASH_MASK = SqueakImageConstants.IDENTITY_HASH_HALF_WORD_MASK;
    private static final int IDENTITY_HASH_BITS = 31;
    private static final int NUM_FLAGS = 2;
    /* Position of the flags within the identity hash (Native Image) or the injected field. */
    private static final int FLAGS_IN_HASH_SHIFT = IDENTITY_HASH_BITS - NUM_FLAGS;
    private static final int FLAGS_IN_HASH_MASK = ((1 << NUM_FLAGS) - 1) << FLAGS_IN_HASH_SHIFT;
    private static final int HOTSPOT_FLAGS_SHIFT = Long.SIZE - NUM_FLAGS;

    private static final String[] NATIVE_IMAGE_OBJECT_LAYOUT_CLASSES = {"com.oracle.svm.shared.config.ObjectLayout", "com.oracle.svm.core.config.ObjectLayout"};
    static final String NATIVE_IMAGE_HASH_SUPPORT_CLASS = "com.oracle.svm.core.identityhashcode.IdentityHashCodeSupport";
    static final String NATIVE_IMAGE_HASH_GENERATOR_METHOD = "generateRandomHashCode";

    /** Whether the bits are stored in an injected int field instead of the object header. */
    private static final boolean USE_FIELD;
    /** Why the object header of this Native Image is not used, for diagnostics. */
    private static String nativeImageFallbackReason;
    /** Offset of the injected field. Recomputed by Native Image, see ObjectHeaderSubstitutions. */
    private static final long FIELD_OFFSET = noFieldOffset();
    /** Offset of the header word that contains the identity hash code. */
    private static final long HEADER_OFFSET;
    /** Position of the identity hash code within the word. */
    private static final int HASH_SHIFT;
    /** All bits of the identity hash code that are not flags. */
    private static final long HASH_BITS;
    private static final long MARK_BIT;
    private static final long VALID_MARK_BIT;
    private static final long MARKING_BITS;
    /**
     * Whether an object needs an identity hash code before it gets a flag. On HotSpot, the unused
     * header bits only survive in objects with a hash. On Native Image, the flags are part of the
     * identity hash code: without other hash bits, {@link #identityHashCode} of all flagged objects
     * would be zero.
     */
    private static final boolean FLAGS_NEED_HASH;
    /** The bits of {@link System#identityHashCode(Object)} that do not change with the flags. */
    private static final int STABLE_IDENTITY_HASH_MASK;

    private static final Equivalence IDENTITY_EQUIVALENCE = new Equivalence() {
        @Override
        public boolean equals(final Object a, final Object b) {
            return a == b;
        }

        @Override
        public int hashCode(final Object o) {
            return o instanceof final AbstractSqueakObjectWithHash object ? object.hashCode() : System.identityHashCode(o);
        }
    };

    static {
        final boolean useField;
        final long headerOffset;
        final int hashShift;
        final int flagsShift;
        final boolean flagsInHash;
        if (TruffleOptions.AOT) {
            /* Initialized at image build time, the values end up in the image. */
            final long[] layout = lookupNativeImageHeaderHashLayout();
            useField = layout == null;
            headerOffset = useField ? -1 : layout[0];
            hashShift = useField ? 0 : (int) layout[1];
            flagsShift = hashShift + FLAGS_IN_HASH_SHIFT;
            flagsInHash = true;
        } else {
            useField = false;
            headerOffset = 0;
            hashShift = probeHotSpotHashShift();
            flagsShift = HOTSPOT_FLAGS_SHIFT;
            flagsInHash = false;
        }
        USE_FIELD = useField;
        HEADER_OFFSET = headerOffset;
        HASH_SHIFT = hashShift;
        final long allHashBits = (long) Integer.MAX_VALUE << hashShift;
        MARK_BIT = 1L << flagsShift;
        VALID_MARK_BIT = 1L << (flagsShift + 1);
        MARKING_BITS = MARK_BIT | VALID_MARK_BIT;
        HASH_BITS = allHashBits & ~MARKING_BITS;
        FLAGS_NEED_HASH = !useField;
        STABLE_IDENTITY_HASH_MASK = flagsInHash && !useField ? ~FLAGS_IN_HASH_MASK : ~0;
    }

    private ObjectHeaderUtils() {
    }

    /*
     * Squeak hash
     */

    /** Returns the Squeak hash of the object, or 0 if it does not have one yet. */
    public static int getSqueakHash(final AbstractSqueakObjectWithHash object) {
        return (int) (readWord(object) >>> HASH_SHIFT) & SQUEAK_HASH_MASK;
    }

    /** Sets the Squeak hash, replacing any identity hash code of the VM; thread safe. */
    public static void setSqueakHash(final AbstractSqueakObjectWithHash object, final int newHash) {
        assert newHash != 0 && (newHash & SQUEAK_HASH_MASK) == newHash : "Invalid hash: " + newHash;
        long oldWord;
        do {
            oldWord = readWordVolatile(object);
        } while (!compareAndSetWord(object, oldWord, (oldWord & ~HASH_BITS) | ((long) newHash << HASH_SHIFT)));
    }

    /**
     * Gives an object without a Squeak hash a new one and returns it; thread safe. If the VM has
     * stored an identity hash code whose low 22 bits happen to be zero (one in four million), this
     * changes the identity hash code of the object.
     */
    @TruffleBoundary
    public static int createSqueakHash(final AbstractSqueakObjectWithHash object) {
        final int newHash = newSqueakHash();
        while (true) {
            final long oldWord = readWordVolatile(object);
            final int oldHash = (int) (oldWord >>> HASH_SHIFT) & SQUEAK_HASH_MASK;
            if (oldHash != 0) {
                return oldHash; // the VM or another thread was faster
            } else if (compareAndSetWord(object, oldWord, oldWord | ((long) newHash << HASH_SHIFT))) {
                return newHash;
            }
        }
    }

    private static int newSqueakHash() {
        return ThreadLocalRandom.current().nextInt(1, SQUEAK_HASH_MASK + 1);
    }

    /*
     * Marking
     *
     * The marking state of an object is:
     *   unmarked if VALID_MARK_BIT == 0
     *   unmarked if VALID_MARK_BIT == 1 and MARK_BIT != currentMarkingFlag
     *     marked if VALID_MARK_BIT == 1 and MARK_BIT == currentMarkingFlag.
     */

    /**
     * @return <tt>true</tt> if marked with <tt>currentMarkingFlag</tt>, <tt>false</tt> otherwise;
     *         thread safe
     */
    public static boolean isMarkedWith(final AbstractSqueakObjectWithHash object, final boolean currentMarkingFlag) {
        return (readWordVolatile(object) & MARKING_BITS) == markingBits(currentMarkingFlag);
    }

    /**
     * Mark the object; thread safe.
     *
     * @return <tt>false</tt> if already marked, <tt>true</tt> otherwise
     */
    public static boolean tryToMarkWith(final AbstractSqueakObjectWithHash object, final boolean currentMarkingFlag) {
        final long desiredBits = markingBits(currentMarkingFlag);
        long oldWord;
        do {
            oldWord = readWordVolatile(object);
            if ((oldWord & MARKING_BITS) == desiredBits) {
                return false; // Already marked
            }
        } while (!compareAndSetWord(object, oldWord, withHashIfNeeded((oldWord & ~MARKING_BITS) | desiredBits)));
        return true; // Successfully marked
    }

    private static long markingBits(final boolean currentMarkingFlag) {
        return VALID_MARK_BIT | (currentMarkingFlag ? MARK_BIT : 0);
    }

    private static long withHashIfNeeded(final long word) {
        if (FLAGS_NEED_HASH && (word & HASH_BITS) == 0) {
            return word | ((long) newSqueakHash() << HASH_SHIFT);
        } else {
            return word;
        }
    }

    /*
     * Java identity hash codes
     */

    /**
     * Like {@link System#identityHashCode(Object)}, but does not change when the flags of a Squeak
     * object change. It still changes when a Squeak hash is set with
     * {@link #setSqueakHash(AbstractSqueakObjectWithHash, int)}. This is the
     * {@link Object#hashCode()} of Squeak objects.
     */
    public static int identityHashCode(final AbstractSqueakObjectWithHash object) {
        return System.identityHashCode(object) & STABLE_IDENTITY_HASH_MASK;
    }

    /**
     * An identity {@link Equivalence} for collections that may contain Squeak objects: unlike
     * {@link Equivalence#IDENTITY}, it uses their {@link Object#hashCode()}.
     */
    public static Equivalence identityEquivalence() {
        return IDENTITY_EQUIVALENCE;
    }

    /**
     * The replacement for the identity hash code generator of Native Image: the flag bits are zero
     * and the Squeak hash is not.
     */
    static int generateNativeImageIdentityHashCode() {
        final int hash = ThreadLocalRandom.current().nextInt() & Integer.MAX_VALUE & ~FLAGS_IN_HASH_MASK;
        return (hash & SQUEAK_HASH_MASK) == 0 ? hash | 1 : hash;
    }

    /*
     * Word access
     */

    private static long readWord(final AbstractSqueakObjectWithHash object) {
        if (USE_FIELD) {
            return UNSAFE.getInt(nonNull(object), FIELD_OFFSET);
        } else {
            return UNSAFE.getLong(nonNull(object), HEADER_OFFSET);
        }
    }

    private static long readWordVolatile(final AbstractSqueakObjectWithHash object) {
        if (USE_FIELD) {
            return UNSAFE.getIntVolatile(nonNull(object), FIELD_OFFSET);
        } else {
            return UNSAFE.getLongVolatile(nonNull(object), HEADER_OFFSET);
        }
    }

    private static boolean compareAndSetWord(final AbstractSqueakObjectWithHash object, final long expectedWord, final long newWord) {
        if (USE_FIELD) {
            return UNSAFE.compareAndSwapInt(nonNull(object), FIELD_OFFSET, (int) expectedWord, (int) newWord);
        } else {
            return UNSAFE.compareAndSwapLong(nonNull(object), HEADER_OFFSET, expectedWord, newWord);
        }
    }

    /** See UnsafeUtils#nonNull(Object). */
    private static AbstractSqueakObjectWithHash nonNull(final AbstractSqueakObjectWithHash object) {
        if (object == null) {
            throw new NullPointerException();
        }
        return object;
    }

    /*
     * Layout detection
     */

    /** Not a compile-time constant, so that javac does not inline the value. */
    private static long noFieldOffset() {
        return -1;
    }

    /** Used at image build time to decide whether a field needs to be injected. */
    static boolean usesField() {
        return USE_FIELD;
    }

    /**
     * Finds the position of the identity hash code in the mark word, and checks that the bits
     * above it are unused.
     */
    private static int probeHotSpotHashShift() {
        final int feature = Runtime.version().feature();
        if (feature < 24 || feature > 25) {
            /* The unused bits of the mark word must be verified for each JDK release. */
            throw unsupported("JDK " + feature + " is not known to have unused bits in the object header");
        }
        int hashShift = -1;
        int confirmations = 0;
        for (int i = 0; i < 16 && confirmations < 4; i++) {
            final Object probe = new Object();
            final long before = UNSAFE.getLong(probe, 0L);
            final int hash = System.identityHashCode(probe);
            final long after = UNSAFE.getLong(probe, 0L);
            final long diff = before ^ after;
            final int shift = Long.numberOfTrailingZeros(diff) - Integer.numberOfTrailingZeros(hash);
            if (shift < 0 || shift >= Long.SIZE || diff != (long) hash << shift) {
                continue; // a GC changed the header in between
            }
            if (shift + IDENTITY_HASH_BITS > HOTSPOT_FLAGS_SHIFT || after >>> (shift + IDENTITY_HASH_BITS) != 0) {
                throw unsupported("the object header has no unused bits (compact object headers are not supported, use -XX:-UseCompactObjectHeaders)");
            }
            if (hashShift == -1) {
                hashShift = shift;
            } else if (hashShift != shift) {
                throw unsupported("the position of the identity hash code in the object header is inconsistent");
            }
            confirmations++;
        }
        if (confirmations < 4) {
            throw unsupported("the identity hash code was not found in the object header");
        }
        return hashShift;
    }

    /**
     * Returns the offset of the header word with the identity hash code and the position of the
     * hash in it, or null if the object header of this Native Image cannot be used.
     */
    private static long[] lookupNativeImageHeaderHashLayout() {
        try {
            Object layout = null;
            for (final String className : NATIVE_IMAGE_OBJECT_LAYOUT_CLASSES) {
                final Class<?> layoutClass;
                try {
                    layoutClass = Class.forName(className);
                } catch (final ClassNotFoundException e) {
                    continue;
                }
                if (ImageSingletons.contains(layoutClass)) {
                    layout = ImageSingletons.lookup(layoutClass);
                    break;
                }
            }
            if (layout == null) {
                /* Default layout (Serial GC): no identity hash code in the header. */
                nativeImageFallbackReason = "no object layout with an identity hash code in the header is registered";
                return null;
            }
            final Class<?> layoutClass = layout.getClass();
            if (!(boolean) invoke(layoutClass, layout, "isIdentityHashFieldInObjectHeader")) {
                nativeImageFallbackReason = "the identity hash code is not in the object header";
                return null;
            }
            final int offset = (int) invoke(layoutClass, layout, "getObjectHeaderIdentityHashOffset");
            final int numBits = (int) invoke(layoutClass, layout, "getIdentityHashCodeNumBits");
            final int shift = (int) invoke(layoutClass, layout, "getIdentityHashCodeShift");
            if (numBits != IDENTITY_HASH_BITS || shift + numBits <= Integer.SIZE || shift + numBits > Long.SIZE || offset % Long.BYTES != 0) {
                /* Not a layout that is known to work. */
                nativeImageFallbackReason = "unsupported identity hash code layout (offset " + offset + ", " + numBits + " bits, shift " + shift + ")";
                return null;
            }
            /* The hash generator must exist, it is substituted. */
            Class.forName(NATIVE_IMAGE_HASH_SUPPORT_CLASS).getDeclaredMethod(NATIVE_IMAGE_HASH_GENERATOR_METHOD);
            return new long[]{offset, shift};
        } catch (final ReflectiveOperationException | RuntimeException e) {
            nativeImageFallbackReason = e.toString();
            return null;
        }
    }

    private static Object invoke(final Class<?> declaringClass, final Object receiver, final String methodName) throws ReflectiveOperationException {
        final Method method = ReflectionUtils.lookupMethod(declaringClass, methodName);
        return method.invoke(receiver);
    }

    /**
     * Checks at run time that the object header is laid out as determined at image build time and
     * that the hash generator is substituted. Cheap, called once per context.
     */
    public static void verify() {
        LogUtils.MAIN.fine(() -> "Squeak hashes are stored in: " + describe());
        if (!TruffleOptions.AOT || USE_FIELD) {
            return; // HotSpot is probed in the static initializer
        }
        for (int i = 0; i < 16; i++) {
            final Object probe = new Object();
            final int hash = System.identityHashCode(probe);
            final int hashInHeader = (int) (UNSAFE.getLong(probe, HEADER_OFFSET) >>> HASH_SHIFT) & Integer.MAX_VALUE;
            if (hash != hashInHeader || (hash & FLAGS_IN_HASH_MASK) != 0 || (hash & SQUEAK_HASH_MASK) == 0) {
                throw unsupported("unexpected identity hash code 0x" + Integer.toHexString(hash) + " (in header: 0x" + Integer.toHexString(hashInHeader) + ")");
            }
        }
    }

    public static String describe() {
        if (USE_FIELD) {
            return "injected field at offset " + FIELD_OFFSET + " (" + nativeImageFallbackReason + ")";
        } else {
            return "object header at offset " + HEADER_OFFSET + ", hash shift " + HASH_SHIFT + ", flags at bit " + Long.numberOfTrailingZeros(MARK_BIT);
        }
    }

    private static IllegalStateException unsupported(final String reason) {
        return new IllegalStateException("TruffleSqueak cannot store Squeak hashes in Java object headers: " + reason);
    }
}
