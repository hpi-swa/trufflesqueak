# TruffleSqueak Agent Reference

## Preflight Checks

Run these before spending time on build failures:

```bash
java --version
mx --version
python3 --version
cmake --version
python3 -c "import re; print(re.search(r'\"version\"\s*:\s*\"(\d+\.\d+\.\d+)', open('mx.trufflesqueak/suite.py').read()).group(1))"
```

The GraalVM version should match `mx.trufflesqueak/suite.py`.

## Setup

Prefer the following manual setup below for local development:

```bash
# Install dependencies (Ubuntu 24.04)
sudo apt-get update
sudo apt-get install -y build-essential zlib1g-dev cmake python3-pip

# Install Oracle GraalVM matching the current suite version.
# If SDKMAN is available, this is the easiest option:
sdk install java <graalvm-version>-graal
sdk use java <graalvm-version>-graal
# Alternatively, use `mx fetch-jdk`.

# Install pre-commit hooks
python3 -m pip install --user pre-commit
pre-commit install

# Work from the parent directory of the TruffleSqueak checkout
export TS_WORKSPACE="$(cd .. && pwd)"

# Clone mx next to trufflesqueak and add it to PATH
git clone https://github.com/graalvm/mx.git "$TS_WORKSPACE/mx"
export PATH="$TS_WORKSPACE/mx:$PATH"

# Clone graal next to trufflesqueak at the version imported by the suite
mx sforceimport

# Fetch the Smalltalk-side sources (`image` branch); the Squeak tests need them
git submodule update --init src/image
```

## Build and Run

Read `mx.trufflesqueak/suite.py` first. It is the quickest way to understand project names, imported suites, and distribution names.

```bash
# Build JVM standalone (faster to build) and find the target build directory
mx --env jvm build
mx --env jvm paths --output "TRUFFLESQUEAK_JVM_STANDALONE"

# Build native standalone (slower to build) and find the target build directory
mx --env native build --build-log important
mx --env native paths --output "TRUFFLESQUEAK_NATIVE_STANDALONE"

# Launch TruffleSqueak from the standalone's bin/ directory.
# `--code` (or `-c`) is a launcher flag and implies `--headless`.
trufflesqueak --code "<smalltalk code>"

# Everything after `--` is passed to the image; `--evaluate` is an image argument.
trufflesqueak --headless --quiet -- --evaluate "<smalltalk code>"

# Run 10 iterations of the Towers benchmark from AWFY
trufflesqueak --headless --quiet -- --evaluate "AWFYHarness run: #('Towers' 10 1500)"

# Run JUnit tests. Build the test distributions first: without them,
# `mx unittest` runs zero tests and still succeeds.
mx build --dependencies TRUFFLESQUEAK_TEST,TRUFFLESQUEAK_TCK
mx unittest --suite trufflesqueak
mx unittest <TestClass>#<testMethod>  # accepts only one Class#method

# Run TruffleSqueak tests (from the repository root). The script path must be absolute:
# the Squeak image resolves relative paths against its own directory, not the working directory.
trufflesqueak --vm.ea --download-image trufflesqueak-test -- "$(pwd)/src/image-tests/runSqueakTests.st"

# Run Cuis tests
trufflesqueak --vm.ea --download-image cuis-7.5-test -- -s src/image-tests/runCuisTests.st

# Check style and formatting (also done by the pre-commit hooks).
# CI runs `mx gate --strict-mode --omit-clean --tags style,fullbuild,test`.
mx checkstyle --primary
mx eclipseformat --eclipse-exe builtin --no-backup --primary
```

## Running Smalltalk Code Headlessly

Mistakes here usually show up as a silent hang or a wrong result, not as an error.

- Run anything that involves processes, forks, or timing as a startup script: `trufflesqueak --headless --download-image trufflesqueak-test -- /absolute/path/script.st [args]` (`Smalltalk arguments` answers the args). `--code` and `--evaluate` can answer misleading results after a process switch.
- Let scripts write their results to a file and end with `Smalltalk snapshot: false andQuit: true`.
- Relative file paths in a script resolve against the image's directory, not the shell's working directory.
- Before a script compiles methods, run `Utilities authorName: 'X'; setAuthorInitials: 'X'`. Otherwise the image waits for a UI prompt.
- An uncaught error opens a debugger and the run idles forever. Look for `SqueakDebug.log` in the image's directory, or pass `--watchdog-timeout=<minutes>` to get a dump of the Smalltalk processes.
- Without an image argument, the launcher uses the alphabetically last `.image` in the standalone's `resources/` directory. After `--download-image trufflesqueak-test` that is the test image, which has no AWFY classes; pass `--download-image trufflesqueak` or an image path to select the standard image.
- `mx --env jvm build` recreates the standalone's `resources/` directory, so downloaded images are lost. Keep copies outside `mxbuild/`, together with their `.changes` and `.sources` files.
- `runSqueakTests.st` saves the image while it runs. Start every run of the Squeak suite from a freshly downloaded image: delete everything in the standalone's `resources/` directory except `README.md` first.
- `AWFYHarness run:` quits the VM when it is done.
- The Squeak and Cuis test suites expect a display. Mirror CI with `Xvfb :99 -screen 0 1024x768x24 &` and `DISPLAY=:99`. Where Xvfb is not available, `SDL_VIDEODRIVER=offscreen` has worked for the Squeak suite.
- Cuis writes to `UserChanges/` in the working directory. Do not start several Cuis runs from the same directory: they interfere with each other and can loop forever.
- To distinguish native from JVM standalones in Smalltalk code or test scripts, use `Java isAOT`. Cuis images do not contain the TruffleSqueak packages and therefore have no `Java` class.

## Before Opening a Pull Request

- Put a fix and its test in the same commit. `runPrimitive(primCode, rcvr, args...)` in `AbstractSqueakTestCase` is the quickest way to test a numbered primitive.
- Run the style checks and the JUnit tests from Build and Run.
- Check new or changed node and primitive code with a native build. Only Native Image reports "Blocklisted methods are reachable for runtime compilation", which means a specialization reaches JDK code (e.g. `String` or collection methods) without `@TruffleBoundary`.
- Native Image reports one violation per blocklisted method, not one per call site. After fixing the reported site, audit the other sites reachable from specializations by hand before starting the next build.
- For changes on hot paths, run a few AWFY benchmarks including Json with the vm-args of the `peak` benchmark job in `.github/workflows/ci.yml` and search the output for `opt failed`. Changes that are semantically equivalent have caused deopt loops that only occur in native builds.
- Smalltalk-side tests live on the `image` branch (`src/image`). A new test method needs an entry in the class's `methodProperties.json`, and that branch's CI runs on the OpenSmalltalk VM, not on TruffleSqueak.

## Performance Work

### Builds

- CI and release native standalones are PGO builds (see the instrument and build jobs in `.github/workflows/ci.yml`); a local `mx --env native build` is not. PGO already inlines hot virtual calls, so devirtualization-style gains measured locally can vanish. Compare PGO builds before reporting numbers.
- mx does not track `NATIVE_IMAGE_OPTIONS`. Delete `mxbuild/<platform>/libsmalltalkvm*` to force a new image build after changing it.
- With `BOOTSTRAP_GRAALVM` set to an Oracle GraalVM, as in CI, the native build uses that GraalVM's `native-image` and compiler instead of building SubstrateVM from the `graal` checkout. Changes to TruffleSqueak and the Truffle runtime take effect, changes to the Graal compiler or SubstrateVM do not; those need a from-source build without `BOOTSTRAP_GRAALVM`.

### Measuring

- The launcher sets `engine.Mode=latency` unless an argument mentions `engine.Mode`. Pass `--engine.Mode=default` for peak-performance runs, as CI does. Latency mode compiles with the first tier only and disables splitting, and the test jobs run in it, so test-suite time and peak performance are different regimes.
- Several AWFY benchmarks have bimodal peak times (seen with DeltaBlue, Towers, List, Storage, and Json), also on unchanged builds. Repeat runs, and prefer instruction counts over wall time on noisy machines.
- Machine speed can drift by several percent within hours. Only compare numbers from interleaved A/B runs, and check a micro-benchmark win at the level it is meant for (benchmark or test suite): large micro-benchmark gains have not shown up in the test suites.
- The Squeak suite prints each test as `<test> ... (<n>ms)`: the name appears before the test starts and its own duration is appended when it ends. Use these durations for timing; a name without a duration is the test that is still running or hung.

### Tools

- `--cpusampler` has recorded zero samples with TruffleSqueak. Profile the native standalone with `perf` instead and map JIT addresses with `--engine.TraceCompilation`; build with `-H:-DeleteLocalSymbols` to get symbols for the image's own code.
- Many Graal options work on the native standalone as `--vm.Djdk.graal.<Option>=...` (e.g. `Dump=:1`, `PrintBackendCFG=true`). Not every option is honoured there: `EarlyLICM=false` has changed the generated code, while other phase toggles were accepted without effect. Confirm the effect, e.g. in a graph dump, before drawing conclusions.
- "Deopt taken too many times" comes from Graal's deopt cycle detection: once a call target has been compiled successfully 15 times, a compilation fails permanently when exactly the same compiled code deoptimizes at the same location again. This can also hit code that is legitimately invalidated and then recompiled unchanged. `--compiler.DeoptCycleDetectionThreshold=8` makes such failures reproducible; the CI test jobs disable the check with `-1`, the `peak` benchmark job does not.

### Design Constraints

- `become` must not invalidate compiled code. Do not introduce global assumptions that are invalidated when objects are forwarded.
- Do not replace casts with `instanceof` fallbacks in hot bytecodes: the failure path then gets compiled instead of deoptimizing, which grows code and has slowed down Json.
- The interpreter loops are very large methods, and inlining more into them has made them slower. Use `@InliningCutoff` deliberately and measure the interpreter (`--engine.Compilation=false`) separately from peak.

## Codebase Map

- `mx.trufflesqueak/suite.py`: suite metadata, external dependencies, project list, and distributions.
- `mx.trufflesqueak/jvm`: mx environment for the JVM standalone.
- `mx.trufflesqueak/native`: mx environment for the native standalone.
- `src/de.hpi.swa.trufflesqueak.launcher/src/de/hpi/swa/trufflesqueak/launcher/TruffleSqueakLauncher.java`: launcher entry point and CLI behavior.
- `src/de.hpi.swa.trufflesqueak/src/de/hpi/swa/trufflesqueak/image`: image loading, writing, and runtime context.
- `src/de.hpi.swa.trufflesqueak/src/de/hpi/swa/trufflesqueak/model`: object model for Squeak objects.
- `src/de.hpi.swa.trufflesqueak/src/de/hpi/swa/trufflesqueak/nodes`: interpreter, primitives, plugins, dispatch, and process nodes.
- `src/de.hpi.swa.trufflesqueak.ffi.native`: native FFI support built via CMake.
- `src/de.hpi.swa.trufflesqueak.test`: JUnit tests.
- `src/image-tests`: scripts executed inside test images.
- `src/image`: Smalltalk-side sources from the `image` branch submodule.

## Runtime Invariants and Crash Signatures

- One-way `become` is lazy: the old object keeps a forwarding pointer. Heap slots and operand-stack values of suspended contexts can still refer to forwarded objects, so code that reads them must follow the pointer. Contexts and closures are never forwarded.
- A `ClassCastException` with "Stack trace is imprecise" in a `*NodeGen` class (native), or an "unexpectedly forwarded" `AssertionError` under `--vm.ea` (JVM), usually means a forwarded receiver was used without being followed.
- A native-only segfault at a tiny address (`0x8`, `0x10`, `0x18`) inside compiled Smalltalk code points to an `Unsafe` access whose base object can be null. Null is not address 0 on Native Image, so guard the base (see the `*Offset` accessors in `UnsafeUtils`).
- When a crash appears in CI, reproduce or bisect before blaming the newest commit; timing-dependent failures often predate the run that first shows them.
- For primitive semantics, the OpenSmalltalk VM is the reference (`src/spur64.stack/interp.c` in `OpenSmalltalk/opensmalltalk-vm`). Released VM binaries can lag behind the VMMaker code in the test image.

## Hints

- Generated code lives in `mxbuild/`; never edit files there.
- If `runSqueakTests.st` stops with "TruffleSqueak packages not found", `src/image` is empty; see Setup.
- Use `--vm.ea --vm.agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=8000` to start in debug mode.
- Use `--experimental-options --engine.Compilation=false` to stay on the interpreter.
- Prefer the JVM standalone while exploring or debugging; switch to native only when needed.
- Native builds pass `--gc=G1` unless `JAVA_HOME` contains `-community`. With a GraalVM Community JDK under another name (e.g. SDKMAN's `<version>-graalce`), point `JAVA_HOME` at a symlink whose name contains `-community`.
