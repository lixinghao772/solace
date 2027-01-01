import sys, time, subprocess, os
sys.path.insert(0, r"D:/workroom/yuwen/tools")
import ui_auto

ADB = ui_auto.ADB
DEV = ui_auto.DEV
PKG = "com.yuwen.warm.debug"

def adb(cmd):
    return subprocess.run([ADB, "-s", DEV] + cmd, capture_output=True, text=True, env=dict(os.environ, MSYS_NO_PATHCONV="1")).stdout

def pid():
    return adb(["shell", "pidof", PKG]).strip()

def find(pred, timeout=5):
    t0 = time.time()
    while time.time() - t0 < timeout:
        for n in ui_auto.nodes():
            if pred(n): return n
        time.sleep(0.4)
    return None

# 确保在自动回复页自测区
for _ in range(4):
    if find(lambda n: "① AI 人设自测" in n['text'], 0.6):
        break
    ui_auto.sh("input swipe 24 1950 24 650 130")
    time.sleep(0.7)

print("PID before:", pid(), flush=True)
# 点 ②
b2 = find(lambda n: n['text'] == "② 通知直回自测", 4)
print("b2 node:", b2, flush=True)
if b2:
    ui_auto.sh(f"input tap {b2['cx']} {b2['cy']}")
for i in range(10):
    time.sleep(1.0)
    # 下拉一点看自测按钮下方的横幅
    ui_auto.sh("input swipe 24 1800 24 1450 180")
    time.sleep(0.3)
    matches = [t for t in ui_auto.texts() if ("验证" in t or "自测" in t or "ACK" in t or "超时" in t) and len(t) < 160]
    print(f"[{i+1}s] pid={pid()} matches={matches}", flush=True)
    if any("真机验证通过" in t or "失败" in t or "超时" in t or "异常" in t for t in matches):
        break

# 点 ③
b3 = find(lambda n: "③ 推一张草稿卡片" in n['text'], 4)
print("b3 node:", b3, flush=True)
if b3:
    ui_auto.sh(f"input tap {b3['cx']} {b3['cy']}")
time.sleep(1.2)
ui_auto.sh("cmd statusbar expand-notifications")
time.sleep(1.5)
sb = find(lambda n: n['text'] == '发送' and n['cls'] == 'android.widget.Button', 3)
print("shade 发送 btn:", sb, flush=True)
if sb:
    ui_auto.sh(f"input tap {sb['cx']} {sb['cy']}")
time.sleep(2.0)
print("PID after shade click:", pid(), flush=True)
adb(["shell", "am", "start", "-n", PKG + "/com.yuwen.app.MainActivity"])
time.sleep(1.5)
ui_auto.sh("input swipe 24 1800 24 1350 180")
time.sleep(0.6)
print("final texts tail:", [t for t in ui_auto.texts() if len(t) < 160][-25:], flush=True)

# 外部通知不带 -c 测试
adb(["shell", "cmd", "notification", "post", "-t", "测试大号", "ext_live_1", "外部白名单消息：周末去看电影吗？"])
time.sleep(8.0)
print("after external post, logs in SP tail:", adb(["shell", "run-as " + PKG + " cat shared_prefs/yuwen_reply_bot_v1.xml"])[-1800:], flush=True)
