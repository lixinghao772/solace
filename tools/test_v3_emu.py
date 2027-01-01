import sys, os, time, subprocess, sqlite3, tempfile, json
sys.path.insert(0, r"D:/workroom/yuwen/tools")
import ui_auto

PKG = "com.yuwen.warm.debug"
SHOTS = r"D:/workroom/yuwen/shots_v3"
os.makedirs(SHOTS, exist_ok=True)
ADB = ui_auto.ADB
DEV = ui_auto.DEV
results = []

def check(name, cond, detail=""):
    results.append((name, bool(cond), detail))
    print(f"[{'PASS' if cond else 'FAIL'}] {name} {detail}", flush=True)

def adb(cmd, timeout=60):
    r = subprocess.run([ADB, "-s", DEV] + cmd, capture_output=True, timeout=timeout, env=dict(os.environ, MSYS_NO_PATHCONV="1"))
    return r.stdout

def shot(name):
    data = subprocess.run([ADB, "-s", DEV, "exec-out", "screencap", "-p"], capture_output=True).stdout
    p = os.path.join(SHOTS, name)
    open(p, "wb").write(data)
    print("shot ->", name, len(data), flush=True)

def texts():
    return ui_auto.texts()

def has(sub):
    return any(sub in t for t in texts())

def tap_text(t, exact=True, timeout=8):
    t0 = time.time()
    while time.time() - t0 < timeout:
        ns = ui_auto.nodes()
        for n in ns:
            val = (n['text'] or n['desc']) if exact else (n['text'] + ' ' + n['desc'])
            if (val == t if exact else t in val) or n['desc'] == t:
                ui_auto.tap(n['cx'], n['cy'])
                return True
        time.sleep(0.6)
    return False

def find_node(pred, timeout=6):
    t0 = time.time()
    while time.time() - t0 < timeout:
        for n in ui_auto.nodes():
            if pred(n): return n
        time.sleep(0.5)
    return None

def scroll_down(swipes=1):
    for _ in range(swipes):
        ui_auto.sh("input swipe 24 1800 24 850 450")
        time.sleep(0.7)

def scroll_up(swipes=1):
    for _ in range(swipes):
        ui_auto.sh("input swipe 24 850 24 1800 450")
        time.sleep(0.7)

def scroll_to(text):
    for _ in range(14):
        if has(text): return True
        scroll_down(1)
    return has(text)

def bottom_tab(label):
    n = find_node(lambda n: n['text'] == label and n['cy'] > 2100, timeout=4)
    if n: ui_auto.tap(n['cx'], n['cy']); time.sleep(1.0); return True
    return False

def get_sp():
    out = adb(["exec-out", "run-as", PKG, "cat", "shared_prefs/yuwen_app_settings_v1.xml"]).decode("utf-8", "ignore")
    m = re.search(r'name="settings_json"[^>]*>(.*?)</string>', out, re.S)
    if not m: return {}
    import html
    return json.loads(html.unescape(m.group(1)))

import re, html

def db_update(fn):
    tmp = os.path.join(tempfile.gettempdir(), f"yw_emu_db_{int(time.time()*1000)}.db")
    for suf in ["", "-wal", "-shm"]:
        data = adb(["exec-out", "run-as", PKG, "cat", f"databases/yuwen.db{suf}"])
        open(tmp + suf, "wb").write(data)
    con = sqlite3.connect(tmp)
    con.execute("PRAGMA wal_checkpoint(TRUNCATE)")
    fn(con)
    con.commit()
    con.close()
    for suf in ["-wal", "-shm"]:
        p = tmp + suf
        if os.path.exists(p): os.remove(p)
    remote_tmp = f"/data/local/tmp/yw_emu_up_{int(time.time())}.db"
    adb(["push", tmp, remote_tmp])
    adb(["shell", f"run-as {PKG} sh -c 'cat {remote_tmp} > databases/yuwen.db && rm -f databases/yuwen.db-wal databases/yuwen.db-shm && rm -f {remote_tmp}'"])
    # force-stop already done by caller before db_update; restart app cleanly after

# --- Phase 1: Provider presets ---
check("在首启模型接口页", has("选平台") and has("DeepSeek") and has("腾讯混元"))
tap_text("DeepSeek"); time.sleep(0.8)
s = get_sp()
check("点 DeepSeek 自动填 deepseek-flash", s.get("chatModel") == "deepseek-flash" and s.get("baseUrl") == "https://api.deepseek.com", s.get("chatModel"))
check("deepseek-flash 快捷 chip 可见", has("deepseek-flash") and has("deepseek-v4-pro"))

tap_text("Kimi"); time.sleep(0.8)
s = get_sp()
check("点 Kimi 自动填 kimi-k3.2-flash", s.get("chatModel") == "kimi-k3.2-flash" and s.get("baseUrl") == "https://api.moonshot.cn/v1", s.get("chatModel"))

tap_text("腾讯混元"); time.sleep(0.8)
s = get_sp()
check("点混元自动填 hy4-flash + TokenHub 地址", s.get("chatModel") == "hy4-flash" and s.get("baseUrl") == "https://tokenhub.tencentmaas.com/v1", s.get("chatModel"))
check("混元型号带纯文本说明标签", has("hy-role · 纯文本"))

tap_text("通义千问"); time.sleep(0.6)
s = get_sp()
check("通义默认 qwen3.8-flash", s.get("chatModel") == "qwen3.8-flash", s.get("chatModel"))

# 测通链路 + Mock 参数记录（baseUrl 换成 127.0.0.1 走 Mock）
s = get_sp()
check("切回智谱默认", tap_text("智谱 GLM") and True)
time.sleep(0.6)

# 稍后再填进入首页
tap_text("稍后再填"); time.sleep(2.0)
check("进入角色首页且有底部 tab", has("余温") and has("角色") and has("听歌"), texts()[:10])
shot("02_home_liquid_glass.png")

# 深色模式切换
tap_text("切换深浅色") # desc on GlassIconButton? node text or desc
