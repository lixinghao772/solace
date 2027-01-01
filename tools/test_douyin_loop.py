import sys, os, time, subprocess, json, re, html

sys.path.insert(0, r"D:/workroom/yuwen/tools")
import ui_auto

PKG = "com.yuwen.warm.debug"
FD = "com.ss.android.ugc.aweme"
ADB = ui_auto.ADB
DEV = ui_auto.DEV
results = []

def check(name, cond, detail=""):
    results.append((name, bool(cond)))
    print(f"[{'PASS' if cond else 'FAIL'}] {name} {detail}", flush=True)

def adb(cmd, timeout=60):
    return subprocess.run([ADB, "-s", DEV] + cmd, capture_output=True, timeout=timeout, env=dict(os.environ, MSYS_NO_PATHCONV="1")).stdout.decode("utf-8", "ignore")

def shot(name):
    data = subprocess.run([ADB, "-s", DEV, "exec-out", "screencap", "-p"], capture_output=True).stdout
    open(r"D:/workroom/yuwen/shots_v3/" + name, "wb").write(data)

adb(["reverse", "tcp:18080", "tcp:18080"])
# 清理本地 Mock 请求记录文件
open(r"D:/workroom/yuwen/test_out/reply_mock.jsonl", "w").close()

# 把 settings baseUrl 指向 Mock（设置文件在进程停止后改，只改 settings_json 不含 NLS 服务的并发缓存问题——因为改完立即启动）
# 先确保进程停止后一次性写完
s_raw = adb(["exec-out", "run-as", PKG, "cat", "shared_prefs/yuwen_app_settings_v1.xml"])
m = re.search(r'name="settings_json"[^>]*>(.*?)</string>', s_raw, re.S)
s_obj = json.loads(html.unescape(m.group(1)))
s_obj.update({"baseUrl": "http://127.0.0.1:18080/v1", "chatModel": "deepseek-flash", "liteModel": "deepseek-flash", "presetKind": "DEEPSEEK", "onboardDone": True})
j = json.dumps(s_obj, ensure_ascii=False)
import tempfile
local_sp = os.path.join(tempfile.gettempdir(), "yw_set_llm.xml")
open(local_sp, "w", encoding="utf-8").write(f"<?xml version='1.0' encoding='utf-8' ?><map><string name=\"settings_json\">{html.escape(j, quote=False)}</string></map>")
adb(["shell", "am", "force-stop", PKG]); time.sleep(2.5)
adb(["push", local_sp, "/data/local/tmp/yw_set_llm.xml"])
adb(["shell", f"run-as {PKG} sh -c 'cat /data/local/tmp/yw_set_llm.xml > shared_prefs/yuwen_app_settings_v1.xml'"])
adb(["shell", "am", "start", "-W", "-n", PKG + "/com.yuwen.app.MainActivity"]); time.sleep(4.0)

# 授权通知监听
adb(["shell", "cmd", "notification", "allow_listener", f"{PKG}/com.yuwen.app.reply.ReplyNotificationListenerService"])
time.sleep(1.0)

# 导航到自动回复页（全部走 UI 设置 ReplyBotStore.update，避免 SharedPreferences 内存缓存竞态）
for _ in range(5):
    if any(n['text'] == '角色' and n['cy'] > 2100 for n in ui_auto.nodes()):
        break
    ui_auto.sh("input keyevent 4"); time.sleep(1.0)
for n in ui_auto.nodes():
    if n['text'] == '我的' and n['cy'] > 2100:
        ui_auto.tap(n['cx'], n['cy']); break
time.sleep(1.2)
for n in ui_auto.nodes():
    if n['text'] == '小号自动回复':
        ui_auto.tap(n['cx'], n['cy']); break
time.sleep(1.5)

def switch_state_near(title_text):
    ns = ui_auto.nodes()
    label = next((n for n in ns if n['text'] == title_text), None)
    if not label: return None, None
    sw = next((n for n in ns if "Switch" in n['cls'] and abs(n['cy'] - label['cy']) < 80), None)
    return label, sw

def set_switch(title_text, want):
    label, sw = switch_state_near(title_text)
    if sw is None: return False
    if sw['checked'] != want:
        ui_auto.sh(f"input tap {sw['cx']} {sw['cy']}"); time.sleep(0.6)
    _, sw2 = switch_state_near(title_text)
    return sw2 and sw2['checked'] == want

# 1. 勾选抖音（现在模拟抖音已安装）
ok_dy = set_switch("抖音", True)
check("UI 勾选「抖音」应用开关生效", ok_dy)
# 2. 免打扰先关掉以便测试
set_switch("免打扰时段不回", False)
# 3. 白名单填测试大号
ns = ui_auto.nodes()
wl_label = next((n for n in ns if n['text'].startswith("白名单昵称")), None)
ets = [n for n in ns if n['cls'] == 'android.widget.EditText']
if wl_label:
    below = [e for e in ets if e['cy'] > wl_label['cy']]
    target = min(below, key=lambda e: e['cy']) if below else ets[0]
    ui_auto.type_unicode(target, "测试大号")
    ui_auto.hide_kb()
time.sleep(0.6)
# 4. 切到「全自动直接发」
seg = next((n for n in ui_auto.nodes() if n['text'] == '全自动直接发'), None)
if seg: ui_auto.tap(seg['cx'], seg['cy']); time.sleep(0.6)
# 5. 开启顶部总开关（回到顶部）
for _ in range(4):
    ui_auto.sh("input swipe 24 700 24 1700 200"); time.sleep(0.4)
ok_run = set_switch("自动回复已开启", True) or set_switch("自动回复未开启", True)
check("总开关开启为运行中状态", has_text := ("自动回复已开启" in ui_auto.texts()))
shot("v3_douyin_bot_ready_ui.png")

# 核对落盘 cfg
cfg_xml = adb(["shell", f"run-as {PKG} cat shared_prefs/yuwen_reply_bot_v1.xml"])
print("live cfg xml:", cfg_xml[:450], flush=True)

# 清除模拟抖音旧的回复记录
adb(["shell", f"run-as {FD} rm -f files/last_reply.txt"])
adb(["logcat", "-c"])

# 用模拟抖音包名发出私信通知，然后切回主屏幕（不在抖音前台）
adb(["shell", f'am start -n {FD}/.FakeDouyinActivity --es sender 测试大号 --es msg 今晚有空出来吃个面不'])
time.sleep(0.8)
adb(["shell", "input", "keyevent", "3"])
time.sleep(9.0)

reply_file = adb(["shell", f"run-as {FD} cat files/last_reply.txt"]).strip()
print("FakeDouyin received file content:", repr(reply_file), flush=True)
check("端到端：抖音包名私信 → 余温后台 AI → RemoteInput 直发 → 模拟抖音真实收到中文回复",
      "今晚七点老地方" in reply_file, reply_file)

# 核对模拟抖音通知栏收到了回复请求体且关思考
lines = open(r"D:/workroom/yuwen/test_out/reply_mock.jsonl", encoding="utf-8").read().strip().splitlines()
reqs = [json.loads(l) for l in lines if l.strip()]
check("模拟抖音自动回复的模型请求已关闭 thinking 且生成短句", len(reqs) >= 1 and reqs[-1].get("thinking", {}).get("type") == "disabled", f"requests={len(reqs)}")

# 白名单外的人（陌生人）不应再回复（timestamp 不变）
adb(["shell", f'am start -n {FD}/.FakeDouyinActivity --es sender 陌生人小李 --es msg 陌生人发的测试私信'])
time.sleep(0.5)
adb(["shell", "input", "keyevent", "3"])
time.sleep(6.0)
reply_file2 = adb(["shell", f"run-as {FD} cat files/last_reply.txt"]).strip()
check("白名单外的私信被拦截，模拟抖音未收到第二条回复", reply_file2 == reply_file, "unchanged=" + str(reply_file2 == reply_file))

# 把余温打开到自动回复页，截日志页面
adb(["shell", f'am start -n {PKG}/com.yuwen.app.MainActivity'])
time.sleep(1.5)
for _ in range(8):
    if any("实时运行记录" in t for t in ui_auto.texts()):
        break
    ui_auto.sh("input swipe 24 1950 24 650 130"); time.sleep(0.5)
for _ in range(2):
    if any("已自动回复" in t for t in ui_auto.texts()): break
    ui_auto.sh("input swipe 24 1500 24 950 150"); time.sleep(0.5)
shot("v3_douyin_e2e_success_logs.png")
ts = [t for t in ui_auto.texts() if "自动回复" in t or "后台直发" in t or "今晚七点" in t]
print("UI visible reply log lines:", ts, flush=True)
check("余温 UI 实时运行记录显示「后台直发」成功", any("后台直发" in t for t in ts), str(ts))

print("DOUYIN LOOP SUMMARY:", len(results), "total,", len([r for r in results if not r[1]]), "failed", flush=True)
