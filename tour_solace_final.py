import subprocess, time, re
import xml.etree.ElementTree as ET
from pathlib import Path

ADB = r"D:/workroom/.toolchain/sdk/platform-tools/adb.exe"
FF = r"D:/workroom/ustc_video/ffmpeg.exe"
PKG = "com.yuwen.warm.debug"
OUT = Path(r"D:/workroom/yuwen/shots_solace_final")
WEB = Path(r"D:/workroom/yuwen/website/assets/screens")
OUT.mkdir(exist_ok=True)
WEB.mkdir(parents=True, exist_ok=True)

def run(*args, timeout=60):
    return subprocess.run([ADB, "-s", "emulator-5554"] + list(args), capture_output=True, timeout=timeout).stdout

def dump_root():
    for _ in range(3):
        run("shell", "uiautomator", "dump", "/sdcard/t.xml")
        raw = run("exec-out", "cat", "/sdcard/t.xml").decode("utf-8", errors="ignore")
        try: return ET.fromstring(raw)
        except Exception: time.sleep(0.4)
    return None

def center(b):
    n=[int(x) for x in re.findall(r"\d+",b)]
    return (n[0]+n[2])//2, (n[1]+n[3])//2

def tap(text=None, contains=None, desc=None, timeout_after=1.8):
    root=dump_root()
    if root is None: return False
    for el in root.iter("node"):
        t=el.get("text",""); d=el.get("content-desc","")
        ok = (desc and desc==d) or (text and t==text) or (contains and contains in t)
        if ok:
            x,y=center(el.get("bounds"))
            run("shell","input","tap",str(x),str(y))
            time.sleep(timeout_after)
            return True
    print("  miss:", text or contains or desc)
    return False

def texts():
    r=dump_root()
    return [el.get("text") for el in r.iter("node") if el.get("text")] if r is not None else []

def ensure_root():
    # Press BACK until bottom dock labels visible and dialogs closed
    for _ in range(7):
        ts = texts()
        has_dock = all(k in ts for k in ["角色","导入","听歌","我的"])
        if has_dock: return True
        run("shell","input","keyevent","BACK")
        time.sleep(1.4)
    return False

def go_tab(name):
    ensure_root()
    ok = tap(text=name, timeout_after=2.0) or tap(desc=name, timeout_after=2.0)
    if not ok: print("  go_tab failed", name)

def save(name):
    raw = run("exec-out","screencap","-p",timeout=30)
    p=OUT/f"{name}.png"; p.write_bytes(raw)
    subprocess.run([FF,"-y","-v","error","-i",str(p),"-vf","scale=900:2000:flags=lanczos","-q:v","3",str(WEB/f"{name}.jpg")],check=True)
    print(f"saved {name} | sample:", [t for t in texts() if t][:10])

run("install","-r","D:/workroom/yuwen/solace-v0.4.0-debug.apk",timeout=180)
run("shell","settings","put","system","screen_off_timeout","600000")
run("shell","input","keyevent","KEYCODE_WAKEUP")
run("shell","wm","dismiss-keyguard")
run("shell","am","force-stop",PKG)
time.sleep(1)
run("shell","am","start","-n",f"{PKG}/com.yuwen.app.MainActivity")
time.sleep(6)
ensure_root()

# Home
go_tab("角色"); save("s1_home")

# Import
go_tab("导入"); save("s2_import")

# Music
go_tab("听歌"); save("s3_music")

# Me & API
go_tab("我的"); save("s4_me")
if not (tap(contains="模型接口", timeout_after=2.2) or (run("shell","input","swipe","540","1650","540","850","350"), time.sleep(1), tap(contains="模型接口", timeout_after=2.2))[2]):
    pass
time.sleep(1)
save("s5_api")
go_tab("我的")

# Glass
if not tap(contains="液态玻璃", timeout_after=2.2):
    run("shell","input","swipe","540","1650","540","850","350"); time.sleep(1)
    tap(contains="液态玻璃", timeout_after=2.2)
time.sleep(1)
save("s6_glass")
go_tab("我的")

# Auto reply
if not tap(text="小号自动回复", timeout_after=2.2):
    tap(contains="自动回复", timeout_after=2.2)
save("s8_reply")
go_tab("我的")

# Chat via role card 小林
go_tab("角色")
tap(text="小林", timeout_after=2.5)
save("s7_chat")

# Memory via top-right ... menu (coordinates on 1080x2400 screen: x=1015, y=120)
run("shell","input","tap","1015","120")
time.sleep(1.2)
if tap(contains="记忆库与滚动摘要", timeout_after=2.0):
    time.sleep(1)
    save("s9_memory")
else:
    print("memory menu fallback")

# Open AI setup also good; now check launcher drawer icon
run("shell","input","keyevent","KEYCODE_HOME")
time.sleep(1.5)
run("shell","input","swipe","540","1900","540","650","350")
time.sleep(1.5)
save("drawer_all")
tap(text="solace", timeout_after=0) # DO NOT tap label? tap() clicks! Avoid!
