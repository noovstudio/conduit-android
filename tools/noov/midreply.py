#!/usr/bin/env python3
"""Joins a reply while the bot writes it: opening the chat, tapping its notification, coming
back from the background and losing the connection; then a workstream beside its bot's chat on
a tablet-wide screen, opened halfway and losing the connection. The screen must show the reply
from its first word, go on growing and end as Hermes saved it. Sample data only.
  midreply.py script DEMO.json                             adds the replies to the demo script
  midreply.py OUT_DIR PACKAGE URL USER PASSWORD [WAY...]   tests the app that is installed and signed in"""
import asyncio, html, json, re, subprocess, sys, threading, time
from pathlib import Path

PANEL = ["panel", "lostpanel"]
WAYS = ["open", "notification", "background", "offline", *PANEL]
BOT = "chef"
WORDS = [f"w{n:02}" for n in range(1, 100)]  # Numbered, so a hole or a repeat can't hide.


def title(way):
    return f"Numbers {way}"


if sys.argv[1] == "script":
    path = Path(sys.argv[2])
    script = json.loads(path.read_text())
    script.setdefault("replies", []).extend({"title": title(way), "turns": [
        {"match": f"hello {way}", "steps": [{"content": "Ready."}]},
        {"match": f"count {way}", "steps": [
            {"delay": 1, "content": " ".join(WORDS[:12]), "tool_calls": [{"name": "terminal", "arguments": {"command": "ls"}}]},
            {"delay": 3, "content": " ".join(WORDS[12:])}]}]} for way in WAYS)
    path.write_text(json.dumps(script))
    sys.exit()

import httpx, uiautomator2

import dialog

sys.path.insert(0, "iphone/scripts/app-store")
from seed_demo import Gateway

out, package, url, user, password = sys.argv[1:6]
out = Path(out)
out.mkdir(parents=True, exist_ok=True)
phone = uiautomator2.connect()
loop = asyncio.new_event_loop()
threading.Thread(target=loop.run_forever, daemon=True).start()


def wait_for(work):
    return asyncio.run_coroutine_threadsafe(work, loop).result(180)


def sh(command):
    return subprocess.run(["adb", "shell", command], capture_output=True, text=True, timeout=90).stdout


def nodes():
    for tag in re.findall(r"<node [^>]*>", dialog.screen(phone.dump_hierarchy, sh, package)):
        n = {k: html.unescape(v) for k, v in re.findall(r'([\w-]+)="([^"]*)"', tag)}
        yield n.get("text", ""), n.get("content-desc", ""), n.get("class", ""), list(map(int, re.findall(r"\d+", n["bounds"])))


def find(what, test, seconds=30):
    end = time.time() + seconds
    while time.time() < end:
        for text, label, kind, (left, top, right, bottom) in nodes():
            if test(label or text, kind, top):
                return (left + right) // 2, (top + bottom) // 2
        time.sleep(0.5)
    raise RuntimeError(f"the test could not find {what}")


def tap(what, test):
    x, y = find(what, test)
    sh(f"input tap {x} {y}")


def numbers(text):
    return re.findall(r"\bw\d\d\b", text)


def shown():
    return numbers(" ".join(text for text, *_ in nodes()))


def photograph(name):
    (out / f"{name}.png").write_bytes(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=90).stdout)


def start_app():
    sh(f"monkey -p {package} -c android.intent.category.LAUNCHER 1")


def open_chat(way):
    sh(f"am force-stop {package}")
    start_app()
    tap("the Chats tab", lambda name, kind, top: name.startswith("Chats") and top > 2100)
    tap(title(way), lambda name, kind, top: name.startswith(title(way)) and top < 2100)


def dashboard(method, path, **more):
    with httpx.Client(base_url=url, timeout=30, trust_env=False) as http:
        http.post("/auth/password-login", json={"provider": "basic", "username": user, "password": password}).raise_for_status()
        answer = http.request(method, path, **more)
    if answer.is_error:
        raise RuntimeError(f"{path} answered {answer.status_code}: {answer.text[:200]}")
    return answer.json()


def open_work_panel(way, chat):
    """Files the chat as the bot's workstream and lists it beside the bot's own chat."""
    dashboard("POST", "/api/plugins/conduit_push/workstreams/adopt", params={"conduit_profile": BOT},
              json={"session_id": chat, "title": title(way), "via": "phone"})
    sh(f"am force-stop {package}; wm density 216")  # 800 dp wide: a phone has no room beside a chat.
    time.sleep(3)
    start_app()
    tap("the Bots tab", lambda name, kind, top: name == "Bots" and top > 2100)
    tap("the bot", lambda name, kind, top: name.lower() in (BOT, f"open {BOT}"))
    find("the bot's chat", lambda name, kind, top: kind == "android.widget.EditText")  # A bot's card can say "1 working" too.
    tap("the work line", lambda name, kind, top: re.match(r"Work$|\d+ (working|ready|needs)", name) and top < 400)


def saved(chat, **where):
    rows = dashboard("GET", f"/api/sessions/{chat}/messages", params=where)["messages"]
    return numbers(" ".join(str(row.get("content")) for row in rows if row["role"] == "assistant"))


def join(way, gateway):
    bot = {"profile": BOT} if way in PANEL else {}
    made = wait_for(gateway.rpc("session.create", {"cols": 96, "source": "desktop", **bot}))
    live, stored = made["session_id"], made.get("stored_session_id") or made["session_id"]
    wait_for(gateway.run_turns(live, [{"match": f"hello {way}"}]))
    if way in PANEL:
        def row():
            tap(title(way), lambda name, kind, top: name == title(way))

        open_work_panel(way, stored)
        if way == "lostpanel":
            row()
            time.sleep(5)
        wait_for(gateway.run_turns(live, [{"match": f"count {way}"}], wait=False))
        time.sleep(14)
        if way == "panel":
            row()
        else:
            sh("svc wifi disable; svc data disable")
            time.sleep(10)
            sh("svc wifi enable; svc data enable")
    elif way in ("open", "notification"):
        wait_for(gateway.run_turns(live, [{"match": f"count {way}"}], wait=False))
        time.sleep(14)  # Into the answer, past the saved step.
        if way == "open":
            open_chat(way)
        else:  # What a tapped notification hands to the app.
            sh(f"am force-stop {package}")
            extra = "--es app.conduit.android.push."
            sh(f"am start -n {package}/app.conduit.android.MainActivity {extra}session_id {stored} {extra}type response.ready")
    else:
        open_chat(way)
        tap("the message field", lambda name, kind, top: kind == "android.widget.EditText")
        time.sleep(1)
        phone.send_keys(f"count {way}")
        tap("Send", lambda name, kind, top: name == "Send")
        time.sleep(14)
        sh("input keyevent HOME" if way == "background" else "svc wifi disable; svc data disable")
        time.sleep(10)
        start_app() if way == "background" else sh("svc wifi enable; svc data enable")

    sizes, problems, end = [], [], time.time() + 150
    while time.time() < end:
        words = shown()
        if words and words != WORDS[:len(words)]:
            if not problems:
                photograph(f"{way}-halfway-WRONG")
                missing = sorted(set(WORDS[:int(words[-1][1:])]) - set(words))
                problems.append(f"halfway it showed {words[0]} to {words[-1]}, missing {' '.join(missing) or 'none but repeated'}")
        elif 12 < len(words) < len(WORDS):
            if not sizes:
                photograph(f"{way}-halfway")
            sizes.append(len(words))
        if words[-1:] == WORDS[-1:]:
            break
        time.sleep(1)
    # The work list is read every five seconds, so its Stop can outlast the reply a little.
    end = time.time() + 40
    while working := [name for text, label, *_ in nodes() if re.match(r"Stop$|\d+ working", name := label or text)]:
        if time.time() > end:
            problems.append(f"finished, it still showed {working}")
            break
        time.sleep(1)
    photograph(f"{way}-finished")
    if not problems and (not sizes or sizes[-1] == sizes[0]):
        problems.append(f"the test never saw it grow: {sizes}")
    words, kept = shown(), saved(stored, **bot)
    if kept != WORDS:
        problems.append(f"Hermes itself saved {len(kept)} words")
    if words != kept:
        problems.append(f"finished, it showed {len(words)} words of {len(kept)}: {' '.join(words)}")
    print("MIDREPLY", way, "; ".join(problems) or f"ok: {sizes[0]} to {sizes[-1]} words, then all {len(kept)} as saved", flush=True)
    return not problems


async def sign_in():
    return await Gateway(url, user, password).__aenter__()


sh(f"settings put system font_scale 0.9; cmd locale set-app-locales {package} --user 0 --locales en")
print(sh(f"dumpsys package {package} | grep -m1 versionName").strip(), flush=True)
gateway, failed = wait_for(sign_in()), dialog.faults
for way in sys.argv[6:] or WAYS:
    try:
        ok = join(way, gateway)
    except Exception as error:
        photograph(f"{way}-BROKEN")
        print("MIDREPLY", way, "the test broke:", repr(error)[:300], flush=True)
        ok = False
    if not ok:
        failed.append(way)
sh("wm density reset")
sys.exit("wrong: " + ", ".join(failed) if failed else 0)
