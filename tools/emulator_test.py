"""Runs the real APK on three emulators that share a virtual Bluetooth radio.

1. A and C find each other, A adds C and sends a message; C gets it and A sees the receipt.
2. C's app is closed. A writes again, B takes a copy, A's app is closed, C comes back:
   the message can only come from B.
3. C's Bluetooth is switched off and on: messages still arrive.
"""
import os
import re
import sqlite3
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET

APP = "app.raff.messenger"
PERMISSIONS = """ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION BLUETOOTH_SCAN BLUETOOTH_ADVERTISE
BLUETOOTH_CONNECT POST_NOTIFICATIONS""".split()
OUT = "emulator-out"


class Phone:
    def __init__(self, serial, name):
        self.serial, self.name = serial, name

    def adb(self, *args, timeout=120, check=False):
        r = subprocess.run(["adb", "-s", self.serial, *args], capture_output=True, timeout=timeout)
        if check and r.returncode:
            raise RuntimeError(f"{self.name}: adb {args}: {(r.stdout + r.stderr).decode(errors='replace')}")
        return r.stdout

    def shell(self, command, **kw):
        return self.adb("shell", command, **kw).decode(errors="replace")

    def nodes(self):
        self.shell("uiautomator dump /sdcard/ui.xml")
        raw = self.adb("exec-out", "cat", "/sdcard/ui.xml")
        try:
            return list(ET.fromstring(raw).iter("node"))
        except ET.ParseError:
            return []

    def tap(self, test, what, timeout=120):
        def find():
            for n in self.nodes():
                if test(n):
                    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
                    self.shell(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
                    return True
        wait(f"{self.name}: {what}", find, timeout)
        time.sleep(1)

    def tap_text(self, text, timeout=120):
        self.tap(lambda n: n.get("text") == text, f"button {text}", timeout)

    def type(self, text):
        self.tap(lambda n: n.get("class") == "android.widget.EditText", "text field")
        self.shell(f"input text {text}")
        time.sleep(1)

    def launch(self):
        self.shell(f"am start -W -n {APP}/app.raff.mesh.MainActivity")

    def close(self):
        self.shell(f"am force-stop {APP}")

    def rows(self, sql):
        with tempfile.TemporaryDirectory() as d:
            for suffix in ("", "-wal"):
                data = self.adb("exec-out", "cat", f"/data/data/{APP}/databases/raff.db{suffix}")
                with open(f"{d}/raff.db{suffix}", "wb") as f:
                    f.write(data)
            db = sqlite3.connect(f"{d}/raff.db")
            try:
                return db.execute(sql).fetchall()
            except sqlite3.DatabaseError:
                return []
            finally:
                db.close()

    def save(self, label):
        with open(f"{OUT}/{label}-{self.name}.png", "wb") as f:
            f.write(self.adb("exec-out", "screencap", "-p"))


def wait(what, check, timeout):
    start = time.time()
    while time.time() - start < timeout:
        result = check()
        if result:
            print(f"ok   {time.time() - start:6.1f}s  {what}", flush=True)
            return time.time() - start
        time.sleep(2)
    raise RuntimeError(f"timed out after {timeout}s: {what}")


def run(a, b, c, apk, table):
    for p in (a, b, c):
        p.adb("root")  # the signed build is not debuggable, so its database is read as root
        p.adb("wait-for-device")
        p.shell("settings put global hide_error_dialogs 1; wm density 320; for s in window_animation_scale "
                "transition_animation_scale animator_duration_scale; do settings put global $s 0; done")
        p.adb("install", "-r", apk, timeout=180, check=True)
        for permission in PERMISSIONS:
            p.shell(f"pm grant {APP} android.permission.{permission}")
        p.shell("cmd bluetooth_manager enable; settings put secure show_ime_with_hard_keyboard 0")
        p.launch()
        p.type(p.name)
        p.tap_text("ابدأ")
        wait(f"{p.name}: Bluetooth mesh is on", lambda: "MeshService" in p.shell(f"dumpsys activity services {APP}"), 60)
        p.save("1-home")

    def sees(p, other):
        return any(n.get("text") == other for n in p.nodes())
    found = wait("A sees C over Bluetooth", lambda: sees(a, "C"), 240)
    table.append(("اكتشاف A لـ C", "تم", found))

    def add_friend():
        nodes = a.nodes()
        name = next((n for n in nodes if n.get("text") == "C"), None)
        if name is None:
            return False
        top = int(re.findall(r"\d+", name.get("bounds"))[1])
        buttons = [n for n in nodes if n.get("text") == "ضيف صاحب"]
        if not buttons:
            return False
        near = min(buttons, key=lambda n: abs(int(re.findall(r"\d+", n.get("bounds"))[1]) - top))
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", near.get("bounds")))
        a.shell(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
        time.sleep(2)
        return a.rows("SELECT 1 FROM contacts WHERE name = 'C'")
    wait("A adds C", add_friend, 60)
    a.tap(lambda n: n.get("text", "").startswith("C"), "open chat with C")
    a.type("hello")
    a.tap_text("ابعت")
    got = wait("C receives hello", lambda: c.rows("SELECT 1 FROM messages WHERE mine = 0 AND text = 'hello'"), 180)
    table.append(("رسالة مباشرة A→C", "وصلت", got))
    acked = wait("A sees the receipt", lambda: a.rows("SELECT 1 FROM messages WHERE text = 'hello' AND delivered = 1"), 180)
    table.append(("إشعار الوصول رجع لـ A", "وصل", acked))
    for p in (a, c):
        p.save("2-direct")

    c.close()
    time.sleep(5)
    a.type("carried")
    a.tap_text("ابعت")
    sent = a.rows("SELECT id FROM messages WHERE text = 'carried'")[0][0]
    took = wait("B carries it", lambda: b.rows(f"SELECT 1 FROM carried WHERE id = '{sent}'"), 300)
    table.append(("B شال رسالة C وهو مقفول", "تم", took))
    a.close()
    time.sleep(5)
    c.launch()
    got = wait("C receives it from B while A is closed",
               lambda: c.rows("SELECT 1 FROM messages WHERE mine = 0 AND text = 'carried'"), 300)
    table.append(("B سلّم C والمرسل A مقفول", "وصلت", got))
    a.launch()
    acked = wait("A sees the receipt B carried back", lambda: a.rows(f"SELECT 1 FROM messages WHERE id = '{sent}' AND delivered = 1"), 300)
    table.append(("الإشعار رجع لـ A", "وصل", acked))
    count = c.rows("SELECT COUNT(*) FROM messages WHERE mine = 0")[0][0]
    table.append(("عدد الرسايل عند C (المفروض 2)", str(count), 0))
    if count != 2:
        raise RuntimeError(f"C has {count} messages instead of 2")
    for p in (a, b, c):
        p.save("3-carried")

    c.shell("cmd bluetooth_manager disable")
    time.sleep(15)
    c.shell("cmd bluetooth_manager enable")
    a.tap(lambda n: n.get("text", "").startswith("C"), "open chat with C again")
    a.type("again")
    a.tap_text("ابعت")
    got = wait("C receives after Bluetooth was off", lambda: c.rows("SELECT 1 FROM messages WHERE mine = 0 AND text = 'again'"), 300)
    table.append(("رسالة بعد قفل بلوتوث C وفتحه", "وصلت", got))


def main():
    os.makedirs(OUT, exist_ok=True)
    phones = [Phone(s, n) for s, n in zip(sys.argv[2:5], "ABC")]
    table, error = [], None
    try:
        run(*phones, sys.argv[1], table)
    except Exception as e:  # keep the evidence, then fail
        error = e
        for p in phones:
            p.save("failed")
    for p in phones:
        with open(f"{OUT}/log-{p.name}.txt", "wb") as f:
            f.write(p.adb("logcat", "-d", timeout=120))
        crash = p.adb("logcat", "-d", "-b", "crash").decode(errors="replace").strip()
        if APP in crash:
            print(f"crash on {p.name}:\n{crash[:3000]}")
            error = error or RuntimeError(f"app crashed on {p.name}")
    with open(f"{OUT}/results.md", "w", encoding="utf-8") as f:
        f.write("| الخطوة | النتيجة | الزمن (ث) |\n|---|---|---|\n")
        for step, result, seconds in table:
            f.write(f"| {step} | {result} | {seconds:.0f} |\n")
        if error:
            f.write(f"\nفشل: {error}\n")
    if error:
        print(f"::error::{str(error)[:900]}")
        sys.exit(1)


main()
