import sys, os, time, subprocess, sqlite3, tempfile, json, re, html, threading, zlib, struct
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
        has_img = any(isinstance(m.get("content"), list) for m in msgs)
        if has_img:
            content = "大背景是红色，圆点是黄色"
        elif "只回复两个字" in all_txt:
            content = "在的"
        else:
            content = "今晚七点老地方，我请你吃面，别迟到。"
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

def tap_pred(pred, timeout=5):
    n = find(pred, timeout)
    if n: ui_auto.tap(n['cx'], n['cy']); return True
    return False

def tap_text(t, timeout=5):
    return tap_pred(lambda n: n['text'] == t or n['desc'] == t, timeout)

def scroll_down(swipes=1):
    for _ in range(swipes):
        ui_auto.sh("input swipe 24 1800 24 850 400"); time.sleep(0.6)

def scroll_up(swipes=1):
    for _ in range(swipes):
        ui_auto.sh("input swipe 24 850 24 1800 400"); time.sleep(0.6)

def scroll_to(text, max_s=14):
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
        # 如果当前是子页，点左上「返回」描述节点或按一次 BACK
        if has("返回"):
            tap_text("返回") or ui_auto.sh("input keyevent 4")
        else:
            ui_auto.sh("input keyevent 4")
        time.sleep(1.2)
    return bottom_tabs_present() and tap_text(label)

def restart_onboarding_false():
    adb(["shell", "am", "force-stop", PKG]); time.sleep(1.5)
    adb(["shell", "am", "start", "-W", "-n", PKG + "/com.yuwen.app.MainActivity"]); time.sleep(3.5)

def pull_sp_text(name="yuwen_app_settings_v1.xml"):
    return adb(["exec-out", "run-as", PKG, "cat", "shared_prefs/" + name]).decode("utf-8", "ignore")

def get_settings():
    out = pull_sp_text()
    m = re.search(r'name="settings_json"[^>]*>(.*?)</string>', out, re.S)
    return json.loads(html.unescape(m.group(1))) if m else {}

def set_settings_offline(mutator):
    s = get_settings()
    mutator(s)
    j = json.dumps(s, ensure_ascii=False)
    xml = f"""<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="settings_json">{html.escape(j, quote=False)}</string>
</map>
"""
    local = os.path.join(tempfile.gettempdir(), "yw_emu_sp.xml")
    open(local, "w", encoding="utf-8").write(xml)
    adb(["shell", "am", "force-stop", PKG]); time.sleep(1.2)
    adb(["push", local, "/data/local/tmp/yw_sp.xml"])
    adb(["shell", f"run-as {PKG} sh -c 'cat /data/local/tmp/yw_sp.xml > shared_prefs/yuwen_app_settings_v1.xml'"])
    restart_onboarding_false()

def set_apikey_via_ui(key_ascii):
    ensure_tab("我的")
    scroll_to("模型接口（API Key）")
    tap_text("模型接口（API Key）"); time.sleep(1.5)
    if not has("一键测通"):
        restart_onboarding_false()
        ensure_tab("我的"); scroll_to("模型接口（API Key）"); tap_text("模型接口（API Key）"); time.sleep(1.5)
    # 找到占位提示对应输入框（空 EditText）
    ets = [n for n in ui_auto.nodes() if n['cls'] == "android.widget.EditText"]
    target = next((e for e in ets if not e['text']), ets[0])
    ok = ui_auto.type_unicode(target, key_ascii)
    ui_auto.hide_kb(); time.sleep(0.5)
    return ok

# 0. 准备：adb reverse 映射 Mock 端口
adb(["reverse", "tcp:18080", "tcp:18080"])

# 1. 厂商参数真机抓包验证：通过 ApiSetupScreen 的「一键测通」真实发请求给本地 Mock
def goto_api_screen():
    ensure_tab("我的")
    for _ in range(3):
        if has("一键测通"): return True
        scroll_to("模型接口（API Key）", 6)
        if tap_text("模型接口（API Key）", timeout=2):
            time.sleep(1.5)
            if has("一键测通"): return True
    return has("一键测通")

set_apikey_via_ui("sk-emutest123456")

param_cases = [
    ("kimi-k3.2-flash", "https://api.moonshot.cn/v1"),
    ("deepseek-flash", "https://api.deepseek.com"),
    ("hy4-flash", "https://tokenhub.tencentmaas.com/v1"),
]
for model, _realbase in param_cases:
    # 把 baseUrl 指向本地 Mock，chatModel 设为对应官方模型名（客户端按模型名识别厂商规则）
    def mut(s, m=model):
        s["baseUrl"] = "http://127.0.0.1:18080/v1"
        s["chatModel"] = m; s["liteModel"] = m
        s["presetKind"] = "CUSTOM"
    set_settings_offline(mut)
    if not goto_api_screen():
        check(f"进入模型接口页({model})", False)
        continue
    # 若自动带出了 presetKind CUSTOM 导致 preset 卡没显示不影响一键测通；滚到 API Key 卡
    scroll_to("一键测通", 8)
    before = len(REQ_BODIES)
    tap_text("一键测通")
    time.sleep(4.0)
    new_bodies = REQ_BODIES[before:]
    check(f"{model} 一键测通发出了请求", len(new_bodies) >= 1, f"count={len(new_bodies)}")
    if new_bodies:
        b0 = new_bodies[0]
        if model.startswith("kimi"):
            check("Kimi 请求不带 temperature 且带 reasoning_effort=low", "temperature" not in b0 and b0.get("reasoning_effort") == "low", json.dumps({k: b0.get(k) for k in ("temperature", "reasoning_effort")}, ensure_ascii=False))
            check("Kimi 一键测通界面显示成功", has("文字对话正常"))
        elif model == "deepseek-flash":
            check("DeepSeek Flash 请求自动关闭 thinking", b0.get("thinking", {}).get("type") == "disabled", str(b0.get("thinking")))
            check("DeepSeek 一键测通文字+看图都验证", len(new_bodies) == 2 and has("图片识别正常"), f"reqs={len(new_bodies)}")
        else:
            check("混元 hy4-flash 自动关思考且纯文本只测文字", b0.get("thinking", {}).get("type") == "disabled" and len(new_bodies) == 1, f"reqs={len(new_bodies)}")
            check("混元测通提示纯文本可用", has("纯文本") and has("文字对话正常"))

# 2. 深浅色切换验证（首页图标）
ensure_tab("角色")
icon = find(lambda n: n['desc'] == '切换深浅色', 5)
check("找到首页切换深浅色按钮", icon is not None)
if icon:
    before_t = get_settings().get("themeIndex")
    ui_auto.sh(f"input tap {icon['cx']} {icon['cy']}")
    time.sleep(1.8)
    after_t = get_settings().get("themeIndex")
    check("深浅色切换 themeIndex 翻转", after_t != before_t, f"{before_t} -> {after_t}")
    shot("03_home_dark_glass.png")
    # 切回浅色
    ui_auto.sh(f"input tap {icon['cx']} {icon['cy']}")
    time.sleep(1.5)
    check("切回浅色 themeIndex", get_settings().get("themeIndex") == 0)

# 3. 玻璃设置页对齐检查（精确比对右边界 x）
ensure_tab("我的")
scroll_to("液态玻璃与底纹")
tap_text("液态玻璃与底纹"); time.sleep(1.5)
scroll_down(3)
vals = [n for n in ui_auto.nodes() if re.match(r'^\d+(%| dp)$', n['text'])]
xs = set(int(n['bounds'].split('[')[2].split(',')[0]) for n in vals)
check("5 个滑条数值右边界 x 严格相等且数量>=5", len(vals) >= 5 and len(xs) == 1, f"count={len(vals)} rightX={xs}")
# 预设卡文字都在卡片水平中心：节点中心 cx 约等于 4 等分位置
preset_labels = [n for n in ui_auto.nodes() if n['text'] in ('纯固态卡', '薄雾玻璃', '液态玻璃', '水滴通透') and 400 < n['cy'] < 1700]
# 重新滚到预设可见
scroll_up(2)
pres = [n for n in ui_auto.nodes() if n['text'] in ('纯固态卡', '薄雾玻璃', '液态玻璃', '水滴通透') and 300 < n['cy'] < 1800]
cy_set = set(n['cy'] for n in pres[:4])
check("4 个预设卡标题在同一水平线等高对齐", len(cy_set) == 1, f"ys={sorted(cy_set)}")
shot("07_glass_lab_sliders_clean.png")
restart_onboarding_false()

# 4. 聊天背景（预设 + 相册自定义图持久化）
def open_chat_xiaolin():
    ensure_tab("角色")
    for _ in range(3):
        n = find(lambda n: n['text'] == '小林' and n['cy'] < 1700, 3)
        if n:
            ui_auto.tap(n['cx'], n['cy'])
            time.sleep(2.0)
            if find(lambda x: x['desc'] == '更多', 2) and find(lambda x: x['desc'] == '返回', 1):
                return True
        restart_onboarding_false()
    return False

check("从首页进入小林聊天", open_chat_xiaolin())
shot("08_chat_default_bg_glass.png")

tap_text("更多"); time.sleep(0.8)
check("菜单含「聊天背景」", has("聊天背景"))
tap_text("聊天背景"); time.sleep(1.0)
tap_text("燕麦拿铁"); time.sleep(0.6)
tap_text("完成"); time.sleep(0.8)
# 退出聊天再重进验证持久化
ui_auto.sh("input keyevent 4"); time.sleep(1.5)
check("退出聊天回到首页", open_chat_xiaolin())
check("燕麦拿铁聊天背景持久化", get_settings().get("chatBgPreset") == 2)
shot("09_chat_bg_oatmeal.png")

# 纯 Python 生成 PNG 壁纸（暖杏渐变）
def write_png(path, w=540, h=960):
    raw = bytearray()
    for y in range(h):
        raw.append(0)
        t = y / h
        r = int(246 - 90 * t); g = int(214 - 55 * t); b = int(196 + 30 * t)
        raw.extend(bytes([r, g, b]) * w)
    def chunk(tag, data):
        c = struct.pack(">I", len(data)) + tag + data
        return c + struct.pack(">I", zlib.crc32(tag + data) & 0xffffffff)
    png = b"\x89PNG\r\n\x1a\n"
    png += chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
    png += chunk(b"IDAT", zlib.compress(bytes(raw), 6))
    png += chunk(b"IEND", b"")
    open(path, "wb").write(png)

png_path = r"D:/workroom/yuwen/shots_v3/test_wallpaper_src.png"
write_png(png_path)
adb(["push", png_path, "/sdcard/Pictures/yw_wall.png"])
adb(["shell", "am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", "file:///sdcard/Pictures/yw_wall.png"])
time.sleep(2.0)

tap_text("更多"); time.sleep(0.8)
tap_text("聊天背景"); time.sleep(1.0)
tap_text("从相册选择聊天背景"); time.sleep(2.5)
shot("10_gallery_picker.png")
# 点第一张缩略图（ImageView 且宽高 > 150px 且在屏幕中部以下）
picked = False
for _ in range(8):
    imgs = [n for n in ui_auto.nodes() if "ImageView" in n['cls']]
    cand = []
    for n in imgs:
        nums = list(map(int, re.findall(r'\d+', n['bounds'])))
        if len(nums) == 4 and nums[2] - nums[0] > 150 and nums[3] - nums[1] > 150:
            cand.append((nums[1], n))
    if cand:
        cand.sort(key=lambda t: t[0])
        ui_auto.tap(cand[0][1]['cx'], cand[0][1]['cy'])
        picked = True; break
    time.sleep(1.0)
time.sleep(2.0)
s = get_settings()
check("相册壁纸选中并持久化到私有目录", picked and s.get("chatBgPreset") == 5 and s.get("chatBgImagePath", "").endswith(".jpg"), f"picked={picked} preset={s.get('chatBgPreset')} path={s.get('chatBgImagePath')}")
tap_text("完成"); time.sleep(0.8)
shot("11_chat_custom_wallpaper.png")

fails = [r for r in results if not r[1]]
print("SUMMARY:", len(results), "total,", len(fails), "failed", flush=True)
for f in fails: print("  FAILED:", f, flush=True)
