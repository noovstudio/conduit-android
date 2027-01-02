#!/usr/bin/env python3
"""Gradle steps of noov.yml that have to tell a compile error from a failed test.
  build.py compile            compile the app and its tests; if that fails, name file and line and stop the whole run
  build.py test --tests CLASS...   the unit tests; when one hangs, name it and run them once more
  build.py old REF TEST...    these test files on the app code of REF: right only when an assertion fails there
  build.py check              self-test"""
import os, re, shutil, subprocess, sys, threading
import xml.etree.ElementTree as ET
from pathlib import Path

from plan import TESTS, test_classes

COMPILE = [":app:compileDebugUnitTestKotlin", ":app:compileDebugUnitTestJavaWithJavac"]
RESULTS = Path("app/build/test-results/testDebugUnitTest")
HUNG = int(os.environ.get("HUNG_AFTER", 600))  # A third of all unit tests takes about three minutes.
# Kotlin: "e: file:///repo/A.kt:3:5 text". Java and resources: "/repo/A.java:3: error: text", "ERROR: /repo/a.xml:3:5: text".
PLACE = re.compile(r"^(?:e: file://|ERROR: ?)?(/[^\s:]+\.(?:kts?|java|xml)):(\d+)(?::\d+)?:? (.+)$", re.M)
ASSERTION = re.compile(r"Assertion\w*Error|ComparisonFailure")


def errors(log, root):
    """GitHub annotations, one per compile error. Warnings start with "w: " and never match."""
    found = [f"::error file={p.removeprefix(root + '/')},line={n}::{p.removeprefix(root + '/')}:{n} {text}" for p, n, text in PLACE.findall(log)]
    return list(dict.fromkeys(found))


def gradle(*args):
    log = []
    with subprocess.Popen(["./gradlew", *args, *os.environ.get("GRADLE_FLAGS", "").split()], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True) as p:
        for line in p.stdout:
            print(line, end="", flush=True)
            log.append(line)
    return p.returncode == 0, "".join(log)


def unit_tests(args):
    """Gradle has no limit per test, so one that never ends would hold the run until the step times out."""
    for turn in (1, 2):
        hung = []

        def stop():
            hung.append(True)
            for pid in subprocess.run(["pgrep", "-f", "Gradle Test Executor"], capture_output=True, text=True).stdout.split():
                stack = subprocess.run(["jstack", pid], capture_output=True, text=True).stdout
                print(f"::warning::Hangs: {', '.join(dict.fromkeys(re.findall(r'at (app[.]conduit[.]\S*Test[.]\w+)', stack))) or 'outside a test'}", flush=True)
                subprocess.run(["kill", "-9", pid])

        timer = threading.Timer(HUNG, stop)
        timer.start()
        ok, _ = gradle(":app:testDebugUnitTest", *args)
        timer.cancel()
        for test, kind, message in failures(RESULTS) if not ok else ():  # Gradle's own log leaves the message out.
            print(f"{test}: {kind}: {message}", flush=True)
        if ok or not hung:
            return ok
    return False


def compiles(why):
    ok, log = gradle(*COMPILE)
    if not ok:
        # GitHub shows ten annotations of a step at most.
        print("\n".join(errors(log, os.getcwd())[:9] + [f"::error::{why}"]), flush=True)
    return ok


def failures(folder):
    """(test, exception type, first line of the message) of every failed test."""
    return [(f"{case.get('classname')} > {case.get('name')}", f.get("type", ""), (f.get("message") or "").split("\n")[0])
            for path in sorted(Path(folder).glob("*.xml")) for case in ET.parse(path).iter("testcase")
            for f in case.findall("failure") + case.findall("error")]


def old(ref, names):
    files = [path for name in names for path in TESTS.rglob(f"{name}.kt")]
    if not names or len(files) != len(names):
        sys.exit(f"::error::Not every test file was found: {names}")
    new = {path: path.read_bytes() for path in files}
    subprocess.run(["git", "fetch", "-q", "--depth", "1", "origin", ref], check=True)
    # Everything as it was, so that only the chosen tests are new to that code.
    shutil.rmtree("app/src")
    subprocess.run(["git", "checkout", "-q", "FETCH_HEAD", "--", "app/src"], check=True)
    for path, text in new.items():
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(text)
    shutil.rmtree(RESULTS, ignore_errors=True)
    if not compiles(f"The tests don't compile on the app code of {ref}, so they prove nothing about it"):
        sys.exit(1)
    passed, _ = gradle(":app:testDebugUnitTest", *(a for c in test_classes(files) for a in ("--tests", c)))
    failed = failures(RESULTS)
    for test, kind, message in failed:
        print(f"OLD CODE {test}: {kind}: {message}")
    if passed or not any(ASSERTION.search(kind) for _, kind, _ in failed):
        sys.exit(f"::error::{'The tests pass' if passed else 'No assertion failed'} on the app code of {ref}, so they don't show the problem")
    print(f"::notice::Right: an assertion fails on the app code of {ref}")


def check():
    log = ("w: file:///r/app/A.kt:1:1 unused\ne: file:///r/app/B.kt:12:5 Unresolved reference 'and'.\ne: file:///r/app/B.kt:12:5 Unresolved reference 'and'.\n"
           "/r/app/C.java:7: error: ';' expected\nERROR: /r/app/res/values/s.xml:3:5: AAPT: error: not found\n\tat /r/x\n> Task :app:compileDebugKotlin FAILED\n")
    assert errors(log, "/r") == ["::error file=app/B.kt,line=12::app/B.kt:12 Unresolved reference 'and'.",
                                 "::error file=app/C.java,line=7::app/C.java:7 error: ';' expected",
                                 "::error file=app/res/values/s.xml,line=3::app/res/values/s.xml:3 AAPT: error: not found"]
    for kind in ("java.lang.AssertionError", "org.junit.ComparisonFailure", "org.opentest4j.AssertionFailedError", "junit.framework.AssertionFailedError"):
        assert ASSERTION.search(kind), kind
    for kind in ("java.lang.NoSuchMethodError", "java.lang.NullPointerException", ""):
        assert not ASSERTION.search(kind), kind
    print("check: ok")


if __name__ == "__main__":
    mode, *args = sys.argv[1:]
    if mode == "check":
        check()
    elif mode == "test":
        sys.exit(not unit_tests(args))
    elif mode == "old":
        old(args[0], args[1:])
    elif not compiles("The app or its tests don't compile, so the whole run stops here"):
        subprocess.run(["gh", "run", "cancel", os.environ["GITHUB_RUN_ID"], "-R", os.environ["GITHUB_REPOSITORY"]])
        sys.exit(1)
