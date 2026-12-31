"""Runs the real APK on three emulators that share a virtual Bluetooth radio and a virtual Wi-Fi.

Usage: emulator_test.py APK SERIAL_A SERIAL_B SERIAL_C. With SITE_PORT set, the APK was built to use the stand-in site there.

Bluetooth alone: 1. A finds C, writes to C, and sees the receipt. 2. C's app is closed. A writes again, B takes a copy,
A's app is closed, C comes back: the message can only come from B. 3. C's Bluetooth goes off and on.
Wi-Fi: 4. both join the same Wi-Fi, link, and still exchange messages once Bluetooth is off.
Internet: 5. both sign in, Bluetooth and Wi-Fi go off, and messages go through the site, each shown once.
6. B's owner takes the Bluetooth permission back: the app opens and says so.
"""
import os
import re
import sqlite3
import subprocess
import sys
import tempfile
import time
from xml.etree import ElementTree

import uiautomator2

import fake_site

APP = "app.raff.messenger"
PERMISSIONS = """ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION BLUETOOTH_SCAN BLUETOOTH_ADVERTISE
BLUETOOTH_CONNECT POST_NOTIFICATIONS""".split()
OUT = "emulator-out"
FIELD = {"className": "android.widget.EditText"}


class Phone:
    def __init__(self, serial, letter, name):
        self.serial, self.letter, self.name = serial, letter, name

    def adb(self, *args, timeout=120, check=False):
        r = subprocess.run(["adb", "-s", self.serial, *args], capture_output=True, timeout=timeout)
        if check and r.returncode:
            raise RuntimeError(f"{self.letter}: adb {args}: {(r.stdout + r.stderr).decode(errors='replace')}")
        return r.stdout

    def shell(self, command, **kw):
        return self.adb("shell", command, **kw).decode(errors="replace")

    def on(self, act, **what):
        """Compose may redraw between finding a thing and using it; then it has to be found again."""
        for attempt in range(5):
            try:
                return act(self.ui(**what))
            except Exception as e:
                if attempt == 4 or not any(sign in repr(e) for sign in ("StaleObject", "UiObjectNotFound")):
                    raise
                time.sleep(1)

    def places(self, **what):
        """Centres of the app's matching nodes, from one snapshot of the screen: a live node goes stale while things move."""
        names = {"description": "content-desc", "className": "class"}
        found = []
        for node in ElementTree.fromstring(self.ui.dump_hierarchy()).iter("node"):
            if node.get("package") == APP and all(
                (node.get("text") or "").startswith(v) if k == "textStartsWith" else node.get(names.get(k, k)) == v
                for k, v in what.items()
            ):
                left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
                found.append(((left + right) // 2, (top + bottom) // 2))
        return found

    def sees(self, **what):
        return bool(self.places(**what))

    def tap(self, timeout=60, **what):
        wait(f"{self.letter}: {what}", lambda: self.sees(**what), timeout, quiet=True)
        places = self.places(**what)
        if places:
            self.ui.click(*places[0])
        time.sleep(1)

    def tap_until(self, opened, what, **target):
        """Taps again if the tap landed while the screen was moving."""
        def done():
            if not opened():
                places = self.places(**target)
                if places and places[0][1] > 1400:  # under the bottom bar
                    self.ui.swipe_ext("up", 0.5)
                elif places:
                    self.ui.click(*places[0])
                time.sleep(2)
            return opened()
        wait(f"{self.letter}: {what}", done, 60, quiet=True)

    def tab(self, name):
        self.tap(text=name)

    def write(self, text):
        self.on(lambda field: field.set_text(text), **FIELD)
        self.tap(text="إرسال")

    def launch(self):
        self.shell(f"am start -W -n {APP}/app.raff.mesh.MainActivity")
        time.sleep(2)

    def close(self):
        self.shell(f"am force-stop {APP}")

    def open_chat(self, other):
        self.launch()
        if self.sees(text="إرسال"):
            return
        self.tab("المحادثات")
        self.tap_until(lambda: self.sees(text="إرسال"), "chat is open", textStartsWith=other.name)

    def leave_chat(self):
        if self.sees(description="رجوع"):
            self.tap(description="رجوع")

    def bluetooth(self, on):
        self.shell(f"cmd bluetooth_manager {'enable' if on else 'disable'}")

    def wifi(self, on):
        self.shell(f"svc wifi {'enable' if on else 'disable'}")

    def mobile_data(self):
        """The emulator's modem sometimes does not come back when Wi-Fi goes; then no app has internet."""
        def up():
            networks = self.shell("dumpsys connectivity networks").splitlines()
            return any("CELLULAR" in n and "&VALIDATED" in n for n in networks)
        try:
            wait(f"{self.letter} has mobile data", up, 45)
        except RuntimeError:
            print(f"{self.letter}: no mobile data, restarting the modem", flush=True)
            self.shell("cmd connectivity airplane-mode enable")
            time.sleep(5)
            self.shell("cmd connectivity airplane-mode disable; svc data enable")
            wait(f"{self.letter} has mobile data", up, 90)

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

    def got(self, text):
        return bool(self.rows(f"SELECT 1 FROM messages WHERE mine = 0 AND text = '{text}'"))

    def arrived(self, text):
        return bool(self.rows(f"SELECT 1 FROM messages WHERE mine = 1 AND delivered = 1 AND text = '{text}'"))

    def save(self, label):
        with open(f"{OUT}/{label}-{self.letter}.png", "wb") as f:
            f.write(self.adb("exec-out", "screencap", "-p"))


def wait(what, check, timeout, quiet=False):
    start = time.time()
    while time.time() - start < timeout:
        if check():
            took = time.time() - start
            if not quiet:
                print(f"ok   {took:6.1f}s  {what}", flush=True)
            return took
        time.sleep(1)
    raise RuntimeError(f"timed out after {timeout}s: {what}")


def run(a, b, c, apk, table, online):
    def step(label, result, what, check, timeout):
        table.append((label, result, wait(what, check, timeout)))

    for p in (a, b, c):
        p.adb("root")  # the signed build is not debuggable, so its database is read as root
        p.adb("wait-for-device")
        p.shell("settings put global hide_error_dialogs 1; wm size 780x1688; wm density 320; "
                "for s in window_animation_scale transition_animation_scale animator_duration_scale; do settings put global $s 0; done")
        p.shell("logcat -G 16M; setprop log.tag.bt_vhci_forwarder S")  # it fills the log while Bluetooth is off
        p.adb("install", "-r", apk, timeout=180, check=True)
        for permission in PERMISSIONS:
            p.shell(f"pm grant {APP} android.permission.{permission}")
        p.shell("settings put secure show_ime_with_hard_keyboard 0")
        p.wifi(False)
        if online:
            p.shell("settings put global mobile_data_always_on 1")  # Android's default: it stays up beside Wi-Fi
            p.mobile_data()
        p.bluetooth(True)
        p.ui = uiautomator2.connect(p.serial)
        p.launch()

        def welcome():
            slow = p.ui(text="System UI isn't responding")  # Android's own notice after a slow first boot, over the app
            if slow.exists:
                print(f"{p.letter}: System UI was slow to start", flush=True)
                p.ui(text="Wait").click()
            return p.sees(**FIELD)
        wait(f"{p.letter}: welcome", welcome, 90)
        if p is a:
            p.save("01-welcome")
        p.on(lambda field: field.set_text(p.name), **FIELD)
        if p is a:
            time.sleep(1)
        p.tap(text="ابدأ")
        wait(f"{p.letter}: the service is on", lambda: "MeshService" in p.shell(f"dumpsys activity services {APP}"), 60)
        if p is a:
            wait("A's list is open", lambda: p.sees(text="المحادثات"), 30, quiet=True)
            p.save("02-chats-empty")
            p.tab("الأصدقاء")
            p.save("03-friends-searching")
            p.tab("الاتصال")
            time.sleep(3)
            p.save("04-connection-searching")
            p.tab("المحادثات")

    # Bluetooth alone
    step("اكتشاف A لـ C بالبلوتوث", "تم", "A sees C over Bluetooth", lambda: a.sees(textStartsWith=c.name), 240)
    wait("A sees B", lambda: a.sees(textStartsWith=b.name), 120)
    a.tab("الأصدقاء")
    a.save("05-friends-near")
    a.tab("المحادثات")
    a.tap(textStartsWith=c.name)  # the strip of people nearby: a tap adds a stranger
    wait("A added C", lambda: a.rows(f"SELECT 1 FROM contacts WHERE name = '{c.name}'"), 30)
    a.open_chat(c)
    a.save("06-chat-empty")
    first, carried, again = "مساء الخير، وصلت إلى المعرض؟", "وجدت الطبعة القديمة في صالة ٢", "نلتقي عند المدخل"
    a.write(first)
    step("رسالة مباشرة A→C بالبلوتوث", "وصلت", "C receives the first message", lambda: c.got(first), 180)
    step("إشعار الوصول رجع لـ A", "وصل", "A sees the receipt", lambda: a.arrived(first), 180)
    c.launch()
    time.sleep(2)
    c.save("07-chats-unread")

    c.close()
    time.sleep(5)
    a.write(carried)
    sent = a.rows(f"SELECT id FROM messages WHERE text = '{carried}'")[0][0]
    step("B شال رسالة C وهو مقفول", "تم", "B carries it", lambda: b.rows(f"SELECT 1 FROM carried WHERE id = '{sent}'"), 300)
    a.save("08-chat-underway")
    b.tab("الاتصال")
    b.save("09-connection-carrying")
    a.close()
    time.sleep(5)
    c.launch()
    step("B سلّم C والمرسل A مقفول", "وصلت", "C receives it from B while A is closed", lambda: c.got(carried), 300)
    a.launch()
    step("الإشعار رجع لـ A", "وصل", "A sees the receipt B carried back", lambda: a.arrived(carried), 300)

    c.bluetooth(False)
    c.tab("الأصدقاء")
    wait("C says that Bluetooth is off", lambda: c.sees(text="تشغيل"), 30)
    c.save("10-friends-bluetooth-off")
    time.sleep(10)
    c.bluetooth(True)
    a.open_chat(c)
    a.write(again)
    step("رسالة بعد قفل بلوتوث C وفتحه", "وصلت", "C receives after Bluetooth was off", lambda: c.got(again), 300)
    answer = "أنا هنا، أمام دار الشروق"
    c.open_chat(a)
    c.write(answer)
    step("رد C→A", "وصل", "A receives C's answer", lambda: a.got(answer), 180)

    # Wi-Fi: found by Bluetooth, then on its own
    for p in (a, c):
        p.wifi(True)
    for p in (a, c):
        wait(f"{p.letter} is on Wi-Fi", lambda: "inet " in p.shell("ip -4 addr show wlan0"), 90)
        print(p.letter, re.findall(r"inet (\S+)", p.shell("ip -4 addr show wlan0")), flush=True)
    step("A وC انتقلوا للواي فاي لوحدهم", "تم", "A is linked to C over Wi-Fi", lambda: a.sees(textStartsWith="متصل عبر الواي فاي"), 180)
    a.save("11-chat-wifi")
    a.leave_chat()
    a.tab("الاتصال")
    time.sleep(2)
    a.save("12-connection-wifi")
    for p in (a, c):
        p.bluetooth(False)
    time.sleep(10)
    over_wifi = "هذه عبر الواي فاي وحده"
    a.open_chat(c)
    a.write(over_wifi)
    step("رسالة بالواي فاي والبلوتوث مقفول", "وصلت", "C receives over Wi-Fi with Bluetooth off", lambda: c.got(over_wifi), 60)
    step("إشعارها رجع بالواي فاي", "وصل", "A sees that receipt", lambda: a.arrived(over_wifi), 60)

    expected = 4
    if online:
        for p in (a, c):
            p.bluetooth(True)
            p.leave_chat()
            p.tab("الاتصال")
            p.ui.swipe_ext("up", 0.5)  # with people around, the internet row starts under the bar
            time.sleep(1)
            p.tap_until(lambda: p.sees(**FIELD), "the sign-in screen is open", text="دخول")
            p.on(lambda field: field.set_text(fake_site.PEOPLE[1 if p is a else 3][0]), **FIELD, instance=0)
            p.on(lambda field: field.set_text(fake_site.PASSWORD), **FIELD, instance=1)
            if p is a:
                p.save("13-sign-in")
            p.tap(text="دخول")

            def signed_in():
                if not p.sees(textStartsWith="حسابك في رف"):
                    p.ui.swipe_ext("up", 0.5)  # back on the connection screen, the account is at its end
                return p.sees(textStartsWith="حسابك في رف")
            wait(f"{p.letter} is signed in", signed_in, 60)
        for p, other in ((a, 3), (c, 1)):
            wait(f"{p.letter} knows the other's account", lambda: p.rows(f"SELECT 1 FROM contacts WHERE account = {other}"), 240)
        c.open_chat(a)
        c.save("14-chat-confirm-account")
        c.tap(text="تأكيد")
        a.open_chat(c)
        a.tap(text="تأكيد")
        for p in (a, c):
            p.bluetooth(False)
            p.wifi(False)
            p.mobile_data()
        far, back = "أنا في البيت الآن، هل ما زلت هناك؟", "نعم، أراك غدًا"
        step("A اتحوّل للإنترنت لوحده", "تم", "A says it reaches C over the internet", lambda: a.sees(textStartsWith="تصله رسائلك عبر الإنترنت"), 120)
        a.write(far)
        step("رسالة بالإنترنت والبلوتوث والواي فاي مقفولين", "وصلت", "C receives over the internet", lambda: c.got(far), 120)
        step("A عرف إن C قراها", "وصل", "A sees that C read it", lambda: a.arrived(far), 120)
        c.write(back)
        step("رد بالإنترنت", "وصل", "A receives over the internet", lambda: a.got(back), 120)
        a.save("15-chat-internet")
        a.leave_chat()
        a.tab("الاتصال")
        time.sleep(2)
        a.save("16-connection-internet")
        # The Bluetooth copies are still on their way and must not show again.
        for p in (a, c):
            p.bluetooth(True)
        wait("A meets C again", lambda: a.sees(text=c.name), 240)
        time.sleep(60)
        expected = 5
        table.append(("رسايل A بعد رجوع البلوتوث (المفروض 2)", str(a.rows("SELECT COUNT(*) FROM messages WHERE mine = 0")[0][0]), 0))
        if a.rows("SELECT COUNT(*) FROM messages WHERE mine = 0")[0][0] != 2:
            raise RuntimeError("A shows a message twice")

    count = c.rows("SELECT COUNT(*) FROM messages WHERE mine = 0")[0][0]
    table.append((f"عدد الرسايل عند C (المفروض {expected})", str(count), 0))
    if count != expected:
        raise RuntimeError(f"C has {count} messages instead of {expected}")
    a.leave_chat()
    a.tab("المحادثات")
    a.save("17-chats")
    a.tab("الأصدقاء")
    a.tap(text="٢")
    a.save("18-friends")

    for permission in ("BLUETOOTH_SCAN", "BLUETOOTH_ADVERTISE", "BLUETOOTH_CONNECT"):
        b.shell(f"pm revoke {APP} android.permission.{permission}")
    b.launch()
    b.tab("الاتصال")
    step("B من غير إذن البلوتوث", "بيفتح ويقول السبب", "B opens without the Bluetooth permission", lambda: b.sees(text="السماح"), 60)
    wait("B's service still runs", lambda: "MeshService" in b.shell(f"dumpsys activity services {APP}"), 30)
    b.save("19-connection-no-permission")


def main():
    os.makedirs(OUT, exist_ok=True)
    port = os.environ.get("SITE_PORT")
    if port:
        fake_site.Site(int(port))
    phones = [Phone(s, l, n) for s, l, n in zip(sys.argv[2:5], "ABC", ("سارة", "عمر", "ليلى"))]
    table, error, chip_crashed, app_crashed = [], None, False, False
    try:
        run(*phones, sys.argv[1], table, bool(port))
    except Exception as e:  # keep the evidence, then fail
        error = e
        for p in phones:
            p.save("failed")
            with open(f"{OUT}/network-{p.letter}.txt", "w", encoding="utf-8") as f:
                f.write(p.shell("dumpsys connectivity networks; dumpsys telephony.registry | grep -iE 'mDataConnectionState|mServiceState'")[:20000])
            # ٣١ ديسمبر ٢٠٢٦: `p.ui` بيتظبط جوه run() عند سطر ١٩١، وأي فشل قبله
            # (زي «B has mobile data») كان بيخلّي السطر ده يرمي AttributeError
            # ويطمر الخطأ الأصلي في اللوج. getattr بيسيب اللوج يقول الحقيقة.
            with open(f"{OUT}/failed-{p.letter}.xml", "w", encoding="utf-8") as f:
                ui = getattr(p, "ui", None)
                f.write(ui.dump_hierarchy() if ui else "")
    for p in phones:
        log = p.adb("logcat", "-d", timeout=120)
        with open(f"{OUT}/log-{p.letter}.txt", "wb") as f:
            f.write(log)
        # The emulator's virtual chip lost its line to the emulator. Nothing an app does; it does not come back by itself.
        chip_crashed = chip_crashed or b"Send error writing to UART" in log
        crash = p.adb("logcat", "-d", "-b", "crash").decode(errors="replace").strip()
        # The test takes B's Bluetooth permission back on purpose (the revoke step above).
        # Android kills the process for that, and the kill lands in the crash buffer.
        # That is the system obeying the test, not the app crashing.
        crash = "\n".join(
            line for line in crash.splitlines() if "permissions revoked" not in line
        )
        if APP in crash:
            print(f"crash on {p.letter}:\n{crash[:3000]}")
            error, app_crashed = error or RuntimeError(f"app crashed on {p.letter}"), True
            with open(f"{OUT}/crash-{p.letter}.txt", "w", encoding="utf-8") as f:
                f.write(crash)
        else:
            # Keep the buffer anyway: next time the check fires, the evidence is in the branch.
            with open(f"{OUT}/crash-{p.letter}.txt", "w", encoding="utf-8") as f:
                f.write(crash or "(empty)")
    with open(f"{OUT}/results.md", "w", encoding="utf-8") as f:
        f.write("| الخطوة | النتيجة | الزمن (ث) |\n|---|---|---|\n")
        for label, result, seconds in table:
            f.write(f"| {label} | {result} | {seconds:.0f} |\n")
        if error:
            f.write(f"\nفشل: {str(error)[:300]}\n")
    if error:
        if chip_crashed and not app_crashed:
            print(f"::warning::the emulator's Bluetooth chip crashed, after which: {str(error)[:600]}")
            sys.exit(75)
        print(f"::error::{str(error)[:900]}")
        sys.exit(1)


main()
