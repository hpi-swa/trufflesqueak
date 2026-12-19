/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes.accessing;

import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.GenerateCached;
import com.oracle.truffle.api.dsl.GenerateInline;
import com.oracle.truffle.api.dsl.GenerateUncached;
import com.oracle.truffle.api.dsl.ImportStatic;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.nodes.Node;

import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.BoxedFloat;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.nodes.AbstractNode;
import de.hpi.swa.trufflesqueak.nodes.accessing.FloatObjectNodesFactory.FloatObjectNormalizeNodeGen;

public final class FloatObjectNodes {

    @GenerateInline
    @GenerateUncached
    @GenerateCached(false)
    @ImportStatic(BoxedFloat.class)
    public abstract static class FloatObjectNormalizeNode extends AbstractNode {

        public static FloatObjectNormalizeNode getUncached() {
            return FloatObjectNormalizeNodeGen.getUncached();
        }

        public abstract Object execute(Node node, double value);

        @Specialization(guards = "isUnboxable(value)")
        protected static final double doUnboxed(final double value) {
            return value;
        }

        @Specialization(guards = "!isUnboxable(value)")
        protected static final NativeObject doBoxed(final double value,
                        @Bind final SqueakImageContext image) {
            return BoxedFloat.valueOf(image, value);
        }
    }
}
