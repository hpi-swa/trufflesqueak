/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.model;

import de.hpi.swa.trufflesqueak.exceptions.SqueakExceptions.SqueakException;
import de.hpi.swa.trufflesqueak.image.SqueakImageChunk;
import de.hpi.swa.trufflesqueak.image.SqueakImageWriter;

import jdk.internal.ValueBased;

/* Value-based: instances are never used as monitors, so Native Image does not reserve a monitor slot. */
@ValueBased
public final class EmptyObject extends AbstractSqueakObjectWithClassAndHash {

    public EmptyObject(final SqueakImageChunk chunk) {
        super(chunk);
    }

    public EmptyObject(final ClassObject classObject) {
        super(classObject);
    }

    public EmptyObject(final EmptyObject original) {
        super(original);
    }

    @Override
    public void fillin(final SqueakImageChunk chunk) {
        // Nothing to do.
    }

    @Override
    public int instsize() {
        return 0;
    }

    @Override
    public int size() {
        return 0;
    }

    public void become(final EmptyObject other) {
        becomeOtherClass(other);
    }

    @Override
    public void write(final SqueakImageWriter writer) {
        if (writeHeader(writer)) {
            throw SqueakException.create("Empty objects should not have any slots:", this);
        }
    }
}
