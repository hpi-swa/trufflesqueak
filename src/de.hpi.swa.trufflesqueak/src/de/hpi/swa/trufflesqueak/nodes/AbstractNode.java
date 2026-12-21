/*
 * Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2026 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.nodes;

import com.oracle.truffle.api.CompilerAsserts;
import com.oracle.truffle.api.dsl.ImportStatic;
import com.oracle.truffle.api.dsl.TypeSystemReference;
import com.oracle.truffle.api.nodes.LoopNode;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.NodeInfo;
import de.hpi.swa.trufflesqueak.image.SqueakImageContext;
import de.hpi.swa.trufflesqueak.model.BooleanObject;
import de.hpi.swa.trufflesqueak.model.CompiledCodeObject;
import de.hpi.swa.trufflesqueak.model.NativeObject;
import de.hpi.swa.trufflesqueak.model.PointersObject;
import de.hpi.swa.trufflesqueak.nodes.plugins.LargeIntegers;
import de.hpi.swa.trufflesqueak.shared.SqueakLanguageConfig;
import de.hpi.swa.trufflesqueak.util.FrameAccess;

@ImportStatic({BooleanObject.class, CacheLimits.class, FrameAccess.class, SqueakGuards.class, LargeIntegers.class})
@TypeSystemReference(SqueakTypes.class)
@NodeInfo(language = SqueakLanguageConfig.ID)
public abstract class AbstractNode extends Node {

    public static SqueakImageContext getContext(final Node node) {
        return SqueakImageContext.get(node);
    }

    public final SqueakImageContext getContext() {
        final SqueakImageContext image = getContext(this);
        /*
         * Fails if this node is not a constant adopted by a root node, in which case the context
         * is read from a thread local (extra null checks, possible deopts). Usual causes: inlined
         * or uncached nodes (`this` is a shared singleton), or nodes that are not adopted. Use
         * `@Bind SqueakImageContext image` or `getContext(node)` with `@Bind Node node` instead.
         * A temporary `assert getRootNode() != null` here may help to find the offending node.
         */
        CompilerAsserts.partialEvaluationConstant(image);
        return image;
    }

    /**
     * Reports the iterations of a loop in a primitive to the runtime, so that they count towards
     * the hotness of the enclosing call target (see {@link LoopNode#reportLoopCount}).
     */
    public static void reportLoopCount(final Node node, final long count) {
        if (count > 0) {
            LoopNode.reportLoopCount(node, count > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) count);
        }
    }

    protected final CompiledCodeObject getCode() {
        return ((AbstractRootNode) getRootNode()).getCode();
    }

    protected final boolean isBitmap(final NativeObject object) {
        return object.hasSqueakClass(getContext().bitmapClass);
    }

    protected final boolean isPoint(final PointersObject object) {
        return getContext().isPoint(object);
    }

    protected final boolean isSemaphore(final PointersObject object) {
        return object.hasSqueakClass(getContext().semaphoreClass);
    }

}
