/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.test;

import static org.junit.Assert.assertTrue;

import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Tests for the primitives of the BitBltPlugin. The expected values are the ones that the
 * OpenSmalltalk VM answers (CogVM source as per VMMaker.oscog-eem.4077), unless noted otherwise.
 */
@SuppressWarnings("static-method")
public final class BitBltTest extends AbstractSqueakTestCaseWithImage {
    @BeforeClass
    public static void installPrimitiveMethods() {
        /* The methods of the image hide primitive failures behind their fallback code. */
        patchMethod("BitBlt", "tsCopyBits", "tsCopyBits <primitive: ''primitiveCopyBits'' module: ''BitBltPlugin''> ^ #failed");
        patchMethod("BitBlt", "tsCopyBits:", "tsCopyBits: a <primitive: ''primitiveCopyBits'' module: ''BitBltPlugin''> ^ #failed");
        patchMethod("BitBlt", "tsCopyBits:with:", "tsCopyBits: a with: b <primitive: ''primitiveCopyBits'' module: ''BitBltPlugin''> ^ #failed");
        patchMethod("BitBlt", "tsDisplayString:from:to:map:xTable:kern:",
                        "tsDisplayString: s from: a to: b map: m xTable: x kern: k <primitive: ''primitiveDisplayString'' module: ''BitBltPlugin''> ^ #failed");
        patchMethod("BitBlt", "tsWarpBits:sourceMap:", "tsWarpBits: n sourceMap: m <primitive: ''primitiveWarpBits'' module: ''BitBltPlugin''> ^ #failed");
        patchMethod("Form", "tsPixelValueAtX:y:", "tsPixelValueAtX: x y: y <primitive: ''primitivePixelValueAt'' module: ''BitBltPlugin''> ^ #failed");
        patchMethod("Form", "tsPixelValueAtX:y:put:", "tsPixelValueAtX: x y: y put: p <primitive: ''primitivePixelValueAtPut'' module: ''BitBltPlugin''> ^ #failed");
    }

    /** Forms whose bits are surface handles are not supported, the primitives must fail for them. */
    @Test
    public void testSurfaceHandleAsDestination() {
        assertTrue((boolean) evaluate("| f bb | f := Form extent: 8@8 depth: 32. bb := BitBlt toForm: f. f instVarNamed: 'bits' put: 12345. bb combinationRule: " +
                        "3; destX: 0 destY: 0 width: 4 height: 4. bb tsCopyBits == #failed "));
    }

    @Test
    public void testSurfaceHandleAsSource() {
        assertTrue((boolean) evaluate("| f d bb | f := Form extent: 8@8 depth: 32. d := Form extent: 8@8 depth: 32. bb := BitBlt toForm: d. bb sourceForm: f; " +
                        "combinationRule: 3; destX: 0 destY: 0 width: 4 height: 4; sourceX: 0; sourceY: 0. f instVarNamed: 'bits' put: 12345. bb " +
                        "tsCopyBits == #failed "));
    }

    /** Positions and extents are clipped with 64-bit arithmetic, as in the OpenSmalltalk VM. */
    @Test
    public void testClipFarRight() {
        assertTrue((boolean) evaluate("| d bb | d := Form extent: 8@8 depth: 32. bb := BitBlt toForm: d. bb combinationRule: 3; fillColor: Color white; destX: " +
                        "2147483647 destY: 0 width: 10 height: 4. bb tsCopyBits == bb and: [d bits allSatisfy: [:w | w = 0]] "));
    }

    @Test
    public void testClipFarBelow() {
        assertTrue((boolean) evaluate("| d bb | d := Form extent: 8@8 depth: 32. bb := BitBlt toForm: d. bb combinationRule: 3; fillColor: Color white; destX: " +
                        "0 destY: 2147483647 width: 4 height: 10. bb tsCopyBits == bb and: [d bits allSatisfy: [:w | w = 0]] "));
    }

    @Test
    public void testClipHugeExtent() {
        assertTrue((boolean) evaluate("[| d bb | d := Form extent: 8@8 depth: 32. bb := BitBlt toForm: d. bb combinationRule: 3; fillColor: Color white; destX: " +
                        "2 destY: 2 width: 2147483647 height: 2147483647. bb tsCopyBits. d bits inject: 0 into: [:a :b | a + b]] value = " +
                        "154618822620 "));
    }

    @Test
    public void testClipBeyond32Bits() {
        assertTrue((boolean) evaluate("| d bb | d := Form extent: 8@8 depth: 32. bb := BitBlt toForm: d. bb combinationRule: 3; fillColor: Color white; destX: " +
                        "4294967296 destY: 0 width: 4 height: 4. bb tsCopyBits == bb and: [d bits allSatisfy: [:w | w = 0]] "));
    }

    @Test
    public void testBitsTooSmallForHugeForm() {
        assertTrue((boolean) evaluate("| d bb | d := Form extent: 8@8 depth: 1. bb := BitBlt toForm: d. d instVarNamed: 'width' put: 2097152 * 32; " +
                        "instVarNamed: 'height' put: 1024. bb combinationRule: 3; fillColor: Color black; destX: 0 destY: 500 width: 8 height: 1. " +
                        "bb tsCopyBits == #failed "));
    }

    @Test
    public void testRuleBeyond32Bits() {
        assertTrue((boolean) evaluate("| d bb | d := Form extent: 8@8 depth: 32. bb := BitBlt toForm: d. bb combinationRule: 4294967299; fillColor: Color " +
                        "white; destX: 0 destY: 0 width: 4 height: 4. bb tsCopyBits == #failed "));
    }

    /** Unexpected objects in the receiver must fail the primitive instead of raising internal errors. */
    @Test
    public void testSourceFormIsString() {
        assertTrue((boolean) evaluate("| bb | bb := BitBlt toForm: (Form extent: 8@8 depth: 32). bb combinationRule: 3; destX: 0 destY: 0 width: 4 height: 4. " +
                        "bb instVarNamed: 'sourceForm' put: 'abc'. bb tsCopyBits == #failed "));
    }

    @Test
    public void testDepthZero() {
        assertTrue((boolean) evaluate("| d bb | d := Form extent: 8@8 depth: 32. bb := BitBlt toForm: d. d instVarNamed: 'depth' put: 0. bb combinationRule: 3; " +
                        "fillColor: Color white; destX: 0 destY: 0 width: 4 height: 4. bb tsCopyBits == #failed "));
    }

    /** A Form can be used as halftone (old-style halftone forms). */
    @Test
    public void testHalftoneForm() {
        assertTrue((boolean) evaluate("[| d h bb | d := Form extent: 8@8 depth: 32. h := Form extent: 32@2 depth: 1. h bits at: 1 put: 16rFFFFFFFF. bb := " +
                        "BitBlt toForm: d. bb combinationRule: 3; destX: 0 destY: 0 width: 4 height: 4. bb instVarNamed: 'halftoneForm' put: h. " +
                        "bb tsCopyBits. d bits inject: 0 into: [:a :b | a + b]] value = 34359738360 "));
    }

    @Test
    public void testHalftoneNotABitmap() {
        assertTrue((boolean) evaluate("| d bb | d := Form extent: 8@8 depth: 32. bb := BitBlt toForm: d. bb combinationRule: 3; destX: 0 destY: 0 width: 4 " +
                        "height: 4. bb instVarNamed: 'halftoneForm' put: 42. bb tsCopyBits == #failed "));
    }

    @Test
    public void testColorMapTableNotWords() {
        assertTrue((boolean) evaluate("| s d bb cm | s := Form extent: 8@8 depth: 32. d := Form extent: 8@8 depth: 32. cm := ColorMap shifts: nil masks: nil " +
                        "colors: nil. cm instVarNamed: 'shifts' put: 'abcd'. bb := BitBlt toForm: d. bb sourceForm: s; combinationRule: 3; destX: " +
                        "0 destY: 0 width: 4 height: 4. bb instVarNamed: 'colorMap' put: cm. bb tsCopyBits == #failed "));
    }

    /** primitivePixelValueAt and primitivePixelValueAtPut check the form. */
    @Test
    public void testPixelValueAtSmallBits() {
        assertTrue((boolean) evaluate("| f | f := Form extent: 64@64 depth: 32. f instVarNamed: 'bits' put: (Bitmap new: 600). (f tsPixelValueAtX: 60 y: 60) == " +
                        "#failed "));
    }

    @Test
    public void testPixelValueAtNilBits() {
        assertTrue((boolean) evaluate("| f | f := Form extent: 8@8 depth: 32. f instVarNamed: 'bits' put: nil. (f tsPixelValueAtX: 1 y: 1) == #failed "));
    }

    @Test
    public void testPixelValueAtDepthZero() {
        assertTrue((boolean) evaluate("| f | f := Form extent: 8@8 depth: 32. f instVarNamed: 'depth' put: 0. (f tsPixelValueAtX: 1 y: 1) == #failed "));
    }

    @Test
    public void testPixelValueAtOutside() {
        assertTrue((boolean) evaluate("| f | f := Form extent: 8@8 depth: 32. f fillWhite. {f tsPixelValueAtX: -1 y: 1. f tsPixelValueAtX: 8 y: 1. f " +
                        "tsPixelValueAtX: 1 y: 8. f tsPixelValueAtX: 7 y: 7} = {0. 0. 0. 16rFFFFFFFF} "));
    }

    /** rgbDiff (rule 32) counts the differences of all words, including the first word of a row. */
    @Test
    public void testRgbDiffCountsAllWords() {
        assertTrue((boolean) evaluate("[| s d bb | s := Form extent: 8@8 depth: 32. d := Form extent: 8@8 depth: 32. s fillWhite. bb := BitBlt toForm: d. bb " +
                        "sourceForm: s; combinationRule: 32; destX: 0 destY: 0 width: 4 height: 4; sourceX: 0; sourceY: 0. bb tsCopyBits] value = " +
                        "12240 "));
    }

    @Test
    public void testDisplayStringLargeKern() {
        assertTrue((boolean) evaluate("[| d s bb | d := Form extent: 64@16 depth: 32. s := Form extent: 64@16 depth: 1. bb := BitBlt toForm: d. bb sourceForm: " +
                        "s; combinationRule: 3; destX: 0 destY: 0 width: 8 height: 16; sourceX: 0; sourceY: 0. bb tsDisplayString: 'abc' from: 1 " +
                        "to: 3 map: (Array new: 256 withAll: 0) xTable: #(0 8 16) kern: 4294967297. bb instVarNamed: 'destX'] value = 12884901915 "));
    }

    /** The source map of WarpBlt must have an entry for each pixel value of the source. */
    @Test
    public void testWarpSourceMapTooSmall() {
        assertTrue((boolean) evaluate("| s d bb | s := Form extent: 8@8 depth: 8. d := Form extent: 8@8 depth: 32. bb := WarpBlt toForm: d. bb sourceForm: s; " +
                        "combinationRule: 3; cellSize: 2. bb sourceQuad: {0@0. 0@8. 8@8. 8@0} destRect: (0@0 extent: 8@8). (bb tsWarpBits: 2 " +
                        "sourceMap: (Bitmap new: 64)) == #failed "));
    }
}
