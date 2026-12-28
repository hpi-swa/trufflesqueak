# TruffleSqueak Agent Reference

## Preflight Checks

Run these before spending time on build failures:

```bash
java --version
mx --version
python3 -c "import re; print(re.search(r'\"version\"\s*:\s*\"([\d.]+)', open('mx.trufflesqueak/suite.py').read()).group(1))"
```

The GraalVM version should match `mx.trufflesqueak/suite.py`.

## Setup

Prefer this manual setup for local development:

```bash
# Install dependencies (Ubuntu 24.04)
sudo apt-get update
sudo apt-get install -y build-essential zlib1g-dev cmake pre-commit

# Install Oracle GraalVM matching the current suite version.
# If SDKMAN is available, this is the easiest option:
sdk install java <graalvm-version>-graal
sdk use java <graalvm-version>-graal
# Alternatively, use `mx fetch-jdk`.

# Install pre-commit hooks
pre-commit install

# Clone mx next to trufflesqueak and add it to PATH
git clone https://github.com/graalvm/mx.git ../mx
export PATH="$(cd ../mx && pwd):$PATH"

# Clone graal next to trufflesqueak at the version imported by the suite
mx sforceimport

# Fetch the Smalltalk-side sources (`image` branch); the Squeak tests need them
git submodule update --init src/image
```

## Build and Run

```bash
# Build JVM standalone (faster to build; prefer it while exploring or debugging)
mx --env jvm build
export PATH="$(mx --env jvm paths --output TRUFFLESQUEAK_JVM_STANDALONE)/bin:$PATH"

# Build native standalone (slower to build)
mx --env native build --build-log important
mx --env native paths --output TRUFFLESQUEAK_NATIVE_STANDALONE

# `--code` is a launcher flag and implies `--headless`.
trufflesqueak --code "<smalltalk code>"

# Everything after `--` is passed to the image; `--evaluate` is an image argument.
trufflesqueak --headless --quiet -- --evaluate "<smalltalk code>"

# Run 10 iterations of the Towers benchmark from AWFY (`AWFYHarness run:` quits the VM when done)
trufflesqueak --headless --quiet --engine.Mode=default -- --evaluate "AWFYHarness run: #('Towers' 10 1500)"

# Run JUnit tests. Build the test distributions first: without them,
# `mx unittest` runs zero tests and still succeeds.
mx build --dependencies TRUFFLESQUEAK_TEST,TRUFFLESQUEAK_TCK
mx unittest --suite trufflesqueak
mx unittest <TestClass>#<testMethod>  # accepts only one Class#method

# Run TruffleSqueak tests (from the repository root; absolute script path, see below)
trufflesqueak --vm.ea --download-image trufflesqueak-test -- "$(pwd)/src/image-tests/runSqueakTests.st"

# Run Cuis tests
trufflesqueak --vm.ea --download-image cuis-7.5-test -- -s src/image-tests/runCuisTests.st

# Check style and formatting (also done by the pre-commit hooks).
# CI runs `mx gate --strict-mode --omit-clean --tags style,fullbuild,test`.
mx checkstyle --primary
mx eclipseformat --eclipse-exe builtin --no-backup --primary
mx checkcopyrights --primary  # new files need the copyright header; append `-- --fix` to add it
mx pyformat                   # only after changing Python files in mx.trufflesqueak/
```

## Running Smalltalk Code Headlessly

Mistakes here usually show up as a silent hang or a wrong result, not as an error.

- Run anything that involves processes, forks, or timing as a startup script: `trufflesqueak --headless --download-image trufflesqueak-test -- /absolute/path/script.st [args]` (`Smalltalk arguments` answers the args). `--code` and `--evaluate` can answer misleading results after a process switch.
- Let scripts write their results to a file and end with `Smalltalk snapshot: false andQuit: true`.
- In Squeak images, relative file paths (including the script path) resolve against the image's directory, not the shell's working directory. Cuis takes its script path relative to the working directory.
- Before a script compiles methods, run `Utilities authorName: 'X'; setAuthorInitials: 'X'`. Otherwise the image waits for a UI prompt.
- An uncaught error opens a debugger and the run idles forever. Look for `SqueakDebug.log` in the image's directory, or pass `--watchdog-timeout=<minutes>` to get a dump of the Smalltalk processes.
- `mx build` recreates the standalone's `resources/` directory, which deletes downloaded images. Keep images you want to reuse outside `mxbuild/`.
- The Squeak and Cuis test suites expect a display. Mirror CI with `Xvfb :99 -screen 0 1024x768x24 &` and `DISPLAY=:99`. Where Xvfb is not available, `SDL_VIDEODRIVER=offscreen` has worked for the Squeak suite.

## Before Opening a Pull Request

- Run the style checks and the JUnit tests from Build and Run.
- Check new or changed node and primitive code with a native build. Only Native Image reports "Blocklisted methods are reachable for runtime compilation", which a missing `@TruffleBoundary` can cause.
- Native Image reports one violation per blocklisted method, not one per call site. After fixing the reported site, audit the other sites reachable from specializations before rebuilding.
- Smalltalk-side tests live on the `image` branch (`src/image`). A new test method needs an entry in the class's `methodProperties.json`.
- Name the branch `perf/<topic>` for performance-relevant changes. Only `main`, tags, and `perf/` branches collect fresh PGO profiles and run the benchmarks in CI; other branches reuse the profiles of `main`. When in doubt, use `perf/`.

## Benchmarking

- Pass `--engine.Mode=default` for peak-performance runs, as CI does. Test jobs run with small inlining budgets and without splitting to keep compilations cheap on runners with few cores, so test-suite time doesn't reflect peak performance.
- Several AWFY benchmarks have bimodal peak times, also on unchanged builds. Repeat runs, and prefer instruction counts over wall time on noisy machines.
- Only compare numbers from interleaved A/B runs to avoid machine speed drifts.
- To inspect compiler graphs, dump them with `--vm.Djdk.graal.Dump=Truffle:1 --vm.Djdk.graal.PrintGraph=File --vm.Djdk.graal.DumpPath=<dir>` (narrow with `--engine.CompileOnly=<name>`) and read the `.bgv` files with `mx igvutil list|filter <file>` from `graal/compiler`.
- Profile the native standalone with `perf` and map JIT addresses with `--engine.TraceCompilation`. To get symbols for the image's own code, build with `NATIVE_IMAGE_OPTIONS="-H:+UnlockExperimentalVMOptions -H:-DeleteLocalSymbols"`. mx does not track `NATIVE_IMAGE_OPTIONS`, so force a rebuild of the native image after changing it.
- Use `--engine.BackgroundCompilation=false` for deterministic reproducers: compilations then happen synchronously instead of racing with the interpreter.
- `--compiler.TraceInlining` and `--engine.TraceSplitting` print inlining and splitting decisions; `trufflesqueak --experimental-options --help:engine --help:compiler --help:internal` lists all Truffle options.

## Hints

- Generated code lives in `mxbuild/`; never edit files there.
- Use `--vm.ea --vm.agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=8000` to start in debug mode.
- Use `--experimental-options --engine.Compilation=false` to stay on the interpreter.
- Prefer the JVM standalone while exploring or debugging; switch to native only when needed.
- Native builds omit node source positions to keep Native Image's memory usage low, so deopt locations and stack traces of compiled code can be imprecise. To investigate deopts in a native standalone, rebuild with `NATIVE_IMAGE_OPTIONS="-H:+UnlockExperimentalVMOptions -H:+IncludeNodeSourcePositions -H:-UnlockExperimentalVMOptions" mx --env native build`.
- With `BOOTSTRAP_GRAALVM` set (as in CI), the native build uses that GraalVM's native-image and compiler, so only TruffleSqueak and Truffle runtime changes take effect. Graal compiler or SubstrateVM changes need a from-source build without it.
