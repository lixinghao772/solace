import sys, os, time, subprocess, tempfile, json, re, html, threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

sys.path.insert(0, r"D:/workroom/yuwen/tools")
import ui_auto

PKG = "com.yuwen.warm.debug"
SHOTS = r"D:/workroom/yuwen/shots_v3"
ADB = ui_auto.ADB
DEV = ui_auto.DEV
results = []
REQ_BODIES = []

class MockHandler(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_POST(self):
        ln = int(self.headers.get("Content-Length", "0"))
        body = json.loads(self.rfile.read(ln).decode("utf-8", "ignore"))
        REQ_BODIES.append(body)
        msgs = body.get("messages", [])
        all_txt = " ".join(str(m.get("content", "")) for m in msgs)
        content = "在的" if "只回复两个字" in all_txt else "今晚七点老地方，我请你吃面。"
        data = json.dumps({"choices": [{"message": {"role": "assistant", "content": content}}], "usage": {"prompt_tokens": 12, "completion_tokens": 9}}).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

srv = ThreadingHTTPServer(("127.0.0.1", 18080), MockHandler)
threading.Thread(target=srv.serve_forever, daemon=True).start()

def check(name, cond, detail=""):
    results.append((name, bool(cond), detail))
    print(f"[{'PASS' if cond else 'FAIL'}] {name} {detail}", flush=True)

def adb(cmd, timeout=60):
    return subprocess.run([ADB, "-s", DEV] + cmd, capture_output=True, timeout=timeout, env=dict(os.environ, MSYS_NO_PATHCONV="1")).stdout

def shot(name):
    data = subprocess.run([ADB, "-s", DEV, "exec-out", "screencap", "-p"], capture_output=True).stdout
    open(os.path.join(SHOTS, name), "wb").write(data)

def texts(): return ui_auto.texts()
def has(sub): return any(sub in t for t in texts())

def find(pred, timeout=4):
    t0 = time.time()
    while time.time() - t0 < timeout:
        for n in ui_auto.nodes():
            if pred(n): return n
        time.sleep(0.35)
    return None

def tap_text(t, timeout=4):
    n = find(lambda n: n['text'] == t or n['desc'] == t, timeout)
    if n: ui_auto.tap(n['cx'], n['cy']); return True
    return False

def swipe_up_fast():
    ui_auto.sh("input swipe 24 1950 24 650 130")
    time.sleep(0.55)

def scroll_to(text, max_s=20):
    for _ in range(max_s):
        if has(text): return True
        swipe_up_fast()
    return has(text)

def bottom_tabs_present():
    return find(lambda n: n['text'] == '角色' and n['cy'] > 2100, timeout=0.6) is not None

def ensure_tab(label):
    for _ in range(4):
        if bottom_tabs_present():
            n = find(lambda n: n['text'] == label and n['cy'] > 2100, timeout=1)
            if n: ui_auto.tap(n['cx'], n['cy']); time.sleep(0.9); return True
        if has("返回"):
            tap_text("返回", 1) or ui_auto.sh("input keyevent 4")
        else:
            ui_auto.sh("input keyevent 4")
        time.sleep(1.0)
    return False

def restart_app():
    adb(["shell", "am", "force-stop", PKG]); time.sleep(1.2)
    adb(["shell", "am", "start", "-W", "-n", PKG + "/com.yuwen.app.MainActivity"]); time.sleep(3.0)

def pull_sp_text(name="yuwen_app_settings_v1.xml"):
    return adb(["exec-out", "run-as", PKG, "cat", "shared_prefs/" + name]).decode("utf-8", "ignore")

def push_sp_text(name, xml):
    local = os.path.join(tempfile.gettempdir(), f"yw_emu_{name}")
    open(local, "w", encoding="utf-8").write(xml)
    adb(["push", local, "/data/local/tmp/yw_sp_push.xml"])
    adb(["shell", f"run-as {PKG} sh -c 'cat /data/local/tmp/yw_sp_push.xml > shared_prefs/{name}'"])

def set_bot_cfg(mutator):
    raw = pull_sp_text("yuwen_reply_bot_v1.xml")
    m = re.search(r'name="cfg"[^>]*>(.*?)</string>', raw, re.S)
    cfg = json.loads(html.unescape(m.group(1))) if m else {}
    mutator(cfg)
    j = json.dumps(cfg, ensure_ascii=False)
    xml = f"<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map><string name=\"cfg\">{html.escape(j, quote=False)}</string><string name=\"logs\">%s</string></map>\n"
    # 保留原有 logs（不覆盖）
    lm = re.search(r'name="logs"[^>]*>(.*?)</string>', raw, re.S)
    logs_raw = html.unescape(lm.group(1)) if lm else "[]"
    xml = f"<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map><string name=\"cfg\">{html.escape(j, quote=False)}</string><string name=\"logs\">{html.escape(logs_raw, quote=False)}</string></map>\n"
    adb(["shell", "am", "force-stop", PKG]); time.sleep(1.0)
    push_sp_text("yuwen_reply_bot_v1.xml", xml)
    restart_app()

def read_bot_logs():
    raw = pull_sp_text("yuwen_reply_bot_v1.xml")
    m = re.search(r'name="logs"[^>]*>(.*?)</string>', raw, re.S)
    return json.loads(html.unescape(m.group(1))) if m else []

adb(["reverse", "tcp:18080", "tcp:18080"])

# 配置 LLM 走本地 Mock（Key 之前已在 Keystore 里填过 sk-emutest123456）
s_m = re.search(r'name="settings_json"[^>]*>(.*?)</string>', pull_sp_text(), re.S)
s_obj = json.loads(html.unescape(s_m.group(1)))
s_obj.update({"baseUrl": "http://127.0.0.1:18080/v1", "chatModel": "deepseek-flash", "liteModel": "deepseek-flash", "presetKind": "DEEPSEEK", "onboardDone": True})
j = json.dumps(s_obj, ensure_ascii=False)
adb(["shell", "am", "force-stop", PKG]); time.sleep(1.0)
push_sp_text("yuwen_app_settings_v1.xml", f"<?xml version='1.0' encoding='utf-8' ?><map><string name=\"settings_json\">{html.escape(j, quote=False)}</string></map>")
restart_app()

# 预设卡水平对齐断言（过滤预览卡里的同名「液态玻璃」：取出现次数最多的同一 cy 的 4 个）
ensure_tab("我的")
tap_text("液态玻璃与底纹"); time.sleep(1.2)
for _ in range(6):
    ui_auto.sh("input swipe 24 700 24 1700 300"); time.sleep(0.3)
pres = [n for n in ui_auto.nodes() if n['text'] in ('纯固态卡', '薄雾玻璃', '液态玻璃', '水滴通透')]
# 去掉左上角预览卡内部文字：预设 chips 是 4 个等宽位置
from collections import Counter
cnt = Counter(n['cy'] for n in pres)
best_cy, freq = cnt.most_common(1)[0]
check("4 个风格预设文字严格同一水平线（4 个同 y）", freq == 4, f"cy={best_cy} freq={freq}")

ensure_tab("我的")
# 「小号自动回复」已挪到第一屏
check("「我的」第一屏直接看到「小号自动回复」入口", has("小号自动回复"))
shot("v3_me_top_with_autoreply.png")
tap_text("小号自动回复"); time.sleep(1.2)
check("进入自动回复页，模式与第1步可见", has("回复模式") and has("第 1 步"))
shot("v3_autoreply_top.png")

# 授权通知监听并验证 UI 状态刷新
adb(["shell", "cmd", "notification", "allow_listener", f"{PKG}/com.yuwen.app.reply.ReplyNotificationListenerService"])
# 触发一次 ON_RESUME
adb(["shell", "input", "keyevent", "3"]); time.sleep(0.8)
adb(["shell", "am", "start", "-n", PKG + "/com.yuwen.app.MainActivity"]); time.sleep(1.5)
# AppRoot Nav stack 在内存中仍是 AutoReplyScreen（未杀进程）
check("开启监听权限后第 1 步状态变「已开启」", has("已开启") and has("通知读取权限"))
check("四步教程齐全（滚动找到第 4 步）", scroll_to("第 4 步"))
shot("v3_autoreply_step4.png")

# 自测区 3 项自测
set_bot_cfg(lambda c: (c.update({"running": True, "autoSend": False, "onlyWhitelist": True, "whitelist": "测试大号", "packages": ["com.android.shell"], "quietEnabled": False, "cooldownSec": 5})))
ensure_tab("我的"); tap_text("小号自动回复"); time.sleep(1.2)
check("滚动到自测区", scroll_to("① AI 人设自测"))
ui_auto.sh("input swipe 24 1300 24 900 150"); time.sleep(0.6)
tap_text("① AI 人设自测")
ok_ai = find(lambda n: "自测成功" in n['text'] or "自测生成成功" in n['text'], timeout=20)
check("① AI 人设自测生成回复成功", ok_ai is not None, ok_ai['text'] if ok_ai else texts()[-5:])
persona_reqs = [b for b in REQ_BODIES if "手机后台替用户回复私信" in str(b)]
check("自动回复模型请求关闭 thinking", len(persona_reqs) >= 1 and persona_reqs[-1].get("thinking", {}).get("type") == "disabled", str(persona_reqs[-1].get("thinking") if persona_reqs else None))

tap_text("② 通知直回自测")
ok_ri = find(lambda n: "通知后台直回通道真机验证通过" in n['text'], timeout=12)
check("② RemoteInput 跨进程中文回写真机验证通过", ok_ri is not None, ok_ri['text'] if ok_ri else [t for t in texts() if '自测' in t])
shot("v3_autoreply_selftests_12_ok.png")

# ③ 草稿通知按钮回调
for _ in range(4):
    if has("③ 推一张草稿卡片"): break
    swipe_up_fast()
tap_text("③ 推一张草稿卡片到通知栏（去下拉点「发送」试试）")
time.sleep(1.2)
adb(["shell", "cmd", "statusbar", "expand-notifications"])
time.sleep(1.5)
shot("v3_draft_notification_shade.png")
send_btn = find(lambda n: n['text'] == '发送' and n['cls'] == 'android.widget.Button', 4)
check("下拉通知栏出现草稿卡片与「发送」按钮", send_btn is not None, [t for t in texts() if '自测' in t or '七点' in t or '发送' in t])
if send_btn:
    ui_auto.tap(send_btn['cx'], send_btn['cy'])
    time.sleep(1.5)
    adb(["shell", "am", "start", "-n", PKG + "/com.yuwen.app.MainActivity"]); time.sleep(1.5)
    ok_cb = find(lambda n: "草稿推送与通知按钮回调链路验证通过" in n['text'], timeout=5)
    check("③ 通知栏点「发送」按钮回调执行成功", ok_cb is not None, ok_cb['text'] if ok_cb else "")

# --- 真实 NotificationListenerService 外部通知链路 ---
# 先发一条探测包名
adb(["shell", "cmd", "notification", "post", "-t", "探测", "probe_tag", "探测包名内容ABC"])
time.sleep(1.2)
dump_n = adb(["shell", "dumpsys", "notification", "--noredact"]).decode("utf-8", "ignore")
pkgs = re.findall(r'NotificationRecord\([^:]*:\s*([a-zA-Z0-9_.]+)/', dump_n)
probe_pkg = next((p for p in pkgs if p != PKG and 'gms' not in p and 'android.google' not in p), None) or "com.android.shell"
print("probe posted package =", probe_pkg, flush=True)

set_bot_cfg(lambda c: (c.update({"running": True, "autoSend": True, "onlyWhitelist": True, "whitelist": "测试大号", "packages": [probe_pkg], "quietEnabled": False, "cooldownSec": 5, "onlyPrivateMsg": False, "replyGroups": False})))
adb(["shell", "cmd", "notification", "allow_listener", f"{PKG}/com.yuwen.app.reply.ReplyNotificationListenerService"])
time.sleep(3.0)
# 先清掉通知栏旧探测通知，再发干净的白名单私信（带 content-intent 与自定义 tag）
adb(["shell", "service", "call", "notification", "1"]) if False else None
adb(["shell", "cmd", "notification", "post", "-t", "测试大号", "-c", f"activity -n {PKG}/com.yuwen.app.MainActivity", "live_msg_1", "今晚想不想吃烧烤呀？"]) 
time.sleep(8.0)
logs1 = read_bot_logs()
real_logs1 = [l for l in logs1 if l.get("incoming") and ("烧烤" in l.get("incoming") or "七点老地方" in l.get("reply", ""))]
check("真实监听服务收到外部通知并自动生成回复（白名单通过）", len(real_logs1) >= 1, json.dumps(logs1[:2], ensure_ascii=False)[:380])

# 白名单拦截测试
set_bot_cfg(lambda c: (c.update({"whitelist": "只回这个人的人名"})))
time.sleep(2.5)
adb(["shell", "cmd", "notification", "post", "-t", "陌生昵称XYZ", "-c", f"activity -n {PKG}/com.yuwen.app.MainActivity", "live_msg_2", "白名单之外的私信测试内容"])
time.sleep(4.0)
logs2 = read_bot_logs()
blocked = [l for l in logs2 if "白名单" in l.get("status", "") and l.get("sender") == "陌生昵称XYZ"]
check("真实监听服务白名单拦截生效（写入拦截日志）", len(blocked) >= 1, json.dumps(logs2[:2], ensure_ascii=False)[:320])

# 看运行日志 UI
ensure_tab("我的"); tap_text("小号自动回复"); time.sleep(1.2)
scroll_to("实时运行记录")
shot("v3_autoreply_live_logs.png")

fails = [r for r in results if not r[1]]
print("PART3B SUMMARY:", len(results), "total,", len(fails), "failed", flush=True)
for f in fails: print("  FAILED:", f, flush=True)
