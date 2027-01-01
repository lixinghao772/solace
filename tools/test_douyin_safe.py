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

def in_app():
    f = adb(["shell", "dumpsys window | grep mCurrentFocus"])
    return PKG in f

def shot(name):
    data = subprocess.run([ADB, "-s", DEV, "exec-out", "screencap", "-p"], capture_output=True).stdout
    open(r"D:/workroom/yuwen/shots_v3/" + name, "wb").write(data)

def open_autoreply_page():
    adb(["shell", "am", "start", "-W", "-n", PKG + "/com.yuwen.app.MainActivity"])
    time.sleep(2.5)
    for _ in range(5):
        if any(n['text'] == '角色' and n['cy'] > 2100 for n in ui_auto.nodes()):
            break
        ui_auto.sh("input keyevent 4"); time.sleep(1.0)
    for n in ui_auto.nodes():
        if n['text'] == '我的' and n['cy'] > 2100:
            ui_auto.tap(n['cx'], n['cy']); break
    time.sleep(1.2)
    ns = ui_auto.nodes()
    e = next((n for n in ns if n['text'] == '小号自动回复'), None)
    if e: ui_auto.tap(e['cx'], e['cy']); time.sleep(1.5)
    return has_title("第 1 步")

def has_title(s):
    return any(s in t for t in ui_auto.texts())

def swipe_x75_up(dist=520):
    ui_auto.sh(f"input swipe 75 1700 75 {1700-dist} 240"); time.sleep(0.5)

def swipe_x75_down(dist=520):
    ui_auto.sh(f"input swipe 75 1100 75 {1100+dist} 240"); time.sleep(0.5)

def set_switch(label_text, want):
    # 先滚回顶部区域：小步向下滚内容（手指向下移动）
    for _ in range(6):
        if not in_app(): open_autoreply_page()
        swipe_x75_down(480)
    time.sleep(0.4)
    for step in range(22):
        if not in_app():
            print("left app during set_switch, reopening...", flush=True)
            open_autoreply_page()
        ns = ui_auto.nodes()
        lbls = [n for n in ns if n['text'] == label_text]
        for lbl in lbls:
            sws = [n for n in ns if n['checkable'] and abs(n['cy'] - lbl['cy']) < 90]
            if sws and 200 < sws[0]['cy'] < 2050:
                sw = sws[0]
                if sw['checked'] != want:
                    ui_auto.tap(sw['cx'], sw['cy']); time.sleep(0.6)
                return True
        # 没找到时：若第1步标题可见且目标不在顶部，往下滚；否则先往下找
        swipe_x75_up(520)
    return False

# 1. 进入自动回复页并配置
check("打开自动回复页", open_autoreply_page())
# 滚到抖音开关（第2步）后精确点一次
ok_dy = False
for _ in range(16):
    ns = ui_auto.nodes()
    lbl = next((n for n in ns if n['text'] == '抖音'), None)
    if lbl and 200 < lbl['cy'] < 2050:
        sws = [n for n in ns if n['checkable'] and abs(n['cy'] - lbl['cy']) < 60]
        if sws:
            sw = sws[0]
            if not sw['checked']: ui_auto.tap(sw['cx'], sw['cy']); time.sleep(0.6)
            ok_dy = True; break
    swipe_x75_up(560)
check("勾选「抖音」应用开关", ok_dy)

# 滚到免打扰开关关掉
ok_q = False
for _ in range(16):
    ns = ui_auto.nodes()
    lbl = next((n for n in ns if n['text'] == '免打扰时段不回'), None)
    if lbl and 200 < lbl['cy'] < 2050:
        sws = [n for n in ns if n['checkable'] and abs(n['cy'] - lbl['cy']) < 60]
        if sws:
            sw = sws[0]
            if sw['checked']: ui_auto.tap(sw['cx'], sw['cy']); time.sleep(0.6)
            ok_q = True; break
    swipe_x75_up(560)
check("关闭免打扰时段", ok_q)

# 填白名单（若尚未填入）
for _ in range(16):
    ns = ui_auto.nodes()
    w = next((n for n in ns if n['text'].startswith("白名单昵称")), None)
    if w and 240 < w['cy'] < 1900:
        ets = [e for e in ns if e['cls'] == 'android.widget.EditText' and e['cy'] > w['cy']]
        if ets:
            t = min(ets, key=lambda e: e['cy'])
            ui_auto.type_unicode(t, "测试大号")
            ui_auto.hide_kb(); break
    swipe_x75_up(480)
time.sleep(0.5)

# 回顶部设全自动 & 开总开关（手指大幅向下小步多次，用 x=75 不触发侧滑）
for _ in range(14):
    swipe_x75_down(450)
    if has_title("回复模式"): break
time.sleep(0.5)
seg = next((n for n in ui_auto.nodes() if n['text'] == '全自动直接发' and 150 < n['cy'] < 2100), None)
if seg: ui_auto.tap(seg['cx'], seg['cy']); time.sleep(0.6)

# 顶部 Switch 直接按坐标找（标题下方同一卡片内）
ns = ui_auto.nodes()
title_node = next((n for n in ns if n['text'] in ('自动回复已开启', '自动回复未开启')), None)
if title_node:
    sws = [n for n in ns if n['checkable'] and abs(n['cy'] - title_node['cy']) < 120]
    if sws and not sws[0]['checked']:
        ui_auto.tap(sws[0]['cx'], sws[0]['cy']); time.sleep(0.8)
time.sleep(1.0)

cfg_xml = adb(["shell", f"run-as {PKG} cat shared_prefs/yuwen_reply_bot_v1.xml"])
mc = re.search(r'name="cfg"[^>]*>(.*?)</string>', cfg_xml, re.S)
cfg = json.loads(html.unescape(mc.group(1))) if mc else {}
print("final cfg:", json.dumps({k: cfg.get(k) for k in ("running","autoSend","packages","whitelist","quietEnabled")}, ensure_ascii=False), flush=True)
check("最终运行配置就绪（运行中+全自动+勾选抖音+白名单测试大号+非免打扰）",
      cfg.get("running") and cfg.get("autoSend") and "com.ss.android.ugc.aweme" in cfg.get("packages", []) and cfg.get("whitelist") == "测试大号" and not cfg.get("quietEnabled"))

# 授权监听并确认模型地址
adb(["shell", "cmd", "notification", "allow_listener", f"{PKG}/com.yuwen.app.reply.ReplyNotificationListenerService"])
time.sleep(2.0)
# 确认 settings baseUrl 是 mock
s_xml = adb(["shell", f"run-as {PKG} cat shared_prefs/yuwen_app_settings_v1.xml"])
print("baseUrl mock in SP:", "127.0.0.1:18080" in s_xml, flush=True)

open(r"D:/workroom/yuwen/test_out/reply_mock.jsonl", "w").close()
adb(["shell", f"run-as {FD} rm -f files/last_reply.txt"])
adb(["logcat", "-c"])

# 触发抖音包名私信通知
adb(["shell", f'am start -n {FD}/.FakeDouyinActivity --es sender 测试大号 --es msg 今晚有空出来吃个面不'])
time.sleep(1.0)
adb(["shell", "input", "keyevent", "3"])
time.sleep(10.0)

reply_file = adb(["shell", f"run-as {FD} cat files/last_reply.txt"]).strip()
print("FakeDouyin last_reply.txt:", repr(reply_file), flush=True)
check("端到端：抖音包名私信 → 余温后台 AI → RemoteInput 直发 → 模拟抖音收到回复",
      "今晚七点老地方" in reply_file, reply_file)
if "今晚七点老地方" not in reply_file:
    print("logcat ReplyBot:", adb(["logcat", "-d", "-s", "ReplyBot:V"])[-1500:], flush=True)

# 白名单外拦截验证
adb(["shell", f'am start -n {FD}/.FakeDouyinActivity --es sender 陌生人小李 --es msg 陌生人测试不该回'])
time.sleep(0.5)
adb(["shell", "input", "keyevent", "3"])
time.sleep(6.0)
reply_file2 = adb(["shell", f"run-as {FD} cat files/last_reply.txt"]).strip()
check("白名单外私信拦截未回", reply_file2 == reply_file and reply_file != "")

# 余温日志截图（安全坐标滚动）
open_autoreply_page()
for _ in range(20):
    if has_title("实时运行记录"): break
    swipe_x75_up(560)
for _ in range(2):
    if any("后台直发" in t for t in ui_auto.texts()): break
    swipe_x75_up(260)
shot("v3_douyin_e2e_success_logs.png")
ts = [t for t in ui_auto.texts() if "后台直发" in t or "今晚七点" in t]
check("余温 UI 显示后台直发成功日志", any("后台直发" in t for t in ts), str(ts))

print("SAFE DOUYIN SUMMARY:", len(results), "total,", len([r for r in results if not r[1]]), "failed", flush=True)
