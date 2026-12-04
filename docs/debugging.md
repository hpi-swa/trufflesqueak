# Debugging TruffleSqueak

Notes for diagnosing crashes, hangs, and wrong results. See [AGENTS.md](../AGENTS.md) for setup, build, and test commands.

## Runtime Invariants and Crash Signatures

- One-way `become` is lazy: the old object keeps a forwarding pointer. Heap slots and operand-stack values of suspended contexts can still refer to forwarded objects, so code that reads them must follow the pointer. Contexts and closures are never forwarded.
- A `ClassCastException` with "Stack trace is imprecise" in a `*NodeGen` class (native), or an "unexpectedly forwarded" `AssertionError` under `--vm.ea` (JVM), usually means a forwarded receiver was used without being followed.
- A native-only segfault at a tiny address (`0x8`, `0x10`, `0x18`) inside compiled Smalltalk code points to an `Unsafe` access whose base object can be null. Null is not address 0 on Native Image, so guard the base (see the `*Offset` accessors in `UnsafeUtils`).
- When a crash appears in CI, reproduce or bisect before blaming the newest commit; timing-dependent failures often predate the run that first shows them.
- For primitive semantics, the OpenSmalltalk VM is the reference (`src/spur64.stack/interp.c` in `OpenSmalltalk/opensmalltalk-vm`). Released VM binaries can lag behind the VMMaker code in the test image.

## Headless Runs

The most common pitfalls are listed in AGENTS.md; these are the less common ones.

- Without an image argument, the launcher uses the alphabetically last `.image` in the standalone's `resources/` directory. After `--download-image trufflesqueak-test` that is the test image, which has no AWFY classes; pass `--download-image trufflesqueak` or an image path to select the standard image.
- `mx --env jvm build` recreates the standalone's `resources/` directory, so downloaded images are lost. Keep copies outside `mxbuild/`, together with their `.changes` and `.sources` files.
- The Squeak and Cuis test suites expect a display. Where Xvfb is not available, `SDL_VIDEODRIVER=offscreen` has worked for the Squeak suite.
- Cuis writes to `UserChanges/` in the working directory. Do not start several Cuis runs from the same directory: they interfere with each other and can loop forever.
