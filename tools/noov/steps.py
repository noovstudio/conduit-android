#!/usr/bin/env python3
"""Shares the emulator test over its phones. A step is a shot of parity.py or a way of midreply.py; both
scripts list their own, so a new one gets a phone without being named here or in a workflow.
  steps.py plan ONLY                writes phones=[{part, shots, ways}] to GITHUB_OUTPUT, even by how long each step
                                    took in the last full pass: six for "all" or "ways", else as few as the steps need
  steps.py trial ONLY               refuses a trial that doesn't name its steps
  steps.py report ONLY PHONES_JSON DIR   after the phones: fails when a step had no phone, had two or never ran;
                                    writes DIR/steps.json for the next plan and how long each phone took
  steps.py check                    self-test
ONLY: comma-separated shot prefixes and ways, e.g. 40,lanes; "ways" is every way and "all" is everything."""
import io, json, os, re, statistics, subprocess, sys, tempfile, time, urllib.request, zipfile
from collections import Counter
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).parent
SHOTS = Path("iphone/scripts/parity/shots.json")
SHOTS_URL = f"https://raw.githubusercontent.com/noovstudio/hermes-conduit/{os.environ.get('DEMO_REF', 'noov')}/scripts/parity/shots.json"
# A shot can leave a bot picked (09) or the light theme on (90) for the next ones.
# "notices" has only passed where 99-always-agreed left nothing waiting: an approval puts a notification of its own there.
TOGETHER = [r"0\d-|1[0-2]-", r"9\d-|notices$"]
# After "Always allow" nothing waits for an answer anymore; "titles" switches off the titles the other two look for.
APART = [{"99-always-agreed", "waits"}, {"titles", "notices"}, {"titles", "runs"}]
NEW = {True: 30, False: 180}  # Seconds for a shot and for a way nobody measured yet.
PHONES = 6  # With two machines for unit tests, one for the proof and one for the APK: ten, half of what the account may use.
START = 75  # Signing in, until a phone was measured.
SLOW = 20  # Minutes a full test may take before the report warns.
is_shot = lambda step: step[0].isdigit()
everything = lambda only: {"all", "ways"} & {*re.split(r"[,\s]+", only)}


class Lap:
    """What ran on this phone and how long it took, for the report. Begun anew when the phone had to restart."""
    def __init__(self, name):
        self.file, self.took, self.since = Path(f"ran-{name}.json"), {}, time.time()

    def done(self, step):
        now = time.time()
        self.took[step], self.since = round(now - self.since), now
        self.file.write_text(json.dumps({"took": self.took, "end": now}))


def registered():
    """Every step there is, in the order one phone runs them."""
    listed = lambda *command: subprocess.run([sys.executable, *command], capture_output=True, text=True, check=True).stdout.split()
    with tempfile.TemporaryDirectory() as folder:
        shots = SHOTS if SHOTS.exists() else Path(folder, "shots.json")
        if shots != SHOTS:
            shots.write_bytes(urllib.request.urlopen(SHOTS_URL, timeout=30).read())
        return listed(HERE / "parity.py", "list", shots) + listed(HERE / "midreply.py", "list")


def choose(only, steps):
    chosen = set()
    for word in filter(None, re.split(r"[,\s]+", only)):
        hits = {s for s in steps if word == "all" or s == word or (s.startswith(word) if is_shot(word) else word == "ways" and not is_shot(s))}
        if not hits:
            sys.exit(f"::error::No step is called {word!r}. Shots go by prefix; the ways are {' '.join(s for s in steps if not is_shot(s))}")
        chosen |= hits
    if not chosen:
        sys.exit("::error::Name the steps to run, e.g. 40,lanes: shot prefixes of shots.json and ways of midreply.py")
    if any(s.startswith("9") for s in chosen):
        chosen.add("90-light")
    return [s for s in steps if s in chosen]


def share(steps, count, times, last=()):
    """The steps of each phone: the longest first, each to the phone that is done soonest."""
    units = {}
    for s in steps:
        units.setdefault(next((t for t in TOGETHER if re.match(t, s)), s), []).append(s)
    units = sorted(units.values(), key=lambda unit: -cost(unit, times))

    def place(phones):
        for unit in units:
            if not any(unit[0] in phone for phone in phones):
                free = [n for n, phone in enumerate(phones) if not any(pair & {*unit} and pair & {*phone} for pair in APART)]
                if not free:
                    return None
                phones[min(free, key=lambda n: cost(phones[n], times, n))] += unit
        return phones

    slowest = lambda phones: max(cost(phone, times, n) for n, phone in enumerate(phones))
    phones = place([[] for _ in range(count)])
    # Steps stay where they passed together while that costs less than a minute.
    kept = [[s for unit in units if unit[0] in phone for s in unit] for phone in last]
    if phones and len(kept) == count and not any(pair <= {*phone} for pair in APART for phone in kept):
        kept = place(kept)
        if kept and slowest(kept) < slowest(phones) + 60:
            phones = kept
    return phones and [[s for s in steps if s in phone] for phone in phones]


def cost(steps, times, phone=None):
    start = 0 if phone is None else times.get(f"start {phone + 1}", times.get("start", START))
    return start + sum(times.get(s, NEW[is_shot(s)]) for s in steps)


def measured():
    """What the last full pass left behind, else the numbers kept beside this script."""
    try:
        api = lambda path: subprocess.run(["gh", "api", f"repos/{os.environ['GITHUB_REPOSITORY']}/actions/artifacts{path}"], capture_output=True, check=True, timeout=60).stdout
        newest = json.loads(api("?name=full-tests-passed&per_page=1"))["artifacts"][0]
        return json.loads(zipfile.ZipFile(io.BytesIO(api(f"/{newest['id']}/zip"))).read("steps.json"))
    except (KeyError, IndexError, ValueError, OSError, zipfile.BadZipFile, subprocess.SubprocessError) as error:
        print(f"::notice::No times of an earlier full pass ({error!r:.120}), so the ones in steps.json are used")
        return json.loads((HERE / "steps.json").read_text())


def faults(steps, phones, ran):
    given, done = Counter(s for phone in phones for s in phone), Counter(s for phone in ran for s in phone)
    return ([f"{s} was given to no phone" for s in steps if not given[s]]
            + [f"{s} was given to {n} phones" for s, n in given.items() if n > 1]
            + [f"{s} never ran on phone {n}" for n, phone in enumerate(phones, 1) for s in phone if not done[s]]
            + [f"{s} ran {n} times" for s, n in done.items() if n > 1]
            + [f"{s} ran without being asked for" for s in done if s not in steps])


def output(name, value):
    print(f"{name}={value}")
    if "GITHUB_OUTPUT" in os.environ:
        with open(os.environ["GITHUB_OUTPUT"], "a") as f:
            f.write(f"{name}={value}\n")


def trial(only):
    """Refuses a trial that doesn't name its steps: six of them ran into the time limit doing everything on one phone."""
    if everything(only):
        sys.exit("::error::A trial names its steps one by one, e.g. 40,lanes. Everything at once is what the release test is for")
    print(f"::notice::This trial runs only {' '.join(choose(only, registered()))}")


def plan(only):
    steps = choose(only, registered())
    before = measured()
    times = before["times"]
    if everything(only):
        phones = share(steps, PHONES, times, before.get("phones", ()))
    else:  # A phone has 25 minutes for its ways.
        phones = next(filter(None, (share(steps, n, times) for n in range(min(PHONES, 1 + int(cost(steps, times) // 900)), PHONES + 1))))
    for n, phone in enumerate(phones):
        print(f"phone {n + 1}: {cost(phone, times, n) / 60:.1f} min expected: {' '.join(phone)}")
    unknown = [s for s in steps if s not in times]
    if unknown:
        print(f"::notice::Not measured yet: {' '.join(unknown)}")
    output("phones", json.dumps([{"part": f"{n}/{len(phones)}", "shots": ",".join(filter(is_shot, phone)),
                                  "ways": " ".join(s for s in phone if not is_shot(s))} for n, phone in enumerate(phones, 1)]))


def report(only, phones, folder):
    phones = [[*filter(None, phone["shots"].split(",")), *phone["ways"].split()] for phone in json.loads(phones)]
    began = datetime.fromisoformat(os.environ["BEGAN"].replace("Z", "+00:00")).timestamp() if os.environ.get("BEGAN") else None
    ran, times, lines = [], {}, ["| Phone | Steps | Busy | Done after |", "|---|---|---|---|"]
    for n, phone in enumerate(phones, 1):
        took, ends = {}, []
        for file in sorted(Path(folder).glob(f"steps-{n - 1}/ran-*.json")):
            part = json.loads(file.read_text())
            took |= part["took"]
            ends.append(part["end"])
        start = took.pop("start", START)
        times[f"start {n}"] = start
        times |= took
        ran.append(list(took))
        after = f"{(max(ends) - began) / 60:.1f} min" if ends and began and max(ends) > began else "-"  # An earlier attempt's.
        lines.append(f"| {n} | {len(took)} of {len(phone)} | {(start + sum(took.values())) / 60:.1f} min | {after} |")
    times["start"] = statistics.median(times[f"start {n}"] for n in range(1, len(phones) + 1))
    Path(folder, "steps.json").write_text(json.dumps({"times": times, "phones": phones}))
    minutes = (time.time() - began) / 60 if began else 0
    if only == "all" and minutes > SLOW:
        lines.append(f"\nThe full test took {minutes:.0f} minutes, more than {SLOW}.")
        print(f"::warning::The full test took {minutes:.0f} minutes, more than {SLOW}. The longest steps: "
              + ", ".join(f"{s} {t:.0f} s" for s, t in sorted(times.items(), key=lambda x: -x[1])[:5]))
    wrong = faults(choose(only, registered()), phones, ran)
    print("\n".join(lines + [f"::error::{w}" for w in wrong]))
    if "GITHUB_STEP_SUMMARY" in os.environ:
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as f:
            f.write("\n".join(lines + [f"- {w}" for w in wrong]) + "\n")
    sys.exit(1 if wrong else 0)


def check():
    steps, seed = registered(), json.loads((HERE / "steps.json").read_text())["times"]
    assert len(steps) == len(set(steps)) > 60 and {"01-chats", "99-always-agreed", "open", "notices"} <= {*steps}
    flat = lambda phones: [s for phone in phones for s in phone]
    for times in (seed, {}):
        phones = share([*steps, "brandnew"], PHONES, times)
        assert sorted(flat(phones)) == sorted([*steps, "brandnew"]) and not faults([*steps, "brandnew"], phones, phones)
        costs = [cost(phone, times, n) for n, phone in enumerate(phones)]
        assert max(costs) - min(costs) < 120, costs
        for phone in phones:
            assert not any(pair <= {*phone} for pair in APART) and ("90-light" in phone) == ("91-filter-menu-light" in phone)
    # A new step joins the phones as they were; a much slower one makes them anew.
    last = share(steps, PHONES, seed)
    again = share([*steps, "45-new"], PHONES, seed, last)
    assert all({*old} <= {*new} for old, new in zip(last, again)) and "45-new" in flat(again)
    slower = seed | {last[0][0]: 600}
    assert max(cost(p, slower, n) for n, p in enumerate(share(steps, PHONES, slower, last))) < max(cost(p, slower, n) for n, p in enumerate(last))
    assert share(["99-always-agreed", "waits"], 1, seed) is None and share(["99-always-agreed", "waits"], 2, seed)
    assert choose("40,lanes", steps) == ["40-tasks", "lanes"] and choose("92", steps) == ["90-light", "92-row-menu-light"]
    assert choose("all", steps) == steps and choose("4,ways", steps)[-1] == steps[-1]
    for bad in ("", " ", "nosuchway", "40,nosuchway", "97"):
        try:
            choose(bad, steps)
        except SystemExit:
            continue
        raise AssertionError(bad)
    two = [["a", "b"], ["c"]]
    assert not faults(["a", "b", "c"], two, two)
    assert faults(["a", "b", "c", "d"], two, two) == ["d was given to no phone"]
    assert faults(["a", "b", "c"], two, [["a"], ["c"]]) == ["b never ran on phone 1"]
    assert faults(["a", "b", "c"], [["a", "b"], ["c", "a"]], [["a", "b"], ["c", "a"]]) == ["a was given to 2 phones", "a ran 2 times"]
    assert faults(["a", "b", "c"], two, [["a", "b"], ["c", "x"]]) == ["x ran without being asked for"]
    print("check: ok,", len(steps), "steps")


if __name__ == "__main__":
    {"plan": plan, "trial": trial, "report": report, "check": check}[sys.argv[1]](*sys.argv[2:])
