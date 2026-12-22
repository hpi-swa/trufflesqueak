/*
 * Copyright (c) 2026 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2026 Oracle and/or its affiliates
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
class MacMenuShortcutDisabler {
    private static final long NS_EVENT_MODIFIER_FLAG_COMMAND = 1L << 20;
    private static final long NS_EVENT_MODIFIER_FLAG_DEVICE_INDEPENDENT_MASK = 0xffff0000L;
    private static final int MAX_MENU_DEPTH = 8;

    // Must remain null at GraalVM Native Image build time; initialized lazily on the macOS main thread.
    private static ObjC objcInstance;

    private static final class ObjC {
        final MethodHandle objcGetClass;
        final MethodHandle selRegisterName;

        final MethodHandle msgSendPtr;
        final MethodHandle msgSendPtrPtr;
        final MethodHandle msgSendPtrLong;
        final MethodHandle msgSendLong;
        final MethodHandle msgSendVoidPtr;

        ObjC() {
            final Linker linker = Linker.nativeLinker();
            final SymbolLookup lib = SymbolLookup.libraryLookup("libobjc.A.dylib", Arena.global());

            final MemorySegment getClassAddr = lib.find("objc_getClass").orElseThrow();
            objcGetClass = linker.downcallHandle(getClassAddr, FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));

            final MemorySegment selRegNameAddr = lib.find("sel_registerName").orElseThrow();
            selRegisterName = linker.downcallHandle(selRegNameAddr, FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));

            final MemorySegment msgSendAddr = lib.find("objc_msgSend").orElseThrow();

            msgSendPtr = linker.downcallHandle(msgSendAddr,
                            FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));

            msgSendPtrPtr = linker.downcallHandle(msgSendAddr,
                            FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));

            msgSendPtrLong = linker.downcallHandle(msgSendAddr,
                            FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG));

            msgSendLong = linker.downcallHandle(msgSendAddr,
                            FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.ADDRESS));

            msgSendVoidPtr = linker.downcallHandle(msgSendAddr,
                            FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        }
    }

    /**
     * Must be called on the macOS AppKit main thread (e.g., via {@code SDL3Utils.runOnMainThread}).
     */
    public static void disableSystemShortcuts() {
        try (Arena arena = Arena.ofConfined()) {
            ObjC objc = objcInstance;
            if (objc == null) {
                objc = new ObjC();
                objcInstance = objc;
            }

            final MemorySegment nsAppClass = (MemorySegment) objc.objcGetClass.invokeExact(arena.allocateFrom("NSApplication"));
            final MemorySegment sharedAppSel = (MemorySegment) objc.selRegisterName.invokeExact(arena.allocateFrom("sharedApplication"));
            final MemorySegment app = (MemorySegment) objc.msgSendPtr.invokeExact(nsAppClass, sharedAppSel);

            final MemorySegment mainMenuSel = (MemorySegment) objc.selRegisterName.invokeExact(arena.allocateFrom("mainMenu"));
            final MemorySegment mainMenu = (MemorySegment) objc.msgSendPtr.invokeExact(app, mainMenuSel);
            if (isNull(mainMenu)) {
                return;
            }

            final MemorySegment nsStringClass = (MemorySegment) objc.objcGetClass.invokeExact(arena.allocateFrom("NSString"));
            final MemorySegment utf8Sel = (MemorySegment) objc.selRegisterName.invokeExact(arena.allocateFrom("stringWithUTF8String:"));
            final MemorySegment emptyString = (MemorySegment) objc.msgSendPtrPtr.invokeExact(nsStringClass, utf8Sel, arena.allocateFrom(""));
            if (isNull(emptyString)) {
                return;
            }

            final MemorySegment itemArraySel = (MemorySegment) objc.selRegisterName.invokeExact(arena.allocateFrom("itemArray"));
            final MemorySegment countSel = (MemorySegment) objc.selRegisterName.invokeExact(arena.allocateFrom("count"));
            final MemorySegment objectAtIndexSel = (MemorySegment) objc.selRegisterName.invokeExact(arena.allocateFrom("objectAtIndex:"));
            final MemorySegment submenuSel = (MemorySegment) objc.selRegisterName.invokeExact(arena.allocateFrom("submenu"));
            final MemorySegment keyEquivalentSel = (MemorySegment) objc.selRegisterName.invokeExact(arena.allocateFrom("keyEquivalent"));
            final MemorySegment keyEquivModMaskSel = (MemorySegment) objc.selRegisterName.invokeExact(arena.allocateFrom("keyEquivalentModifierMask"));
            final MemorySegment utf8StringSel = (MemorySegment) objc.selRegisterName.invokeExact(arena.allocateFrom("UTF8String"));
            final MemorySegment setKeyEquivSel = (MemorySegment) objc.selRegisterName.invokeExact(arena.allocateFrom("setKeyEquivalent:"));

            stripMenuShortcuts(objc, mainMenu, itemArraySel, countSel, objectAtIndexSel, submenuSel,
                            keyEquivalentSel, keyEquivModMaskSel, utf8StringSel, setKeyEquivSel, emptyString, 0);
        } catch (final VirtualMachineError e) {
            throw e;
        } catch (final Throwable t) {
            warning("MacMenuShortcutDisabler: Failed to strip shortcuts: " + t);
        }
    }

    private static void stripMenuShortcuts(final ObjC objc, final MemorySegment menu,
                    final MemorySegment itemArraySel, final MemorySegment countSel,
                    final MemorySegment objectAtIndexSel, final MemorySegment submenuSel,
                    final MemorySegment keyEquivalentSel, final MemorySegment keyEquivModMaskSel,
                    final MemorySegment utf8StringSel, final MemorySegment setKeyEquivSel,
                    final MemorySegment emptyString, final int depth) throws Throwable {
        if (isNull(menu) || depth > MAX_MENU_DEPTH) {
            return;
        }

        final MemorySegment items = (MemorySegment) objc.msgSendPtr.invokeExact(menu, itemArraySel);
        if (isNull(items)) {
            return;
        }

        final long count = (long) objc.msgSendLong.invokeExact(items, countSel);
        for (long i = 0; i < count; i++) {
            final MemorySegment item = (MemorySegment) objc.msgSendPtrLong.invokeExact(items, objectAtIndexSel, i);
            if (isNull(item)) {
                continue;
            }

            final MemorySegment keyEquivObj = (MemorySegment) objc.msgSendPtr.invokeExact(item, keyEquivalentSel);
            if (!isNull(keyEquivObj)) {
                final MemorySegment cStrPtr = (MemorySegment) objc.msgSendPtr.invokeExact(keyEquivObj, utf8StringSel);
                if (!isNull(cStrPtr)) {
                    final String keyEquiv = cStrPtr.reinterpret(Long.MAX_VALUE).getString(0);
                    if (!keyEquiv.isEmpty() && !isCommandQ(objc, item, keyEquiv, keyEquivModMaskSel)) {
                        objc.msgSendVoidPtr.invokeExact(item, setKeyEquivSel, emptyString);
                    }
                }
            }

            final MemorySegment submenu = (MemorySegment) objc.msgSendPtr.invokeExact(item, submenuSel);
            if (!isNull(submenu)) {
                stripMenuShortcuts(objc, submenu, itemArraySel, countSel, objectAtIndexSel, submenuSel,
                                keyEquivalentSel, keyEquivModMaskSel, utf8StringSel, setKeyEquivSel, emptyString, depth + 1);
            }
        }
    }

    private static boolean isCommandQ(final ObjC objc, final MemorySegment item,
                    final String keyEquiv, final MemorySegment keyEquivModMaskSel) throws Throwable {
        if (!"q".equals(keyEquiv)) {
            return false;
        }
        final long modifiers = (long) objc.msgSendLong.invokeExact(item, keyEquivModMaskSel);
        return (modifiers & NS_EVENT_MODIFIER_FLAG_DEVICE_INDEPENDENT_MASK) == NS_EVENT_MODIFIER_FLAG_COMMAND;
    }
}
