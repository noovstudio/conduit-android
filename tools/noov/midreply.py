#!/usr/bin/env python3
"""Joins a reply while the bot writes it: opening the chat, tapping its notification, coming
back from the background and losing the connection; then a workstream beside its bot's chat on
a tablet-wide screen, opened halfway and losing the connection. The screen must show the reply
from its first word, go on growing and end as Hermes saved it. Then replies that fail, refused by
the model (in Indonesian) and cut off halfway: the screen must say why, and Retry must send once. Then a
failed message with a picture and a file: Retry must send both again, on the model picked there. Then the unread dots
on Bots, and a muted unread chat under All. Then the name on top of another bot's chat. Then the list of what two
bots wait for, until both are answered. Then the projects of two bots under All. Then the sections of
All and of one bot, closed and opened, and what a search finds in closed ones. Then three replies in one chat on a
phone that never picked what notifications show: each line says its own words. Then words selected in a reply: Quote
stands beside Copy. Then the past runs of a bot's scheduled jobs: a tap opens the chat, or says why not. Then
another Kanban board, picked with the lane chips scrolled away: they start over and follow the lanes. Then a turn with three
replies: each has its own head and buttons, its steps above it, and the arrow down covers none of the buttons. Then the Conduit
plugin, put back one version on the sample host and updated from Settings: every restart is named, none reads as a
failure. Sample data only.
  midreply.py script DEMO.json                             adds the replies to the demo script
  midreply.py list                                         prints the ways for steps.py, needs no phone
  midreply.py OUT_DIR PACKAGE URL USER PASSWORD [WAY...]   tests the app that is installed and signed in"""
import asyncio, base64, functools, hashlib, html, json, os, re, sqlite3, struct, subprocess, sys, threading, time, uuid, zlib
from pathlib import Path

PANEL = ["panel", "lostpanel"]
FAILS = ["refused", "cut", "files"]
WAYS = ["open", "notification", "background", "offline", *PANEL, *FAILS, "dots", "titles", "waits", "projects", "quotes", "runs", "lanes", "replies",
        "sections", "notices", "plugin"]  # Add new ones before these three: closed sections and notifications can hide what another way looks for,
# and "plugin" restarts Hermes.
BOT = "chef"
WORDS = [f"w{n:02}" for n in range(1, 100)]  # Numbered, so a hole or a repeat can't hide.
MODEL_WORKS = Path("/tmp/model-works")  # Until it exists, the scripted model fails the FAILS.
MODEL_ASKED = Path("/tmp/model-asked.jsonl")  # What reached the model with the message of "files".
OTHER_MODEL = "hermes-4-70b"
NEWS = {"bread": ("**Bread:** sourdough is [back on the menu](https://example.com/menu).", "Bread: sourdough is back on the menu."),
        "fish": ("The fish arrives at *nine*.", "The fish arrives at nine."),
        "table": ("Table four is booked for six people.", "Table four is booked for six people.")}
WEATHER = "Rain falls on the harbour today.\n\nWind turns north tomorrow.\n\n- Sun on Friday\n- Fog after that\n\n```\nforecast --days 4\n```"
TIDE = "High tide is at nine tonight."
NOTE = "The ferry leaves from pier nine."
CARGO = ["The manifest lists four crates.", "Two crates are still on the quay.", "All four crates are on board now."]
STUB = Path("iphone/scripts/app-store/llm_stub.py")


def title(way):
    return f"Numbers {way}"


if sys.argv[1] == "list":
    print(*WAYS)
    sys.exit()

if sys.argv[1] == "script":
    path = Path(sys.argv[2])
    script = json.loads(path.read_text())
    script.setdefault("replies", []).extend({"title": title(way), "turns": [
        {"match": f"hello {way}", "steps": [{"content": "Ready."}]},
        {"match": f"count {way}", "steps": [
            {"delay": 1, "content": " ".join(WORDS[:12]), "tool_calls": [{"name": "terminal", "arguments": {"command": "ls"}}]},
            {"delay": 3, "content": " ".join(WORDS[12:])}]}]} for way in WAYS if way not in FAILS)
    script["replies"].extend({"title": title(way), "turns": [
        {"match": f"hello {way}", "steps": [{"content": "Ready."}]},
        {"match": f"count {way}", "steps": [{"content": " ".join(WORDS[:20])}]}]} for way in FAILS)
    script["replies"].append({"title": title("asks"), "turns": [{"match": "throw out the old recipes", "steps": [
        {"content": "Removing them now.", "tool_calls": [{"name": "terminal", "arguments": {"command": "rm -rf recipes/old"}}]},
        {"content": "Done."}]}]})
    script["replies"].append({"title": "Kitchen news", "turns": [
        {"match": f"any news about the {about}", "steps": [{"content": said}]} for about, (said, _) in NEWS.items()]})
    script["replies"].append({"title": "Harbour weather", "turns": [{"match": "weather at the harbour", "steps": [{"content": WEATHER}]}]})
    script["replies"].append({"title": "Evening tide", "turns": [{"match": "check the harbour tides", "steps": [{"content": TIDE}]}]})
    # The stub picks a step by how many tool results there are, so two calls at once skip one.
    look = [{"name": "terminal", "arguments": {"command": command}} for command in ("sleep 3", "ls")]
    script["replies"].append({"title": "Cargo", "turns": [
        {"match": "list the piers", "steps": [{"content": "\n\n".join(f"Pier {n} is open." for n in range(1, 31))}]},
        {"match": "check the cargo", "steps": [{"content": said, "tool_calls": look} for said in CARGO[:2] for _ in look] + [{"content": CARGO[2]}]}]})
    path.write_text(json.dumps(script))
    stub = STUB.read_text()
    for before, after in {
        '        calls = tool_calls_of(step)\n': f'''        asked = "" if os.path.exists("{MODEL_WORKS}") else json.dumps(body.get("messages", []))
        if "count files" in json.dumps(body.get("messages", [])) and body.get("tools"):
            with open("{MODEL_ASKED}", "a") as f:
                f.write(json.dumps(body) + "\\n")
        if "count refused" in asked or "count files" in asked:
            self.send_json(503, {{"error": {{"message": "http://10.9.8.7:1234 refused key sk-abc123456789"}}}})
            return
        cut = "count cut" in asked
        if cut:
            step = {{"content": "{' '.join(WORDS[:8])} "}}
        calls = tool_calls_of(step)
''',
        '        final = chunk({}, finish)\n': '        if cut:\n            return\n        final = chunk({}, finish)\n',
        '"context_length": 131072}\n': f'"context_length": 131072}},\n                {{"id": "{OTHER_MODEL}", "object": "model", "owned_by": "conduit-demo", "context_length": 131072}}\n',
    }.items():
        assert stub.count(before) == 1, before
        stub = stub.replace(before, after)
    STUB.write_text(stub)
    sys.exit()

import httpx, uiautomator2

import dialog
from steps import Lap

sys.path.insert(0, "iphone/scripts/app-store")
from seed_demo import Gateway

out, package, url, user, password = sys.argv[1:6]
out = Path(out)
out.mkdir(parents=True, exist_ok=True)
phone = uiautomator2.connect()
loop = asyncio.new_event_loop()
threading.Thread(target=loop.run_forever, daemon=True).start()


LANG = "en"
INDONESIAN = {name: text for file in Path("app/src/main/res/values-in").glob("l10n_*.xml")
              for name, text in re.findall(r'name="(\w+)"[^>]*>"(.*)"</string>', file.read_text())}


def say(english):
    """What the app writes for this in the language it runs in."""
    return INDONESIAN["l_" + hashlib.sha1(english.encode()).hexdigest()[:12]] if LANG == "in" else english


def speak(language):
    global LANG
    LANG = language
    sh(f"cmd locale set-app-locales {package} --user 0 --locales {'id' if language == 'in' else language}")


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


def tap(what, test, hold=False):
    x, y = find(what, test)
    sh(f"input swipe {x} {y} {x} {y} 1200" if hold else f"input tap {x} {y}")


def type_in(text):
    """Sets the text. send_keys pastes it and puts the old clipboard back after a second: a busy app then pastes nothing."""
    phone(focused=True).set_text(text)
    end = time.time() + 10
    while not any(kind.endswith("EditText") and text in value for value, _, kind, _ in nodes()):
        if time.time() > end:
            raise RuntimeError(f"{text!r} never reached the field")
        time.sleep(0.5)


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
    tap("the Chats tab", lambda name, kind, top: name.startswith(say("Chats")) and top > 2100)
    tap(title(way), lambda name, kind, top: name.startswith(title(way)) and top < 2100)


@functools.cache
def signed_in():
    """Signed in once: Hermes refuses an eleventh password within a minute."""
    http = httpx.Client(base_url=url, timeout=30, trust_env=False, limits=httpx.Limits(max_keepalive_connections=0))
    http.post("/auth/password-login", json={"provider": "basic", "username": user, "password": password}).raise_for_status()
    return http


def dashboard(method, path, **more):
    answer = signed_in().request(method, path, **more)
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
    tap("the Bots tab", lambda name, kind, top: name.startswith("Bots") and top > 2100)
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
            sh(f"am start -n {package}/app.conduit.android.MainActivity {extra}session_id {stored} {extra}profile default {extra}type response.ready")
    else:
        open_chat(way)
        tap("the message field", lambda name, kind, top: kind == "android.widget.EditText")
        time.sleep(1)
        type_in(f"count {way}")
        tap("Send", lambda name, kind, top: name == "Send")
        time.sleep(14)
        sh("input keyevent HOME" if way == "background" else "svc wifi disable; svc data disable")
        time.sleep(10)
        start_app() if way == "background" else sh("svc wifi enable; svc data enable")
        time.sleep(2)
        if "mInputShown=true" in sh("dumpsys input_method"):  # Both replies of the turn only fit without the keyboard.
            sh("input keyevent BACK")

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


def fail(way, gateway):
    made = wait_for(gateway.rpc("session.create", {"cols": 96, "source": "desktop"}))
    live, stored = made["session_id"], made.get("stored_session_id") or made["session_id"]
    wait_for(gateway.run_turns(live, [{"match": f"hello {way}"}]))
    MODEL_WORKS.unlink(missing_ok=True)
    problems, begun = [], WORDS[:8] if way == "cut" else []

    def check_card(when):
        find("why the reply failed", lambda name, kind, top: name == say("The model service is having trouble"), 90)
        for words in ("Try again in a few minutes, or switch to another model.", "Retry", "Switch model"):
            find(words, lambda name, kind, top: name == say(words))
        time.sleep(2)
        photograph(f"{way}-{when}")
        screen = " ".join(text + " " + label for text, label, *_ in nodes())
        raw = [word for word in ("10.9.8.7", "refused key", "503", "Provider said", "truncated", "not processed") if word in screen]
        if raw:
            problems.append(f"{when}, it showed the raw error: {raw}")
        if shown() != begun:
            problems.append(f"{when}, it showed {shown()} of the answer, not {begun}")

    # One of them in the language of the phone this ships to.
    speak("in" if way == "refused" else "en")
    open_chat(way)
    tap("the message field", lambda name, kind, top: kind == "android.widget.EditText")
    time.sleep(1)
    type_in(f"count {way}")
    tap("Send", lambda name, kind, top: name == say("Send"))
    check_card("failed")
    open_chat(way)
    check_card("opened-again")
    if LANG == "in":
        sh("settings put system font_scale 1.3")
        open_chat(way)
        check_card("large-text")
        sh("settings put system font_scale 0.9")
        open_chat(way)
        check_card("normal-text-again")
    sh("svc wifi disable; svc data disable")
    time.sleep(15)
    tap("Retry", lambda name, kind, top: name == say("Retry"))
    time.sleep(3)
    photograph(f"{way}-retry-offline")
    sh("svc wifi enable; svc data enable")
    back = time.time()
    MODEL_WORKS.touch()
    if way == "refused":
        time.sleep(25)
    # While Hermes is still out of reach the banner has a Retry of its own, above the card's: it only reconnects.
    print(f"   {way}: {sum(text == say('Retry') for text, *_ in nodes())} Retry on screen {time.time() - back:.0f} s after the network came back", flush=True)
    while any(text == say("Showing a saved copy") for text, *_ in nodes()):
        if time.time() > back + 90:
            raise RuntimeError("the chat was still offline 90 s after the network came back")
        time.sleep(1)
    print(f"   {way}: back online within {time.time() - back:.0f} s", flush=True)
    if way == "refused":
        time.sleep(5)  # The other one is tapped at once, while the chat is still being read again.
    # A retry whose answer got lost leaves the words in the message field instead.
    x, y = find("Retry or Send", lambda name, kind, top: name in (say("Retry"), say("Send")))
    sh(f"input tap {x} {y} & input tap {x} {y} & wait")
    end = time.time() + 60
    while time.time() < end and shown() != WORDS[:20]:
        time.sleep(1)
    time.sleep(5)
    photograph(f"{way}-retried")
    if shown() != WORDS[:20]:
        problems.append(f"retried, it showed {shown()}")
    if any(text == say("Wait for the reply to finish") for text, *_ in nodes()):
        problems.append("retried, it still asked to wait for the reply")
    rows = dashboard("GET", f"/api/sessions/{stored}/messages")["messages"]
    sent = [row for row in rows if row["role"] == "user" and f"count {way}" in str(row.get("content"))]
    if len(sent) != 1 or not any("hello" in str(row.get("content")) for row in rows):
        problems.append(f"Hermes has the message {len(sent)} times: {[(r['role'], str(r.get('content'))[:30]) for r in rows]}")
    print("MIDREPLY", way, "; ".join(problems) or "ok: it said why, and Retry sent the message once", flush=True)
    return not problems


def picture():
    """A small red PNG."""
    part = lambda kind, data: struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    return (b"\x89PNG\r\n\x1a\n" + part(b"IHDR", struct.pack(">IIBBBBB", 200, 200, 8, 2, 0, 0, 0))
            + part(b"IDAT", zlib.compress((b"\0" + b"\xd0\x30\x30" * 200) * 200)) + part(b"IEND", b""))


def files(way, gateway):
    """A failed message with a picture and a file, sent from another device, so this phone has neither at first."""
    home, problems, image = Path(os.environ["DEMO_WORK"]), [], picture()
    subprocess.run([home / "src/.venv/bin/hermes", "config", "set", "model.supports_vision", "true"],
                   env={**os.environ, "HERMES_HOME": str(home / "home")}, check=True, capture_output=True, timeout=90)
    MODEL_WORKS.unlink(missing_ok=True)
    MODEL_ASKED.unlink(missing_ok=True)
    speak("en")
    made = wait_for(gateway.rpc("session.create", {"cols": 96, "source": "desktop"}))
    live, stored = made["session_id"], made.get("stored_session_id") or made["session_id"]
    wait_for(gateway.run_turns(live, [{"match": f"hello {way}"}]))
    wait_for(gateway.rpc("image.attach_bytes", {"session_id": live, "content_base64": base64.b64encode(image).decode(), "filename": "pier.png"}))
    note = wait_for(gateway.rpc("file.attach", {"session_id": live, "path": "", "name": "ferry.txt",
                                                "data_url": "data:text/plain;base64," + base64.b64encode(NOTE.encode()).decode()}))
    print("   the file's place:", note["ref_text"], flush=True)
    wait_for(gateway.run_turns(live, [{"match": f"{note['ref_text']}\n\ncount {way}"}]))

    def asked():
        """(model, has the picture, has the file) of everything the model was asked with this message."""
        seen = []
        for line in MODEL_ASKED.read_text().splitlines() if MODEL_ASKED.exists() else []:
            body = json.loads(line)
            pictures = [base64.b64decode(data) for data in re.findall(r"data:image/png;base64,([A-Za-z0-9+/=]+)", json.dumps(body["messages"]))]
            seen.append((body["model"], image in pictures, NOTE in json.dumps(body["messages"])))
        return seen

    def card(when):
        find("why the reply failed", lambda name, kind, top: name == "The model service is having trouble", 90)
        time.sleep(3)
        photograph(f"{way}-{when}")

    def retry():
        tap("Retry", lambda name, kind, top: name == "Retry")

    def expect_asked(model, when):
        end = time.time() + 60
        while len(asked()) <= before and time.time() < end:
            time.sleep(1)
        new = asked()[before:]
        print(f"   {when}: the model was asked {new}", flush=True)
        if not new or any(one != (model, True, True) for one in new):
            problems.append(f"{when}, the model was asked {new}")

    before = 0
    expect_asked("hermes-4-405b", "1 sent")
    open_chat(way)
    card("1-failed")
    kept, away, before = Path(note["path"]), Path(note["path"] + ".away"), len(asked())
    kept.rename(away)
    retry()
    find("why it can't be retried", lambda name, kind, top: "wasn't found on this phone or in Hermes" in name)
    card("2-file-gone")
    away.rename(kept)
    if len(asked()) != before:
        problems.append("without its file, the message was sent all the same")
    retry()  # Both come from Hermes now.
    expect_asked("hermes-4-405b", "3 retried with the files of Hermes")
    card("3-failed-again")
    before = len(asked())
    tap("Switch model", lambda name, kind, top: name == "Switch model")
    find("the other model", lambda name, kind, top: OTHER_MODEL in name)
    time.sleep(2)
    photograph(f"{way}-4-models")
    tap("the other model", lambda name, kind, top: OTHER_MODEL in name)
    time.sleep(3)
    card("5-model-picked")
    MODEL_WORKS.touch()
    retry()  # And now from this phone.
    expect_asked(OTHER_MODEL, "6 retried on the other model")
    end = time.time() + 60
    while time.time() < end and shown() != WORDS[:20]:
        time.sleep(1)
    time.sleep(5)
    photograph(f"{way}-6-retried")
    if shown() != WORDS[:20]:
        problems.append(f"retried, it showed {shown()}")
    rows = dashboard("GET", f"/api/sessions/{stored}/messages")["messages"]
    sent = [row for row in rows if row["role"] == "user" and f"count {way}" in str(row.get("content"))]
    if len(sent) != 1:
        problems.append(f"Hermes has the message {len(sent)} times: {[(r['role'], str(r.get('content'))[:60]) for r in rows]}")
    print("MIDREPLY", way, "; ".join(problems) or "ok: Retry sent the picture and the file again, on the model picked there", flush=True)
    return not problems


def change(chat, **what):
    """Changes a chat of the bot the way another device does."""
    now = dashboard("GET", f"/api/sessions/{chat}/mutation-snapshot", params={"profile": BOT})
    dashboard("PATCH", f"/api/sessions/{chat}", json={
        **what, "profile": BOT, "request_id": str(uuid.uuid4()),
        "expected_revision": now["runtime_revision"], "expected_generation": now["runtime_generation"]})


def titles(way, gateway):
    """A chat of a bot the dashboard doesn't run as carries its own name, however it is opened."""
    name, problems = "Ferries between Lisbon, Porto and the Azores, every day of the spring", []

    def chat_of_bot():
        made = wait_for(gateway.rpc("session.create", {"cols": 96, "source": "desktop", "profile": BOT}))
        wait_for(gateway.run_turns(made["session_id"], [{"match": f"hello {way}"}]))
        return made.get("stored_session_id") or made["session_id"]

    def on_top():
        words = [(text, label) for text, label, *_ in nodes()]
        backs = [n for n, (_, label) in enumerate(words) if label == "Back"]
        return next((text for text, _ in words[backs[-1] + 1:] if text), "") if backs else ""

    def expect(title, when):
        end = time.time() + 40
        while on_top() != title and time.time() < end:
            time.sleep(0.5)
        time.sleep(4)
        photograph(f"{way}-{when}")
        if on_top() != title:
            problems.append(f"{when}, the top read {on_top()!r}, not {title!r}")

    def list_of(chip):
        sh(f"am force-stop {package}")
        start_app()
        tap("the Chats tab", lambda n, kind, top: n.startswith("Chats") and top > 2100)
        tap(chip, lambda n, kind, top: n.lower().startswith(chip) and top < 300)
        time.sleep(4)

    def tap_chat():
        tap("the chat", lambda n, kind, top: n.startswith(name[:20]) and 300 < top < 2100)

    def notification(chat):
        sh(f"am force-stop {package}")
        extra = "--es app.conduit.android.push."
        sh(f"am start -n {package}/app.conduit.android.MainActivity {extra}session_id {chat} {extra}profile {BOT} {extra}type response.ready")

    chat = chat_of_bot()
    change(chat, title=name)
    list_of("all")
    tap_chat()
    expect(name, "1-from-all")
    list_of(BOT)
    tap_chat()
    expect(name, "2-from-the-bot")
    list_of("all")
    tap("Search", lambda n, kind, top: n == "Search")
    tap("the search field", lambda n, kind, top: kind == "android.widget.EditText")
    time.sleep(1)
    type_in(f"hello {way}")
    time.sleep(3)
    tap_chat()
    expect(name, "3-from-search")
    notification(chat)
    expect(name, "4-from-a-notification")
    change(chat, title="Ferry plan")
    expect("Ferry plan", "5-renamed-while-open")

    home = Path(os.environ["DEMO_WORK"])
    subprocess.run([home / "src/.venv/bin/hermes", "-p", BOT, "config", "set", "auxiliary.title_generation.enabled", "false"],
                   env={**os.environ, "HERMES_HOME": str(home / "home")}, check=True, capture_output=True, timeout=90)
    chat = chat_of_bot()
    given = dashboard("GET", f"/api/sessions/{chat}", params={"profile": BOT}).get("title")
    notification(chat)
    expect(given or f"hello {way}", "6-without-a-title")
    print("NOTE the chat without a title:", f"Hermes named it {given!r} after all" if given else "Hermes has no title for it", flush=True)
    print("MIDREPLY", way, "; ".join(problems) or "ok: every way in showed the chat's own name", flush=True)
    return not problems


def waits(way, gateway):
    """Chats > Filter > Needs you lists what every bot waits for and nothing else, until it is answered."""
    home, problems = Path(os.environ["DEMO_WORK"]), []
    sh("wm density reset")
    for key, value in (("mode", "manual"), ("timeout", "7200")):  # The bot was copied before the demo asked for approval.
        subprocess.run([home / "src/.venv/bin/hermes", "-p", BOT, "config", "set", f"approvals.{key}", value],
                       env={**os.environ, "HERMES_HOME": str(home / "home")}, check=True, capture_output=True, timeout=90)

    def chat_of_bot(name, **what):
        made = wait_for(gateway.rpc("session.create", {"cols": 96, "source": "desktop", "profile": BOT}))
        wait_for(gateway.run_turns(made["session_id"], [{"match": f"hello {way}"}]))
        change(made.get("stored_session_id") or made["session_id"], title=name, **what)
        return made["session_id"]

    chat_of_bot("Bread times", unread=True)
    asks = chat_of_bot("Sort the recipes")
    wait_for(gateway.run_turns(asks, [{"match": "throw out the old recipes"}], wait=False))
    time.sleep(8)

    def all_chats():
        sh(f"am force-stop {package}")
        start_app()
        tap("the Chats tab", lambda n, kind, top: n.startswith(say("Chats")) and top > 2100)
        tap("All", lambda n, kind, top: n.lower().startswith(say("All").lower()) and top < 300)
        time.sleep(8)

    def needs_you(count, when):
        tap("the filter", lambda n, kind, top: n == say("Filter chats"))
        tap("Needs you", lambda n, kind, top: n == say("Needs you") and top > 250)
        time.sleep(3)
        photograph(f"{way}-{when}")
        line = say("%s waiting") % count if count else say("Nothing needs you")
        find(f"{line!r}", lambda n, kind, top: n == line and top > 300)
        rows = [text for text, *_ in nodes() if f" · {say('Approval needed')}" in text]
        print(f"   {when}: {rows}", flush=True)
        if len(rows) != count:
            problems.append(f"{when}, it listed {rows}, not {count}")
        if any(text == "Unread chats" for text, *_ in nodes()):
            problems.append(f"{when}, it listed unread chats")

    def answer(bot):
        tap(bot, lambda n, kind, top: f"{bot} · approval needed" in n.lower())
        tap("Once", lambda n, kind, top: n == "Once")
        find("the answer", lambda n, kind, top: n.startswith("Done."))
        sh("input keyevent BACK")
        time.sleep(22)  # The list is read every 20 seconds.
        photograph(f"{way}-back-from-{bot}")

    speak("in")
    all_chats()
    needs_you(2, "1-two-bots-id")
    speak("en")
    all_chats()
    needs_you(2, "2-two-bots")
    answer(BOT)
    needs_you(1, "3-one-answered")
    answer("hermes")
    needs_you(0, "4-none")
    print("MIDREPLY", way, "; ".join(problems) or "ok: it listed both bots, and each left once answered", flush=True)
    return not problems


def projects(way, gateway):
    """Under All, Projects lists both bots' projects with their bots, and two of one name open their own chats."""
    problems, mine, theirs, both = [], "/tmp/hermes/garden", f"/tmp/{BOT}/garden", "/tmp/trip"
    for name, folder, profile in (("Garden", mine, "default"), ("Garden", theirs, BOT), ("Trip", both, "default"), ("Trip", both, BOT)):
        Path(folder).mkdir(parents=True, exist_ok=True)
        wait_for(gateway.rpc("projects.create", {"name": name, "folders": [folder], "primary_path": folder, "profile": profile}))
    made = wait_for(gateway.rpc("session.create", {"cols": 96, "source": "desktop", "profile": BOT, "cwd": theirs}))
    wait_for(gateway.run_turns(made["session_id"], [{"match": f"hello {way}"}]))
    change(made.get("stored_session_id") or made["session_id"], title="Tomato plan")

    def list_of(chip, when, folders):
        sh(f"am force-stop {package}")
        start_app()
        tap("the Chats tab", lambda n, kind, top: n.startswith(say("Chats")) and top > 2100)
        tap(chip, lambda n, kind, top: n.lower().startswith(say(chip).lower()) and top < 300)
        time.sleep(4)
        tap("More", lambda n, kind, top: n == say("More") and top < 600)
        time.sleep(1)
        # The menu hangs on the right; the chats list can have a heading of that name on the left.
        x, y = next(((l + r) // 2, (t + b) // 2) for text, _, _, (l, t, r, b) in nodes() if text == say("Projects") and l > 300)
        sh(f"input tap {x} {y}")
        find("the list", lambda n, kind, top: n == say("Sort Projects"))
        time.sleep(5)
        photograph(f"{way}-{when}")
        listed = sorted(text for text, *_ in nodes() if text.startswith("/tmp/"))
        print(f"   {when}: {[text for text, *_ in nodes() if text]}", flush=True)
        if listed != sorted(folders):
            problems.append(f"{when}, it listed {listed}, not {sorted(folders)}")

    speak("in")
    list_of("All", "1-all-id", [mine, theirs, both])
    speak("en")
    list_of("All", "2-all", [mine, theirs, both])
    for when, folder, has in (("3-garden-of-the-bot", theirs, True), ("4-garden-of-hermes", mine, False)):
        if any(text == folder for text, *_ in nodes()):
            tap(folder, lambda n, kind, top: n == folder)
            time.sleep(5)
            photograph(f"{way}-{when}")
            if any(text == "Tomato plan" for text, *_ in nodes()) != has:
                problems.append(f"{when}, the bot's chat was {'missing' if has else 'there'}")
            sh("input keyevent BACK")
            time.sleep(2)
    list_of(BOT, "5-one-bot", [theirs, both])
    list_of("All", "6-all-again", [mine, theirs, both])
    print("MIDREPLY", way, "; ".join(problems) or "ok: All listed both bots' projects, one bot only its own", flush=True)
    return not problems


def sections(way, gateway):
    """A tap closes and opens a section, a relaunch keeps it, and a search looks inside closed ones, under All and in one bot.
    A chat opened from its notification opens its own section alone."""
    problems, chats, store = [], {}, Path(os.environ["DEMO_WORK"], "home/profiles", BOT, "state.db")
    for name, days, pinned in (("Sourdough starter", 0, True), ("Lemon tart", 1, False), ("Soup stock", 3, False), ("Soup spoons", 5, False), ("Pickled onions", 20, False)):
        made = wait_for(gateway.rpc("session.create", {"cols": 96, "source": "desktop", "profile": BOT}))
        chat = made.get("stored_session_id") or made["session_id"]
        wait_for(gateway.run_turns(made["session_id"], [{"match": f"hello {way}"}]))
        change(chat, title=name, pinned=pinned, unread=pinned)
        chats[name] = chat
        if name == "Soup spoons":  # Filed the way another device does.
            dashboard("PUT", "/api/plugins/conduit_push/conduit-prefs", json={  # The main profile's copy: the one the app reads for every bot.
                "installation_id": str(uuid.uuid4()), "device": "Tablet",
                "changes": {"chats.categories": {"order": ["Cutlery"], "chats": {BOT: {chat: "Cutlery"}}}}})
        time.sleep(2)
        db = sqlite3.connect(store, timeout=30)  # Hermes has no way to make a chat of last week.
        with db:
            db.execute("UPDATE sessions SET started_at = started_at - :ago, last_activity_at = last_activity_at - :ago WHERE id = :chat", {"ago": days * 86400, "chat": chat})
            db.execute("UPDATE messages SET timestamp = timestamp - :ago WHERE session_id = :chat", {"ago": days * 86400, "chat": chat})
        db.close()

    def list_of(chip):
        sh(f"am force-stop {package}")
        start_app()
        tap("the Chats tab", lambda n, kind, top: n.startswith(say("Chats")) and top > 2100)
        tap(chip, lambda n, kind, top: n.lower().startswith(say(chip).lower()) and top < 300)
        time.sleep(8)

    def toggle(*titles):
        for title in titles:
            tap(title, lambda n, kind, top: n == say(title) and top > 420)
            time.sleep(1)

    def expect(when, here=(), gone=(), closed=()):
        time.sleep(2)
        photograph(f"{way}-{when}")
        words = [text for text, *_ in nodes() if text]
        print(f"   {when}: {words}", flush=True)
        wrong = [f"no {name!r}" for name in here if name not in words] + [f"{name!r} still there" for name in gone if name in words]
        for title in map(say, closed):
            if title not in words or not words[words.index(title) + 1].isdigit():
                wrong.append(f"no count beside {title!r}")
        if wrong:
            problems.append(f"{when}: {', '.join(wrong)}")

    def notified(name):
        """Taps the chat's notification, then goes back to the list."""
        extra = "--es app.conduit.android.push."
        sh(f"am start -n {package}/app.conduit.android.MainActivity {extra}session_id {chats[name]} {extra}profile {BOT} {extra}type response.ready")
        find("the chat's message field", lambda n, kind, top: kind == "android.widget.EditText")
        find(f"the title {name}", lambda n, kind, top: n.startswith(name) and top < 300)
        time.sleep(3)
        tap("Back", lambda n, kind, top: n == "Back")
        tap("the Chats tab", lambda n, kind, top: n.startswith(say("Chats")) and top > 2100)
        time.sleep(6)

    days = ["Pinned", "Today", "Yesterday", "Last 7 days", "Older"]
    list_of("All")
    expect("1-open", ["Sourdough starter"])
    toggle("Today")
    expect("2-today-closed", ["Sourdough starter", "Lemon tart"], ["Soup stock", "Pickled onions"], days)
    toggle("Pinned", "Yesterday", "Older")
    expect("3-only-older-open", ["Pickled onions"], ["Sourdough starter", "Lemon tart", "Soup stock"], days)
    list_of("All")
    expect("4-after-a-relaunch", ["Pickled onions"], ["Sourdough starter", "Lemon tart", "Soup stock"], days)
    speak("in")
    list_of("All")
    expect("5-indonesian", ["Pickled onions"], ["Sourdough starter", "Lemon tart", "Soup stock"], days)
    speak("en")
    list_of(BOT)
    expect("6-one-bot", ["Pickled onions"], ["Sourdough starter", "Lemon tart", "Soup stock"], [day for day in days if day != "Today"])  # Its only chat of today is pinned.
    toggle("Cutlery")
    shut = [day for day in days if day != "Today"] + ["Cutlery"]
    hidden = ["Sourdough starter", "Lemon tart", "Soup stock", "Soup spoons"]
    expect("7-one-bot-category-closed", ["Pickled onions"], hidden, shut)
    tap("Search", lambda n, kind, top: n == "Search")
    tap("the search field", lambda n, kind, top: kind == "android.widget.EditText")
    time.sleep(1)
    type_in("Sou")
    expect("8-one-bot-search", ["Sourdough starter", "Soup stock", "Soup spoons"], ["Pickled onions"])
    tap("Search", lambda n, kind, top: n == "Search")
    expect("9-one-bot-search-over", ["Pickled onions"], hidden, shut)
    tap("the filter", lambda n, kind, top: n == "Filter chats")
    tap("Unread", lambda n, kind, top: n == "Unread" and top > 250)
    expect("10-one-bot-unread", ["Sourdough starter"], ["Pickled onions"])
    list_of("All")
    tap("Search", lambda n, kind, top: n == "Search")
    tap("the search field", lambda n, kind, top: kind == "android.widget.EditText")
    time.sleep(1)
    type_in("Soup")
    expect("11-search", ["Soup stock", "Soup spoons"])
    list_of("All")
    toggle("Older", "Yesterday", "Today", "Pinned")
    expect("12-open-again", ["Sourdough starter"])
    toggle("Today", "Yesterday")  # The two below are closed by now.
    expect("13-before-its-notification", ["Sourdough starter"], ["Lemon tart", "Soup stock", "Pickled onions"], days[1:])
    sh(f"am force-stop {package}")
    notified("Lemon tart")
    expect("14-after-its-notification", ["Sourdough starter", "Lemon tart"], ["Soup stock", "Pickled onions"], ["Today", "Last 7 days", "Older"])
    list_of(BOT)  # Its category is still closed from above.
    expect("15-one-bot-before-its-notification", [], ["Soup spoons", "Soup stock", "Pickled onions"], ["Cutlery", "Last 7 days", "Older"])
    sh("input keyevent HOME")
    notified("Soup spoons")
    expect("16-one-bot-after-its-notification", ["Soup spoons"], ["Soup stock", "Pickled onions"], ["Last 7 days", "Older"])
    print("MIDREPLY", way, "; ".join(problems) or "ok: the sections closed, stayed closed, opened, and a search looked inside", flush=True)
    return not problems


def dots(way, gateway):
    """A reply in the bot's own chat puts a dot on its face and the tab, until it is read here or elsewhere."""
    chat = json.loads(Path(os.environ["DEMO_WORK"], "bot-chats.json").read_text())[BOT]
    problems = []

    def bot(name, kind, top):
        return name.lower() in (BOT, f"open {BOT}") and top < 2100

    replies = 0

    def reply():
        nonlocal replies
        replies += 1
        live = wait_for(gateway.resume_bot_chat(BOT, chat))
        wait_for(gateway.run_turns(live, [{"match": f"hello {way}"}]))
        note("just replied")

    def note(when):
        """What Hermes and the app know at this point, to tell them apart when a dot is wrong."""
        where = {"params": {"profile": BOT}}
        rows = dashboard("GET", f"/api/sessions/{chat}/messages", **where)["messages"]
        kept = dashboard("GET", f"/api/sessions/{chat}", **where)
        bots = wait_for(gateway.rpc("profiles.list"))["profiles"]
        listed = next(b for b in bots if b["name"] == BOT).get("canonical_session") or {}
        shown_at = dashboard("POST", "/api/plugins/conduit_push/sessions/last-visible",
                             params={"profile": BOT, "conduit_profile": BOT}, json={"ids": [chat]})
        print("NOTE", when, f"now={time.time():.1f} rows={len(rows)} newest={[(r['role'], r.get('timestamp')) for r in rows[-2:]]}",
              f"roster={listed.get('last_active')} id={listed.get('id')} resolved={listed.get('resolved_id')} chat={chat}",
              f"detail={kept.get('last_active')} activity={kept.get('last_activity_at')} read={kept.get('last_read_at')}",
              f"last-visible={shown_at.get('sessions')}", flush=True)
        print("   the app's dot:", tab_dot(), flush=True)

    def tab_dot():
        """None while the tab bar is not on screen. A tab with a dot still holds the plain word too."""
        names = [label or text for text, label, _, box in nodes() if box[1] > 2100]
        return "Bots, New" in names if any(name.startswith("Bots") for name in names) else None

    def expect(dot, when):
        end = time.time() + 75
        while tab_dot() is not dot and time.time() < end:
            time.sleep(0.5)
        time.sleep(6)  # Hermes was asked again meanwhile: a dot that only this phone hid is back.
        photograph(f"{way}-{when}")
        note(when)
        if tab_dot() is not dot:
            problems.append(f"{when}, the Bots tab had {'no' if dot else 'a'} dot")

    def read_here():
        tap("the bot", bot)
        find("its chat", lambda name, kind, top: kind == "android.widget.EditText")
        time.sleep(4)
        end = time.time() + 60  # Until the newest reply shows: what nobody saw stays unread.
        while (seen := " ".join(text for text, *_ in nodes()).count("Ready.")) < replies:
            if time.time() > end:
                raise RuntimeError(f"the chat showed {seen} of {replies} replies")
            time.sleep(0.5)
        print(f"   the chat showed its {replies} replies {time.time() - end + 64:.0f} s after it opened", flush=True)
        sh("input keyevent BACK")

    def mark_read_elsewhere():
        change(chat, unread=False)

    def mute(session, profile):
        dashboard("PUT", "/api/plugins/conduit_push/notifications/muted-chats", params={"conduit_profile": profile},
                  json={"session_ids": [session], "mute_s": None})

    sh(f"am force-stop {package}")
    start_app()
    tap("the Bots tab", lambda name, kind, top: name.startswith("Bots") and top > 2100)
    read_here()
    expect(False, "1-all-read")
    reply()
    expect(True, "2-new-reply")
    read_here()
    expect(False, "3-read-here")
    reply()
    expect(True, "4-another-reply")
    read_here()
    expect(False, "4b-read-here-again")
    reply()
    expect(True, "4c-third-reply")
    mark_read_elsewhere()
    expect(False, "5-read-elsewhere")
    if not problems:  # An app without dots has no such item either.
        tap("the bot", bot, hold=True)
        tap("Mark as Unread", lambda name, kind, top: name == "Mark as Unread")
        expect(True, "6-marked-unread")
        mute(chat, BOT)
        read_here()
        expect(False, "7-muted-read")
        reply()
        expect(True, "8-muted-new-reply")

    # Chats > All: an unread dot and a muted bell on one row.
    made = wait_for(gateway.rpc("session.create", {"cols": 96, "source": "desktop"}))
    wait_for(gateway.run_turns(made["session_id"], [{"match": f"hello {way}"}]))
    mute(made.get("stored_session_id") or made["session_id"], "default")
    sh(f"am force-stop {package}")
    start_app()
    tap("the Chats tab", lambda name, kind, top: name.startswith("Chats") and top > 2100)
    tap("All", lambda name, kind, top: name == "All" and top < 300)
    row = lambda name, kind, top: name.startswith(title(way)) and 300 < top < 2100
    time.sleep(4)
    tap("the chat", row, hold=True)
    tap("Mark as Unread", lambda name, kind, top: name == "Mark as Unread")
    try:
        find("the bell", lambda name, kind, top: name == "Muted" or name.endswith(", Muted"), 20)
    except RuntimeError as error:
        print("MIDREPLY", way, "look at the bell in the picture:", error, flush=True)
    time.sleep(2)
    photograph(f"{way}-9-all-chats")
    tap("the chat", row, hold=True)
    find("Mark as Read", lambda name, kind, top: name == "Mark as Read")
    print("MIDREPLY", way, "; ".join(problems) or "ok: the dots came and went", flush=True)
    return not problems


def notices(way, gateway):
    """Three replies in one chat while the app is away, on a phone where nobody picked what notifications show."""
    sh(f"pm grant {package} android.permission.POST_NOTIFICATIONS; am force-stop {package}")
    start_app()
    tap("the Settings tab", lambda name, kind, top: name.startswith("Settings") and top > 2100)
    row = lambda name, kind, top: name.startswith("Notifications") and 300 < top < 2050
    for _ in range(8):
        try:
            x, y = find("Notifications", row, 3)
            break
        except RuntimeError:
            sh("input swipe 540 1800 540 1100 300")
    sh(f"input tap {x} {y}")
    find("its page", lambda name, kind, top: name == "Push transport")
    if not any("Enabled" in (label or text) for text, label, *_ in nodes()):
        tap("the switch", row)
    find("notifications turned on", lambda name, kind, top: "Enabled" in name)
    photograph(f"{way}-1-settings")
    sh("input keyevent HOME")
    made = wait_for(gateway.rpc("session.create", {"cols": 96, "source": "desktop", "profile": BOT}))
    for about in NEWS:
        wait_for(gateway.run_turns(made["session_id"], [{"match": f"any news about the {about}"}]))
        time.sleep(25)  # One sweep each, as when the replies come minutes apart.
    sh("cmd statusbar expand-notifications")
    end = time.time() + 330  # The slowest sweep off screen is five minutes.
    while True:
        screen = list(nodes())
        seen = " | ".join(text for text, *_ in screen if text)
        missing = [words for _, words in NEWS.values() if words not in seen]
        if not missing or time.time() > end:
            break
        # Folded, a chat shows its newest line only: open the app's group, then the chat in it.
        chat = next((box[1] for text, _, _, box in screen if text.startswith("Kitchen news")), None)
        folds = [box for _, label, _, box in screen if label == "Expand" and chat is not None and abs(box[1] - chat) < 200]
        if folds:
            left, top, right, bottom = min(folds, key=lambda box: abs(box[1] - chat))
            sh(f"input tap {(left + right) // 2} {(top + bottom) // 2}")
        time.sleep(3)
    photograph(f"{way}-2-shade")
    sh("cmd statusbar collapse")
    print("MIDREPLY", way, f"not in the notification: {missing}; it read: {seen[:600]}" if missing else "ok: each line said its own words", flush=True)
    return not missing


def quotes(way, gateway):
    """Words selected in a reply wait over the composer as chips, add up, outlast leaving the chat and are sent; your own
    message's go in the draft. Quote stands right after Copy, alone on screen, and takes only the selected words."""
    problems = []
    sh("wm density reset")
    made = wait_for(gateway.rpc("session.create", {"cols": 96, "source": "desktop"}))
    wait_for(gateway.run_turns(made["session_id"], [{"match": "weather at the harbour"}]))
    chat = made.get("stored_session_id") or made["session_id"]
    opens = f"am start -n {package}/app.conduit.android.MainActivity --es app.conduit.android.push.session_id {chat} --es app.conduit.android.push.profile default --es app.conduit.android.push.type response.ready"
    sh(f"am force-stop {package}; {opens}")

    def box(words):
        find(repr(words), lambda name, kind, top: words in name and kind != "android.widget.EditText")
        screen = list(nodes())
        field = min((b[1] for _, _, kind, b in screen if kind == "android.widget.EditText"), default=9999)
        # A chip over the composer repeats the words.
        boxes = [b for text, label, kind, b in screen if words in (text or label) and kind != "android.widget.EditText" and b[1] < field - 250]
        return min(boxes, key=lambda b: (b[2] - b[0]) * (b[3] - b[1]))

    def draft():
        return next((text for text, _, kind, _ in nodes() if kind == "android.widget.EditText"), "")

    def select(first, last, when):
        left, top, _, bottom = box(first)
        sh(f"input motionevent DOWN {left + 40} {(top + bottom) // 2}")
        time.sleep(1.2)
        if last:
            _, top, right, bottom = box(last)
            for x in (right - 60, right - 10):
                sh(f"input motionevent MOVE {x} {(top + bottom) // 2}")
            sh(f"input motionevent UP {right - 10} {(top + bottom) // 2}")
        else:
            sh(f"input motionevent UP {left + 40} {(top + bottom) // 2}")
        time.sleep(2)
        photograph(f"{way}-{when}")
        # The menu's own words; an icon that copies has a description, not a text.
        menu = [(b[0], b[1], text) for text, _, _, b in nodes() if text in map(say, ("Copy", "Quote", "Select all"))]
        print(f"   {when}: {menu}", flush=True)
        quotes_seen = [item for item in menu if item[2] == say("Quote")]
        row = [text for _, y, text in sorted(menu) if quotes_seen and abs(y - quotes_seen[0][1]) < 20]
        if len(quotes_seen) != 1:
            problems.append(f"{when}, Quote was on screen {len(quotes_seen)} times")
        elif row[:2] != [say("Copy"), say("Quote")]:
            problems.append(f"{when}, the menu read {row}")
        return quotes_seen

    def close_keyboard():
        if "mInputShown=true" in sh("dumpsys input_method"):  # Without a keyboard, Back leaves the chat.
            sh("input keyevent BACK")
            time.sleep(1)

    def check(when, chips, words):
        """The chips over the composer, one unnumbered or several numbered, and the draft under them."""
        time.sleep(2)
        photograph(f"{way}-{when}")
        screen = list(nodes())
        numbered = [label for _, label, _, _ in screen if re.match(say("Quote %s: %s") % (r"\d+", ""), label)]
        want = [say("Quote %s: %s") % (n, chip) for n, chip in enumerate(chips, 1)] if len(chips) > 1 else []
        single = any(label == say("Remove quoted reply") for _, label, _, _ in screen)
        if numbered != want or single != (len(chips) == 1) or (single and not any(text == chips[0] for text, *_ in screen)):
            problems.append(f"{when}, the chips were {numbered or single}, not {chips}")
        # An empty field can answer with its placeholder.
        if draft().strip() != words if words else "Which day" in draft():
            problems.append(f"{when}, the draft was {draft()!r}, not {words!r}")

    def quote(first, last, when, chips, words):
        if select(first, last, when):
            tap("Quote", lambda name, kind, top: name == say("Quote"))
            check(f"{when}-quoted", chips, words)
        close_keyboard()

    time.sleep(6)
    lines = ["Rain falls on the harbour today.", "Wind turns north tomorrow.", "Sun on Friday"]
    words = "Which day is best?"
    quote("weather at the", None, "1-sent-message", [], "> weather")
    tap("the composer", lambda name, kind, top: kind == "android.widget.EditText")
    time.sleep(1)
    type_in(words)
    close_keyboard()
    quote("Rain falls", None, "2-word", ["Rain"], words)
    quote("Rain falls", "Sun on Friday", "3-paragraphs-and-list", ["Rain", " ".join(lines)], words)
    select("forecast --days", None, "4-code")
    tap("the first quote's X", lambda name, kind, top: name == say("Remove quote %s") % 1)
    check("5-removed", [" ".join(lines)], words)
    close_keyboard()
    quote("Rain falls", None, "6-again", [" ".join(lines), "Rain"], words)
    sh("input keyevent BACK")
    find("the chat list", lambda name, kind, top: name.startswith(say("Chats")) and top > 2100)
    sh(opens)
    find("the chat again", lambda name, kind, top: kind == "android.widget.EditText")
    check("7-left-and-back", [" ".join(lines), "Rain"], words)
    tap("Send", lambda name, kind, top: name == say("Send"))
    time.sleep(8)
    check("8-sent", [], "")
    expected = "[Replying to parts of earlier messages]\n1. > " + "\n   > ".join(lines) + f"\n\n2. > Rain\n\n{words}"
    sent = [str(row.get("content")) for row in dashboard("GET", f"/api/sessions/{chat}/messages")["messages"] if row["role"] == "user"][-1]
    if not sent.startswith(expected):
        problems.append(f"Hermes got {sent!r}, not {expected!r}")
    screen = list(nodes())
    if any("Replying to parts" in text + label for text, label, *_ in screen) or not any(say("Quote %s") % 2 in text + label for text, label, *_ in screen):
        problems.append("the sent message didn't show its quotes as cards")
    print("MIDREPLY", way, "; ".join(problems) or "ok: selected words waited as chips, outlasted leaving the chat and were sent; Quote stood beside Copy", flush=True)
    return not problems


def replies(way, gateway):
    """Three replies of one turn, written while the chat is open and read again; then the arrow at several places near the end."""
    problems, buttons = [], [say(name) for name in ("React to this response", "Copy response", "Read response aloud", "More")]
    made = wait_for(gateway.rpc("session.create", {"cols": 96, "source": "desktop"}))
    wait_for(gateway.run_turns(made["session_id"], [{"match": "list the piers"}]))
    chat = made.get("stored_session_id") or made["session_id"]
    opens = f"am start -n {package}/app.conduit.android.MainActivity --es app.conduit.android.push.session_id {chat} --es app.conduit.android.push.profile default --es app.conduit.android.push.type response.ready"

    def check(when, timed):
        find("the last reply", lambda name, kind, top: CARGO[2] in name, 60)
        time.sleep(4)
        photograph(f"{way}-{when}")
        seen = []
        for text, label, _, (_, top, *_) in nodes():
            said = f"{text} {label}"
            kind = next((str(n) for n, words in enumerate(CARGO) if words in said), None) or ("steps" if re.search(r"\b2 steps", said) else
                "copy" if label == buttons[1] else "time" if re.fullmatch(r"\d{1,2}:\d\d(\s?[AP]M)?", text.replace("\u202f", " ")) else None)
            if kind:
                seen.append((top, kind, said.strip()))
        seen.sort()
        print(f"   {when}: {seen}", flush=True)
        order = [kind for _, kind, _ in seen]
        order = order[order.index("0"):] if "0" in order else order
        if order != ["0", "copy", "steps", "time", "1", "copy", "steps", "time", "2", "copy"]:
            problems.append(f"{when}, the screen read {order}")
        if timed and not all(re.search(r"2 steps · \d+s", said) for _, kind, said in seen if kind == "steps"):
            problems.append(f"{when}, a run of steps did not say how long it took")

    sh(f"am force-stop {package}; {opens}")
    find("the chat", lambda name, kind, top: "Pier 30 is open." in name, 60)
    wait_for(gateway.run_turns(made["session_id"], [{"match": "check the cargo"}]))
    check("1-written", True)
    sh(f"am force-stop {package}; {opens}")
    check("2-opened-again", False)

    width, arrows = int(re.findall(r"(\d+)x\d+", sh("wm size"))[-1]), 0
    for step in range(1, 7):
        # Within 40 dp of the end the chat goes back to it, so the first one goes past that.
        sh(f"input swipe 300 1000 300 {1300 if step == 1 else 1110} 600")
        time.sleep(1.5)
        photograph(f"{way}-3-up-{step}")
        screen = list(nodes())
        arrow = next((b for _, label, _, b in screen if label == say("Jump to bottom")), None)
        if not arrow:
            continue
        arrows += 1
        if abs((arrow[0] + arrow[2]) / 2 - width / 2) > 12:
            problems.append(f"{step} up, the arrow was at {arrow}, not in the middle")
        covered = [(label, b) for _, label, _, b in screen if label in buttons and b[0] < arrow[2] and b[2] > arrow[0] and b[1] < arrow[3] and b[3] > arrow[1]]
        if covered:
            problems.append(f"{step} up, the arrow {arrow} covered {covered}")
    if not arrows:
        problems.append("the arrow never came")
    else:
        tap("the arrow", lambda name, kind, top: name == say("Jump to bottom"))
        time.sleep(3)
        photograph(f"{way}-4-down-again")
        screen = list(nodes())
        if any(label == say("Jump to bottom") for _, label, *_ in screen) or not any(CARGO[2] in text for text, *_ in screen):
            problems.append("the arrow did not lead to the end")
    print("MIDREPLY", way, "; ".join(problems) or f"ok: three replies with their own heads, steps and buttons; the arrow stood clear of the buttons {arrows} times", flush=True)
    return not problems


def runs(way, gateway):
    """Under All, a past run of another bot's job opens its chat; a script's shows its output; a deleted one says so."""
    work, problems = Path(os.environ["DEMO_WORK"]), []
    home = work / "home/profiles" / BOT
    (home / "scripts").mkdir(exist_ok=True)
    (home / "scripts/tide.sh").write_text("for hour in $(seq 1 12); do echo \"Hour $hour: the water stands at $hour feet.\"; done\necho 'End of the tide table.'\n")
    for job in (["Check the harbour tides", "--name", "Tide check"], ["--name", "Tide table", "--no-agent", "--script", "tide.sh"]):
        made = subprocess.run([work / "src/.venv/bin/hermes", "-p", BOT, "cron", "create", "every 12h", *job],
                              env={**os.environ, "HERMES_HOME": str(work / "home")}, capture_output=True, text=True, timeout=90)
        if made.returncode:
            raise RuntimeError(f"no job: {made.stdout[-200:]} {made.stderr[-200:]}")
    where, ran = {"params": {"profile": BOT}}, {}
    for job in dashboard("GET", "/api/cron/jobs", **where):
        if job["name"].startswith("Tide"):
            dashboard("POST", f"/api/cron/jobs/{job['id']}/trigger", timeout=180, **where)
            ran[job["name"]] = dashboard("GET", f"/api/cron/jobs/{job['id']}/runs", **where)["runs"][0]
    print("   ran:", {name: [run.get(key) for key in ("id", "source", "title", "preview")] for name, run in ran.items()}, flush=True)

    def history(job):
        """Opens the job's sheet down at its run history, and answers where its run is."""
        sh(f"am force-stop {package}")
        start_app()
        tap("the Chats tab", lambda n, kind, top: n.startswith(say("Chats")) and top > 2100)
        tap(BOT, lambda n, kind, top: n.lower().startswith(BOT) and top < 300)
        time.sleep(4)
        tap("All", lambda n, kind, top: n.lower().startswith(say("All").lower()) and top < 300)
        time.sleep(3)
        tap("the Tasks tab", lambda n, kind, top: n.startswith(say("Tasks")) and top > 2100)
        tap("Scheduled Jobs", lambda n, kind, top: n.startswith(say("Scheduled Jobs")) and top < 800)
        tap(job, lambda n, kind, top: n == job)
        find("the sheet", lambda n, kind, top: n == say("Scheduled job"))
        time.sleep(3)
        sh("input swipe 540 1900 540 700 400")
        time.sleep(2)
        _, heading = find("its history", lambda n, kind, top: n == say("Run history"))
        name = " ".join((ran[job].get("title") or ran[job].get("preview") or ran[job]["id"]).split())[:20]
        return find("its run", lambda n, kind, top: " ".join(n.split()).startswith(name) and top > heading)

    def tap_run(job, when, words, leaves=False, first=lambda: None):
        x, y = history(job)
        photograph(f"{way}-{when}-history")
        first()
        sh(f"input tap {x} {y}")
        try:
            find(words, lambda n, kind, top: say(words) in n if words != TIDE and not words.startswith("End") else words in n, 25)
            if leaves and any(text == say("Run history") for text, *_ in nodes()):
                problems.append(f"{when}, the sheet was still there")
        except (RuntimeError, KeyError):
            problems.append(f"{when}, nothing said {words!r}")
        time.sleep(3)
        photograph(f"{way}-{when}-tapped")
        print(f"   {when}: {[text for text, *_ in nodes() if text]}", flush=True)

    def delete():
        path = f"/api/sessions/{ran['Tide check']['id']}"
        now = dashboard("GET", f"{path}/mutation-snapshot", **where)
        dashboard("DELETE", path, params={"profile": BOT, "request_id": str(uuid.uuid4()),
                  "expected_revision": now["runtime_revision"], "expected_generation": now["runtime_generation"]})

    speak("in")
    tap_run("Tide check", "1-chat", TIDE, leaves=True)
    tap_run("Tide table", "2-script", "End of the tide table.")
    tap_run("Tide check", "3-deleted", "That chat is no longer available.", first=delete)
    print("MIDREPLY", way, "; ".join(problems) or "ok: a run opened its chat or showed its output, and a deleted one said so", flush=True)
    return not problems


def lanes(way, gateway):
    """Another board starts at its first lane with the chips at their left end, and the chips follow a swipe over the lanes."""
    work, problems = Path(os.environ["DEMO_WORK"]), []

    def kanban(*args):
        return subprocess.run([work / "src/.venv/bin/hermes", "kanban", *args], env={**os.environ, "HERMES_HOME": str(work / "home")},
                              check=True, capture_output=True, text=True, timeout=90).stdout

    listed = dashboard("GET", "/api/plugins/kanban/boards")
    full = next(b.get("name") or b["slug"] for b in listed["boards"] if b["slug"] == listed["current"])
    kanban("boards", "create", "clients", "--name", "Clients")  # Only finished cards, beside the demo's board of five lanes.
    for name in ("Menu for the harbour cafe", "Photos for the bakery"):
        kanban("--board", "clients", "complete", json.loads(kanban("--board", "clients", "create", name, "--json"))["id"], "--summary", "Delivered")

    def chips():
        """The chips on the screen from the left: name, left, height. The lanes below repeat the names."""
        names = [say(name) for name in ("Triage", "To Do", "Scheduled", "Ready", "Running", "Blocked", "Review", "Done")]
        found = [(text, left, (top + bottom) // 2) for text, _, _, (left, top, _, bottom) in nodes() if text in names and top > 500]
        return sorted((c for c in found if c[2] - min(f[2] for f in found) < 30), key=lambda c: c[1])

    def swipe(y, times, millis):
        for _ in range(times):
            sh(f"input swipe 950 {y} 150 {y} {millis}")
            time.sleep(1)

    def pick(now, then):
        tap(now, lambda n, kind, top: n == now and top > 400)
        time.sleep(1)
        x, y = [((l + r) // 2, (t + b) // 2) for text, _, _, (l, t, r, b) in nodes() if text == then][-1]
        sh(f"input tap {x} {y}")
        time.sleep(5)

    def expect(when, name, first):
        photograph(f"{way}-{when}")
        row = chips()
        print(f"   {when}: {row}", flush=True)
        if not (row[0][0] == say(name) and row[0][1] < 200 if first else say(name) in [c[0] for c in row]):
            problems.append(f"{when}: the chips show {[c[0] for c in row]}, not {say(name)!r}{' first' if first else ''}")

    speak("in")
    sh(f"am force-stop {package}")
    start_app()
    tap("the Tasks tab", lambda n, kind, top: n.startswith(say("Tasks")) and top > 2100)
    time.sleep(6)
    expect("1-full", "To Do", True)
    swipe(chips()[0][2], 1, 1500)  # Slow, so the row stops halfway instead of at its end.
    photograph(f"{way}-2-chips-scrolled")
    pick(full, "Clients")
    expect("3-only-done", "Done", True)
    swipe(chips()[0][2], 1, 1500)
    pick("Clients", full)
    expect("4-full-again", "To Do", True)
    swipe(1500, 6, 250)
    expect("5-lanes-swiped", "Done", False)
    speak("en")
    print("MIDREPLY", way, "; ".join(problems) or "ok: another board started at its first lane, and the chips followed the lanes", flush=True)
    return not problems


def plugin(way, gateway):
    """Settings > Conduit plugin updates the sample host's plugin, in Indonesian, and says so through its restarts."""
    home, problems, seen = Path(os.environ["DEMO_WORK"]) / "home/plugins/conduit_push", [], []

    def git(*args):
        return subprocess.run(["git", "-C", home, *args], check=True, capture_output=True, text=True, timeout=120).stdout

    def runs():
        try:
            return dashboard("GET", "/api/plugins/conduit_push/capabilities")
        except (httpx.HTTPError, RuntimeError):
            return {}  # It restarts.

    def wait_until(what, test, seconds):
        end = time.time() + seconds
        while not test():
            if time.time() > end:
                raise RuntimeError(f"{what} never came")
            time.sleep(2)

    def version(commit):
        return re.search(r'^version:\s*"?([\d.]+)', git("show", f"{commit}:plugin.yaml"), re.M)[1]

    git("fetch", "--depth", "40", "origin", "HEAD")
    newest = version("FETCH_HEAD")
    older = next(c for c in git("log", "--format=%H", "FETCH_HEAD").split() if version(c) != newest)
    git("reset", "--hard", older)
    for chat in wait_for(gateway.rpc("session.active_list"))["sessions"]:  # The demo holds one at an approval, and no dashboard restarts under it.
        if chat["status"] != "idle":
            wait_for(gateway.rpc("session.interrupt", {"session_id": chat["id"]}))
    before = runs()["boot_id"]
    dashboard("POST", "/api/plugins/conduit_push/self/restart")
    wait_until("the older plugin", lambda: runs().get("boot_id", before) != before, 120)
    old = runs()["loaded_version"]
    print(f"   the sample host runs {old}, {newest} is out", flush=True)

    speak("in")
    sh(f"am force-stop {package}")
    start_app()
    tap("the Settings tab", lambda n, kind, top: n.startswith(say("Settings")) and top > 2100)
    time.sleep(3)
    for _ in range(8):
        if any(text == say("Conduit plugin") and top < 1900 for text, _, _, (_, top, *_) in nodes()):
            break
        sh("input swipe 540 1700 540 900 400")
        time.sleep(1)
    offered = say("%s · Update available").replace("%s", old)
    find("the update in Settings", lambda n, kind, top: offered in n, 60)
    photograph(f"{way}-1-settings")
    tap("Conduit plugin", lambda n, kind, top: n.startswith(say("Conduit plugin")) and top < 2100)
    update = say("Update to %s").replace("%s", "")
    find("the update", lambda n, kind, top: n.startswith(update), 60)
    time.sleep(3)
    photograph(f"{way}-2-update")
    if old not in [text for text, *_ in nodes()]:
        problems.append(f"the page doesn't show the version that runs, {old}")
    tap("the update", lambda n, kind, top: n.startswith(update))
    time.sleep(1)
    photograph(f"{way}-3-asks")
    tap("the yes", lambda n, kind, top: n == say("Update and Restart Hermes"))

    steps = [say(name) for name in ("Downloading the plugin…", "Restarting the gateway…", "Letting running tasks finish…",
                                    "Restarting the dashboard…", "Reconnecting…")]
    ready, failed = say("Conduit plugin %s is ready").replace("%s", newest), say("Couldn't update the Conduit plugin")
    end, last = time.time() + 420, None
    while time.time() < end and last not in (ready, failed):
        last = next((text for text, *_ in nodes() if text in (*steps, ready, failed)), last)
        if last and last not in seen:
            seen.append(last)
            photograph(f"{way}-4-{len(seen)}")
        time.sleep(0.5)
    print("   it said:", seen, flush=True)
    photograph(f"{way}-5-end")
    if last != ready:
        problems.append(f"it ended with {last!r}: {[text for text, *_ in nodes()][:25]}")
    if not set(seen) & set(steps[1:]):
        problems.append("it never said that Hermes restarts")
    if (now := runs().get("loaded_version")) != newest:
        problems.append(f"the host runs {now}, not {newest}")
    sh("input swipe 540 1900 540 500 500")
    time.sleep(2)
    photograph(f"{way}-6-below")
    speak("en")
    print("MIDREPLY", way, "; ".join(problems) or f"ok: {old} became {newest}, with every restart named", flush=True)
    return not problems


async def sign_in():
    return await Gateway(url, user, password).__aenter__()


sh("settings put system font_scale 0.9")
speak("en")
print(sh(f"dumpsys package {package} | grep -m1 versionName").strip(), flush=True)
gateway, failed = wait_for(sign_in()), dialog.faults
ways = sys.argv[6:] or WAYS
lap = Lap("ways")
for way in ways:
    sh("wm density reset")  # The panels leave a wide screen behind.
    speak("en")
    try:
        ok = (plugin if way == "plugin" else replies if way == "replies" else files if way == "files" else notices if way == "notices" else quotes if way == "quotes" else runs if way == "runs" else lanes if way == "lanes" else waits if way == "waits" else projects if way == "projects" else sections if way == "sections" else dots if way == "dots" else titles if way == "titles" else fail if way in FAILS else join)(way, gateway)
    except Exception as error:
        photograph(f"{way}-BROKEN")
        print("MIDREPLY", way, "the test broke:", repr(error)[:300], flush=True)
        ok = False
    lap.done(way)
    if not ok:
        failed.append(way)
sh("wm density reset")
sys.exit("wrong: " + ", ".join(failed) if failed else 0)
