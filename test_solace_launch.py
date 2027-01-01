import subprocess, time, os
from pathlib import Path

ADB = r"D:/workroom/.toolchain/sdk/platform-tools/adb.exe"
FF = r"D:/workroom/ustc_video/ffmpeg.exe"
APK = r"D:/workroom/yuwen/solace-v0.4.0-debug.apk"
OUT = Path(r"D:/workroom/yuwen/shots_solace")
OUT.mkdir(exist_ok=True)
SER = "emulator-5554"

def run(*args, timeout=60):
    r = subprocess.run([ADB, "-s", SER] + list(args), capture_output=True, timeout=timeout)
    return r.stdout

def cap(name):
    data = run("exec-out", "screencap", "-p", timeout=30)
    (OUT / name).write_bytes(data)

print("installing...")
r = subprocess.run([ADB, "-s", SER, "install", "-r", APK], capture_output=True, text=True, timeout=180)
print(r.stdout, r.stderr)
assert "Success" in r.stdout

print(run("shell", "pm", "list", "packages").decode(errors="ignore").count("com.yuwen.warm.debug"))
# static splash frames via debug extra
for pval, tag in [("0.10", "01_reveal_early"), ("0.24", "02_reveal_mid"), ("0.52", "03_full_wordmark")]:
    run("shell", "am", "force-stop", "com.yuwen.warm.debug")
    time.sleep(0.4)
    run("shell", "am", "start", "-n", "com.yuwen.warm.debug/com.yuwen.app.MainActivity", "--ef", "debug_splash_progress", pval)
    time.sleep(2.2)
    cap(f"{tag}.png")
    print("captured", tag)

# real cold start screenrecord
run("shell", "am", "force-stop", "com.yuwen.warm.debug")
time.sleep(0.5)
rec = subprocess.Popen([ADB, "-s", SER, "shell", "screenrecord", "--time-limit", "5", "/sdcard/solace_cold.mp4"], stdout=subprocess.PIPE, stderr=subprocess.PIPE)
time.sleep(0.6)
run("shell", "am", "start", "-n", "com.yuwen.warm.debug/com.yuwen.app.MainActivity")
rec.wait(timeout=20)
run("pull", "/sdcard/solace_cold.mp4", str(OUT / "solace_cold.mp4"))
time.sleep(0.5)
cap("04_after_cold_landing.png")

for t, name in [(0.4,"vid_04"),(0.8,"vid_08"),(1.3,"vid_13"),(1.9,"vid_19"),(3.0,"vid_30"),(4.5,"vid_45")]:
    subprocess.run([FF, "-y", "-v", "error", "-ss", str(t), "-i", str(OUT/"solace_cold.mp4"), "-frames:v", "1", str(OUT/f"{name}.png")], check=True)

# go home and find solace icon on launcher
run("shell", "input", "keyevent", "KEYCODE_HOME")
time.sleep(1.5)
run("shell", "uiautomator", "dump", "/sdcard/ui_launcher.xml")
xml = run("exec-out", "cat", "/sdcard/ui_launcher.xml").decode(errors="ignore")
(OUT / "launcher_ui.xml").write_text(xml, encoding="utf-8")
import re
m = re.search(r'text="solace"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
if not m:
    # try swipe to next home page
    run("shell", "input", "swipe", "900", "1200", "200", "1200", "300")
    time.sleep(1.2)
    run("shell", "uiautomator", "dump", "/sdcard/ui_launcher.xml")
    xml = run("exec-out", "cat", "/sdcard/ui_launcher.xml").decode(errors="ignore")
    m = re.search(r'text="solace"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
cap("05_launcher_icon.png")
print("solace on launcher found:", bool(m), m.groups() if m else None)
if m:
    x=(int(m.group(1))+int(m.group(3)))//2
    y=(int(m.group(2))+int(m.group(4)))//2
    run("shell", "input", "tap", str(x), str(y-100))
    time.sleep(2.5)
    cap("06_launched_by_tapping_icon.png")
print("done")
