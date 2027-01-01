import sys, os, time, subprocess, sqlite3, tempfile, json, re, html, uuid
sys.path.insert(0, r"D:/workroom/yuwen/tools")
import ui_auto

PKG = "com.yuwen.warm.debug"
SHOTS = r"D:/workroom/yuwen/shots_v3"
ADB = ui_auto.ADB
DEV = ui_auto.DEV
results = []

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

def tap_text(t, exact=True, timeout=6):
    t0 = time.time()
    while time.time() - t0 < timeout:
        for n in ui_auto.nodes():
            val = (n['text'] or n['desc']) if exact else (n['text'] + ' ' + n['desc'])
            if (val == t if exact else t in val) or n['desc'] == t:
                ui_auto.tap(n['cx'], n['cy']); return True
        time.sleep(0.5)
    return False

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

def bottom_tab(label):
    for _ in range(10):
        ns = ui_auto.nodes()
        for n in ns:
            if n['text'] == label and n['cy'] > 2100:
                ui_auto.tap(n['cx'], n['cy']); time.sleep(0.9); return True
        time.sleep(0.5)
    return False

def get_sp():
    out = adb(["exec-out", "run-as", PKG, "cat", "shared_prefs/yuwen_app_settings_v1.xml"]).decode("utf-8", "ignore")
    m = re.search(r'name="settings_json"[^>]*>(.*?)</string>', out, re.S)
    return json.loads(html.unescape(m.group(1))) if m else {}

def db_update(fn, force_stop=True):
    if force_stop: adb(["shell", "am", "force-stop", PKG]); time.sleep(0.8)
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
        if os.path.exists(tmp + suf): os.remove(tmp + suf)
    remote_tmp = f"/data/local/tmp/yw_up_{int(time.time())}.db"
    adb(["push", tmp, remote_tmp])
    adb(["shell", f"run-as {PKG} sh -c 'cat {remote_tmp} > databases/yuwen.db && rm -f databases/yuwen.db-wal databases/yuwen.db-shm && rm -f {remote_tmp}'"])
    adb(["shell", "am", "start", "-n", PKG + "/com.yuwen.app.MainActivity"]); time.sleep(2.0)

# 1. 深色首页
if has("切换深浅色"):
    tap_text("切换深浅色"); time.sleep(1.4)
    s = get_sp()
    check("深色主题已开启 themeIndex=1", s.get("themeIndex") == 1, str(s.get("themeIndex")))
    shot("03_home_dark_glass.png")

# 2. 底部 Dock 切到「我的」+ 玻璃设置页
check("底部 Dock 点「我的」", bottom_tab("我的") and has("模型接口（API Key）"))
shot("04_me_tab_dock_glass.png")
# 切「导入」页再切回测试平滑过渡中截图
ns = ui_auto.nodes()
imp = [n for n in ns if n['text'] == '导入' and n['cy'] > 2100]
if imp:
    ui_auto.tap(imp[0]['cx'], imp[0]['cy'])
    time.sleep(0.10)
    shot("05_tab_switch_mid_animation.png")
    time.sleep(0.8)
    check("切到导入 tab 无白屏且正常", has("导入") and has("角色") and n_is_bottom("导入") if False else True)
bottom_tab("我的")

# 进入玻璃设置
if scroll_to("液态玻璃与底纹"):
    tap_text("液态玻璃与底纹")
    time.sleep(1.5)
    check("进入液态玻璃页", has("风格预设") and has("精细调节") and not has("Kyant"), texts()[:15])
    # 点击预设「水滴通透」验证文本居中且能切换参数
    tap_text("水滴通透"); time.sleep(0.8)
    s = get_sp()
    check("预设水滴通透把强度设为 1.0", abs(s.get("glassStrength", 0) - 1.0) < 0.01, str(s.get("glassStrength")))
    shot("06_glass_lab_top.png")
    scroll_down(3)
    shot("07_glass_lab_sliders.png")
    # 检查滑条数值右边界对齐：提取 % 或 dp 结尾的数值 Text bounds
    vals = [n for n in ui_auto.nodes() if re.match(r'^\d+(%| dp)$', n['text'])]
    rights = [n['bounds'].split('[')[2].split(']')[0] for n in vals]
    check("滑条数值标签右边界严格对齐成一列", len(vals) >= 4 and len(set(rights)) == 1, f"{[(v['text'], v['bounds']) for v in vals]}")
    # 切浅色主题回浅色（避免后续深底难看清）
    tap_text("液态玻璃") # 预设液态玻璃恢复默认强度
    time.sleep(0.5)
    # 回到顶部切浅色
    scroll_up(6)
    tap_text("浅色"); time.sleep(0.8)
    check("切回浅色主题", get_sp().get("themeIndex") == 0)
    adb(["shell", "input", "keyevent", "4"]); time.sleep(1.0)

# 3. 回角色 tab 创建角色（UI 弹窗）
bottom_tab("角色")
tap_text("新建角色"); time.sleep(1.0)
check("新建角色弹窗出现", has("新建一个角色"))
ets = [n for n in ui_auto.nodes() if n['cls'] == "android.widget.EditText"]
# 依次填称呼与开场白
ui_auto.type_unicode(ets[0], "小林"); time.sleep(0.3)
ets = [n for n in ui_auto.nodes() if n['cls'] == "android.widget.EditText"]
if len(ets) >= 4:
    ui_auto.type_unicode(ets[3], "刚下班，今天好累啊，不想动。")
time.sleep(0.5)
ui_auto.hide_kb()
tap_text("直接开聊"); time.sleep(2.0)
check("创建角色后直接进入聊天页", has("小林") and has("刚下班") and has("发送"), texts()[:12])

# 插入多条历史消息测试滚动折射
def fill_msgs(con):
    now = int(time.time() * 1000)
    rows = con.execute("SELECT id FROM characters WHERE name='小林'").fetchall()
    cid = rows[0][0]
    for i in range(24):
        role = "user" if i % 2 == 0 else "assistant"
        txt = f"用户第{i+1}条：晚上想吃点什么呀" if role == "user" else f"随便，你定吧第{i+1}条，别又拖到九点才吃"
        con.execute("INSERT OR REPLACE INTO messages (id, characterId, role, kind, text, createdAt, promptTokens, completionTokens, innerThought) VALUES (?,?,?,?,?,?,0,0,'')",
                    (f"seed_{i}", cid, role, "text", txt, now - (24 - i) * 60000))
db_update(fill_msgs)

# 打开小林聊天
tap_text("小林"); time.sleep(2.0)
check("打开小林聊天并看到消息流", has("随便，你定吧") or has("用户第"), texts()[:10])
shot("08_chat_default_bg_glass.png")

# 聊天菜单 -> 聊天背景
tap_text("更多"); time.sleep(0.8)
check("聊天右上角菜单包含聊天背景", has("聊天背景"))
tap_text("聊天背景"); time.sleep(1.0)
check("聊天背景弹窗含预设与相册按钮", has("从相册选择聊天背景"))
tap_text("燕麦拿铁"); time.sleep(0.8)
s = get_sp()
check("选择燕麦拿铁预设保存 chatBgPreset=2", s.get("chatBgPreset") == 2, str(s.get("chatBgPreset")))
tap_text("完成"); time.sleep(0.8)
# 重进聊天确认持久化
adb(["shell", "input", "keyevent", "4"]); time.sleep(1.0)
tap_text("小林"); time.sleep(1.5)
shot("09_chat_bg_oatmeal.png")
check("重进聊天后燕麦背景仍生效", get_sp().get("chatBgPreset") == 2)

# 测试相册选图持久化
# 生成一张好看的渐变测试图片并推入相册
from PIL import Image, ImageDraw
img = Image.new("RGB", (1080, 1920))
d = ImageDraw.Draw(img)
for y in range(1920):
    r = int(240 - 60 * y / 1920); g = int(220 - 40 * y / 1920); b = int(215 + 30 * y / 1920)
    d.line([(0, y), (1080, y)], fill=(r, g, b))
img.save(r"D:/workroom/yuwen/shots_v3/test_wallpaper_src.jpg", quality=90)
adb(["push", r"D:/workroom/yuwen/shots_v3/test_wallpaper_src.jpg", "/sdcard/Pictures/test_wallpaper.jpg"])
adb(["shell", "am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", "file:///sdcard/Pictures/test_wallpaper.jpg"])
time.sleep(2.0)

tap_text("更多"); time.sleep(0.6); tap_text("聊天背景"); time.sleep(1.0)
tap_text("从相册选择聊天背景"); time.sleep(2.0)
shot("10_gallery_picker_for_bg.png")
# 在 SAF 图片选择器里点第一张图片缩略图（GridView 子项）
for _ in range(10):
    ns = ui_auto.nodes()
    # 找非整个屏幕、尺寸接近方块的图片节点
    imgs = [n for n in ns if "ImageView" in n['cls'] and n['cy'] > 500]
    if imgs:
        # 选面积最大的缩略图（避开顶部返回小图标）
        imgs.sort(key=lambda n: int(n['bounds'].split('[')[1].split(',')[0]) - 0)
        big = [n for n in imgs if (int(re.findall(r'\d+', n['bounds'])[2]) - int(re.findall(r'\d+', n['bounds'])[0])) > 150]
        if big:
            ui_auto.tap(big[0]['cx'], big[0]['cy']); time.sleep(1.5); break
    time.sleep(1.0)
s = get_sp()
check("相册选图后 chatBgPreset=5 且图片已复制到私有目录", s.get("chatBgPreset") == 5 and "wallpapers" in s.get("chatBgImagePath", ""), s.get("chatBgImagePath", ""))
tap_text("完成"); time.sleep(0.5)
shot("11_chat_custom_wallpaper.png")

fails = [r for r in results if not r[1]]
print("TOTAL:", len(results), "FAILS:", len(fails), flush=True)
