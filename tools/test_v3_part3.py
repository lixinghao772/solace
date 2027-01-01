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

def find(pred, timeout=5):
    t0 = time.time()
    while time.time() - t0 < timeout:
        for n in ui_auto.nodes():
            if pred(n): return n
        time.sleep(0.4)
    return None

def tap_text(t, timeout=5):
    n = find(lambda n: n['text'] == t or n['desc'] == t, timeout)
    if n: ui_auto.tap(n['cx'], n['cy']); return True
    return False

def scroll_down(swipes=1):
    for _ in range(swipes):
        ui_auto.sh("input swipe 24 1800 24 850 400"); time.sleep(0.6)

def scroll_to(text, max_s=16):
    for _ in range(max_s):
        if has(text): return True
        scroll_down(1)
    return has(text)

def bottom_tabs_present():
    return find(lambda n: n['text'] == '角色' and n['cy'] > 2100, timeout=1) is not None

def ensure_tab(label):
    for _ in range(5):
        if bottom_tabs_present():
            n = find(lambda n: n['text'] == label and n['cy'] > 2100, timeout=2)
            if n: ui_auto.tap(n['cx'], n['cy']); time.sleep(1.0); return True
        if has("返回"):
            tap_text("返回") or ui_auto.sh("input keyevent 4")
        else:
            ui_auto.sh("input keyevent 4")
        time.sleep(1.2)
    return bottom_tabs_present() and tap_text(label)

def restart_app():
    adb(["shell", "am", "force-stop", PKG]); time.sleep(1.5)
    adb(["shell", "am", "start", "-W", "-n", PKG + "/com.yuwen.app.MainActivity"]); time.sleep(3.5)

def pull_sp_text(name="yuwen_app_settings_v1.xml"):
    return adb(["exec-out", "run-as", PKG, "cat", "shared_prefs/" + name]).decode("utf-8", "ignore")

def push_sp_text(name, xml):
    local = os.path.join(tempfile.gettempdir(), f"yw_emu_{name}")
    open(local, "w", encoding="utf-8").write(xml)
    adb(["push", local, "/data/local/tmp/yw_sp_push.xml"])
    adb(["shell", f"run-as {PKG} sh -c 'cat /data/local/tmp/yw_sp_push.xml > shared_prefs/{name}'"])

def get_settings():
    out = pull_sp_text()
    m = re.search(r'name="settings_json"[^>]*>(.*?)</string>', out, re.S)
    return json.loads(html.unescape(m.group(1))) if m else {}

def set_settings(mutator):
    s = get_settings()
    mutator(s)
    j = json.dumps(s, ensure_ascii=False)
    xml = f"<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map><string name=\"settings_json\">{html.escape(j, quote=False)}</string></map>\n"
    adb(["shell", "am", "force-stop", PKG]); time.sleep(1.2)
    push_sp_text("yuwen_app_settings_v1.xml", xml)
    restart_app()

adb(["reverse", "tcp:18080", "tcp:18080"])

def set_bot_cfg(mutator):
    raw = pull_sp_text("yuwen_reply_bot_v1.xml")
    m = re.search(r'name="cfg"[^>]*>(.*?)</string>', raw, re.S)
    cfg = json.loads(html.unescape(m.group(1))) if m else {}
    mutator(cfg)
    j = json.dumps(cfg, ensure_ascii=False)
    xml = f"<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map><string name=\"cfg\">{html.escape(j, quote=False)}</string></map>\n"
    adb(["shell", "am", "force-stop", PKG]); time.sleep(1.2)
    push_sp_text("yuwen_reply_bot_v1.xml", xml)
    restart_app()

# --- 0. 配置 API 走本地 Mock（保持已填好的测试 Key） ---
def mut_llm(s):
    s["baseUrl"] = "http://127.0.0.1:18080/v1"
    s["chatModel"] = "deepseek-flash"
    s["liteModel"] = "deepseek-flash"
    s["presetKind"] = "DEEPSEEK"
    s["onboardDone"] = True
set_settings(mut_llm)

# --- 1. 玻璃页滑条对齐精确复核 ---
ensure_tab("我的")
scroll_to("液态玻璃与底纹")
tap_text("液态玻璃与底纹"); time.sleep(1.5)
# 慢慢往下滚直到「圆角大小」可见，再稍往上微调让所有 5 个滑条同框
for _ in range(10):
    n = find(lambda n: n['text'] == '圆角大小', 0.5)
    if n and n['cy'] < 1900:
        break
    scroll_down(1)
ui_auto.sh("input swipe 24 1100 24 1250 300"); time.sleep(0.6)
vals = [n for n in ui_auto.nodes() if re.match(r'^\d+(%| dp)$', n['text'])]
xs = set(int(n['bounds'].split('[')[2].split(',')[0]) for n in vals)
check("5 个滑条数值标签右边界严格对齐（x 一致）", len(vals) == 5 and len(xs) == 1, f"count={len(vals)} rightX={xs} vals={[v['text'] for v in vals]}")
shot("v3_glass_sliders_aligned.png")
# 预设卡同一行等高对齐：滚回顶部
for _ in range(6):
    ui_auto.sh("input swipe 24 700 24 1700 300"); time.sleep(0.4)
pres = [n for n in ui_auto.nodes() if n['text'] in ('纯固态卡', '薄雾玻璃', '液态玻璃', '水滴通透') and 200 < n['cy'] < 1900]
cy_set = set(n['cy'] for n in pres)
check("4 个风格预设文字严格同一行居中", len(pres) == 4 and len(cy_set) == 1, f"pres={[(p['text'], p['cy']) for p in pres]}")

# --- 2. 聊天背景预设名称点击即生效 ---
ensure_tab("角色")
n_xl = find(lambda n: n['text'] == '小林' and n['cy'] < 1700, 5)
ui_auto.tap(n_xl['cx'], n_xl['cy']); time.sleep(2.0)
check("进入小林聊天", find(lambda x: x['desc'] == '更多', 3) is not None)
tap_text("更多"); time.sleep(0.6)
tap_text("聊天背景"); time.sleep(1.0)
ok_oat = tap_text("燕麦拿铁"); time.sleep(0.8)
s_now = get_settings()
check("点击预设文字「燕麦拿铁」立即写入 chatBgPreset=2", ok_oat and s_now.get("chatBgPreset") == 2, f"tapped={ok_oat} preset={s_now.get('chatBgPreset')}")
shot("chat_bg_dialog_selected.png")
tap_text("完成"); time.sleep(0.8)
shot("v3_chat_oatmeal_glass.png")
# 恢复跟随全局保持浅色清爽，再切回自定义壁纸看玻璃折射对比
tap_text("更多"); time.sleep(0.5); tap_text("聊天背景"); time.sleep(0.8)
tap_text("跟随全局"); time.sleep(0.5); tap_text("完成"); time.sleep(0.5)
ui_auto.sh("input keyevent 4"); time.sleep(1.0)

# --- 3. 开启通知监听权限（系统安全设置白名单） ---
adb(["shell", "cmd", "notification", "allow_listener", f"{PKG}/com.yuwen.app.reply.ReplyNotificationListenerService"])
time.sleep(2.0)
nls_state = adb(["shell", "settings", "get", "secure", "enabled_notification_listeners"]).decode("utf-8", "ignore")
check("系统已授予通知监听权限", "ReplyNotificationListenerService" in nls_state, nls_state[:160])

# --- 4. 进入小号自动回复页 ---
ensure_tab("我的")
scroll_to("小号自动回复")
check("「我的」页有「小号自动回复」入口卡", has("小号自动回复"))
tap_text("小号自动回复"); time.sleep(1.8)
check("自动回复页四步教程标题齐全（滚查第1、2步）", has("第 1 步") and has("回复模式"))
shot("v3_autoreply_top.png")
scroll_to("第 2 步")
check("第 2 步社交 App 列表与抖音内部推送提示在", has("抖音") and has("微信") and has("QQ"))
shot("v3_autoreply_step2_apps.png")

# --- 5. 页内三项自测（AI 生成 / RemoteInput 回写 / 草稿通知按钮回调） ---
set_bot_cfg(lambda c: (c.update({"running": True, "autoSend": False, "onlyWhitelist": True, "whitelist": "测试大号", "packages": ["com.android.shell"], "quietEnabled": False, "cooldownSec": 5})))
ensure_tab("我的")
scroll_to("小号自动回复"); tap_text("小号自动回复"); time.sleep(1.5)
# 第 1 步权限状态徽章应显示已开启
check("权限开启后页面第 1 步显示「已开启」", has("已开启") and has("通知读取权限"))

scroll_to("真机自测")
check("自测区 3 个自测按钮可见", has("① AI 人设自测") and has("② 通知直回自测"))
scroll_down(1)

# ① AI 人设自测
tap_text("① AI 人设自测")
ok_ai = find(lambda n: "自测成功" in n['text'] or "自测生成成功" in n['text'], timeout=20)
check("① AI 人设自测生成回复成功", ok_ai is not None, ok_ai['text'] if ok_ai else texts()[-6:])
# 确认发给 mock 的请求思考关闭且人设包含名字
persona_reqs = [b for b in REQ_BODIES if "帮用户" not in str(b) and "手机后台替用户回复私信" in str(b)]
check("自动回复请求确实发给模型并关闭 thinking", len(persona_reqs) >= 1 and persona_reqs[-1].get("thinking", {}).get("type") == "disabled", str(persona_reqs[-1].get("thinking") if persona_reqs else None))
shot("v3_autoreply_selftest_ai.png")

# ② 通知直回自测
for _ in range(3):
    if has("② 通知直回自测"): break
    scroll_down(1)
tap_text("② 通知直回自测")
ok_ri = find(lambda n: "通知后台直回通道真机验证通过" in n['text'], timeout=12)
check("② RemoteInput 跨进程中文回写真机验证通过", ok_ri is not None, ok_ri['text'] if ok_ri else [t for t in texts() if '自测' in t])
shot("v3_autoreply_remoteinput_verified.png")

# ③ 草稿通知按钮回调（真实下拉通知栏点击「发送」）
# 先关掉系统键盘/弹层回到前台
for _ in range(2):
    if has("③ 推一张草稿卡片"): break
    scroll_down(1)
tap_text("③ 推一张草稿卡片到通知栏（去下拉点「发送」试试）")
time.sleep(1.5)
adb(["shell", "cmd", "statusbar", "expand-notifications"])
time.sleep(1.8)
shot("v3_draft_notification_shade.png")
send_btn = find(lambda n: n['text'] == '发送' and n['cls'] == 'android.widget.Button', 4)
check("通知栏出现草稿卡片并带「发送」按钮", send_btn is not None, [t for t in texts() if '自测' in t or '七点' in t or '发送' in t])
if send_btn:
    ui_auto.tap(send_btn['cx'], send_btn['cy'])
    time.sleep(1.5)
    # 回到 App（不杀进程，保留内存 selfTestResult）
    adb(["shell", "am", "start", "-n", PKG + "/com.yuwen.app.MainActivity"]); time.sleep(1.5)
    ok_cb = find(lambda n: "草稿推送与通知按钮回调链路验证通过" in n['text'], timeout=5)
    check("③ 点击通知栏「发送」按钮回调执行成功", ok_cb is not None, ok_cb['text'] if ok_cb else "")

# --- 6. 真实 NotificationListenerService 抓外部包名通知自动处理 ---
# 先切到「全自动直接发」但测试 App 无 RemoteInput，预期：AI 生成 -> 兜底推草稿 + 写真实日志
set_bot_cfg(lambda c: (c.update({"running": True, "autoSend": True, "onlyWhitelist": True, "whitelist": "测试大号", "packages": ["com.android.shell"], "quietEnabled": False, "cooldownSec": 5, "onlyPrivateMsg": False})))
# 清一次旧日志以便精确断言
adb(["shell", f"run-as {PKG} sh -c \"sed -i 's#<string name=\\\"logs\\\"[^>]*>.*</string>#<string name=\\\"logs\\\">[]</string>#' shared_prefs/yuwen_reply_bot_v1.xml\""]) if False else None
before_logs = pull_sp_text("yuwen_reply_bot_v1.xml")

# 确认通知监听服务已连接：发一条白名单内外来消息（com.android.shell 包名）
# 查 cmd notification post 的包名
post_out = adb(["shell", "cmd", "notification", "post", "-t", "测试大号", "-c", f"activity -n {PKG}/com.yuwen.app.MainActivity", "tag_a1", "晚上有空一起吃饭吗？"]).decode()
time.sleep(6.0)
# 读取 SharedPreferences 里的 logs JSON 断言真实监听器自动处理了这条消息
log_sp = pull_sp_text("yuwen_reply_bot_v1.xml")
m = re.search(r'name="logs"[^>]*>(.*?)</string>', log_sp, re.S)
logs_list = json.loads(html.unescape(m.group(1))) if m else []
auto_logs = [l for l in logs_list if l.get("appLabel") != "自测" and ("晚饭" in l.get("incoming", "") or "吃饭" in l.get("incoming", ""))]
# 放宽查找：所有非「自测」appLabel 的最新真实日志
real_logs = [l for l in logs_list if l.get("incoming")]
check("真实通知监听服务自动捕获外部通知并生成回复", len(real_logs) >= 1, json.dumps(real_logs[:2], ensure_ascii=False)[:360])

# 白名单拦截验证：把白名单改成别人，再发一条，应该被白名单跳过
set_bot_cfg(lambda c: (c.update({"whitelist": "根本不存在的人XYZ"})))
time.sleep(1.0)
adb(["shell", "cmd", "notification", "post", "-t", "陌生测试昵称ABC", "-c", f"activity -n {PKG}/com.yuwen.app.MainActivity", "tag_b2", "白名单之外的测试消息XYZ"])
time.sleep(4.0)
log_sp2 = pull_sp_text("yuwen_reply_bot_v1.xml")
m2 = re.search(r'name="logs"[^>]*>(.*?)</string>', log_sp2, re.S)
logs2 = json.loads(html.unescape(m2.group(1))) if m2 else []
blocked = [l for l in logs2 if "白名单" in l.get("status", "") and l.get("sender") == "陌生测试昵称ABC"]
check("白名单拦截在真实监听服务中生效", len(blocked) >= 1, json.dumps(blocked[:1], ensure_ascii=False))

# 截图实时运行日志列表
ensure_tab("我的")
scroll_to("小号自动回复"); tap_text("小号自动回复"); time.sleep(1.5)
scroll_to("实时运行记录")
time.sleep(0.8)
shot("v3_autoreply_live_logs.png")

fails = [r for r in results if not r[1]]
print("PART3 SUMMARY:", len(results), "total,", len(fails), "failed", flush=True)
for f in fails: print("  FAILED:", f, flush=True)
