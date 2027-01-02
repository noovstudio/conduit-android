#!/usr/bin/env python3
"""Signs the installed app in to the demo dashboard and takes the shots named in
scripts/parity/shots.json of noovstudio/hermes-conduit, each from a fresh launch.
The iPhone simulator takes the same ones. Sample data only.
Usage: parity.py SHOTS.json OUT_DIR PACKAGE URL USER PASSWORD [PREFIXES [PART [APK...]]]
PART 2/5 takes the second of five even parts. Each APK is installed over the app in
turn after signing in, and the app must stay signed in.
       parity.py split SHOTS.json 5   prints the parts, needs no phone
Exits 1 when a step found nothing to act on or the app crashed, 75 when Android's own dialog stayed."""
import html, json, re, subprocess, sys, time
from pathlib import Path
from urllib.parse import quote


ESPRESSO = "Espresso machine shortlist"
ROW_MENU = [["scrollto", ESPRESSO], ["hold", ESPRESSO]]
CHAT_MENU = [["scrollto", ESPRESSO], ["tap", ESPRESSO], ["sleep", 3], ["tap", "Conversation options"]]
MOCKUPS = "Clean up old mockups"
ALWAYS = [["scrollto", MOCKUPS], ["tap", MOCKUPS], ["sleep", 3], ["tap", "Always"], ["see", "Always allow this command?"]]
# Menus with large text and in the light theme. Only here: the iPhone run has no time to spare.
# 90 leaves the app light for the ones after it, so these stay last.
MORE = [
    {"name": "73-row-menu-large", "steps": ROW_MENU, "text": "large"},
    {"name": "74-chat-menu-large", "steps": CHAT_MENU, "text": "large"},
    # Always asks again. Cancel has to leave the card as it was, so the next shot finds it still waiting.
    {"name": "75-always-asks", "steps": ALWAYS},
    {"name": "76-always-cancelled", "steps": [*ALWAYS, ["tap", "Cancel"], ["see", "This session"]]},
    {"name": "77-always-asks-id", "steps": [*ALWAYS[:3], ["tap", "Selalu"], ["see", "Selalu izinkan perintah ini?"]], "lang": "id"},
    {"name": "90-light", "steps": [["tap", "Settings"], ["sleep", 1], *[["swipe", "up"]] * 3, ["scrollto", "Appearance"], ["tap", "Appearance"], ["sleep", 2], ["scrollto", "Light"], ["tap", "Light"]]},
    {"name": "91-filter-menu-light", "steps": [["tap", "Filter chats"]]},
    {"name": "92-row-menu-light", "steps": ROW_MENU},
    {"name": "93-chat-menu-light", "steps": CHAT_MENU},
    {"name": "94-bot-menu-light", "steps": [["tap", "Bots"], ["hold", "Chef"]]},
    {"name": "94-always-asks-light", "steps": ALWAYS},
    # New chat under All asks which bot; 11 is the same list in the dark theme, from the plus in the bar.
    {"name": "95-new-chat-light", "steps": [["tapall"], ["taplow", "New chat"], ["sleep", 2]]},
    {"name": "96-new-chat-search", "steps": [["tapall"], ["taplow", "New chat"], ["field"], ["type", "che"], ["sleep", 2]]},
    {"name": "98-new-chat-id", "steps": [["tapchip", "semua"], ["taplow", "Chat baru"], ["see", "Obrolan baru di"], ["sleep", 2]], "lang": "id"},
    # The same screens in Indonesian, whose words run longer: nothing may be cut off.
    {"name": "99-bots-id", "steps": [["taplow", "Bot"], ["sleep", 3], ["swipe", "up"]], "lang": "id"},
    {"name": "99-settings-id", "steps": [["taplow", "Pengaturan"], ["sleep", 2], ["swipe", "up"]], "lang": "id"},
    {"name": "99-tasks-id", "steps": [["taplow", "Tugas"], ["sleep", 3]], "lang": "id"},
    {"name": "99-places-id-large", "steps": [["taplow", "Tempat"], ["sleep", 3]], "lang": "id", "text": "large"},
    {"name": "99-settings-id-large", "steps": [["taplow", "Pengaturan"], ["sleep", 2]], "lang": "id", "text": "large"},
    # Last: it answers the approval the shots above need.
    {"name": "99-always-agreed", "steps": [*ALWAYS, ["tap", "Always allow"], ["wait", "Done."]]},
]


def read(path):
    return json.loads(Path(path).read_text()) + MORE


def steps(shot):
    return shot.get("android", shot.get("steps", []))


def split(shots, parts):
    """Neighbours stay together, because a shot can leave a bot picked for the next one."""
    cost = [14 + sum(s[1] if s[0] == "sleep" else 15 if s[0] == "type" else 7 for s in steps(shot)) for shot in shots]
    groups, spent = [[] for _ in range(parts)], 0
    for shot, seconds in zip(shots, cost):
        groups[min(parts - 1, int((spent + seconds / 2) * parts / sum(cost)))].append(shot)
        spent += seconds
    return groups


if sys.argv[1] == "split":
    for group in split(read(sys.argv[2]), int(sys.argv[3])):
        print(len(group), *(shot["name"] for shot in group))
    sys.exit()

import uiautomator2

import dialog

shots, out, package, url, user, password = sys.argv[1:7]
only, part = (sys.argv[7:9] + ["", ""])[:2]
only = tuple(p for p in only.split(",") if p)
part, parts = map(int, (part or "1/1").split("/"))
shots = [shot for shot in read(shots) if not only or shot["name"].startswith(only)]
shots = split(shots, parts)[part - 1] if shots else sys.exit(f"no shot starts with {only}")
if shots and shots[0]["name"] > "90-light":  # Another phone took 90, so this one is still dark.
    shots = [shot for shot in MORE if shot["name"] == "90-light"] + shots
out = Path(out)
out.mkdir(parents=True, exist_ok=True)
FONT = "0.9"  # Same as the phone this stands in for.


def adb(*args):
    return subprocess.run(["adb", *args], capture_output=True, timeout=90).stdout


def sh(command):
    return adb("shell", command).decode(errors="replace")


phone = uiautomator2.connect()


def screen():
    return dialog.screen(phone.dump_hierarchy, sh, package)


def nodes():
    found = []
    for tag in re.findall(r"<node [^>]*>", screen()):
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
    """A bot in the top row. Its label sits inside the part that takes the tap.
    The status bar above it isn't equally tall on every runner."""
    return n.get("class") == "android.view.View" and n["box"][1] < 200 and 100 < n["box"][3] - n["box"][1] < 200 and n["name"] != ""


def picked():
    """Only the picked bot has its name written out, so it is the widest."""
    return max(filter(chip, nodes()), key=lambda n: n["box"][2] - n["box"][0], default=None)


def run(step):
    kind, target = step[0], step[1] if len(step) > 1 else ""
    if kind == "sleep":
        time.sleep(target)
    elif kind in ("tap", "hold"):
        return press(find(named(target)) or find(starts(target), 1), kind == "hold")
    elif kind == "taplow":  # The gold button, not the one of the same name in the bar above the list.
        return press(find(lambda n: named(target)(n) and n["box"][1] > 2100))
    elif kind == "tapstart":
        return press(find(starts(target)))
    elif kind in ("taptext", "holdtext"):
        return press(find(holds(target)), kind == "holdtext")
    elif kind in ("see", "wait"):
        return bool(find(holds(target)))
    elif kind == "tapall":
        return press(find(lambda n: chip(n) and n["name"] == "All"))
    elif kind == "tapchip":
        hit = find(lambda n: chip(n) and n["name"].lower().startswith(target))
        # Tapping the picked one, the widest, opens the sheet of bots instead.
        return bool(hit) and (hit == picked() or press(hit))
    elif kind == "holdchip":
        return press(picked(), True)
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
screen()
photograph("00-sign-in")
press(find(lambda n: n["name"].startswith("Sign in") and n.get("clickable") == "true", 30) or find(named("Sign in"), 1))
if not find(named("Chats"), 60):
    photograph("00-sign-in-MISSED", "no Chats tab after signing in")
    sys.exit("sign-in did not reach Chats")
time.sleep(5)
photograph("00-signed-in")

for turn, apk in enumerate(sys.argv[9:], 1):
    version = lambda: sh(f"dumpsys package {package} | grep -m1 versionName").strip()
    before = version()
    answer = subprocess.run(["adb", "install", "-r", apk], capture_output=True, text=True, timeout=180)
    if "Success" not in answer.stdout:
        sys.exit(f"{apk} does not install over {before}: " + (answer.stdout + answer.stderr)[-300:])
    sh(f"monkey -p {package} -c android.intent.category.LAUNCHER 1")
    kept = find(named("Chats"), 60)
    time.sleep(4)
    photograph(f"00-replaced-{turn}" + ("" if kept else "-MISSED"))
    print("REPLACED", before, "->", version(), "still signed in" if kept else "signed out", flush=True)
    if not kept:
        sys.exit("signed out by the new version")

missed = dialog.faults
for shot in shots:
    name = shot["name"]
    sh(f"settings put system font_scale {'1.35' if shot.get('text') == 'large' else FONT}")
    sh(f"cmd locale set-app-locales {package} --user 0 --locales {shot.get('lang', 'en')}")
    failed = ""
    try:
        launch()
        for step in steps(shot):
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
