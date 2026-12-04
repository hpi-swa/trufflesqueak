/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.model;

import com.oracle.truffle.api.CompilerDirectives.ValueType;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;

import de.hpi.swa.trufflesqueak.exceptions.RespecializeException;

@ValueType
public final class CharacterObject extends AbstractSqueakObject {
    /** Characters are immediate objects with 30 bits for their value in 64-bit Spur. */
    public static final long MAX_CODE_POINT = 0x3FFFFFFF;

    private final int value;

    private CharacterObject(final int value) {
        assert value > Character.MAX_VALUE : "CharacterObject should only be used for non-primitive chars.";
        this.value = value;
    }

    public CharacterObject(final CharacterObject original) {
        this.value = original.value;
    }

    @Override
    public int getNumSlots() {
        return 0;
    }

    @Override
    public int instsize() {
        return 0;
    }

    @Override
    public int size() {
        return 0;
    }

    public static Object valueOf(final int value) {
        if (value <= Character.MAX_VALUE) {
            return (char) value;
        } else {
            return new CharacterObject(value);
        }
    }

    public static char valueExactOf(final long value) throws RespecializeException {
        if (value <= Character.MAX_VALUE) {
            return (char) value;
        } else {
            throw RespecializeException.transferToInterpreterInvalidateAndThrow();
        }
    }

    public static Object valueOf(final int value, final InlinedConditionProfile isImmediateProfile, final Node node) {
        if (isImmediateProfile.profile(node, value <= Character.MAX_VALUE)) {
            return (char) value;
        } else {
            return new CharacterObject(value);
        }
    }

    @Override
    public long getOrCreateSqueakHash() {
        return getValue();
    }

    public long getValue() {
        return value;
    }
}
