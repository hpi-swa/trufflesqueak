/*
 * Copyright (c) 2017-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.image;

import de.hpi.swa.trufflesqueak.exceptions.SqueakExceptions.SqueakException;
import de.hpi.swa.trufflesqueak.image.SqueakImageConstants.ObjectHeader;
import de.hpi.swa.trufflesqueak.model.ArrayObject;
import de.hpi.swa.trufflesqueak.model.BlockClosureObject;
import de.hpi.swa.trufflesqueak.model.ClassObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.ContextObject;
import de.hpi.swa.trufflesqueak.model.EmptyObject;
import de.hpi.swa.trufflesqueak.model.EphemeronObject;
import de.hpi.swa.trufflesqueak.model.FloatObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.NilObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.model.VariablePointersObject;
import de.hpi.swa.trufflesqueak.model.WeakVariablePointersObject;
import de.hpi.swa.trufflesqueak.nodes.plugins.LargeIntegers;
import de.hpi.swa.trufflesqueak.util.ArrayUtils;
import de.hpi.swa.trufflesqueak.util.MiscUtils;

/**
 * A transient view on one object of the image that is being loaded. Chunks do not own any data:
 * they read from the memory of the {@link SqueakImageReader}, which also keeps track of the objects
 * that have already been created. A chunk is therefore cheap to create, and two chunks for the same
 * object are interchangeable (see {@link #isSameAs(SqueakImageChunk)}).
 */
public final class SqueakImageChunk {
    private final SqueakImageReader reader;
    private final long header;
    /** Position of the first slot relative to the start of the image data. */
    private final long dataPosition;
    private final int numSlots;
    /** Index of the object in {@link SqueakImageReader}'s object table. */
    private final int objectIndex;

    private ClassObject squeakClass;

    SqueakImageChunk(final SqueakImageReader reader, final long header, final long dataPosition, final int numSlots, final int objectIndex) {
        this.reader = reader;
        this.header = header;
        this.dataPosition = dataPosition;
        this.numSlots = numSlots;
        this.objectIndex = objectIndex;
    }

    public boolean isSameAs(final SqueakImageChunk other) {
        return other != null && objectIndex == other.objectIndex;
    }

    public ClassObject asClassObject() {
        final Object object = reader.getObject(objectIndex);
        if (object == null) {
            assert getFormat() == 1;
            return new ClassObject(this);
        } else if (object == NilObject.SINGLETON) {
            return null;
        } else {
            return (ClassObject) object;
        }
    }

    public Object asObject() {
        final Object object = reader.getObject(objectIndex);
        if (object != null) {
            return object;
        }
        final ClassObject classObject = getSqueakClass();
        if (classObject == null) {
            // nil out unreachable object without class
            setObject(NilObject.SINGLETON);
            return NilObject.SINGLETON;
        }
        final SqueakImageContext image = getImage();
        final int format = getFormat();
        if (format == 0) { // no fields
            return new EmptyObject(this);
        } else if (format == 1) { // fixed pointers
            if (classObject.instancesAreClasses()) {
                /*
                 * In rare cases, there are still some classes that are not in the class table for
                 * some reason (e.g. not completely removed from the system yet).
                 */
                return new ClassObject(this);
            } else {
                // classes should already be instantiated at this point, check a bit
                assert classObject != image.metaClass && classObject.getSqueakClass() != image.metaClass;
                return new PointersObject(this);
            }
        } else if (format == 2) { // indexable fields
            return new ArrayObject(this);
        } else if (format == 3) { // fixed and indexable fields
            if (classObject == image.methodContextClass) {
                return new ContextObject(this);
            } else if (image.isBlockClosureClass(classObject) || image.isFullBlockClosureClass(classObject)) {
                return new BlockClosureObject(this);
            } else {
                return new VariablePointersObject(this);
            }
        } else if (format == 4) { // indexable weak fields
            return new WeakVariablePointersObject(this);
        } else if (format == 5) { // fixed fields, special notification
            return new EphemeronObject(this);
        } else if (format <= 8) {
            throw SqueakException.create("Image contains an object with the unused format " + format);
        } else if (format == 9) { // 64-bit integers
            return NativeObject.newNativeLongs(this);
        } else if (format <= 11) { // 32-bit integers
            if (classObject == image.floatClass) {
                return FloatObject.newFrom(this);
            } else {
                return NativeObject.newNativeInts(this);
            }
        } else if (format <= 15) { // 16-bit integers
            return NativeObject.newNativeShorts(this);
        } else if (format <= 23) { // bytes
            if (classObject == image.largePositiveIntegerClass) {
                return LargeIntegers.normalize(this, false);
            } else if (classObject == image.largeNegativeIntegerClass) {
                return LargeIntegers.normalize(this, true);
            } else {
                return NativeObject.newNativeBytes(this);
            }
        } else { // compiled methods
            assert format <= 31;
            return new CompiledCodeObject(this);
        }
    }

    public void setObject(final Object value) {
        assert reader.getObject(objectIndex) == null : "Cannot set object to " + MiscUtils.toObjectString(value) + " as it is already set to " +
                        MiscUtils.toObjectString(reader.getObject(objectIndex));
        reader.setObject(objectIndex, value);
    }

    public boolean isNil() {
        return reader.getObject(objectIndex) == NilObject.SINGLETON;
    }

    int getFormat() {
        return ObjectHeader.getFormat(header);
    }

    public int getHash() {
        return ObjectHeader.getHash(header);
    }

    public long getHeader() {
        return header;
    }

    public ClassObject getSqueakClass() {
        if (squeakClass == null) {
            squeakClass = reader.getClassObject(getClassIndex());
        }
        return squeakClass;
    }

    public SqueakImageContext getImage() {
        return reader.image;
    }

    /** Answers the chunk of this object's class, or {@code null} if the class table has no entry. */
    public SqueakImageChunk getClassChunk() {
        return reader.getClassChunk(getClassIndex());
    }

    public void setSqueakClass(final ClassObject baseSqueakObject) {
        squeakClass = baseSqueakObject;
    }

    public SqueakImageChunk getChunk(final int index) {
        return reader.getChunk(getWord(index));
    }

    public Object getPointer(final int index) {
        return reader.decodePointer(getWord(index));
    }

    public Object[] getPointers(final int start) {
        return getPointers(start, numSlots);
    }

    public Object[] getPointers(final int start, final int end) {
        final int numObjects = end - start;
        if (numObjects == 0) {
            return ArrayUtils.EMPTY_ARRAY;
        }
        if (start < 0 || numObjects < 0 || end > numSlots) {
            throw outOfBounds(end);
        }
        final Object[] result = new Object[numObjects];
        for (int i = 0; i < numObjects; i++) {
            result[i] = reader.decodePointer(reader.getLong(dataPosition + (long) (start + i) * SqueakImageConstants.WORD_SIZE));
        }
        return result;
    }

    public int getClassIndex() {
        return ObjectHeader.getClassIndex(header);
    }

    /** The size of the object's data in bytes, without the padding of non-pointer objects. */
    public int getByteSize() {
        return numSlots == 0 ? 0 : MiscUtils.toIntExact((long) numSlots * SqueakImageConstants.WORD_SIZE - SqueakImageReader.calculateObjectPadding(getFormat()));
    }

    /** Answers a copy of the object's data. */
    public byte[] getBytes() {
        return getBytes(0);
    }

    /** Answers a copy of the object's data, starting at the given byte. */
    public byte[] getBytes(final int start) {
        final int length = getByteSize() - start;
        if (length == 0) {
            return ArrayUtils.EMPTY_BYTE_ARRAY;
        }
        if (start < 0 || length < 0) {
            throw outOfBounds(start);
        }
        return reader.copyBytes(dataPosition + start, length);
    }

    public short[] getShorts() {
        return reader.copyShorts(dataPosition, getByteSize() / Short.BYTES);
    }

    public int[] getInts() {
        return reader.copyInts(dataPosition, getByteSize() / Integer.BYTES);
    }

    public long[] getLongs() {
        return reader.copyLongs(dataPosition, numSlots);
    }

    public long getWord(final int index) {
        if (index < 0 || index >= numSlots) {
            throw outOfBounds(index);
        }
        return reader.getLong(dataPosition + (long) index * SqueakImageConstants.WORD_SIZE);
    }

    public int getWordSize() {
        return numSlots;
    }

    private SqueakException outOfBounds(final int index) {
        return SqueakException.create(MiscUtils.format("Corrupt image: access to slot %s of an object with %s slots (format %s, class index %s)", index, numSlots, getFormat(), getClassIndex()));
    }
}
