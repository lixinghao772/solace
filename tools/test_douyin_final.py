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

def find_switch_for_label(label_text):
    ns = ui_auto.nodes()
    labels = [n for n in ns if n['text'] == label_text]
    for lbl in labels:
        # Switch 类名在 uiautomator 里查看：所有 checkable 节点
        switches = [n for n in ns if (n['checkable'] or 'Switch' in n['cls']) and abs(n['cy'] - lbl['cy']) < 90 and n['cx'] > lbl['cx']]
        if switches:
            sw = min(switches, key=lambda s: abs(s['cy'] - lbl['cy']))
            return lbl, sw
    return None, None

def set_switch_via_ui(label_text, want):
    # 先从顶滚到顶再往下找，保证方向单一
    for _ in range(5):
        ui_auto.sh("input swipe 24 700 24 1700 120"); time.sleep(0.25)
    time.sleep(0.5)
    for step in range(24):
        lbl, sw = find_switch_for_label(label_text)
        if lbl and sw and 190 < sw['cy'] < 2060:
            if sw['checked'] != want:
                ui_auto.tap(sw['cx'], sw['cy']); time.sleep(0.7)
            lbl2, sw2 = find_switch_for_label(label_text)
            ok = (sw2['checked'] == want) if sw2 else False
            print(f"set_switch {label_text} want={want} ok={ok}", flush=True)
            return ok
        # 若 label 可见但 sw 还没对上，打印一次帮助排查
        if step == 3 and lbl:
            print("debug lbl found no sw:", lbl, [n for n in ui_auto.nodes() if n['checkable']][:5], flush=True)
        ui_auto.sh("input swipe 24 1750 24 1300 140"); time.sleep(0.55)
    print("set_switch failed to find:", label_text, flush=True)
    return False

# 进入自动回复页
adb(["shell", "am", "force-stop", PKG]); time.sleep(1.5)
adb(["shell", "am", "start", "-W", "-n", PKG + "/com.yuwen.app.MainActivity"]); time.sleep(3.5)
for _ in range(5):
    if any(n['text'] == '角色' and n['cy'] > 2100 for n in ui_auto.nodes()):
        break
    ui_auto.sh("input keyevent 4"); time.sleep(1.0)
for n in ui_auto.nodes():
    if n['text'] == '我的' and n['cy'] > 2100:
        ui_auto.tap(n['cx'], n['cy']); break
time.sleep(1.2)
ns = ui_auto.nodes()
entry = next((n for n in ns if n['text'] == '小号自动回复'), None)
ui_auto.tap(entry['cx'], entry['cy']); time.sleep(1.5)

ok_dy = set_switch_via_ui("抖音", True)
set_switch_via_ui("免打扰时段不回", False)
set_switch_via_ui("自动回复已开启", True) or set_switch_via_ui("自动回复未开启", True)

# 填白名单
# 滚到白名单字段标签
for _ in range(20):
    ns = ui_auto.nodes()
    w = next((n for n in ns if n['text'].startswith("白名单昵称")), None)
    if w and 250 < w['cy'] < 1900:
        ets = [e for e in ns if e['cls'] == 'android.widget.EditText' and e['cy'] > w['cy']]
        if ets:
            t = min(ets, key=lambda e: e['cy'])
            ui_auto.type_unicode(t, "测试大号")
            ui_auto.hide_kb(); break
    ui_auto.sh("input swipe 24 1750 24 1200 140"); time.sleep(0.5)

# 全自动直接发 分段点击
for _ in range(20):
    n = next((x for x in ui_auto.nodes() if x['text'] == '全自动直接发' and 200 < x['cy'] < 2050), None)
    if n:
        ui_auto.tap(n['cx'], n['cy']); time.sleep(0.7); break
    # 往顶部方向滚（分段器在最顶部总览卡内）
    ui_auto.sh("input swipe 24 700 24 1700 120"); time.sleep(0.4)

# 确保顶部总开关为开启（再检查一遍）
set_switch_via_ui("自动回复已开启", True) or set_switch_via_ui("自动回复未开启", True)
time.sleep(1.0)

cfg_xml = adb(["shell", f"run-as {PKG} cat shared_prefs/yuwen_reply_bot_v1.xml"])
mc = re.search(r'name="cfg"[^>]*>(.*?)</string>', cfg_xml, re.S)
cfg = json.loads(html.unescape(mc.group(1))) if mc else {}
print("resolved cfg:", json.dumps({k: cfg.get(k) for k in ("running","autoSend","packages","whitelist","quietEnabled")}, ensure_ascii=False), flush=True)
ok_cfg = bool(cfg.get("running") and cfg.get("autoSend") and "com.ss.android.ugc.aweme" in cfg.get("packages", []) and cfg.get("whitelist") == "测试大号" and not cfg.get("quietEnabled"))
check("UI 配置全部就绪并持久化正确", ok_cfg)

# 把模型接口确保指向 Mock 且 Key 非空（Key 在 Keystore 里已有 sk-emutest123456）
adb(["shell", "cmd", "notification", "allow_listener", f"{PKG}/com.yuwen.app.reply.ReplyNotificationListenerService"])
time.sleep(2.0)
open(r"D:/workroom/yuwen/test_out/reply_mock.jsonl", "w").close()
adb(["shell", f"run-as {FD} rm -f files/last_reply.txt"])
adb(["logcat", "-c"])

# 触发抖音包名私信
adb(["shell", f'am start -n {FD}/.FakeDouyinActivity --es sender 测试大号 --es msg 今晚有空出来吃个面不'])
time.sleep(1.0)
adb(["shell", "input", "keyevent", "3"])
time.sleep(10.0)

reply_file = adb(["shell", f"run-as {FD} cat files/last_reply.txt"]).strip()
print("FakeDouyin last_reply.txt:", repr(reply_file), flush=True)
check("端到端闭环：抖音包名私信 → 余温后台 AI → RemoteInput 直发 → 模拟抖音收到回复",
      "今晚七点老地方" in reply_file, reply_file)
if "今晚七点老地方" not in reply_file:
    print("ReplyBot logcat:", adb(["logcat", "-d", "-s", "ReplyBot:V"])[-2000:], flush=True)

# 白名单外人拦截
adb(["shell", f'am start -n {FD}/.FakeDouyinActivity --es sender 陌生人小李 --es msg 陌生人测试不该回'])
time.sleep(0.6)
adb(["shell", "input", "keyevent", "3"])
time.sleep(6.0)
reply_file2 = adb(["shell", f"run-as {FD} cat files/last_reply.txt"]).strip()
check("白名单外私信被拦截（未收到第二条回复）", reply_file2 == reply_file and reply_file != "")

# 余温实时日志 UI 截图
adb(["shell", f'am start -n {PKG}/com.yuwen.app.MainActivity'])
time.sleep(1.5)
for _ in range(16):
    if any("实时运行记录" in t for t in ui_auto.texts()): break
    ui_auto.sh("input swipe 24 1800 24 1100 140"); time.sleep(0.5)
ui_auto.sh("input swipe 24 1500 24 1050 160"); time.sleep(0.6)
shot("v3_douyin_e2e_success_logs.png")
ts = [t for t in ui_auto.texts() if "自动回复" in t or "后台直发" in t or "今晚七点" in t]
check("余温 UI 日志显示「后台直发」记录", any("后台直发" in t for t in ts), str(ts))

print("FINAL DOUYIN SUMMARY:", len(results), "total,", len([r for r in results if not r[1]]), "failed", flush=True)
