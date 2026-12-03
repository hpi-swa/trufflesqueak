#
# Copyright (c) 2017-2026 Software Architecture Group, Hasso Plattner Institute
# Copyright (c) 2021-2026 Oracle and/or its affiliates
#
# Licensed under the MIT License.
#

import os
import mx
import mx_gate
import mx_truffle
import mx_unittest

# re-export custom mx project classes so they can be used from suite.py
from mx_cmake import CMakeNinjaProject  # pylint: disable=unused-import
from mx_sdk_vm_ng import (  # pylint: disable=unused-import
    StandaloneLicenses,
    ThinLauncherProject,
    LanguageLibraryProject,
    DynamicPOMDistribution,
)

_SUITE = mx.suite("trufflesqueak")


# Called from suite.py
def trufflesqueak_standalone_deps():
    return mx_truffle.resolve_truffle_dist_names(use_optimized_runtime=True)


# Called from suite.py
def libsmalltalkvm_build_args():
    build_args = []
    if mx.get_arch() == "amd64":
        selected_march = "x86-64-v3"
    elif mx.get_arch() == "aarch64":
        # All Apple silicon CPUs support AES, which is optional in armv8.1-a
        selected_march = "armv8.1-a+aes" if mx.is_darwin() else "armv8.1-a"
    else:
        selected_march = "compatibility"
    build_args.append(f"-march={selected_march}")
    is_oracle_graalvm = "-community" not in os.getenv("JAVA_HOME")
    if is_oracle_graalvm and (mx.is_linux() or mx.is_darwin()):
        build_args.append("--gc=G1")
    else:
        # The Serial GC's default policy (Adaptive2) keeps the young generation small, so the
        # long-lived objects of an image are copied between survivor spaces again and again
        # (e.g., 12% of the time of the Cuis test suite). BySpaceAndTime collects much less often.
        build_args.append("-R:InitialCollectionPolicy=BySpaceAndTime")
    return build_args


def _patch_ThinLauncherProject():
    old_init = ThinLauncherProject.__init__

    def new_init(self, suite, name, deps, workingSets, theLicense=None, **kw_args):
        if mx.is_darwin():
            kw_args["default_vm_args"] += ["--vm.XstartOnFirstThread"]
        old_init(self, suite, name, deps, workingSets, theLicense, **kw_args)

    ThinLauncherProject.__init__ = new_init


_patch_ThinLauncherProject()


def _trufflesqueak_gate_runner(args, tasks):
    with mx_gate.Task("Check Copyrights", tasks, tags=[mx_gate.Tags.style]) as t:
        if t:
            if mx.checkcopyrights(["--primary"]) != 0:
                t.abort(
                    'Copyright errors found. Please run "mx '
                    'checkcopyrights --primary -- --fix" to fix them.'
                )
    with mx_gate.Task("TruffleSqueak JUnit and SUnit tests", tasks, tags=["test"]) as t:
        if t:
            mx_unittest.unittest(
                [
                    "--suite",
                    "trufflesqueak",
                    "--very-verbose",
                    "--color",
                    "--enable-timing",
                ]
            )


def _unittest_config_participant(config):
    (vmArgs, mainClass, mainClassArgs) = config
    vmArgs += ["-Dpolyglotimpl.DisableClassPathIsolation=true"]
    vmArgs += ["--add-exports=java.base/jdk.internal.module=de.hpi.swa.trufflesqueak"]
    mainClassArgs += [
        "-JUnitOpenPackages",
        "de.hpi.swa.trufflesqueak/*=de.hpi.swa.trufflesqueak.test",
    ]
    mainClassArgs += ["-JUnitOpenPackages", "de.hpi.swa.trufflesqueak/*=ALL-UNNAMED"]
    return (vmArgs, mainClass, mainClassArgs)


mx_gate.add_gate_runner(_SUITE, _trufflesqueak_gate_runner)
mx_unittest.add_config_participant(_unittest_config_participant)
