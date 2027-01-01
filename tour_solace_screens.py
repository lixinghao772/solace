import subprocess, time, re
import xml.etree.ElementTree as ET
from pathlib import Path

ADB = r"D:/workroom/.toolchain/sdk/platform-tools/adb.exe"
FF = r"D:/workroom/ustc_video/ffmpeg.exe"
PKG = "com.yuwen.warm.debug"
OUT = Path(r"D:/workroom/yuwen/shots_solace")
WEB = Path(r"D:/workroom/yuwen/website/assets/screens")
WEB.mkdir(parents=True, exist_ok=True)

def run(*args, timeout=40):
    return subprocess.run([ADB, "-s", "emulator-5554"] + list(args), capture_output=True, timeout=timeout).stdout

def dump_xml():
    for _ in range(3):
        run("shell", "uiautomator", "dump", "/sdcard/tour_ui.xml")
        data = run("exec-out", "cat", "/sdcard/tour_ui.xml").decode("utf-8", errors="ignore")
        try:
            return ET.fromstring(data)
        except Exception:
            time.sleep(0.5)
    return None

def center(bounds):
    nums = [int(x) for x in re.findall(r"\d+", bounds)]
    return (nums[0] + nums[2]) // 2, (nums[1] + nums[3]) // 2

def find_node(text=None, contains=None, desc=None):
    root = dump_xml()
    if root is None: return None
    for el in root.iter("node"):
        t = el.get("text", "")
        d = el.get("content-desc", "")
        if desc and desc in d:
            return el
        if text and t == text:
            return el
        if contains and contains in t:
            return el
    return None

def tap_text(text=None, contains=None, desc=None):
    el = find_node(text, contains, desc)
    if el is None:
        print("  [miss] tap target:", text or contains or desc)
        return False
    x, y = center(el.get("bounds"))
    run("shell", "input", "tap", str(x), str(y))
    time.sleep(1.6)
    return True

def dismiss_dialogs():
    xml = ET.tostring(dump_xml(), encoding="unicode") if dump_xml() is not None else ""
    if "permissioncontroller" in xml or "允许" in xml and ("通知" in xml or "permission" in xml):
        run("shell", "input", "keyevent", "BACK")
        time.sleep(1.0)

def cap_to_web(name):
    raw = run("exec-out", "screencap", "-p", timeout=30)
    p = OUT / f"{name}.png"
    p.write_bytes(raw)
    subprocess.run([FF, "-y", "-v", "error", "-i", str(p), "-vf", "scale=900:2000:flags=lanczos", "-q:v", "3", str(WEB / f"{name}.jpg")], check=True)
    root = dump_xml()
    texts = [el.get("text") for el in root.iter("node") if el.get("text")] if root is not None else []
    print(f"saved {name} | visible texts sample: {texts[:14]}")

# Fresh launch & settle
run("shell", "am", "force-stop", PKG)
time.sleep(0.5)
run("shell", "am", "start", "-n", f"{PKG}/com.yuwen.app.MainActivity")
time.sleep(4.0)
dismiss_dialogs()

# If onboard not done, click skip if available
for t in ["稍后再填", "跳过", "稍后"]:
    if tap_text(text=t):
        time.sleep(1.5)
        break

# 1 Home
tap_text(text="角色", desc="角色")
time.sleep(1.0)
cap_to_web("s1_home")

# 2 Import tab
tap_text(text="导入", desc="导入")
time.sleep(1.0)
cap_to_web("s2_import")

# 3 Music tab
tap_text(text="听歌", desc="听歌")
time.sleep(1.0)
cap_to_web("s3_music")

# 4 Me tab
tap_text(text="我的", desc="我的")
time.sleep(1.2)
cap_to_web("s4_me")

# 5 API setup (scroll or tap)
if not (tap_text(contains="模型接口") or tap_text(contains="API 接口")):
    run("shell", "input", "swipe", "540", "1700", "540", "800", "400")
    time.sleep(1.0)
    tap_text(contains="模型接口") or tap_text(contains="API")
time.sleep(1.2)
cap_to_web("s5_api")
run("shell", "input", "keyevent", "BACK")
time.sleep(1.2)

# Ensure on Me tab
tap_text(text="我的", desc="我的")
time.sleep(1.0)
# 6 Glass lab
if not tap_text(contains="液态玻璃"):
    run("shell", "input", "swipe", "540", "1700", "540", "900", "400")
    time.sleep(0.8)
    tap_text(contains="液态玻璃") or tap_text(contains="玻璃工坊")
time.sleep(1.5)
cap_to_web("s6_glass")
run("shell", "input", "keyevent", "BACK")
time.sleep(1.2)

# 8 Auto reply
tap_text(text="我的", desc="我的")
time.sleep(1.0)
if not (tap_text(contains="自动回复") or tap_text(contains="小号代回")):
    run("shell", "input", "swipe", "540", "1700", "540", "800", "400")
    time.sleep(0.8)
    tap_text(contains="自动回复")
time.sleep(1.5)
cap_to_web("s8_reply")
run("shell", "input", "keyevent", "BACK")
time.sleep(1.0)

# 7 Chat (from roles tab tap first character card area below header)
tap_text(text="角色", desc="角色")
time.sleep(1.5)
root = dump_xml()
# find clickable nodes in middle area that aren't bottom dock
clicked = False
if root is not None:
    cands = []
    for el in root.iter("node"):
        if el.get("clickable") == "true":
            x, y = center(el.get("bounds"))
            t = el.get("text", "")
            if 380 < y < 1250 and t not in ("", "＋", "+"):
                cands.append((y, x, t))
    cands.sort()
    print("chat card candidates:", cands[:6])
    if cands:
        run("shell", "input", "tap", str(cands[0][1]), str(cands[0][0]))
        clicked = True
        time.sleep(2.2)
if clicked:
    cap_to_web("s7_chat")
    # Try open memory via top area or back & char detail
    # 9 Memory: press back then open long-press/detail if possible, else use diary/memory from profile
    run("shell", "input", "keyevent", "BACK")
    time.sleep(1.2)

# 9 Memory library fallback: find 记忆库 in UI or char detail
found_mem = False
for label in ["记忆库", "记忆", "日记"]:
    if tap_text(contains=label):
        found_mem = True
        break
if not found_mem:
    # open first character detail via avatar or detail icon on home
    root = dump_xml()
    if root is not None:
        for el in root.iter("node"):
            d = el.get("content-desc", "")
            if "详情" in d or "设置" in d:
                x,y = center(el.get("bounds"))
                run("shell", "input", "tap", str(x), str(y))
                time.sleep(1.5)
                break
    tap_text(contains="记忆")
time.sleep(1.2)
cap_to_web("s9_memory")

print("tour finished")
