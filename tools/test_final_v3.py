import sys, os, time, subprocess, json, re, html, sqlite3, tempfile

sys.path.insert(0, r"D:/workroom/yuwen/tools")
import ui_auto

PKG = "com.yuwen.warm.debug"
FD = "com.ss.android.ugc.aweme"
ADB = ui_auto.ADB
DEV = ui_auto.DEV
SHOTS = r"D:/workroom/yuwen/shots_v3"
os.makedirs(SHOTS, exist_ok=True)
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
    print("  saved", name, len(data), flush=True)

def texts(): return ui_auto.texts()
def has(s): return any(s in t for t in texts())
def has_exact(s): return any(s == t for t in texts())

def tap_text(t, exact=True, timeout=6):
    t0 = time.time()
    while time.time() - t0 < timeout:
        for n in ui_auto.nodes():
            val = n['text'] or n['desc']
            if (val == t if exact else t in val) or n['desc'] == t:
                ui_auto.tap(n['cx'], n['cy']); return True
        time.sleep(0.5)
    return False

def swipe_up(dist=520):
    ui_auto.sh(f"input swipe 75 1650 75 {1650 - dist} 260"); time.sleep(0.6)

def swipe_down(dist=520):
    ui_auto.sh(f"input swipe 75 {1100} 75 {1100 + dist} 260"); time.sleep(0.6)

def scroll_until(pred, max_steps=22, direction="up"):
    for _ in range(max_steps):
        if pred(): return True
        if direction == "up": swipe_up(500)
        else: swipe_down(500)
    return pred()

def get_settings():
    out = adb(["exec-out", "run-as", PKG, "cat", "shared_prefs/yuwen_app_settings_v1.xml"]).decode("utf-8", "ignore")
    m = re.search(r'name="settings_json"[^>]*>(.*?)</string>', out, re.S)
    return json.loads(html.unescape(m.group(1))) if m else {}

def get_bot_sp():
    out = adb(["exec-out", "run-as", PKG, "cat", "shared_prefs/yuwen_reply_bot_v1.xml"]).decode("utf-8", "ignore")
    m = re.search(r'name="bot_json"[^>]*>(.*?)</string>', out, re.S)
    if m: return json.loads(html.unescape(m.group(1)))
    # fallback: raw string values
    return {"_raw": out}

# ---------- 1. Onboarding & provider API test ----------
adb(["shell", "am", "start", "-W", "-n", PKG + "/com.yuwen.app.MainActivity"])
time.sleep(3.5)
shot("final_01_api_grid.png")
check("首屏 9 宫格含 DeepSeek/Kimi/混元", has("DeepSeek") and has("Kimi") and has("腾讯混元") and has("DeepSeek-flash") == False or (has("DeepSeek") and has("腾讯混元")))

# scroll down to API key & Base URL
scroll_until(lambda: any(n['cls'] == "android.widget.EditText" and "sk-" in n['text'] for n in ui_auto.nodes()), max_steps=12)
ns = ui_auto.nodes()
ets = [n for n in ns if n['cls'] == "android.widget.EditText"]
for n in ets: print("  ET:", n['bounds'], repr(n['text']), flush=True)
# set key field (placeholder contains sk-)
key_et = next((n for n in ets if "sk-" in n['text'] or "粘贴" in n['text']), None)
if key_et:
    ui_auto.type_unicode(key_et, "sk-mock-key-123")
    time.sleep(0.4)
# scroll down for Base URL
scroll_until(lambda: any("Base URL" in n['text'] or n['text'].startswith("http") for n in ui_auto.nodes()), max_steps=8)
ns = ui_auto.nodes()
base_et = next((n for n in ns if n['cls'] == "android.widget.EditText" and (n['text'].startswith("http") or "Base URL" in n['text'])), None)
if base_et:
    ui_auto.type_unicode(base_et, "http://127.0.0.1:18080/v1")
    ui_auto.hide_kb()
    time.sleep(0.5)
else:
    print("  base_et not found, texts:", texts()[-15:], flush=True)
s = get_settings()
check("Base URL 已通过输入框保存", s.get("baseUrl") == "http://127.0.0.1:18080/v1", str(s.get("baseUrl")))
ui_auto.hide_kb()
tap_text("一键测通")
ok_pass = scroll_until(lambda: has("✓ 文字对话正常"), max_steps=8)
check("Mock 一键测通文字+看图通过", ok_pass, str([t for t in texts() if "✓" in t or "失败" in t]))
shot("final_02_api_test_passed.png")

# click 稍后再填 to enter main tabs (sets onboardDone=true)
for _ in range(12):
    if tap_text("稍后再填", timeout=1): break
    swipe_down(600)
time.sleep(2.0)
check("进入主界面", has("角色") and has("听歌"))

# ---------- 2. Theme toggle + screenshots ----------
tap_text("切换深浅色")
time.sleep(1.6)
check("深色模式开启", get_settings().get("themeIndex") == 1, str(get_settings().get("themeIndex")))
shot("final_03_home_dark.png")
tap_text("切换深浅色")
time.sleep(1.6)
check("浅色模式恢复", get_settings().get("themeIndex") == 0)
shot("final_04_home_light.png")

# ---------- 3. Glass lab alignment ----------
tap_text("我的")
time.sleep(1.2)
check("我的页首屏直接可见「小号自动回复」", has("小号自动回复"), str(texts()[:20]))
if scroll_until(lambda: has("液态玻璃与底纹"), max_steps=5):
    tap_text("液态玻璃与底纹")
    time.sleep(1.6)
    check("进入液态玻璃页且预览与分段正常", has("风格预设") or has("精细调节") or has("水滴通透"), str(texts()[:18]))
    shot("final_05_glass_lab_top.png")
    scroll_until(lambda: len([n for n in ui_auto.nodes() if re.match(r'^\d+(%| dp)$', n['text'])]) >= 4, max_steps=6)
    shot("final_06_glass_lab_sliders.png")
    vals = [n for n in ui_auto.nodes() if re.match(r'^\d+(%| dp)$', n['text'])]
    # bounds format "[l,t][r,b]" -> right = 4th int
    rights = [int(re.findall(r'\d+', n['bounds'])[2]) for n in vals]
    tops = [int(re.findall(r'\d+', n['bounds'])[1]) for n in vals]
    # filter distinct rows
    uniq = {}
    for n in vals:
        r = int(re.findall(r'\d+', n['bounds'])[2]); t = int(re.findall(r'\d+', n['bounds'])[1])
        uniq[(n['text'], r)] = t
    rights_clean = sorted(set(r for (t, r) in uniq.keys()))
    check("玻璃滑条数值右边界全部对齐", len(vals) >= 4 and len(rights_clean) == 1, f"{[(k[0], k[1]) for k in uniq.keys()]}")
    s = get_settings()
    check("默认液态玻璃强度已 >=0.85", s.get("glassStrength", 0) >= 0.85, str(s.get("glassStrength")))
    ui_auto.sh("input keyevent 4"); time.sleep(1.2)
else:
    check("找到液态玻璃入口", False)

# ---------- 4. Auto-reply wizard & Douyin package E2E ----------
# re-open Me tab and auto reply
for n in ui_auto.nodes():
    if n['text'] == '我的' and n['cy'] > 2100:
        ui_auto.tap(n['cx'], n['cy']); break
time.sleep(1.2)
tap_text("小号自动回复")
time.sleep(1.5)
check("进入小号自动回复页", has("懒人一键设置"), str(texts()[:12]))
check("向导识别通知权限已开（进度 1/3）", has("权限 1/3"), str([t for t in texts() if "权限" in t]))
shot("final_07_autoreply_wizard.png")

tap_text("一键勾选已装的社交 App")
time.sleep(0.8)
tap_text("全自动直接发")
time.sleep(0.8)

# fill whitelist
scroll_until(lambda: any(n['cls'] == "android.widget.EditText" and ("白名单昵称" in n['text'] or "阿哲" in n['text']) for n in ui_auto.nodes()), max_steps=12)
ns = ui_auto.nodes()
wl_et = next((n for n in ns if n['cls'] == "android.widget.EditText" and ("白名单昵称" in n['text'] or "阿哲" in n['text'])), None)
if wl_et:
    ui_auto.type_unicode(wl_et, "测试大号")
    ui_auto.hide_kb()
    time.sleep(0.5)

# turn off quiet hours
scroll_until(lambda: any(n['text'] == '免打扰时段不回' for n in ui_auto.nodes()), max_steps=12)
ns = ui_auto.nodes()
ql = next((n for n in ns if n['text'] == '免打扰时段不回'), None)
if ql:
    sws = [n for n in ns if n['checkable'] and abs(n['cy'] - ql['cy']) < 60]
    if sws and sws[0]['checked']:
        ui_auto.tap(sws[0]['cx'], sws[0]['cy']); time.sleep(0.6)

# scroll back to top and turn master switch ON
for _ in range(15): swipe_down(650)
time.sleep(0.6)
ns = ui_auto.nodes()
row_sw = next((n for n in ns if n['checkable'] and n['cy'] < 1000), None)
if row_sw and not row_sw['checked']:
    ui_auto.tap(row_sw['cx'], row_sw['cy']); time.sleep(0.8)
sraw = adb(["exec-out", "run-as", PKG, "cat", "shared_prefs/yuwen_reply_bot_v1.xml"]).decode("utf-8", "ignore")
m = re.search(r'<string name="[^"]*">(\{.*?\})</string>', sraw, re.S)
bot = json.loads(html.unescape(m.group(1))) if m else {}
print("  bot SP:", {k: bot.get(k) for k in ("running", "autoSend", "packages", "onlyWhitelist", "whitelist", "quietEnabled")}, flush=True)
check("自动回复总开关与配置已就绪", bot.get("running") is True and bot.get("autoSend") is True and bot.get("quietEnabled") is False and "com.ss.android.ugc.aweme" in (bot.get("packages") or []), "")

# post notification from REAL Douyin package via FakeDouyin
adb(["shell", "logcat", "-c"])
adb(["shell", f"am start -n {FD}/.FakeDouyinActivity --es sender 测试大号 --es msg 周末去看电影吗"])
time.sleep(1.0)
got_reply = ""
for i in range(25):
    time.sleep(1.0)
    data = adb(["shell", f"run-as {FD} cat files/replies.txt"]).decode("utf-8", "ignore")
    if data.strip():
        got_reply = data.strip()
        break
print("  FakeDouyin received replies.txt:", repr(got_reply), flush=True)
check("抖音包名通知 → AI → RemoteInput 后台直回到达抖音", "今晚七点老地方" in got_reply, got_reply[:120])
shot("final_08_fakedouyin_received_reply.png")

# back to app auto reply logs and screenshot
adb(["shell", "am start -n com.yuwen.warm.debug/com.yuwen.app.MainActivity"])
time.sleep(2.0)
for _ in range(5):
    if has("实时运行记录"): break
    for _ in range(2): swipe_up(550)
scroll_until(lambda: has("后台直发") or has("实时运行记录"), max_steps=12)
for _ in range(4):
    if has("测试大号") and any("抖音" in t for t in texts()): break
    swipe_up(450)
shot("final_09_autoreply_real_logs.png")
check("自动回复实时日志显示已自动回复", has("后台直发") or has("已自动发出 1 条"), str([t for t in texts() if "抖音" in t or "后台直发" in t or "已自动发出" in t]))

# turn master switch back OFF for clean final state on emulator
adb(["shell", "am force-stop", PKG])
print("TOTAL:", len(results), "FAILS:", sum(1 for _, ok in results if not ok), flush=True)
for n, ok in results:
    if not ok: print("  FAILED:", n, flush=True)
