/*
 * Copyright (c) 2026-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.util;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;

/**
 * Transcendental math functions for use in partially evaluated code.
 *
 * On AMD64, Graal and Native Image replace {@link Math#sin}, {@link Math#log}, {@link Math#exp},
 * etc. with intrinsics. On other architectures, these methods are plain Java code (a port of
 * fdlibm), and partial evaluation inlines it into every caller. For {@link Math#sin}, this is more
 * than 1000 nodes including the loops of {@code __kernel_rem_pio2}, which makes compilations slow
 * (seconds for methods with a few inlined {@code sin}/{@code cos} sends) and compiled code large.
 * On those architectures, call the ahead-of-time compiled implementation behind a boundary instead.
 */
public abstract class MathUtils {
    private static final MathUtils SINGLETON = isAMD64() ? new Intrinsified() : new Boundary();

    private MathUtils() {
    }

    private static boolean isAMD64() {
        final String arch = System.getProperty("os.arch");
        return "amd64".equals(arch) || "x86_64".equals(arch);
    }

    public static double sin(final double value) {
        return SINGLETON.sinImpl(value);
    }

    public static double atan(final double value) {
        return SINGLETON.atanImpl(value);
    }

    public static double log(final double value) {
        return SINGLETON.logImpl(value);
    }

    public static double exp(final double value) {
        return SINGLETON.expImpl(value);
    }

    protected abstract double sinImpl(double value);

    protected abstract double atanImpl(double value);

    protected abstract double logImpl(double value);

    protected abstract double expImpl(double value);

    /** For AMD64, where the compiler replaces the calls with intrinsics. */
    private static final class Intrinsified extends MathUtils {
        @Override
        protected double sinImpl(final double value) {
            return Math.sin(value);
        }

        @Override
        protected double atanImpl(final double value) {
            return Math.atan(value);
        }

        @Override
        protected double logImpl(final double value) {
            return Math.log(value);
        }

        @Override
        protected double expImpl(final double value) {
            return Math.exp(value);
        }
    }

    /** For all other architectures, where the calls must not be partially evaluated. */
    private static final class Boundary extends MathUtils {
        @Override
        @TruffleBoundary(allowInlining = true)
        protected double sinImpl(final double value) {
            return Math.sin(value);
        }

        @Override
        @TruffleBoundary(allowInlining = true)
        protected double atanImpl(final double value) {
            return Math.atan(value);
        }

        @Override
        @TruffleBoundary(allowInlining = true)
        protected double logImpl(final double value) {
            return Math.log(value);
        }

        @Override
        @TruffleBoundary(allowInlining = true)
        protected double expImpl(final double value) {
            return Math.exp(value);
        }
    }

    /**
     * Compares a long with a double that is equal to the long after converting the long to a
     * double. The conversion rounds longs of more than 53 bits, and may round up to 2^63, which
     * is larger than any long and which a cast to long saturates to {@link Long#MAX_VALUE}.
     */
    public static int compareWithEqualDouble(final long longValue, final double doubleValue) {
        assert longValue == doubleValue;
        return doubleValue == 0x1p63 ? -1 : Long.compare(longValue, (long) doubleValue);
    }
}
