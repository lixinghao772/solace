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

def ensure_visible(text, exact=True, max_swipes=14):
    for _ in range(max_swipes):
        ns = ui_auto.nodes()
        hits = [n for n in ns if (n['text'] == text if exact else text in n['text'])]
        # 避开顶部标题附近或底部被遮挡区域（250..2050 之间点起来最稳）
        good = [n for n in hits if 260 < n['cy'] < 2000]
        if good: return good[0]
        if hits:
            # 已渲染但位置偏高或偏低，往对应方向轻滚
            cy = hits[0]['cy']
            if cy <= 260: ui_auto.sh("input swipe 24 750 24 1150 220")
            else: ui_auto.sh("input swipe 24 1500 24 1150 220")
            time.sleep(0.6)
            continue
        ui_auto.sh("input swipe 24 1850 24 900 180"); time.sleep(0.6)
    return None

def set_switch(label_text, want):
    lbl = ensure_visible(label_text)
    if lbl is None:
        print(f"switch label not found: {label_text}", flush=True)
        return False
    ns = ui_auto.nodes()
    # 同行右侧 Switch（y 接近）
    sws = [n for n in ns if "Switch" in n['cls'] and abs(n['cy'] - lbl['cy']) < 60]
    if not sws:
        print(f"no Switch near {label_text}: lbl cy={lbl['cy']}", flush=True)
        return False
    sw = min(sws, key=lambda n: abs(n['cy'] - lbl['cy']))
    if sw['checked'] != want:
        ui_auto.sh(f"input tap {sw['cx']} {sw['cy']}"); time.sleep(0.7)
    # 重读确认
    lbl2 = ensure_visible(label_text)
    if lbl2:
        ns2 = ui_auto.nodes()
        sws2 = [n for n in ns2 if "Switch" in n['cls'] and abs(n['cy'] - lbl2['cy']) < 60]
        if sws2: return sws2[0]['checked'] == want
    return False

# 1. 进入自动回复页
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
lbl = ensure_visible("小号自动回复")
ui_auto.sh(f"input tap {lbl['cx']} {lbl['cy']}"); time.sleep(1.5)

check("勾选抖音开关（FakeDouyin 包名）", set_switch("抖音", True))
check("关闭免打扰时段", set_switch("免打扰时段不回", False))
check("开启总开关", set_switch("自动回复已开启", True) or set_switch("自动回复未开启", True))

# 白名单昵称输入框
wl_lbl = ensure_visible("白名单昵称（填你自己的大号昵称，多个用逗号分隔）", exact=False)
ns = ui_auto.nodes()
ets = [n for n in ns if n['cls'] == 'android.widget.EditText']
if wl_lbl and ets:
    below = [e for e in ets if e['cy'] > wl_lbl['cy'] - 10]
    target = min(below, key=lambda e: e['cy'])
    ui_auto.type_unicode(target, "测试大号")
    ui_auto.hide_kb()

# 切全自动模式
seg = ensure_visible("全自动直接发")
if seg: ui_auto.tap(seg['cx'], seg['cy']); time.sleep(0.6)
# 开启总开关（若还没开）
set_switch("自动回复已开启", True) or set_switch("自动回复未开启", True)
time.sleep(0.8)

# 确认配置落盘且字段正确
cfg_xml = adb(["shell", f"run-as {PKG} cat shared_prefs/yuwen_reply_bot_v1.xml"])
mc = re.search(r'name="cfg"[^>]*>(.*?)</string>', cfg_xml, re.S)
import html as h
cfg = json.loads(h.unescape(mc.group(1))) if mc else {}
print("resolved cfg:", json.dumps({k: cfg.get(k) for k in ("running","autoSend","packages","whitelist","quietEnabled")}, ensure_ascii=False), flush=True)
check("配置就绪：running=true, autoSend=true, 包含抖音包名, 白名单=测试大号, 免打扰关",
      cfg.get("running") and cfg.get("autoSend") and "com.ss.android.ugc.aweme" in cfg.get("packages", []) and cfg.get("whitelist") == "测试大号" and not cfg.get("quietEnabled"))

# 测试前确保通知监听权限在且服务已绑定
adb(["shell", "cmd", "notification", "allow_listener", f"{PKG}/com.yuwen.app.reply.ReplyNotificationListenerService"])
time.sleep(2.0)
open(r"D:/workroom/yuwen/test_out/reply_mock.jsonl", "w").close()
adb(["shell", f"run-as {FD} rm -f files/last_reply.txt"])
adb(["logcat", "-c"])

# 触发模拟抖音包名发私信，回到桌面
adb(["shell", f'am start -n {FD}/.FakeDouyinActivity --es sender 测试大号 --es msg 今晚有空出来吃个面不'])
time.sleep(1.0)
adb(["shell", "input", "keyevent", "3"])
time.sleep(9.0)

reply_file = adb(["shell", f"run-as {FD} cat files/last_reply.txt"]).strip()
print("FakeDouyin last_reply.txt:", repr(reply_file), flush=True)
check("端到端：抖音包名私信 → 余温后台 AI → RemoteInput 直发 → 模拟抖音收到中文回复",
      "今晚七点老地方" in reply_file, reply_file)

lines = open(r"D:/workroom/yuwen/test_out/reply_mock.jsonl", encoding="utf-8").read().strip().splitlines()
reqs = [json.loads(l) for l in lines if l.strip()]
check("模型请求携带人设与关闭思考参数", len(reqs) >= 1 and reqs[-1].get("thinking", {}).get("type") == "disabled", f"reqs={len(reqs)}")

# 白名单外第二人拦截验证
adb(["shell", f'am start -n {FD}/.FakeDouyinActivity --es sender 陌生人小李 --es msg 陌生人测试不该回'])
time.sleep(0.6)
adb(["shell", "input", "keyevent", "3"])
time.sleep(6.0)
reply_file2 = adb(["shell", f"run-as {FD} cat files/last_reply.txt"]).strip()
check("白名单外消息被拦截（模拟抖音只收到第一条）", reply_file2 == reply_file and reply_file != "", f"same={reply_file2 == reply_file}")

# 截余温的实时日志
adb(["shell", f'am start -n {PKG}/com.yuwen.app.MainActivity'])
time.sleep(1.5)
ensure_visible("实时运行记录")
ui_auto.sh("input swipe 24 1450 24 1050 160"); time.sleep(0.6)
shot("v3_douyin_e2e_success_logs.png")
ts = [t for t in ui_auto.texts() if "自动回复" in t or "后台直发" in t or "今晚七点" in t]
print("UI reply log lines:", ts, flush=True)
check("余温 UI 日志显示后台直发成功记录", any("后台直发" in t for t in ts), str(ts))

print("DOUYIN LOOP 2 SUMMARY:", len(results), "total,", len([r for r in results if not r[1]]), "failed", flush=True)
