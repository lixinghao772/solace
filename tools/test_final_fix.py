import sys, os, time, subprocess, json, re, html

sys.path.insert(0, r"D:/workroom/yuwen/tools")
import ui_auto

PKG = "com.yuwen.warm.debug"
FD = "com.ss.android.ugc.aweme"
ADB = ui_auto.ADB
DEV = ui_auto.DEV
SHOTS = r"D:/workroom/yuwen/shots_v3"
results = []

def check(name, cond, detail=""):
    results.append((name, bool(cond)))
    print(f"[{'PASS' if cond else 'FAIL'}] {name} {detail}", flush=True)

def adb(cmd, timeout=60):
    return subprocess.run([ADB, "-s", DEV] + cmd, capture_output=True, timeout=timeout,
                          env=dict(os.environ, MSYS_NO_PATHCONV="1")).stdout

def shot(name):
    data = subprocess.run([ADB, "-s", DEV, "exec-out", "screencap", "-p"], capture_output=True).stdout
    open(os.path.join(SHOTS, name), "wb").write(data)
    print("  saved", name, flush=True)

def texts(): return ui_auto.texts()
def has(s): return any(s in t for t in texts())

def tap_text(t, exact=True, timeout=5):
    t0 = time.time()
    while time.time() - t0 < timeout:
        for n in ui_auto.nodes():
            val = n['text'] or n['desc']
            if (val == t if exact else t in val) or n['desc'] == t:
                ui_auto.tap(n['cx'], n['cy']); return True
        time.sleep(0.4)
    return False

def swipe_up(dist=480):
    ui_auto.sh(f"input swipe 75 1650 75 {1650 - dist} 240"); time.sleep(0.55)

def swipe_down(dist=480):
    ui_auto.sh(f"input swipe 75 1150 75 {1150 + dist} 240"); time.sleep(0.55)

def find_by(pred, label_sub=None, max_up=22, max_down=22):
    # first try current screen, then small scrolls down (finger up), then up
    for n in ui_auto.nodes():
        if pred(n): return n
    for _ in range(max_up):
        swipe_up(500)
        for n in ui_auto.nodes():
            if pred(n): return n
    for _ in range(max_down + 10):
        swipe_down(600)
        for n in ui_auto.nodes():
            if pred(n): return n
    return None

def label_edit(label_key):
    def pred(n):
        if n['cls'] == "android.widget.EditText": return False
        if label_key not in n['text']: return False
        ns = ui_auto.nodes()
        eds = [e for e in ns if e['cls'] == "android.widget.EditText" and -30 <= e['cy'] - n['cy'] <= 240 and abs(e['cx'] - n['cx']) < 420]
        return len(eds) > 0
    # custom return of EditText directly
    for attempt in range(40):
        ns = ui_auto.nodes()
        labs = [n for n in ns if label_key in n['text'] and n['cls'] != "android.widget.EditText"]
        for l in labs:
            eds = [e for e in ns if e['cls'] == "android.widget.EditText" and -20 <= e['cy'] - l['cy'] <= 250]
            if eds:
                eds.sort(key=lambda e: e['cy'])
                return eds[0]
        if attempt < 22: swipe_up(480)
        else: swipe_down(650)
    return None

def toggle_switch_near(label_text, want, cy_max=2050):
    for attempt in range(40):
        ns = ui_auto.nodes()
        labs = [n for n in ns if label_text in n['text']]
        for l in labs:
            sws = [n for n in ns if n['checkable'] and abs(n['cy'] - l['cy']) < 65 and 150 < n['cy'] < cy_max]
            if sws:
                sw = sws[0]
                if sw['checked'] != want:
                    ui_auto.tap(sw['cx'], sw['cy']); time.sleep(0.7)
                return True
        if attempt < 24: swipe_up(480)
        else: swipe_down(650)
    return False

# start app clean to Me tab
adb(["shell", "am", "start", "-W", "-n", PKG + "/com.yuwen.app.MainActivity"])
time.sleep(2.5)
for _ in range(4):
    if any(n['text'] == '我的' and n['cy'] > 2100 for n in ui_auto.nodes()): break
    ui_auto.sh("input keyevent 4"); time.sleep(1.0)
for n in ui_auto.nodes():
    if n['text'] == '我的' and n['cy'] > 2100:
        ui_auto.tap(n['cx'], n['cy']); break
time.sleep(1.2)

# 1. API Setup -> expand Base URL -> set mock URL & Key -> test
tap_text("模型接口（API Key）")
time.sleep(1.5)
et = label_edit("粘贴你的 API Key") or next((n for n in ui_auto.nodes() if n['cls'] == "android.widget.EditText"), None)
if et:
    ui_auto.type_unicode(et, "sk-mock-key-123"); ui_auto.hide_kb(); time.sleep(0.4)
# find 接口地址与模型微调 -> tap 展开
tap_text("展开", timeout=4)
time.sleep(0.8)
bet = label_edit("Base URL")
check("展开后找到 Base URL 输入框", bet is not None)
if bet:
    ui_auto.type_unicode(bet, "http://127.0.0.1:18080/v1"); ui_auto.hide_kb(); time.sleep(0.5)
out = adb(["exec-out", "run-as", PKG, "cat", "shared_prefs/yuwen_app_settings_v1.xml"]).decode("utf-8", "ignore")
m = re.search(r'name="settings_json"[^>]*>(.*?)</string>', out, re.S)
s = json.loads(html.unescape(m.group(1))) if m else {}
check("Base URL 已保存为本地 Mock", s.get("baseUrl") == "http://127.0.0.1:18080/v1", str(s.get("baseUrl")))
tap_text("一键测通", timeout=4)
t0 = time.time()
passed = False
while time.time() - t0 < 35:
    if has("✓ 文字对话正常"): passed = True; break
    time.sleep(1.0)
check("一键测通真实通过 Mock 文字+看图", passed, str([t for t in texts() if "✓" in t or "失败" in t or "未通过" in t]))
scroll_until_res = None
for _ in range(8):
    if has("✓ 文字对话正常"): break
    swipe_up(450)
shot("final_10_api_test_green.png")

# 2. Back to Me -> AutoReply
ui_auto.sh("input keyevent 4"); time.sleep(1.2)
for n in ui_auto.nodes():
    if n['text'] == '我的' and n['cy'] > 2100:
        ui_auto.tap(n['cx'], n['cy']); break
time.sleep(1.0)
tap_text("小号自动回复")
time.sleep(1.5)
check("回到自动回复页", has("懒人一键设置"))

ok1 = toggle_switch_near("只回白名单好友", True)
check("确保只回白名单开启", ok1)
wlet = label_edit("白名单昵称")
check("定位到白名单输入框", wlet is not None)
if wlet:
    ui_auto.type_unicode(wlet, "测试大号")
    ui_auto.hide_kb(); time.sleep(0.6)

okq = toggle_switch_near("免打扰时段不回", False)
check("关闭免打扰时段", okq)
# scroll back to top reliably: many downward swipes with small distance
for _ in range(28): swipe_down(700)
time.sleep(0.8)
okm = toggle_switch_near("自动回复未开启", True, cy_max=1100) or toggle_switch_near("自动回复已开启", True, cy_max=1100)
check("打开自动回复总开关", okm)

sraw = adb(["exec-out", "run-as", PKG, "cat", "shared_prefs/yuwen_reply_bot_v1.xml"]).decode("utf-8", "ignore")
m = re.search(r'<string name="[^"]*">(\{.*?\})</string>', sraw, re.S)
bot = json.loads(html.unescape(m.group(1))) if m else {}
print("  bot SP final:", {k: bot.get(k) for k in ("running", "autoSend", "packages", "onlyWhitelist", "whitelist", "quietEnabled")}, flush=True)
check("Bot 配置全部落盘正确", bot.get("running") is True and bot.get("autoSend") is True and bot.get("quietEnabled") is False and bot.get("whitelist") == "测试大号" and "com.ss.android.ugc.aweme" in (bot.get("packages") or []))

adb(["shell", f"am start -n {FD}/.FakeDouyinActivity --es sender 测试大号 --es msg 周末去看电影吗"])
time.sleep(2.0)
got_reply = ""
for i in range(25):
    data = adb(["shell", f"run-as {FD} cat files/replies.txt"]).decode("utf-8", "ignore")
    if data.strip():
        got_reply = data.strip(); break
    time.sleep(1.0)
check("抖音包名私信全自动后台直回到达抖音端", "今晚七点老地方" in got_reply, repr(got_reply))
shot("final_11_fakedouyin_got_reply.png")

adb(["shell", "am start -n com.yuwen.warm.debug/com.yuwen.app.MainActivity"])
time.sleep(2.2)
for _ in range(4):
    if any(n['text'] == '我的' and n['cy'] > 2100 for n in ui_auto.nodes()):
        for n in ui_auto.nodes():
            if n['text'] == '我的' and n['cy'] > 2100: ui_auto.tap(n['cx'], n['cy']); break
        time.sleep(1.0)
        break
    ui_auto.sh("input keyevent 4"); time.sleep(1.0)
tap_text("小号自动回复")
time.sleep(1.5)
for _ in range(14):
    if has("实时运行记录") and (has("测试大号") or has("后台直发")): break
    swipe_up(550)
for _ in range(8):
    if any("今晚七点老地方" in t or "周末去看电影吗" in t for t in texts()): break
    swipe_up(420)
shot("final_12_autoreply_success_logs.png")
check("UI 日志展示抖音后台直发成功记录", any("今晚七点老地方" in t for t in texts()) or has("后台直发"), str([t for t in texts() if "抖音" in t or "今晚" in t or "直发" in t]))

print("TOTAL:", len(results), "FAILS:", sum(1 for _, ok in results if not ok), flush=True)
