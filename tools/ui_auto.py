import os
import html
import re
import subprocess
import sys
import time

os.environ["MSYS_NO_PATHCONV"] = "1"
ADB = r"D:/workroom/.toolchain/sdk/platform-tools/adb.exe"
DEV = os.environ.get("YW_DEV", "af165dd9")


def sh(cmd, timeout=60):
    r = subprocess.run([ADB, "-s", DEV, "shell", cmd], capture_output=True, text=True, timeout=timeout)
    return r.stdout


def dump():
    sh("uiautomator dump /sdcard/ui.xml")
    return sh("cat /sdcard/ui.xml")


def nodes(xml=None):
    s = xml or dump()
    out = []
    for m in re.finditer(r'<node([^>]*)/?>', s):
        attrs = dict(re.findall(r'(\w[\w-]*)="([^"]*)"', m.group(1)))
        b = attrs.get("bounds", "")
        bm = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", b)
        if not bm:
            continue
        x1, y1, x2, y2 = map(int, bm.groups())
        out.append({
            "text": html.unescape(attrs.get("text", "")),
            "cls": attrs.get("class", ""),
            "desc": html.unescape(attrs.get("content-desc", "")),
            "cx": (x1 + x2) // 2,
            "cy": (y1 + y2) // 2,
            "bounds": b,
            "clickable": attrs.get("clickable") == "true",
            "checkable": attrs.get("checkable") == "true",
            "checked": attrs.get("checked") == "true",
        })
    return out


def tap(x, y):
    sh(f"input tap {int(x)} {int(y)}")


def tap_label(label, exact=False, index=0):
    ns = nodes()
    hits = []
    for n in ns:
        for field in (n["text"], n["desc"]):
            if not field:
                continue
            ok = (field == label) if exact else (label in field)
            if ok:
                hits.append(n)
                break
    if len(hits) <= index:
        raise RuntimeError(f"label not found: {label!r}; visible={[n['text'] or n['desc'] for n in ns if n['text'] or n['desc']]}")
    n = hits[index]
    tap(n["cx"], n["cy"])
    return n


def texts():
    return [n["text"] or n["desc"] for n in nodes() if (n["text"] or n["desc"]).strip()]


import base64


def set_clip(text):
    b64 = "b64:" + base64.b64encode(text.encode("utf-8")).decode("ascii")
    return sh(f"CLASSPATH=/data/local/tmp/clip.jar app_process / ClipSet {b64}")


def kb_shown():
    out = sh("dumpsys input_method")
    for line in out.splitlines():
        if "mInputShown" in line or "isInputViewShown" in line:
            return "true" in line.lower()
    return False


def hide_kb():
    if kb_shown():
        sh("input keyevent 4")
        time.sleep(0.5)


def type_unicode(node, text, clear=True, verify=True):
    tap(node["cx"], node["cy"])
    time.sleep(0.4)
    if clear:
        sh("input keycombination 113 29")  # CTRL+A
        time.sleep(0.15)
        sh("input keyevent 67")  # DEL
        time.sleep(0.15)
    set_clip(text)
    time.sleep(0.2)
    sh("input keyevent 279")  # PASTE
    time.sleep(0.6)
    if verify:
        cur = [n["text"] for n in nodes() if n["cls"] == "android.widget.EditText"]
        target_norm = text.replace(" ", "")
        ok = any(target_norm[:12] in c.replace(" ", "") for c in cur)
        print(f"type_unicode target={text!r} current_ets={cur} ok={ok}", flush=True)
        return ok
    return True


if __name__ == "__main__":
    cmd = sys.argv[1]
    if cmd == "texts":
        for t in texts():
            print(t)
    elif cmd == "tap":
        n = tap_label(sys.argv[2], exact=(len(sys.argv) > 3 and sys.argv[3] == "1"),
                      index=int(sys.argv[4]) if len(sys.argv) > 4 else 0)
        print("tapped", n)
    elif cmd == "tapxy":
        tap(int(sys.argv[2]), int(sys.argv[3]))
    elif cmd == "swipe":
        sh(f"input swipe {sys.argv[2]} {sys.argv[3]} {sys.argv[4]} {sys.argv[5]} {sys.argv[6] if len(sys.argv) > 6 else 300}")
    elif cmd == "wait_text":
        target = sys.argv[2]
        secs = float(sys.argv[3]) if len(sys.argv) > 3 else 30
        t0 = time.time()
        while time.time() - t0 < secs:
            ts = texts()
            for t in ts:
                if target in t:
                    print("FOUND:", t)
                    sys.exit(0)
            time.sleep(1.5)
        print("TIMEOUT waiting for", target)
        for t in texts():
            print("  vis:", t)
        sys.exit(1)
    elif cmd == "shot":
        local = sys.argv[2]
        r = subprocess.run([ADB, "-s", DEV, "exec-out", "screencap", "-p"], capture_output=True)
        with open(local, "wb") as f:
            f.write(r.stdout)
        print("saved", local, len(r.stdout))
