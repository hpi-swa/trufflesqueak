/*
 * Copyright (c) 2026-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.io;

import static de.hpi.swa.trufflesqueak.sdl3.SDL3Utils.isNull;
import static de.hpi.swa.trufflesqueak.sdl3.SDL3Utils.warning;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;

@SuppressWarnings("restricted")
public final class MacMenuShortcutDisabler {
    private static final long NS_EVENT_MODIFIER_FLAG_COMMAND = 1L << 20;
    private static final long NS_EVENT_MODIFIER_FLAG_DEVICE_INDEPENDENT_MASK = 0xffff0000L;
    private static final int MAX_MENU_DEPTH = 8;

    /**
     * Holder that delays native initialization until first use, which prevents libobjc lookups on
     * Windows and Linux. Initialized at run time (see TruffleSqueakFeature), so that a native image
     * looks up libobjc on the machine it runs on. Initializing at build time would snapshot
     * addresses of the build machine's dyld shared cache into the image heap.
     */
    public static final class ObjC {
        static final Linker LINKER = Linker.nativeLinker();
        static final SymbolLookup LIB = SymbolLookup.libraryLookup("libobjc.A.dylib", Arena.global());

        static final MethodHandle OBJC_GET_CLASS;
        static final MethodHandle SEL_REGISTER_NAME;

        static final MethodHandle MSG_SEND_PTR;
        static final MethodHandle MSG_SEND_PTR_PTR;
        static final MethodHandle MSG_SEND_PTR_LONG;
        static final MethodHandle MSG_SEND_LONG;
        static final MethodHandle MSG_SEND_VOID_PTR;

        static {
            final MemorySegment getClassAddr = LIB.find("objc_getClass").orElseThrow();
            OBJC_GET_CLASS = LINKER.downcallHandle(getClassAddr, FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));

            final MemorySegment selRegNameAddr = LIB.find("sel_registerName").orElseThrow();
            SEL_REGISTER_NAME = LINKER.downcallHandle(selRegNameAddr, FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));

            final MemorySegment msgSendAddr = LIB.find("objc_msgSend").orElseThrow();

            MSG_SEND_PTR = LINKER.downcallHandle(msgSendAddr,
                            FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));

            MSG_SEND_PTR_PTR = LINKER.downcallHandle(msgSendAddr,
                            FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));

            MSG_SEND_PTR_LONG = LINKER.downcallHandle(msgSendAddr,
                            FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG));

            MSG_SEND_LONG = LINKER.downcallHandle(msgSendAddr,
                            FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.ADDRESS));

            MSG_SEND_VOID_PTR = LINKER.downcallHandle(msgSendAddr,
                            FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        }
    }

    /**
     * Must be called on the macOS AppKit main thread (e.g., via {@code SDL3Utils.runOnMainThread}).
     */
    public static void disableSystemShortcuts() {
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment nsAppClass = (MemorySegment) ObjC.OBJC_GET_CLASS.invokeExact(arena.allocateFrom("NSApplication"));
            final MemorySegment sharedAppSel = (MemorySegment) ObjC.SEL_REGISTER_NAME.invokeExact(arena.allocateFrom("sharedApplication"));
            final MemorySegment app = (MemorySegment) ObjC.MSG_SEND_PTR.invokeExact(nsAppClass, sharedAppSel);

            final MemorySegment mainMenuSel = (MemorySegment) ObjC.SEL_REGISTER_NAME.invokeExact(arena.allocateFrom("mainMenu"));
            final MemorySegment mainMenu = (MemorySegment) ObjC.MSG_SEND_PTR.invokeExact(app, mainMenuSel);
            if (isNull(mainMenu)) {
                return;
            }

            final MemorySegment nsStringClass = (MemorySegment) ObjC.OBJC_GET_CLASS.invokeExact(arena.allocateFrom("NSString"));
            final MemorySegment utf8Sel = (MemorySegment) ObjC.SEL_REGISTER_NAME.invokeExact(arena.allocateFrom("stringWithUTF8String:"));
            final MemorySegment emptyString = (MemorySegment) ObjC.MSG_SEND_PTR_PTR.invokeExact(nsStringClass, utf8Sel, arena.allocateFrom(""));
            if (isNull(emptyString)) {
                return;
            }

            final MemorySegment itemArraySel = (MemorySegment) ObjC.SEL_REGISTER_NAME.invokeExact(arena.allocateFrom("itemArray"));
            final MemorySegment countSel = (MemorySegment) ObjC.SEL_REGISTER_NAME.invokeExact(arena.allocateFrom("count"));
            final MemorySegment objectAtIndexSel = (MemorySegment) ObjC.SEL_REGISTER_NAME.invokeExact(arena.allocateFrom("objectAtIndex:"));
            final MemorySegment submenuSel = (MemorySegment) ObjC.SEL_REGISTER_NAME.invokeExact(arena.allocateFrom("submenu"));
            final MemorySegment keyEquivalentSel = (MemorySegment) ObjC.SEL_REGISTER_NAME.invokeExact(arena.allocateFrom("keyEquivalent"));
            final MemorySegment keyEquivModMaskSel = (MemorySegment) ObjC.SEL_REGISTER_NAME.invokeExact(arena.allocateFrom("keyEquivalentModifierMask"));
            final MemorySegment utf8StringSel = (MemorySegment) ObjC.SEL_REGISTER_NAME.invokeExact(arena.allocateFrom("UTF8String"));
            final MemorySegment setKeyEquivSel = (MemorySegment) ObjC.SEL_REGISTER_NAME.invokeExact(arena.allocateFrom("setKeyEquivalent:"));

            stripMenuShortcuts(mainMenu, itemArraySel, countSel, objectAtIndexSel, submenuSel,
                            keyEquivalentSel, keyEquivModMaskSel, utf8StringSel, setKeyEquivSel, emptyString, 0);
        } catch (final VirtualMachineError e) {
            throw e;
        } catch (final Throwable t) {
            warning("MacMenuShortcutDisabler: Failed to strip shortcuts: " + t);
        }
    }

    private static void stripMenuShortcuts(final MemorySegment menu,
                    final MemorySegment itemArraySel, final MemorySegment countSel,
                    final MemorySegment objectAtIndexSel, final MemorySegment submenuSel,
                    final MemorySegment keyEquivalentSel, final MemorySegment keyEquivModMaskSel,
                    final MemorySegment utf8StringSel, final MemorySegment setKeyEquivSel,
                    final MemorySegment emptyString, final int depth) throws Throwable {
        if (isNull(menu) || depth > MAX_MENU_DEPTH) {
            return;
        }

        final MemorySegment items = (MemorySegment) ObjC.MSG_SEND_PTR.invokeExact(menu, itemArraySel);
        if (isNull(items)) {
            return;
        }

        final long count = (long) ObjC.MSG_SEND_LONG.invokeExact(items, countSel);
        for (long i = 0; i < count; i++) {
            final MemorySegment item = (MemorySegment) ObjC.MSG_SEND_PTR_LONG.invokeExact(items, objectAtIndexSel, i);
            if (isNull(item)) {
                continue;
            }

            final MemorySegment keyEquivObj = (MemorySegment) ObjC.MSG_SEND_PTR.invokeExact(item, keyEquivalentSel);
            if (!isNull(keyEquivObj)) {
                final MemorySegment cStrPtr = (MemorySegment) ObjC.MSG_SEND_PTR.invokeExact(keyEquivObj, utf8StringSel);
                if (!isNull(cStrPtr)) {
                    final String keyEquiv = cStrPtr.reinterpret(Long.MAX_VALUE).getString(0);
                    if (!keyEquiv.isEmpty() && !isCommandQ(item, keyEquiv, keyEquivModMaskSel)) {
                        ObjC.MSG_SEND_VOID_PTR.invokeExact(item, setKeyEquivSel, emptyString);
                    }
                }
            }

            final MemorySegment submenu = (MemorySegment) ObjC.MSG_SEND_PTR.invokeExact(item, submenuSel);
            if (!isNull(submenu)) {
                stripMenuShortcuts(submenu, itemArraySel, countSel, objectAtIndexSel, submenuSel,
                                keyEquivalentSel, keyEquivModMaskSel, utf8StringSel, setKeyEquivSel, emptyString, depth + 1);
            }
        }
    }

    private static boolean isCommandQ(final MemorySegment item,
                    final String keyEquiv, final MemorySegment keyEquivModMaskSel) throws Throwable {
        if (!"q".equals(keyEquiv)) {
            return false;
        }
        final long modifiers = (long) ObjC.MSG_SEND_LONG.invokeExact(item, keyEquivModMaskSel);
        return (modifiers & NS_EVENT_MODIFIER_FLAG_DEVICE_INDEPENDENT_MASK) == NS_EVENT_MODIFIER_FLAG_COMMAND;
    }
}
