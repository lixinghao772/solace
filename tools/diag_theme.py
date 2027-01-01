import sys, time, json, re, html, subprocess
sys.path.insert(0, r"D:/workroom/yuwen/tools")
import ui_auto

PKG = "com.yuwen.warm.debug"
def get_sp():
    out = subprocess.run([ui_auto.ADB, "-s", ui_auto.DEV, "exec-out", "run-as", PKG, "cat", "shared_prefs/yuwen_app_settings_v1.xml"], capture_output=True, env=dict(__import__('os').environ, MSYS_NO_PATHCONV="1")).stdout.decode("utf-8", "ignore")
    m = re.search(r'name="settings_json"[^>]*>(.*?)</string>', out, re.S)
    return json.loads(html.unescape(m.group(1))) if m else {}

ui_auto.sh("am force-stop " + PKG)
time.sleep(1)
ui_auto.sh("am start -n " + PKG + "/com.yuwen.app.MainActivity")
time.sleep(4)

ns = ui_auto.nodes()
for n in ns:
    if 120 < n['cy'] < 260:
        print("top node:", n['text'], n['desc'], n['bounds'], "clickable=", n['clickable'], flush=True)

print("before themeIndex:", get_sp().get("themeIndex"), flush=True)
# find outer clickable box containing the icon point
icon = [n for n in ns if n['desc'] == '切换深浅色'][0]
cx, cy = icon['cx'], icon['cy']
clickables = [n for n in ns if n['clickable'] and n['bounds'].split('[')[1].split(',')[0] and abs(n['cx'] - cx) < 30 and abs(n['cy'] - cy) < 30]
print("clickables near:", clickables, flush=True)
ui_auto.sh(f"input tap {cx} {cy}")
time.sleep(2.0)
print("after themeIndex:", get_sp().get("themeIndex"), flush=True)
data = subprocess.run([ui_auto.ADB, "-s", ui_auto.DEV, "exec-out", "screencap", "-p"], capture_output=True).stdout
open(r"D:/workroom/yuwen/shots_v3/03_home_dark_glass.png", "wb").write(data)
