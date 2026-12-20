/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.util;

import java.util.function.BooleanSupplier;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Inject;
import com.oracle.svm.core.annotate.RecomputeFieldValue;
import com.oracle.svm.core.annotate.RecomputeFieldValue.Kind;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import com.oracle.svm.core.annotate.TargetElement;

import de.hpi.swa.trufflesqueak.model.AbstractSqueakObjectWithHash;

/** Native Image support for {@link ObjectHeaderUtils}. */
public final class ObjectHeaderSubstitutions {
    private ObjectHeaderSubstitutions() {
    }

    static final class UsesObjectHeader implements BooleanSupplier {
        @Override
        public boolean getAsBoolean() {
            return !ObjectHeaderUtils.usesField();
        }
    }

    static final class UsesField implements BooleanSupplier {
        @Override
        public boolean getAsBoolean() {
            return ObjectHeaderUtils.usesField();
        }
    }
}

/**
 * The identity hash code generator must not set the bits that {@link ObjectHeaderUtils} uses as
 * flags. This applies to the identity hash codes of all objects.
 */
@TargetClass(className = ObjectHeaderUtils.NATIVE_IMAGE_HASH_SUPPORT_CLASS, onlyWith = ObjectHeaderSubstitutions.UsesObjectHeader.class)
final class Target_com_oracle_svm_core_identityhashcode_IdentityHashCodeSupport {
    @Substitute
    public static int generateRandomHashCode() {
        return ObjectHeaderUtils.generateNativeImageIdentityHashCode();
    }
}

/** Without an identity hash code in the object header, the bits are stored in a field. */
@TargetClass(value = AbstractSqueakObjectWithHash.class, onlyWith = ObjectHeaderSubstitutions.UsesField.class)
final class Target_de_hpi_swa_trufflesqueak_model_AbstractSqueakObjectWithHash {
    @Inject @RecomputeFieldValue(kind = Kind.Reset) //
    int squeakHashAndBits;
}

@TargetClass(value = ObjectHeaderUtils.class, onlyWith = ObjectHeaderSubstitutions.UsesField.class)
final class Target_de_hpi_swa_trufflesqueak_util_ObjectHeaderUtils {
    @Alias @RecomputeFieldValue(kind = Kind.FieldOffset, declClass = Target_de_hpi_swa_trufflesqueak_model_AbstractSqueakObjectWithHash.class, name = "squeakHashAndBits") //
    @TargetElement(name = "FIELD_OFFSET") //
    static long fieldOffset;
}
