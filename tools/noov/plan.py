#!/usr/bin/env python3
"""Picks how much of the app a release has to test.
  plan.py lane BASE [STEPS [TEST...]] with STEPS: a trial of those steps (steps.py) and test files. Else compare the checkout with BASE, write lane/tests/proof/steps/units to GITHUB_OUTPUT.
                           TEST without STEPS: these also run on a machine of their own beside the rest, as the proof of a fix
  plan.py shard 2/2        Gradle filters for one of the even parts of the unit tests
  plan.py check            self-test
Fast: a small change inside the screens listed below; only their tests and shots run.
Full: everything else. A file this script doesn't know always means full."""
import os, re, subprocess, sys
from pathlib import Path

import steps

UI = "app/src/main/java/app/conduit/android/ui/"
TESTS = Path("app/src/test/java")
# Screen file -> prefixes of its shots in scripts/parity/shots.json of noovstudio/hermes-conduit.
# 09 leaves the chef bot picked and 11 picks All again, so those two always travel together.
SCREENS = {
    "CombinedChats": "0,11,12,70,80,81", "ChatFolders": "0,11,12", "MessageSearchList": "05,06", "SessionActionsUi": "04,07,25",
    "ChatScreen": "2,31,71", "MessageItem": "2,31,71",
    "TasksScreen": "4", "KanbanBoardEditorSheet": "40,41", "ScheduledJobsScreen": "42",
    "PlacesScreen": "6", "PulseScreen": "60,61", "InboxScreen": "60,62",
    "ArtifactsScreen": "60,63", "ProjectsScreen": "10", "ProjectCreateSheets": "10",
    "SettingsHome": "5,72",
}
SMALL = 200  # changed lines of app code
# Sign-in, stored data and notifications get the full run even inside a listed screen.
RISKY = re.compile(r"(?i)password|credential|cookie|token|sign_?in|preferences|datastore|database|keystore|notification|broadcastreceiver")
NO_EFFECT = re.compile(r"docs/|[^/]+\.md$|\.github/(?!workflows/noov)")
TOP_LEVEL = re.compile(r"^(?!private)(?:@\S+ +)*(?:(?:internal|public|data|sealed|enum|abstract|open|inline|suspend|const|value) +)*"
                       r"(?:fun|class|object|val|var|interface) +(?:<[^>]*> *)?(?:[\w.<>?]+\.)?(\w+)", re.M)


def test_classes(files):
    """Every test class in these files, as Gradle names them."""
    found = []
    for path in sorted(files):
        text = Path(path).read_text()
        if "@Test" in text:
            package = re.search(r"^package ([\w.]+)", text, re.M)[1]
            found += [f"{package}.{name}" for name in re.findall(r"^(?:internal |public |open )?class (\w+)", text, re.M)]
    return found


def choose(changes, tests_for):
    """changes: {path: (added lines, removed lines)}. Returns (lane, reason, test classes, shot prefixes)."""
    full = lambda why: ("full", why, [], "")
    shots, tests, size = [], [], 0
    for path, (added, removed) in changes.items():
        if NO_EFFECT.match(path):
            continue
        if path.startswith("app/src/test/"):
            if not path.endswith("Test.kt"):
                return full(f"{path} is shared by tests")
            tests.append(path)
        elif re.fullmatch(r"app/src/main/res/values[^/]*/l10n_(?:strings|noov)\.xml", path):
            if removed:
                return full(f"{path} changes text other screens may show")
        elif path.startswith(UI) and path.removeprefix(UI).removesuffix(".kt") in SCREENS:
            risky = next(filter(RISKY.search, added + removed), None)
            if risky:
                return full(f"{path} touches sign-in, stored data or notifications: {risky.strip()[:80]}")
            size += len(added) + len(removed)
            shots += SCREENS[path.removeprefix(UI).removesuffix(".kt")].split(",")
            tests += tests_for(path)
        else:
            return full(f"{path} is not one of the listed screens")
    if size > SMALL:
        return full(f"{size} changed lines, more than {SMALL}")
    if not shots or not tests:
        return full("no listed screen with tests changed")
    return "fast", f"{size} changed lines in listed screens", sorted(set(tests)), ",".join(sorted(set(shots)))


def tests_naming(path):
    """Test files that mention something this file offers to others."""
    names = TOP_LEVEL.findall(Path(path).read_text()) if Path(path).exists() else []
    word = re.compile(r"\b(?:" + "|".join(map(re.escape, names or ["$"])) + r")\b")
    return [str(t) for t in TESTS.rglob("*Test.kt") if word.search(t.read_text())]


def read_changes(base):
    changes, path = {}, ""
    for line in subprocess.run(["git", "diff", "--no-renames", "-U0", base, "HEAD"], capture_output=True, text=True, check=True).stdout.splitlines():
        if line.startswith("diff --git "):
            path = line.split(" b/", 1)[1]
            changes[path] = ([], [])
        elif line.startswith("+") and not line.startswith("+++ "):
            changes[path][0].append(line[1:])
        elif line.startswith("-") and not line.startswith("--- "):
            changes[path][1].append(line[1:])
    return changes


def outputs(**values):
    text = "".join(f"{k}={v}\n" for k, v in values.items())
    print(text)
    if "GITHUB_OUTPUT" in os.environ:
        with open(os.environ["GITHUB_OUTPUT"], "a") as f:
            f.write(text)


def parts(n):
    return "[" + ",".join(f'"{i}/{n}"' for i in range(1, n + 1)) + "]"


def check():
    offers = lambda path: ["app/src/test/java/a/TasksTest.kt"]
    lane = lambda changes: choose(changes, offers)[0]
    tasks = {UI + "TasksScreen.kt": (["maxLines = 3"], ["maxLines = 2"])}
    assert choose(tasks, offers)[2:] == (["app/src/test/java/a/TasksTest.kt"], "4")
    assert lane(tasks | {"docs/FEATURES.md": (["x"], []), "app/src/main/res/values/l10n_strings.xml": (["x"], [])}) == "fast"
    assert lane(tasks | {"app/src/main/res/values/l10n_strings.xml": (["x"], ["y"])}) == "full"
    for path in ("app/src/main/java/app/conduit/android/net/DashboardHttp.kt", "app/src/main/java/app/conduit/android/push/PushNotifier.kt", UI + "SignInScreen.kt",
                 UI + "SessionsScreen.kt", UI + "theme/Color.kt", "app/build.gradle.kts", ".github/workflows/noov.yml", "tools/noov/parity.py", "app/src/main/AndroidManifest.xml"):
        assert lane(tasks | {path: (["x"], [])}) == "full", path
    assert lane({UI + "TasksScreen.kt": (["context.getSharedPreferences(x)"], [])}) == "full"
    assert lane({UI + "TasksScreen.kt": (["x"] * 201, [])}) == "full"
    assert lane({"docs/FEATURES.md": (["x"], [])}) == "full" and lane({}) == "full"
    for name in SCREENS:
        assert Path(UI + name + ".kt").exists(), name
        assert tests_naming(UI + name + ".kt"), f"{name} has no tests"
    every = test_classes(TESTS.rglob("*.kt"))
    assert len(every) == len(set(every)) and len(every) > 400
    assert sorted(c for i in range(2) for c in every[i::2]) == sorted(every)
    print("check: ok,", len(every), "test classes")
    # Here and not in noov.yml: a release may not move a branch whose workflow files changed.
    steps.check()
    for mode in (["test"], []):
        subprocess.run([sys.executable, "tools/l10n/check_id.py", *mode], check=True)


if __name__ == "__main__":
    mode = sys.argv[1]
    if mode == "check":
        check()
    elif mode == "shard":
        part, of = map(int, sys.argv[2].split("/"))
        print(" ".join(f"--tests {c}" for c in test_classes(TESTS.rglob("*.kt"))[part - 1::of]))
    else:
        base, trial, *names = sys.argv[2:] + [""] * (4 - len(sys.argv))
        if os.environ.get("GITHUB_REF_NAME", "").startswith("test/") and not trial and os.environ.get("FULL") != "true":
            sys.exit("::error::A test/ branch is never published: name the steps to try, e.g. trial=40,lanes, or ask for all of them with full=true")
        names = [n for n in names if n] or (["SessionSubtitleTest"] if trial else [])
        named = [p for n in names for p in TESTS.rglob(f"{n}.kt")]
        if len(named) != len(names):
            sys.exit(f"::error::Not every test file was found: {names}")
        if trial:
            steps.trial(trial)
            lane, why, tests, shots = "trial", "nothing will be published", named, trial
        else:
            lane, why, tests, shots = choose(read_changes(base), tests_naming) if base else ("full", "no earlier full pass to compare with", [], "")
        print(f"::notice::{lane} tests: {why}")
        # Ten runners at most, the phones of steps.py included: half of what the account may use at once, so other repositories don't queue.
        full = lane == "full"
        proof = [] if trial else named
        units = parts(2 if full else 1)
        # The fast lane leaves out shots only: the ways walk through several screens each.
        outputs(lane=lane, steps="all" if full else shots if trial else f"{shots},ways", units=units[:-1] + ',"proof"]' if proof else units,
                tests=" ".join(f"--tests {c}" for c in test_classes(tests)), proof=" ".join(f"--tests {c}" for c in test_classes(proof)))
