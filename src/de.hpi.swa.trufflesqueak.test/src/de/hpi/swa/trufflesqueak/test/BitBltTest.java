/*
 * Copyright (c) 2026-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2027 Oracle and/or its affiliates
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

    @Test
    public void testPixelValueAtPut() {
        assertTrue((boolean) evaluate("| f old | f := Form extent: 9@3 depth: 8. f bits at: 1 put: 16r11223344. old := f tsPixelValueAtX: 2 y: 0 put: 16rAB. " +
                        "{old. f bits at: 1. (f tsPixelValueAtX: 9 y: 0 put: 1) == #failed. (f tsPixelValueAtX: 0 y: 0 put: -1) == #failed} = " +
                        "{16r33. 16r1122AB44. true. true} "));
    }

    /** rgbDiff (rule 32) counts the differences of all words, including the first word of a row. */
    @Test
    public void testRgbDiffCountsAllWords() {
        assertTrue((boolean) evaluate("[| s d bb | s := Form extent: 8@8 depth: 32. d := Form extent: 8@8 depth: 32. s fillWhite. bb := BitBlt toForm: d. bb " +
                        "sourceForm: s; combinationRule: 32; destX: 0 destY: 0 width: 4 height: 4; sourceX: 0; sourceY: 0. bb tsCopyBits] value = " +
                        "12240 "));
    }

    /** The alpha blending rules round to nearest, like current OpenSmalltalk VMs. */
    @Test
    public void testAlphaBlendRounding() {
        assertTrue((boolean) evaluate("[| s d bb | s := Form extent: 4@1 depth: 32. d := Form extent: 4@1 depth: 32. s bits at: 1 put: 16r01010101; at: 2 put: " +
                        "16r80FF8001; at: 3 put: 16rFE0000FF; at: 4 put: 16r7F7F7F7F. d bits at: 1 put: 16rFF000000; at: 2 put: 16rFF0080FF; at: " +
                        "3 put: 16r00FF0000; at: 4 put: 16r80808080. bb := BitBlt toForm: d. bb sourceForm: s; combinationRule: 24; destX: 0 " +
                        "destY: 0 width: 4 height: 1; sourceX: 0; sourceY: 0. bb tsCopyBits. d bits asArray] value = #(4278190080 4286611584 " +
                        "4261478654 3212869760) "));
    }

    @Test
    public void testAlphaBlendScaledRounding() {
        assertTrue((boolean) evaluate("[| s d bb | s := Form extent: 4@1 depth: 32. d := Form extent: 4@1 depth: 32. s bits at: 1 put: 16r01010101; at: 2 put: " +
                        "16r80804001; at: 3 put: 16rFE0000FE; at: 4 put: 16r7F7F7F7F. d bits at: 1 put: 16rFF000000; at: 2 put: 16rFF0080FF; at: " +
                        "3 put: 16r00FF0000; at: 4 put: 16r80808080. bb := BitBlt toForm: d. bb sourceForm: d; combinationRule: 34; destX: 0 " +
                        "destY: 0 width: 4 height: 1; sourceX: 0; sourceY: 0. bb instVarNamed: 'sourceForm' put: s. bb tsCopyBits. d bits " +
                        "asArray] value = #(4278255873 4286611584 4261478654 3217014719) "));
    }

    @Test
    public void testAlphaBlendConstRounding() {
        assertTrue((boolean) evaluate("[| s d bb | s := Form extent: 4@1 depth: 32. d := Form extent: 4@1 depth: 32. s bits at: 1 put: 16r01010101; at: 2 put: " +
                        "16r80FF8001; at: 3 put: 16rFE0000FF; at: 4 put: 16r7F7F7F7F. d bits at: 1 put: 16rFF000000; at: 2 put: 16rFF0080FF; at: " +
                        "3 put: 16r00FF0000; at: 4 put: 16r80808080. bb := BitBlt toForm: d. bb sourceForm: s; combinationRule: 30; destX: 0 " +
                        "destY: 0 width: 4 height: 1; sourceX: 0; sourceY: 0. bb tsCopyBits: 100. d bits asArray] value = #(2600468480 3445915803 " +
                        "1687879780 2155905152) "));
    }

    @Test
    public void testAlphaBlendConst16Rounding() {
        assertTrue((boolean) evaluate("[| s d bb | s := Form extent: 4@1 depth: 16. d := Form extent: 4@1 depth: 16. s bits at: 1 put: 16r7FFF0421; at: 2 put: " +
                        "16r7C1F03E0. d bits at: 1 put: 16r00017C00; at: 2 put: 16r03FF4210. bb := BitBlt toForm: d. bb sourceForm: s; " +
                        "combinationRule: 30; destX: 0 destY: 0 width: 4 height: 1; sourceX: 0; sourceY: 0. bb tsCopyBits: 77. d bits asArray] " +
                        "value = #(623532032 652160683) "));
    }

    /** The rules alphaScale (42), alphaUnscale (43) and alphaBlendUnscaled (44). */
    @Test
    public void testAlphaScaleUnscale() {
        assertTrue((boolean) evaluate("[| d bb r | d := Form extent: 4@1 depth: 32. d bits at: 1 put: 16r80FF8001; at: 2 put: 16r01FFFFFF; at: 3 put: " +
                        "16rFF123456; at: 4 put: 16r00FFFFFF. bb := BitBlt toForm: d. bb combinationRule: 42; destX: 0 destY: 0 width: 4 height: " +
                        "1. bb tsCopyBits. r := d bits asArray. bb combinationRule: 43. bb tsCopyBits. r, d bits asArray] value = #(2155888641 " +
                        "16843009 4279383126 0 2164228098 33554431 4279383126 0) "));
    }

    @Test
    public void testAlphaBlendUnscaled() {
        assertTrue((boolean) evaluate("[| s d bb | s := Form extent: 4@1 depth: 32. d := Form extent: 4@1 depth: 32. s bits at: 1 put: 16r01010101; at: 2 put: " +
                        "16r80FF8001; at: 3 put: 16rFE0000FF; at: 4 put: 16r7F7F7F7F. d bits at: 1 put: 16rFF000000; at: 2 put: 16r400080FF; at: " +
                        "3 put: 16r00FF0000; at: 4 put: 16r80808080. bb := BitBlt toForm: d. bb sourceForm: s; combinationRule: 44; destX: 0 " +
                        "destY: 0 width: 4 height: 1; sourceX: 0; sourceY: 0. bb tsCopyBits. d bits asArray] value = #(4278190080 2697756724 " +
                        "4261413119 3212803967) "));
    }

    /** primitiveCopyBits accepts any number of arguments, the rules check the ones they need. */
    @Test
    public void testRule41ColorAndAlpha() {
        assertTrue((boolean) evaluate("[| s d bb | s := Form extent: 8@8 depth: 32. d := Form extent: 8@8 depth: 32. s fillWhite. bb := BitBlt toForm: d. bb " +
                        "sourceForm: s; combinationRule: 41; destX: 0 destY: 0 width: 4 height: 4; sourceX: 0; sourceY: 0. bb tsCopyBits: " +
                        "16r808080 with: 128. d bits inject: 0 into: [:a :b | a + b]] value = 34157622256 "));
    }

    @Test
    public void testRule41WithoutArguments() {
        assertTrue((boolean) evaluate("| s d bb | s := Form extent: 8@8 depth: 32. d := Form extent: 8@8 depth: 32. s fillWhite. bb := BitBlt toForm: d. bb " +
                        "sourceForm: s; combinationRule: 41; destX: 0 destY: 0 width: 4 height: 4; sourceX: 0; sourceY: 0. bb tsCopyBits == " +
                        "#failed "));
    }

    @Test
    public void testArgumentIgnoredByOtherRules() {
        assertTrue((boolean) evaluate("| s d bb | s := Form extent: 8@8 depth: 32. d := Form extent: 8@8 depth: 32. s fillWhite. bb := BitBlt toForm: d. bb " +
                        "sourceForm: s; combinationRule: 3; destX: 0 destY: 0 width: 4 height: 4; sourceX: 0; sourceY: 0. (bb tsCopyBits: 'x') == " +
                        "bb and: [(d bits inject: 0 into: [:a :b | a + b]) = 68719476720] "));
    }

    @Test
    public void testAlphaArgumentRequired() {
        assertTrue((boolean) evaluate("| s d bb | s := Form extent: 8@8 depth: 32. d := Form extent: 8@8 depth: 32. bb := BitBlt toForm: d. bb sourceForm: s; " +
                        "combinationRule: 30; destX: 0 destY: 0 width: 4 height: 4; sourceX: 0; sourceY: 0. {bb tsCopyBits. bb tsCopyBits: 300. " +
                        "bb tsCopyBits: 1 with: 2} = #(#failed #failed #failed) "));
    }

    /** primitiveDisplayString checks its arguments and does not change them. */
    @Test
    public void testDisplayStringFloatInXTable() {
        assertTrue((boolean) evaluate("| d s bb xTable | d := Form extent: 64@16 depth: 32. s := Form extent: 64@16 depth: 1. xTable := {0. 8.5. 16}. bb := " +
                        "BitBlt toForm: d. bb sourceForm: s; combinationRule: 3; destX: 0 destY: 0 width: 8 height: 16; sourceX: 0; sourceY: 0. " +
                        "(bb tsDisplayString: 'abc' from: 1 to: 3 map: (Array new: 256 withAll: 0) xTable: xTable kern: 0) == #failed and: " +
                        "[xTable = {0. 8.5. 16}] "));
    }

    @Test
    public void testDisplayStringStartIndexZero() {
        assertTrue((boolean) evaluate("| d s bb | d := Form extent: 64@16 depth: 32. s := Form extent: 64@16 depth: 1. bb := BitBlt toForm: d. bb sourceForm: " +
                        "s; combinationRule: 3; destX: 0 destY: 0 width: 8 height: 16; sourceX: 0; sourceY: 0. (bb tsDisplayString: '' from: 0 " +
                        "to: 0 map: (Array new: 256 withAll: 0) xTable: #(0 8 16) kern: 0) == #failed "));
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

    /** Arithmetic rules must not compute with source words that a row does not need. */
    @Test
    public void testSubWordWithSkew() {
        assertTrue((boolean) evaluate("[| d bb | d := Form extent: 63@8 depth: 16. 1 to: d bits size do: [:i | d bits at: i put: (i * 16r9E3779B1 bitAnd: " +
                        "16rFFFFFFFF)]. bb := BitBlt toForm: d. bb sourceForm: d; combinationRule: 19; destX: 37 destY: 1 width: 59 height: 6; " +
                        "sourceX: 28; sourceY: 3. bb tsCopyBits. d bits inject: 0 into: [:a :b | (a * 31 + b) \\\\ 1000000007]] value = 357550282 "));
    }

    /** A copy within a form through a color map reads the source before it is overwritten. */
    @Test
    public void testOverlappingCopyWithColorMap() {
        assertTrue((boolean) evaluate("| d e map bb1 bb2 | d := Form extent: 40@3 depth: 8. 1 to: d bits size do: [:i | d bits at: i put: (i * 16r01234567 " +
                        "bitAnd: 16rFFFFFFFF)]. e := d deepCopy. map := Bitmap new: 256. 1 to: 256 do: [:i | map at: i put: 256 - i]. bb1 := " +
                        "BitBlt toForm: d. bb1 sourceForm: d; combinationRule: 3; colorMap: map; destX: 9 destY: 1 width: 25 height: 2; sourceX: " +
                        "2; sourceY: 1. bb1 tsCopyBits. bb2 := BitBlt toForm: e. bb2 sourceForm: e deepCopy; combinationRule: 3; colorMap: map; " +
                        "destX: 9 destY: 1 width: 25 height: 2; sourceX: 2; sourceY: 1. bb2 tsCopyBits. d bits = e bits "));
    }
}
