/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.util;

import java.util.Arrays;

import org.graalvm.collections.UnmodifiableEconomicMap;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;

public final class ArrayUtils {
    @CompilationFinal(dimensions = 1) public static final Object[] EMPTY_ARRAY = new Object[0];
    @CompilationFinal(dimensions = 1) public static final byte[] EMPTY_BYTE_ARRAY = new byte[0];
    @CompilationFinal(dimensions = 1) public static final String[] EMPTY_STRINGS_ARRAY = new String[0];

    private ArrayUtils() {
    }

    public static void arraycopy(final Object[] src, final int srcPos, final Object[] dest, final int destPos, final int length) {
        try {
            System.arraycopy(src, srcPos, dest, destPos, length);
        } catch (final Throwable t) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            throw t;
        }
    }

    /**
     * Copies a range to higher indices of the same array in ascending order. Unlike
     * {@link System#arraycopy}, this repeats the elements between the two start indices if the
     * ranges overlap, as an element-wise loop does.
     */
    @TruffleBoundary
    public static void copyAscending(final Object array, final int srcPos, final int destPos, final int length) {
        final int period = destPos - srcPos;
        assert period > 0;
        for (int offset = 0; offset < length; offset += period) {
            System.arraycopy(array, srcPos + offset, array, destPos + offset, Math.min(period, length - offset));
        }
    }

    public static Object[] clone(final Object[] original) {
        return original.length == 0 ? EMPTY_ARRAY : original.clone();
    }

    public static boolean contains(final byte[] objects, final byte element) {
        for (final byte object : objects) {
            if (object == element) {
                return true;
            }
        }
        return false;
    }

    public static boolean contains(final char[] objects, final char element) {
        for (final char object : objects) {
            if (object == element) {
                return true;
            }
        }
        return false;
    }

    /** Compares raw bits, like identity of Floats, so that NaN tags and -0.0 are found correctly. */
    public static boolean contains(final double[] objects, final double element) {
        final long elementBits = Double.doubleToRawLongBits(element);
        for (final double object : objects) {
            if (Double.doubleToRawLongBits(object) == elementBits) {
                return true;
            }
        }
        return false;
    }

    public static boolean contains(final int[] objects, final int element) {
        for (final long object : objects) {
            if (object == element) {
                return true;
            }
        }
        return false;
    }

    public static boolean contains(final long[] objects, final long element) {
        for (final long object : objects) {
            if (object == element) {
                return true;
            }
        }
        return false;
    }

    public static boolean contains(final Object[] objects, final Object element) {
        for (final Object object : objects) {
            if (object == element) {
                return true;
            }
        }
        return false;
    }

    public static boolean containsEqual(final String[] strings, final String element) {
        for (final String string : strings) {
            if (string.equals(element)) {
                return true;
            }
        }
        return false;
    }

    public static byte[] copyOf(final byte[] original, final int newLength) {
        try {
            return Arrays.copyOf(original, newLength);
        } catch (final Throwable t) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            throw t;
        }
    }

    public static boolean isAllZero(final byte[] array) {
        for (final byte b : array) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    public static void fill(final byte[] array, final byte value) {
        try {
            Arrays.fill(array, value);
        } catch (final Throwable t) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            throw t;
        }
    }

    public static void fill(final char[] array, final char value) {
        try {
            Arrays.fill(array, value);
        } catch (final Throwable t) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            throw t;
        }
    }

    public static void fill(final double[] array, final double value) {
        try {
            Arrays.fill(array, value);
        } catch (final Throwable t) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            throw t;
        }
    }

    public static void fill(final int[] array, final int value) {
        try {
            Arrays.fill(array, value);
        } catch (final Throwable t) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            throw t;
        }
    }

    public static void fill(final long[] array, final long value) {
        try {
            Arrays.fill(array, value);
        } catch (final Throwable t) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            throw t;
        }
    }

    public static void fill(final Object[] array, final int fromIndex, final int toIndex, final Object value) {
        try {
            Arrays.fill(array, fromIndex, toIndex, value);
        } catch (final Throwable t) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            throw t;
        }
    }

    public static void fill(final Object[] array, final Object value) {
        try {
            Arrays.fill(array, value);
        } catch (final Throwable t) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            throw t;
        }
    }

    public static void fill(final short[] array, final short value) {
        try {
            Arrays.fill(array, value);
        } catch (final Throwable t) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            throw t;
        }
    }

    @TruffleBoundary
    public static void fillRandomly(final byte[] bytes) {
        MiscUtils.getSecureRandom().nextBytes(bytes);
    }

    public static int indexOf(final long[] array, final long value) {
        for (int i = 0; i < array.length; i++) {
            if (array[i] == value) {
                return i;
            }
        }
        return -1;
    }

    public static void replaceAll(final Object[] array, final UnmodifiableEconomicMap<Object, Object> objectsToReplacements) {
        for (int i = 0; i < array.length; i++) {
            final Object replacement = objectsToReplacements.get(array[i]);
            if (replacement != null) {
                array[i] = replacement;
            }
        }
    }

    @TruffleBoundary
    public static String toJoinedString(final CharSequence delimiter, final Object[] objects) {
        return String.join(delimiter, toStrings(objects));
    }

    @TruffleBoundary
    public static String[] toStrings(final Object[] objects) {
        final String[] strings = new String[objects.length];
        for (int i = 0; i < objects.length; i++) {
            strings[i] = String.valueOf(objects[i]);
        }
        return strings;
    }

    public static Object[] withAll(final int size, final Object element) {
        final Object[] array = new Object[size];
        fill(array, element);
        return array;
    }
}
