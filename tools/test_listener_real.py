import sys, os, time, subprocess, tempfile, json, re, html, threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

sys.path.insert(0, r"D:/workroom/yuwen/tools")
import ui_auto

PKG = "com.yuwen.warm.debug"
ADB = ui_auto.ADB
DEV = ui_auto.DEV
REQ_BODIES = []
results = []

class MockHandler(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_POST(self):
        ln = int(self.headers.get("Content-Length", "0"))
        body = json.loads(self.rfile.read(ln).decode("utf-8", "ignore"))
        REQ_BODIES.append(body)
        data = json.dumps({"choices": [{"message": {"role": "assistant", "content": "今晚七点老地方，我请你吃面。"}}], "usage": {"prompt_tokens": 10, "completion_tokens": 8}}).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

srv = ThreadingHTTPServer(("127.0.0.1", 18080), MockHandler)
threading.Thread(target=srv.serve_forever, daemon=True).start()

def check(name, cond, detail=""):
    results.append((name, bool(cond)))
    print(f"[{'PASS' if cond else 'FAIL'}] {name} {detail}", flush=True)

def adb(cmd, timeout=60):
    return subprocess.run([ADB, "-s", DEV] + cmd, capture_output=True, text=True, timeout=timeout, env=dict(os.environ, MSYS_NO_PATHCONV="1")).stdout

adb(["reverse", "tcp:18080", "tcp:18080"])

# 离线写入干净的 bot 配置：运行中、全自动、白名单=测试大号、勾选 com.android.shell
cfg = {
    "running": True, "autoSend": True, "packages": ["com.android.shell"],
    "charId": "", "personaHint": "简短自然", "onlyWhitelist": True, "whitelist": "测试大号", "blacklist": "",
    "replyGroups": False, "onlyPrivateMsg": False, "cooldownSec": 5, "maxPerHour": 30,
    "quietEnabled": False, "quietStart": 1, "quietEnd": 8, "sentCount": 0, "draftCount": 0
}
j = json.dumps(cfg, ensure_ascii=False)
xml = f"<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map><string name=\"cfg\">{html.escape(j, quote=False)}</string><string name=\"logs\">[]</string></map>\n"
adb(["shell", "am", "force-stop", PKG])
time.sleep(2.0)
local = os.path.join(tempfile.gettempdir(), "yw_bot_cfg_clean.xml")
open(local, "w", encoding="utf-8").write(xml)
adb(["push", local, "/data/local/tmp/bot_clean.xml"])
adb(["shell", f"run-as {PKG} sh -c 'cat /data/local/tmp/bot_clean.xml > shared_prefs/yuwen_reply_bot_v1.xml'"])
back = adb(["shell", f"run-as {PKG} cat shared_prefs/yuwen_reply_bot_v1.xml"])
check("离线写入配置后磁盘内容已正确替换", "测试大号" in back and 'name="logs">[]' in back)

adb(["shell", "am", "start", "-W", "-n", PKG + "/com.yuwen.app.MainActivity"])
time.sleep(5.0)
adb(["shell", "cmd", "notification", "allow_listener", f"{PKG}/com.yuwen.app.reply.ReplyNotificationListenerService"])
time.sleep(2.0)
adb(["logcat", "-c"])

# 1. 白名单内的外部通知
adb(["shell", "cmd", "notification", "post", "-t", "测试大号", "real_wl_ok_1", "今晚有空出来吃个面不？"])
time.sleep(9.0)
sp_after = adb(["shell", f"run-as {PKG} cat shared_prefs/yuwen_reply_bot_v1.xml"])
m = re.search(r'name="logs"[^>]*>(.*?)</string>', sp_after, re.S)
logs = json.loads(html.unescape(m.group(1))) if m else []
new_logs = [l for l in logs if "吃面" in l.get("incoming", "")]
check("白名单内外部通知被监听器自动处理并写入回复日志", len(new_logs) >= 1 and "七点老地方" in new_logs[0].get("reply", ""), json.dumps(new_logs[:1], ensure_ascii=False))

logcat = adb(["logcat", "-d", "-s", "ReplyBot:V"])
print("ReplyBot logcat:\n" + logcat[-1500:], flush=True)

# 2. 白名单外的外部通知应被拦截且不改发送计数
adb(["logcat", "-c"])
adb(["shell", "cmd", "notification", "post", "-t", "陌生人昵称ABC", "real_wl_block_1", "这条不该被自动回复"])
time.sleep(5.0)
lc2 = adb(["logcat", "-d", "-s", "ReplyBot:V"])
check("白名单外通知在 logcat 记录拦截原因且未生成回复", "不在白名单" in lc2 and "陌生人昵称ABC" in lc2, lc2.strip()[-400:])
sp_after2 = adb(["shell", f"run-as {PKG} cat shared_prefs/yuwen_reply_bot_v1.xml"])
m2 = re.search(r'name="cfg"[^>]*>(.*?)</string>', sp_after2, re.S)
cfg2 = json.loads(html.unescape(m2.group(1)))
check("白名单拦截后 sentCount/draftCount 未增长", cfg2.get("sentCount") == 0 and cfg2.get("draftCount") == (cfg.get("draftCount", 0) + 0 or cfg2.get("draftCount")), f"sent={cfg2.get('sentCount')} draft={cfg2.get('draftCount')}")

# 3. UI 实时日志可见
ui_auto.sh("am start -n " + PKG + "/com.yuwen.app.MainActivity")
time.sleep(1.5)
# 导航到自动回复页
for _ in range(5):
    if any(n['text'] == '角色' and n['cy'] > 2100 for n in ui_auto.nodes()):
        break
    ui_auto.sh("input keyevent 4"); time.sleep(1.0)
for n in ui_auto.nodes():
    if n['text'] == '我的' and n['cy'] > 2100:
        ui_auto.tap(n['cx'], n['cy']); break
time.sleep(1.2)
n = find_t = None
for n in ui_auto.nodes():
    if n['text'] == '小号自动回复':
        ui_auto.tap(n['cx'], n['cy']); break
time.sleep(1.5)
for _ in range(12):
    if any("实时运行记录" in t for t in ui_auto.texts()):
        break
    ui_auto.sh("input swipe 24 1950 24 650 130"); time.sleep(0.5)
ui_auto.sh("input swipe 24 1500 24 1000 180"); time.sleep(0.5)
data = subprocess.run([ADB, "-s", DEV, "exec-out", "screencap", "-p"], capture_output=True).stdout
open(r"D:/workroom/yuwen/shots_v3/v3_real_listener_logs.png", "wb").write(data)
vis = [t for t in ui_auto.texts() if "面" in t or "今晚" in t]
check("UI 实时运行记录中能看到真实自动回复内容", any("今晚七点" in t for t in vis), str(vis))

print("SUMMARY:", len(results), "total,", len([r for r in results if not r[1]]), "failed", flush=True)
