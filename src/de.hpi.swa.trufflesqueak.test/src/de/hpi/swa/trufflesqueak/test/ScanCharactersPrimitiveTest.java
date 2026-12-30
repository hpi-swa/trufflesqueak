/*
 * Copyright (c) 2026-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.util.Arrays;

import org.junit.Test;

import de.hpi.swa.trufflesqueak.exceptions.PrimitiveFailed;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.model.layout.ObjectLayouts.CHARACTER_SCANNER;
import de.hpi.swa.trufflesqueak.nodes.primitives.Primitive.Primitive6;
import de.hpi.swa.trufflesqueak.nodes.primitives.PrimitiveNodeFactory;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;

@SuppressWarnings("static-method")
public final class ScanCharactersPrimitiveTest extends AbstractSqueakTestCaseWithDummyImage {
    private static final String END_OF_RUN = "endOfRun";
    private static final String CROSSED_X = "crossedX";

    @Test
    public void testScan() {
        final PointersObject scanner = scanner(0L, widths(10), map(1L));
        assertEquals(END_OF_RUN, ((NativeObject) scan(scanner, 100L, 0L)).asStringUnsafe());
        assertEquals(30L, scanner.instVarAt0Slow(CHARACTER_SCANNER.DEST_X));
        assertEquals(3L, scanner.instVarAt0Slow(CHARACTER_SCANNER.LAST_INDEX));

        final PointersObject crossingScanner = scanner(85L, widths(10), map(1L));
        assertEquals(CROSSED_X, ((NativeObject) scan(crossingScanner, 100L, 0L)).asStringUnsafe());
        assertEquals(95L, crossingScanner.instVarAt0Slow(CHARACTER_SCANNER.DEST_X));
        assertEquals(2L, crossingScanner.instVarAt0Slow(CHARACTER_SCANNER.LAST_INDEX));
    }

    @Test
    public void testScanFailsForEntriesThatAreNotSmallIntegers() {
        final Object[] badEntries = {NilObject.SINGLETON, 2.5, symbol("a"), image.asArrayOfObjects()};
        for (final Object badEntry : badEntries) {
            final Object[] map = map(1L);
            map['b'] = badEntry;
            assertFails(scanner(0L, widths(10), map), 0L);

            final Object[] xTable = widths(10);
            xTable[1] = badEntry;
            assertFails(scanner(0L, xTable, map(1L)), 0L);
            xTable[1] = 10L;
            xTable[2] = badEntry;
            assertFails(scanner(0L, xTable, map(1L)), 0L);
        }
        /* Glyph indices out of range. */
        assertFails(scanner(0L, widths(10), map(-1L)), 0L);
        assertFails(scanner(0L, widths(10), map(257L)), 0L);
    }

    @Test
    public void testScanFailsForNegativePositions() {
        assertFails(scanner(-5L, widths(10), map(1L)), 0L);
        assertFails(scanner(0L, widths(-10), map(1L)), 0L);
        assertFails(scanner(0L, widths(10), map(1L)), -50L);
        final PointersObject scanner = scanner(0L, widths(10), map(1L));
        scanner.instVarAtPut0Slow(CHARACTER_SCANNER.LAST_INDEX, NilObject.SINGLETON);
        assertFails(scanner, 0L);
    }

    private static void assertFails(final PointersObject scanner, final long kern) {
        assertThrows(PrimitiveFailed.class, () -> scan(scanner, 100L, kern));
    }

    private static Object scan(final PointersObject scanner, final long rightX, final long kern) {
        final Object[] stops = ArrayUtils.withAll(258, NilObject.SINGLETON);
        stops[256] = symbol(END_OF_RUN);
        stops[257] = symbol(CROSSED_X);
        final NativeObject string = image.asByteString("abc");
        return ((Primitive6) PrimitiveNodeFactory.getOrCreateIndexed(103, 7)).execute(null, scanner, 1L, 3L, string, rightX, image.asArrayOfObjects(stops), kern);
    }

    private static NativeObject symbol(final String value) {
        return NativeObject.newNativeBytes(image.getByteSymbolClass(), value.getBytes());
    }

    private static PointersObject scanner(final long destX, final Object[] xTable, final Object[] map) {
        final ClassObject scannerClass = new ClassObject(image);
        scannerClass.setFormat(65536L /* fixed pointers */ | 4);
        scannerClass.setOtherPointers(ArrayUtils.EMPTY_ARRAY);
        final PointersObject scanner = new PointersObject(scannerClass);
        scanner.instVarAtPut0Slow(CHARACTER_SCANNER.DEST_X, destX);
        scanner.instVarAtPut0Slow(CHARACTER_SCANNER.LAST_INDEX, 1L);
        scanner.instVarAtPut0Slow(CHARACTER_SCANNER.XTABLE, array(xTable));
        scanner.instVarAtPut0Slow(CHARACTER_SCANNER.MAP, array(map));
        return scanner;
    }

    private static ArrayObject array(final Object[] elements) {
        return image.asArrayOfObjects(Arrays.copyOf(elements, elements.length));
    }

    /* An xTable of 256 glyphs with the given width. */
    private static Object[] widths(final long width) {
        final Object[] xTable = new Object[258];
        for (int i = 0; i < xTable.length; i++) {
            xTable[i] = i * width;
        }
        return xTable;
    }

    private static Object[] map(final long glyphIndex) {
        final Object[] map = new Object[256];
        Arrays.fill(map, glyphIndex);
        return map;
    }
}
