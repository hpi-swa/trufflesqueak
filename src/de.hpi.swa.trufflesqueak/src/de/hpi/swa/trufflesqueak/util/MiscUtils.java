/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.util;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryUsage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.Security;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.locks.LockSupport;
import javax.management.MBeanServer;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.CompilationFinal;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.TruffleLogger;
import com.oracle.truffle.api.interop.UnsupportedMessageException;
import com.sun.management.HotSpotDiagnosticMXBean;
import de.hpi.swa.trufflesqueak.util.ObjectGraphUtils.ObjectGraphOperations;

public final class MiscUtils {

    // The delta between Squeak Epoch (January 1st 1901) and POSIX Epoch (January 1st 1970)
    public static final long EPOCH_DELTA_SECONDS = (69L * 365 + 17) * 24 * 3600;
    public static final long EPOCH_DELTA_MICROSECONDS = EPOCH_DELTA_SECONDS * 1000 * 1000;

    public static final String[] GC_YOUNG_GEN_NAMES = {"G1 Young Generation", "PS Scavenge"};
    public static final String[] GC_OLD_GEN_NAMES = {"G1 Old Generation", "PS MarkSweep"};
    public static final String GC_EDEN_SPACE_SUFFIX = "Eden Space";
    public static final String GC_SURVIVOR_SPACE_SUFFIX = "Survivor Space";
    public static final String GC_OLD_GEN_SUFFIX = "Old Gen";

    @CompilationFinal private static volatile SecureRandom random;

    public static final UnsupportedMessageException UNSUPPORTED_MESSAGE_EXCEPTION = UnsupportedMessageException.create();

    private MiscUtils() {
    }

    public static long clamp(final long value, final long min, final long max) {
        return Math.max(min, Math.min(value, max));
    }

    @TruffleBoundary
    public static long currentTimeMillis() {
        return System.currentTimeMillis();
    }

    /** Current UTC time in microseconds since the Unix epoch (microsecond resolution). */
    @TruffleBoundary
    public static long currentTimeMicros() {
        final Instant now = Instant.now();
        return now.getEpochSecond() * 1_000_000L + now.getNano() / 1_000;
    }

    public static boolean dumpHeap(final String filePath, final boolean live) {
        final MBeanServer server = ManagementFactory.getPlatformMBeanServer();
        try {
            final HotSpotDiagnosticMXBean mxBean = ManagementFactory.newPlatformMXBeanProxy(server, "com.sun.management:type=HotSpotDiagnostic", HotSpotDiagnosticMXBean.class);
            mxBean.dumpHeap(filePath, live);
            return true;
        } catch (IOException e) {
            LogUtils.MAIN.throwing(MiscUtils.class.getName(), "dumpHeap", e);
            return false;
        }
    }

    @TruffleBoundary
    public static boolean equals(final String left, final String right) {
        return left.equals(right);
    }

    @TruffleBoundary
    public static String format(final String format, final Object... args) {
        return String.format(format, args);
    }

    @TruffleBoundary
    public static <K, V> V get(final Map<K, V> map, final K key) {
        return map.get(key);
    }

    @TruffleBoundary
    public static long getCollectionCount() {
        long totalGCCount = 0;
        for (final GarbageCollectorMXBean gcBean : ManagementFactory.getGarbageCollectorMXBeans()) {
            final long count = gcBean.getCollectionCount();
            totalGCCount += Math.max(count, 0);
        }
        return totalGCCount;
    }

    @TruffleBoundary
    public static long getCollectionCount(final String[] names) {
        final GarbageCollectorMXBean mxBean = getGarbageCollectorMXBean(names);
        return mxBean != null ? mxBean.getCollectionCount() : 1L; // avoid division by zero
    }

    @TruffleBoundary
    public static long getCollectionTime(final String[] names) {
        final GarbageCollectorMXBean mxBean = getGarbageCollectorMXBean(names);
        return mxBean != null ? mxBean.getCollectionTime() : 1L; // avoid division by zero
    }

    @TruffleBoundary
    private static GarbageCollectorMXBean getGarbageCollectorMXBean(final String[] names) {
        for (final GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (ArrayUtils.containsEqual(names, bean.getName())) {
                return bean;
            }
        }
        return null;
    }

    @TruffleBoundary
    public static long getMemoryPoolUsageCommitted(final String suffix) {
        final MemoryUsage usage = getUsage(suffix);
        return usage != null ? usage.getCommitted() : 1L; // avoid division by zero
    }

    @TruffleBoundary
    public static long getMemoryPoolUsageFree(final String suffix) {
        final MemoryUsage usage = getUsage(suffix);
        return usage != null ? usage.getCommitted() - usage.getUsed() : 1L;
    }

    @TruffleBoundary
    public static long getMemoryPoolUsageUsed(final String suffix) {
        final MemoryUsage usage = getUsage(suffix);
        return usage != null ? usage.getUsed() : 1L; // avoid division by zero
    }

    @TruffleBoundary
    private static MemoryUsage getUsage(final String suffix) {
        final MemoryPoolMXBean mxBean = getMemoryPoolMXBean(suffix);
        return mxBean == null ? null : mxBean.getUsage();
    }

    @TruffleBoundary
    private static MemoryPoolMXBean getMemoryPoolMXBean(final String suffix) {
        for (final MemoryPoolMXBean bean : ManagementFactory.getMemoryPoolMXBeans()) {
            if (bean.getName().endsWith(suffix)) {
                return bean;
            }
        }
        return null;
    }

    @TruffleBoundary
    public static String getGraalVMInformation() {
        final String graalVMVersion = System.getProperty("graalvm.version", "");
        if (graalVMVersion.isEmpty()) {
            return ""; // No information available; not running on GraalVM.
        }
        final String graalVMHome = System.getProperty("graalvm.home", "n/a");
        return String.format("GRAAL_VERSION=%s\nGRAAL_HOME=%s", graalVMVersion, graalVMHome);
    }

    public static SecureRandom getSecureRandom() {
        /* SecureRandom must be initialized at (native image) runtime. */
        if (random == null) {
            CompilerDirectives.transferToInterpreterAndInvalidate();
            random = getSecureRandomInstance();
        }
        return random;
    }

    private static SecureRandom getSecureRandomInstance() {
        if (Security.getAlgorithms("SecureRandom").contains("NATIVEPRNGNONBLOCKING")) {
            try {
                return SecureRandom.getInstance("NATIVEPRNGNONBLOCKING");
            } catch (NoSuchAlgorithmException e) {
                throw CompilerDirectives.shouldNotReachHere(e);
            }
        } else {
            return new SecureRandom();
        }
    }

    @TruffleBoundary
    public static long getStartTime() {
        return ManagementFactory.getRuntimeMXBean().getStartTime();
    }

    @TruffleBoundary
    public static String getSystemProperties() {
        final Properties properties = System.getProperties();
        final StringBuilder sb = new StringBuilder(256);
        sb.append("\n\n== System Properties =================================>\n");
        final Object[] keys = properties.keySet().toArray();
        Arrays.sort(keys);
        for (final Object systemKey : keys) {
            final String key = (String) systemKey;
            sb.append(String.format("%s = %s\n", key, System.getProperty(key, "n/a")));
        }
        sb.append("<= System Properties ===================================\n\n");
        return sb.toString();
    }

    /** Called from JavaTest>>testLanguageClass. */
    @TruffleBoundary
    public static long getUptime() {
        return ManagementFactory.getRuntimeMXBean().getUptime();
    }

    @TruffleBoundary
    public static String getVMInformation() {
        final String releaseFilePath = System.getProperty("java.home") + File.separator + "release";
        final Properties properties = new Properties();
        try (InputStream is = Files.newInputStream(Paths.get(releaseFilePath))) {
            properties.load(is);
        } catch (final IOException e) {
            return String.format("\n%s (%s; %s)\n", System.getProperty("java.vm.name"), System.getProperty("java.vm.version"), System.getProperty("java.vm.info"));
        }
        final String source = properties.getProperty("SOURCE", "unknown source").replace("\"", "");
        final String graalVMVersion = properties.getProperty("GRAALVM_VERSION", "unknown GraalVM version").replace("\"", "");
        final String javaVersion = properties.getProperty("JAVA_VERSION", "unknown Java version").replace("\"", "");
        final String osName = properties.getProperty("OS_NAME", "unknown os name").replace("\"", "");
        final String osArch = properties.getProperty("OS_ARCH", "unknown os arch").replace("\"", "");
        final String commitInfo = properties.getProperty("COMMIT_INFO", "unknown commit").replace("\"", "");
        return String.format("%s\nbuilt for GraalVM %s (Java %s, %s, %s)\n%s", source, graalVMVersion, javaVersion, osName, osArch, commitInfo);
    }

    @TruffleBoundary
    public static String getVMPath() {
        final String binaryName = OS.isWindows() ? "java.exe" : "java";
        return System.getProperty("java.home") + File.separatorChar + "bin" + File.separatorChar + binaryName;
    }

    public static boolean isBlank(final String str) {
        for (int i = 0; i < str.length(); i++) {
            if (!Character.isWhitespace(str.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static double millisToSeconds(final double millis) {
        return millis / 1000d;
    }

    private static double nanosToSeconds(final double nanos) {
        return nanos / (1000d * 1000d * 1000d);
    }

    @TruffleBoundary
    public static void printResourceSummary() {
        final TruffleLogger log = LogUtils.MAIN;
        log.info("# Resource Summary");
        final double totalProcessTimeSeconds = millisToSeconds(System.currentTimeMillis() - ManagementFactory.getRuntimeMXBean().getStartTime());
        final long processCPUTime = ((com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean()).getProcessCpuTime();
        log.info("- Total process time: %ss | CPU load: %.2f".formatted(totalProcessTimeSeconds, nanosToSeconds(processCPUTime) / totalProcessTimeSeconds));
        log.info("");
        log.info("## GC Statistics");
        long totalGCCount = 0;
        long totalGCTime = 0;
        for (final GarbageCollectorMXBean gcBean : ManagementFactory.getGarbageCollectorMXBeans()) {
            final long time = gcBean.getCollectionTime();
            final long count = gcBean.getCollectionCount();
            totalGCTime += Math.max(time, 0);
            totalGCCount += Math.max(count, 0);
            final double timeSeconds = millisToSeconds(time);
            log.info("- %10.4fs (%5.2f%% of total time) in %4s GCs of %s".formatted(timeSeconds, timeSeconds / totalProcessTimeSeconds * 100, count, gcBean.getName()));
        }
        final double totalGCSeconds = millisToSeconds(totalGCTime);
        log.info("- %10.4fs (%5.2f%% of total time) in %4s GCs in total".formatted(totalGCSeconds, totalGCSeconds / totalProcessTimeSeconds * 100, totalGCCount));
        log.info("");
        log.info("## Object Graph Operations Statistics");
        for (var operation : ObjectGraphOperations.values()) {
            final double timeSeconds = millisToSeconds(operation.getMillis());
            log.info("- %10.4fs (%5.2f%% of total time) for %4s '%s'".formatted(timeSeconds, timeSeconds / totalProcessTimeSeconds * 100, operation.getCount(), operation.getName()));
        }
    }

    @TruffleBoundary
    public static long runtimeFreeMemory() {
        return Runtime.getRuntime().freeMemory();
    }

    @TruffleBoundary
    public static long runtimeMaxMemory() {
        return Runtime.getRuntime().maxMemory();
    }

    /** Memory that can still be allocated without a GC (including uncommitted heap). */
    @TruffleBoundary
    public static long runtimeAvailableMemory() {
        final Runtime runtime = Runtime.getRuntime();
        return runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory());
    }

    @TruffleBoundary
    public static long runtimeTotalMemory() {
        return Runtime.getRuntime().totalMemory();
    }

    @TruffleBoundary
    public static void parkNanos(final long nanos) {
        LockSupport.parkNanos(nanos);
    }

    @TruffleBoundary
    public static byte[] stringToBytes(final String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    @TruffleBoundary
    public static int[] stringToCodePointsArray(final String value) {
        return value.codePoints().toArray();
    }

    @TruffleBoundary
    public static String stringValueOf(final char value) {
        return String.valueOf(value);
    }

    @TruffleBoundary
    public static void systemGC() {
        System.gc();
    }

    @TruffleBoundary
    public static byte[] toBytes(final String value) {
        return value.getBytes();
    }

    public static byte toByteExact(final int value) {
        assert (byte) value == value;
        return (byte) value;
    }

    /** Similar to {@link Math#toIntExact(long)}, but uses an assertion. */
    public static int toIntExact(final long value) {
        assert (int) value == value;
        return (int) value;
    }

    public static long toJavaMicrosecondsUTC(final long microseconds) {
        return microseconds - EPOCH_DELTA_MICROSECONDS;
    }

    public static long toSqueakMicrosecondsLocal(final long microseconds) {
        return toSqueakMicrosecondsUTC(microseconds) + timeZoneOffsetSeconds(Math.floorDiv(microseconds, 1_000_000L)) * 1_000_000L;
    }

    public static long toSqueakMicrosecondsUTC(final long microseconds) {
        return microseconds + EPOCH_DELTA_MICROSECONDS;
    }

    public static long toSqueakSecondsLocal(final long seconds) {
        return seconds + EPOCH_DELTA_SECONDS + timeZoneOffsetSeconds(seconds);
    }

    /**
     * Offset of the default time zone from UTC at the given POSIX time, looked up on every call so
     * that DST changes are picked up and native images do not keep the offset from build time.
     */
    @TruffleBoundary
    public static long timeZoneOffsetSeconds(final long posixSeconds) {
        return ZoneId.systemDefault().getRules().getOffset(Instant.ofEpochSecond(posixSeconds)).getTotalSeconds();
    }

    @TruffleBoundary
    public static String toString(final Object value) {
        return value.toString();
    }

    /** Copy of {@link Object#toString()}. */
    public static String toObjectString(final Object value) {
        return value == null ? "null" : value.getClass().getName() + "@" + Integer.toHexString(value.hashCode());
    }

    public static UnsupportedMessageException throwUnsupportedMessageException() throws UnsupportedMessageException {
        CompilerDirectives.transferToInterpreter();
        throw UNSUPPORTED_MESSAGE_EXCEPTION;
    }
}
