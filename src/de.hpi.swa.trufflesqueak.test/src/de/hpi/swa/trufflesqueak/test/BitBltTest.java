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
}
