#!/usr/bin/env python3
"""Android's own "... isn't responding" dialogs on a slow runner. They hide the app, so they are
waited out; when one won't go, the phone has to be restarted and asked again (exit code AGAIN).
A dialog about the app itself is left on screen: that is a fault of the app. Only its offer to
install a newer release, which an older version makes, is put off.
  dialog.py check    self-test"""
import html, re, sys, time

AGAIN = 75
APP = "Conduit"
faults = []  # What this walk already found wrong. A restart must not hide it.
BOX = r'"[^>]*? bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"'


def system_dialog(seen):
    """(title, where to tap) of a dialog about anything but the app, or of its update offer, or None."""
    if re.search('text="(Allow app installs|Izinkan pemasangan aplikasi)"', seen):
        later = re.search('text="(?:Later|Nanti)' + BOX, seen)
        if later:
            left, top, right, bottom = map(int, later.groups())
            return "the update offer", ((left + right) // 2, (top + bottom) // 2)
    title = re.search(r"""text="([^"]+ (?:isn't responding|keeps stopping|has stopped))\"""", html.unescape(seen))
    if title and APP not in title[1]:
        button = re.search('text="Wait' + BOX, seen) or re.search('text="Close app' + BOX, seen)
        left, top, right, bottom = map(int, button.groups()) if button else (0, 0, 0, 0)
        return title[1], ((left + right) // 2, (top + bottom) // 2)


def screen(dump, sh, package, pause=3):
    """What is on screen, once no system dialog covers it."""
    for _ in range(5):
        seen = dump()
        found = system_dialog(seen)
        if not found:
            return seen
        title, (x, y) = found
        print("waited out:", title, flush=True)
        if y:
            sh(f"input tap {x} {y}")
        time.sleep(pause)
    if package in sh("logcat -d -b crash"):
        sys.exit("the app crashed")
    if faults:
        sys.exit("wrong before the system dialog: " + ", ".join(faults))
    print("SYSTEM DIALOG stays:", title, flush=True)
    sys.exit(AGAIN)


def check():
    about = lambda name: (f'<node text="{name} isn&apos;t responding" bounds="[0,0][9,9]"/><node text="Close app" bounds="[0,10][20,20]"/>'
                          '<node text="Wait" x="1" bounds="[0,20][20,40]"/>')
    assert system_dialog(about("System UI")) == ("System UI isn't responding", (10, 30))
    assert system_dialog(about("Conduit NOOV")) is None and system_dialog('<node text="Chats"/>') is None
    offer = '<node text="Allow app installs" bounds="[0,0][9,9]"/><node text="Later" bounds="[0,20][20,40]"/>'
    assert system_dialog(offer) == ("the update offer", (10, 30))

    def ends(name, crash="", before=()):
        faults[:] = before
        try:
            return screen(lambda: about(name), lambda command: crash if "logcat" in command else "", "app.x", 0)
        except SystemExit as end:
            return end.code
        finally:
            faults.clear()

    assert ends("System UI") == AGAIN and "Conduit" in ends("Conduit NOOV")
    assert ends("System UI", "FATAL app.x") == "the app crashed" and "41" in ends("System UI", before=["41"])
    screens = [about("System UI"), "<fine>"]
    assert screen(lambda: screens.pop(0), lambda command: "", "app.x", 0) == "<fine>"
    print("check: ok")


if __name__ == "__main__":
    check()
