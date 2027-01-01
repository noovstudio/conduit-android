#!/usr/bin/env python3
"""Signs the installed app in to the demo dashboard and takes the shots named in
scripts/parity/shots.json of noovstudio/hermes-conduit, each from a fresh launch.
The iPhone simulator takes the same ones. Sample data only.
Usage: parity.py SHOTS.json OUT_DIR PACKAGE URL USER PASSWORD [PREFIXES]
Exits 1 when a step found nothing to act on or the app crashed."""
import html, json, re, subprocess, sys, time
from pathlib import Path
from urllib.parse import quote

import uiautomator2

shots, out, package, url, user, password = sys.argv[1:7]
only = [p for p in (sys.argv[7] if len(sys.argv) > 7 else "").split(",") if p]
out = Path(out)
out.mkdir(parents=True, exist_ok=True)
FONT = "0.9"  # Same as the phone this stands in for.


def adb(*args):
    return subprocess.run(["adb", *args], capture_output=True, timeout=90).stdout


def sh(command):
    return adb("shell", command).decode(errors="replace")


phone = uiautomator2.connect()


def nodes():
    found = []
    for tag in re.findall(r"<node [^>]*>", phone.dump_hierarchy()):
        n = {k: html.unescape(v) for k, v in re.findall(r'([\w-]+)="([^"]*)"', tag)}
        n["name"] = n.get("content-desc") or n.get("text") or ""
        n["box"] = list(map(int, re.findall(r"-?\d+", n.get("bounds", "")))) or [0] * 4
        if n["box"][2] > n["box"][0] and n["box"][3] > n["box"][1]:
            found.append(n)
    return found


def find(test, seconds=8):
    end = time.time() + seconds
    while True:
        hit = next(filter(test, nodes()), None)
        if hit or time.time() > end:
            return hit
        time.sleep(0.5)


def press(n, hold=False):
    if not n:
        return False
    x, y = (n["box"][0] + n["box"][2]) // 2, (n["box"][1] + n["box"][3]) // 2
    sh(f"input swipe {x} {y} {x} {y} 1200" if hold else f"input tap {x} {y}")
    time.sleep(1)
    return True


def named(target):
    """A control is named by its label, maybe followed by its state ("Chats, 2 unread")."""
    return lambda n: n["name"] == target or n["name"].startswith((target + ",", target + ".", target + "\n"))


def starts(target):
    return lambda n: n["name"].startswith(target)


def holds(target):
    return lambda n: target.lower() in (n["name"] + n.get("text", "")).lower()


def chip(n):
    """A bot in the top row. Its label sits inside the part that takes the tap."""
    return 140 < n["box"][1] < 200 and 100 < n["box"][3] - n["box"][1] < 200 and n["name"] != ""


def run(step):
    kind, target = step[0], step[1] if len(step) > 1 else ""
    if kind == "sleep":
        time.sleep(target)
    elif kind in ("tap", "hold"):
        return press(find(named(target)) or find(starts(target), 1), kind == "hold")
    elif kind == "tapstart":
        return press(find(starts(target)))
    elif kind in ("taptext", "holdtext"):
        return press(find(holds(target)), kind == "holdtext")
    elif kind in ("see", "wait"):
        return bool(find(holds(target)))
    elif kind == "tapall":
        return press(find(lambda n: chip(n) and n["name"] == "All"))
    elif kind == "tapchip":
        return press(find(lambda n: chip(n) and n["name"].lower().startswith(target)))
    elif kind == "holdchip":
        # Only the picked one has its name written out, so it is the widest.
        return press(max(filter(chip, nodes()), key=lambda n: n["box"][2] - n["box"][0], default=None), True)
    elif kind == "scrollto":
        for _ in range(6):
            hit = find(starts(target), 2)
            # Below this line a row can sit under the tab bar.
            if hit and hit["box"][3] < 2150:
                return True
            sh("input swipe 540 1800 540 1100 300")
            time.sleep(1)
        return False
    elif kind == "swipe":
        sh("input swipe 540 1900 540 700 300" if target == "up" else "input swipe 540 700 540 1900 300")
        time.sleep(1)
    elif kind == "field":
        return press(find(lambda n: n.get("class") == "android.widget.EditText"))
    elif kind == "type":
        time.sleep(1)
        phone.send_keys(target)
    else:
        raise SystemExit(f"unknown step {step}")
    return True


def photograph(name, note=""):
    (out / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p"))
    (out / f"{name}.txt").write_text(note + "\n" + phone.dump_hierarchy())


def launch():
    sh(f"am force-stop {package}")
    sh(f"monkey -p {package} -c android.intent.category.LAUNCHER 1")
    # The phone opens on Bots, the iPhone on Chats: every shot starts from Chats.
    press(find(lambda n: n["box"][1] > 2100 and (named("Chats")(n) or named("Obrolan")(n)), 25))
    time.sleep(3)


sh(f"settings put system font_scale {FONT}")
sh("cmd uimode night yes")
sh(f"pm grant {package} android.permission.POST_NOTIFICATIONS")
link = f"conduit://connect?url={quote(url, safe='')}&username={user}&password={password}"
sh(f"am start -a android.intent.action.VIEW -d '{link}' {package}")
time.sleep(4)
photograph("00-sign-in")
press(find(lambda n: n["name"].startswith("Sign in") and n.get("clickable") == "true", 30) or find(named("Sign in"), 1))
if not find(named("Chats"), 60):
    photograph("00-sign-in-MISSED", "no Chats tab after signing in")
    sys.exit("sign-in did not reach Chats")
time.sleep(5)
photograph("00-signed-in")

missed = []
for shot in json.loads(Path(shots).read_text()):
    name = shot["name"]
    if only and not name.startswith(tuple(only)):
        continue
    sh(f"settings put system font_scale {'1.35' if shot.get('text') == 'large' else FONT}")
    sh(f"cmd locale set-app-locales {package} --user 0 --locales {shot.get('lang', 'en')}")
    failed = ""
    try:
        launch()
        for step in shot.get("android", shot.get("steps", [])):
            if not run(step):
                failed = " ".join(map(str, step))
                break
        time.sleep(1.5)
        photograph(name + ("-MISSED" if failed else ""), failed)
    except Exception as error:  # One odd screen must not cost the others.
        failed = repr(error)[:300]
    print("PARITY", name, "missed: " + failed if failed else "ok", flush=True)
    if failed:
        missed.append(name)

crash = adb("logcat", "-d", "-b", "crash").decode(errors="replace")
(out / "crash.log").write_text(crash)
if package in crash:
    print(crash[-3000:])
    sys.exit("the app crashed")
sys.exit("missed: " + ", ".join(missed) if missed else 0)
