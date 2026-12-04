# Performance Work on TruffleSqueak

Notes for measuring and improving the performance of TruffleSqueak. See [AGENTS.md](../AGENTS.md) for setup, build, and test commands.

## Builds

- CI and release native standalones are PGO builds (see the instrument and build jobs in `.github/workflows/ci.yml`); a local `mx --env native build` is not. PGO already inlines hot virtual calls, so devirtualization-style gains measured locally can vanish. Compare PGO builds before reporting numbers.
- mx does not track `NATIVE_IMAGE_OPTIONS`. Delete `mxbuild/<platform>/libsmalltalkvm*` to force a new image build after changing it.
- With `BOOTSTRAP_GRAALVM` set to an Oracle GraalVM, as in CI, the native build uses that GraalVM's `native-image` and compiler instead of building SubstrateVM from the `graal` checkout. Changes to TruffleSqueak and the Truffle runtime take effect, changes to the Graal compiler or SubstrateVM do not; those need a from-source build without `BOOTSTRAP_GRAALVM`.

## Measuring

- The launcher sets `engine.Mode=latency` unless an argument mentions `engine.Mode`. Pass `--engine.Mode=default` for peak-performance runs, as CI does. Latency mode compiles with the first tier only and disables splitting, and the test jobs run in it, so test-suite time and peak performance are different regimes.
- Several AWFY benchmarks have bimodal peak times (seen with DeltaBlue, Towers, List, Storage, and Json), also on unchanged builds. Repeat runs, and prefer instruction counts over wall time on noisy machines.
- Machine speed can drift by several percent within hours. Only compare numbers from interleaved A/B runs, and check a micro-benchmark win at the level it is meant for (benchmark or test suite): large micro-benchmark gains have not shown up in the test suites.
- The Squeak suite prints each test as `<test> ... (<n>ms)`: the name appears before the test starts and its own duration is appended when it ends. Use these durations for timing; a name without a duration is the test that is still running or hung.

## Tools

- `--cpusampler` has recorded zero samples with TruffleSqueak. Profile the native standalone with `perf` instead and map JIT addresses with `--engine.TraceCompilation`; to get symbols for the image's own code, build with `NATIVE_IMAGE_OPTIONS="-H:+UnlockExperimentalVMOptions -H:-DeleteLocalSymbols -H:-UnlockExperimentalVMOptions"` (see Builds for forcing the rebuild).
- Many Graal options work on the native standalone as `--vm.Djdk.graal.<Option>=...` (e.g. `Dump=:1`, `PrintBackendCFG=true`). Not every option is honoured there: `EarlyLICM=false` has changed the generated code, while other phase toggles were accepted without effect. Confirm the effect, e.g. in a graph dump, before drawing conclusions.
- "Deopt taken too many times" comes from Graal's deopt cycle detection: once a call target has been compiled successfully 15 times, a compilation fails permanently when exactly the same compiled code deoptimizes at the same location again. This can also hit code that is legitimately invalidated and then recompiled unchanged. `--compiler.DeoptCycleDetectionThreshold=8` makes such failures reproducible; the CI test jobs disable the check with `-1`, the `peak` benchmark job does not. `--compiler.DeoptCycleDetectionAllowedRepeats=<n>` (default `0`) tolerates that many repeats. `--engine.CompilationFailureAction=Print` prints the failure; to get the stack trace of the deopt location on a native standalone, build the image with `-H:+IncludeNodeSourcePositions`. See "Automatic Detection of Deoptimization Cycles" in `truffle/docs/Optimizing.md` of the `graal` checkout.
- Use `--engine.BackgroundCompilation=false` for deterministic reproducers: compilations then happen synchronously instead of racing with the interpreter.
- To trace deoptimizations, pass `--vm.XX:+TraceDeoptimization` to a native standalone and `--vm.Dpolyglot.engine.TraceTransferToInterpreter=true` to a JVM standalone (the latter must be a system property).
- `--compiler.TraceInlining` and `--engine.TraceSplitting` print inlining and splitting decisions.
- `trufflesqueak --experimental-options --help:engine --help:compiler --help:internal` lists the available Truffle options.

## Design Constraints

- `become` must not invalidate compiled code. Do not introduce global assumptions that are invalidated when objects are forwarded.
- Do not replace casts with `instanceof` fallbacks in hot bytecodes: the failure path then gets compiled instead of deoptimizing, which grows code and has slowed down Json.
- The interpreter loops are very large methods, and inlining more into them has made them slower. Use `@InliningCutoff` deliberately and measure the interpreter (`--engine.Compilation=false`) separately from peak.
