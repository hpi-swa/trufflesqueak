# Images for TruffleSqueak

## TruffleSqueak Image Creation

Run the following in a workspace, then save and quit the image:

```smalltalk
Metacello new
    baseline: 'TruffleSqueak';
    repository: 'github://hpi-swa/trufflesqueak:image/src';
    load: #('tests').
Metacello new
    baseline: 'AWFYBenchmarks';
    repository: 'github://hpi-swa/trufflesqueak:image-awfy/src';
    load.
(Smalltalk at: #TruffleSqueakUtilities) setUpImage.
```

## TruffleSqueak Test Image Creation

Run the following in a workspace, then save and quit the image:

```smalltalk
Metacello new
    baseline: 'TruffleSqueak';
    repository: 'github://hpi-swa/trufflesqueak:image/src';
    load: #('tests').
(Smalltalk at: #TruffleSqueakUtilities) setUpTestImage.
```

## Cuis Test Image Creation

Run the following in a [Cuis-Smalltalk-Dev](https://github.com/Cuis-Smalltalk/Cuis-Smalltalk-Dev) checkout:

```bash
./CuisVM.app/Contents/MacOS/Squeak CuisImage/Cuis?.?-????.image -d "\
  Utilities classPool at: #AuthorName put: 'TruffleSqueak'.
  Utilities classPool at: #AuthorInitials put: 'TS'.
  ChangeSet installNewUpdates.
  CodePackageFile installPackage: DirectoryEntry currentDirectory // 'Packages/BaseImageTests.pck.st'.
  ChangeSet fileIn: DirectoryEntry currentDirectory // '.ContinuousIntegrationScripts/TestResultConsolePrinter.st'.
  Smalltalk saveAndQuit.
"
```

## Pharo Images

TruffleSqueak can run [Pharo](https://pharo.org) 14 images (64-bit Spur). Download an image, its
changes file, and the matching sources file, for example from
<https://files.pharo.org/get-files/140/pharoImage-x86_64.zip> (despite its name, the image is not
specific to a CPU architecture), and use Pharo's command line interface:

```bash
trufflesqueak --headless Pharo.image eval "1 + 2"
trufflesqueak --headless Pharo.image test --no-xterm "Kernel-Tests"
trufflesqueak --headless Pharo.image --help
```

Without `--headless` and without image arguments, TruffleSqueak opens Pharo's user interface (it
passes `--interactive` to the image, like the Pharo launcher does):

```bash
trufflesqueak Pharo.image
```

`--code` evaluates code through Pharo's compiler as well:

```bash
trufflesqueak --headless --code "Smalltalk version" Pharo.image
```

Notes:

- Pharo calls C libraries through its foreign function interface (`ThreadedFFI`). TruffleSqueak
  implements it with Java's Foreign Function & Memory API. All calls run on the thread of the
  image, also those of worker runners, and callbacks are only supported on this thread.
- Use the JVM standalone for Pharo's user interface and for other code that calls C libraries. In
  native standalones, only functions with signatures that were registered when the standalone was
  built can be called (a restriction of Native Image), and callbacks are not available.
- TruffleSqueak bundles the SDL2 and cairo libraries of the Pharo VM (with FreeType, libpng and
  pixman), so that Pharo's user interface and its Athens graphics work without installing them.
  Pharo finds them because TruffleSqueak answers its library directory as the directory of the VM.
  Other libraries that the image looks up by name (for example `libgit2`) must be installed on the
  system. On Linux, the image only searches the directories of the image and the VM,
  `LD_LIBRARY_PATH`, and the usual x86-64 library directories, so on other architectures set
  `LD_LIBRARY_PATH` for such libraries (for example to `/usr/lib/aarch64-linux-gnu`).
- `--log.smalltalk.ffi.level=FINER` logs symbol lookups and calls of the foreign function interface.
- Pharo images see the usual 61-bit SmallInteger range. Integers between 2^60 and 2^63 are
  LargeIntegers for the image, but TruffleSqueak represents them as 64-bit values internally, so
  that code depending on their memory layout (for example serializers) can behave differently.
