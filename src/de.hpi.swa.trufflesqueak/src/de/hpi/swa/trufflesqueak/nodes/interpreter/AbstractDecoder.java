/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.interpreter;

import com.oracle.truffle.api.CompilerAsserts;

import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;

public abstract class AbstractDecoder {
    protected static final byte NEEDS_EXTENSION = -128;
    protected static final byte NEEDS_SWITCH = -127;
    protected static final byte NEEDS_SPECIAL_SELECTORS = -126;

    protected static final byte SP_NIL_TAG = 0;
    protected static final byte SP_BIAS = 1;

    private static final int CALL_PRIMITIVE_NUM_BYTES = 3;

    public record ShadowBlockParams(int numArgs, int numCopied, int blockSize) {
    }

    public abstract ShadowBlockParams decodeShadowBlock(CompiledCodeObject code, int shadowBlockIndex);

    public abstract boolean hasStoreIntoTemp1AfterCallPrimitive(CompiledCodeObject code);

    public abstract int pcPreviousTo(CompiledCodeObject code, int pc);

    public abstract int determineMaxNumStackSlots(CompiledCodeObject code, int initialPC, int maxPC, int initialSP);

    protected abstract int decodeNumBytes(CompiledCodeObject code, int index);

    protected abstract String decodeBytecodeToString(CompiledCodeObject code, int currentByte, int bytecodeIndex);

    public final String decodeToString(final CompiledCodeObject code) {
        CompilerAsserts.neverPartOfCompilation();
        final StringBuilder sb = new StringBuilder();
        final int endPC = endPC(code);
        int bytecodeIndex = 0;
        int lineIndex = 1;
        int indent = 0;
        final byte[] bytes = code.getBytes();
        while (bytecodeIndex < endPC) {
            final int currentByte = Byte.toUnsignedInt(bytes[bytecodeIndex]);
            sb.append(lineIndex);
            for (int j = 0; j < 1 + indent; j++) {
                sb.append(' ');
            }
            final int numBytecodes = decodeNumBytes(code, bytecodeIndex);
            sb.append('<');
            for (int j = bytecodeIndex; j < bytecodeIndex + numBytecodes; j++) {
                if (j > bytecodeIndex) {
                    sb.append(' ');
                }
                if (j < bytes.length) {
                    sb.append(String.format("%02X", bytes[j]));
                }
            }
            sb.append("> ");
            sb.append(decodeBytecodeToString(code, currentByte, bytecodeIndex));
            if (currentByte == 143) {
                indent++; // increment indent on push closure
            } else if (currentByte == 125) {
                indent--; // decrement indent on block return
            }
            lineIndex++;
            bytecodeIndex += numBytecodes;
            if (bytecodeIndex < endPC) {
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    public final int findLineNumber(final CompiledCodeObject code, final int successorIndex) {
        if (successorIndex == 0) { // handle backjumps to startPC
            return 1;
        }
        final int endPC = endPC(code);
        int index = 0;
        assert index < successorIndex && successorIndex <= endPC : successorIndex + " not between 0 and " + endPC;
        int lineNumber = 0;
        while (index != successorIndex && index < endPC) {
            index += decodeNumBytes(code, index);
            lineNumber++;
        }
        assert index == successorIndex && lineNumber <= endPC;
        return lineNumber;
    }

    /**
     * Answers the index after the last bytecode of the given code object. Compiled blocks consist
     * of bytecodes only. Methods end with a trailer, whose format is up to the image: Squeak encodes
     * its kind and length in the last byte (see CompiledMethodTrailer), Cuis used to do something
     * similar and now always uses four bytes for its history pointer, which can have any value.
     * Therefore, the end is determined from the bytecodes, in the same way as Cogit>>endPCOf: does
     * in the OpenSmalltalk VM: it is the first return that no branch or block jumps over. All bytes
     * of a malformed method without such a return are considered bytecodes.
     */
    public final int endPC(final CompiledCodeObject code) {
        final byte[] bc = code.getBytes();
        if (code.isCompiledBlock()) {
            return bc.length;
        } else if (isQuickMethod(code)) {
            return CALL_PRIMITIVE_NUM_BYTES; // no bytecodes other than the callPrimitive
        } else {
            return findEndPC(bc);
        }
    }

    /* Quick methods return self, a constant, or an instance variable (see #isQuick). */
    private static boolean isQuickMethod(final CompiledCodeObject code) {
        if (code.hasPrimitive()) {
            final int primitiveIndex = code.primitiveIndex();
            return 256 <= primitiveIndex && primitiveIndex <= 519;
        } else {
            return false;
        }
    }

    protected abstract int findEndPC(byte[] bc);
}
