import sys, time, os, json, subprocess, struct, base64
sys.path.insert(0, r"D:/workroom/yuwen/tools")
import flow, ui_auto

results = []
def record(name, ok, detail=""):
    print(f"[{'PASS' if ok else 'FAIL'}] {name}: {detail}", flush=True)
    results.append((name, ok, detail))

# --- PNG export (now standard V2 data wrapper) + roundtrip import ---
export_dir = "/sdcard/Android/data/com.yuwen.warm.debug/files/Documents/exports"
png_bytes = b""
chara_json = None
try:
    flow.restart()
    flow.open_chat("小林")
    ui_auto.tap_label("更多", exact=True)
    time.sleep(0.8)
    ui_auto.tap_label("角色卡设定 / 酒馆卡导出", exact=True)
    time.sleep(1.8)
    flow.scroll_and_tap("导出内嵌角色卡图片 (.png)", exact=True)
    time.sleep(4)
    flow.dismiss_share_sheet()
    png_ls = ui_auto.sh(f"ls -t '{export_dir}'")
    pngs = [l.strip() for l in png_ls.splitlines() if l.strip().endswith(".png")]
    r = subprocess.run([ui_auto.ADB, "-s", ui_auto.DEV, "exec-out", f"cat '{export_dir}/{pngs[0]}'"], capture_output=True, env=dict(os.environ, MSYS_NO_PATHCONV="1"))
    png_bytes = r.stdout
    local_png = r"D:/workroom/yuwen/test_out/exported_card_v2.png"
    open(local_png, "wb").write(png_bytes)
    pos = 8
    while pos + 8 < len(png_bytes):
        ln = struct.unpack(">I", png_bytes[pos:pos+4])[0]
        ctype = png_bytes[pos+4:pos+8]
        data = png_bytes[pos+8:pos+8+ln]
        if ctype == b"tEXt" and data.startswith(b"chara\x00"):
            chara_json = json.loads(base64.b64decode(data[6:]).decode("utf-8"))
            break
        pos += 12 + ln
    nm = (chara_json or {}).get("data", {}).get("name")
    wb_count = len((chara_json or {}).get("data", {}).get("character_book", {}).get("entries", []))
    record("酒馆角色卡 PNG 导出（标准 V2 data）", chara_json and chara_json.get("spec") == "chara_card_v2" and nm == "小林", f"name={nm} worldBookEntries={wb_count}")
except Exception as e:
    record("酒馆角色卡 PNG 导出", False, str(e)[:200])

# --- JSON export via ColorOS save picker ---
try:
    flow.scroll_and_tap("保存并导出角色卡 (.json)", exact=True)
    time.sleep(3)
    print("json save top pkg:", flow.top_pkg())
    # close bottom info sheet if 关闭 present at lower half
    for _ in range(2):
        close_btns = [n for n in ui_auto.nodes() if n["text"] == "关闭" and n["cy"] > 1200]
        if close_btns:
            ui_auto.tap(close_btns[-1]["cx"], close_btns[-1]["cy"])
            time.sleep(1.0)
    ns = ui_auto.nodes()
    save_btns = [n for n in ns if n["text"] == "保存" or n["desc"] == "保存"]
    save_btns.sort(key=lambda x: x["cy"], reverse=True)
    print("save buttons:", save_btns[:2])
    if save_btns:
        ui_auto.tap(save_btns[0]["cx"], save_btns[0]["cy"])
        time.sleep(3)
    print("after save tap top pkg:", flow.top_pkg(), "texts:", ui_auto.texts()[:12])
    flow.shot("p2c_after_json_save.png")
    find_out = ui_auto.sh("find /sdcard -name '*角色卡*.json' -mmin -15 2>/dev/null")
    jfiles = [l.strip() for l in find_out.splitlines() if l.strip().endswith(".json")]
    print("recent json files:", jfiles)
    if jfiles:
        rj = subprocess.run([ui_auto.ADB, "-s", ui_auto.DEV, "exec-out", f"cat '{jfiles[0]}'"], capture_output=True, env=dict(os.environ, MSYS_NO_PATHCONV="1"))
        jmeta = json.loads(rj.stdout.decode("utf-8"))
        ok_j = jmeta.get("spec") == "chara_card_v2" and (jmeta.get("data", {}).get("name") == "小林" or jmeta.get("name") == "小林")
        record("酒馆角色卡 JSON 导出", ok_j, f"path={jfiles[0]} name={jmeta.get('data',{}).get('name') or jmeta.get('name')}")
    else:
        record("酒馆角色卡 JSON 导出", False, "no json file found on /sdcard")
except Exception as e:
    record("酒馆角色卡 JSON 导出", False, str(e)[:200])

# --- Import custom JSON card ---
try:
    card_json = {
        "spec": "chara_card_v2", "spec_version": "2.0",
        "data": {
            "name": "酒馆验收角色Z",
            "description": "喜欢深夜看星星的图书管理员，说话简短温柔。",
            "personality": "温柔、细心",
            "scenario": "深夜图书馆偶遇",
            "first_mes": "你也来借这本旧诗集吗？",
            "mes_example": "用户：你好\n酒馆验收角色Z：嘘，小声一点。",
            "alternate_greetings": [],
            "character_book": {"name": "图书管理员世界书", "entries": [{"name": "诗集梗", "keys": ["诗集"], "content": "她收藏了一本绝版诗集。", "constant": False, "enabled": True, "insertion_order": 1}]},
            "extensions": {}
        }
    }
    local_j = r"D:/workroom/yuwen/test_out/tavern_import_test2.json"
    json.dump(card_json, open(local_j, "w", encoding="utf-8"), ensure_ascii=False)
    ui_auto.sh("mkdir -p /sdcard/00yw")
    ui_auto.sh(f"cp '{local_j}' /dev/null")  # local path not on device; use push
    env = dict(os.environ, MSYS_NO_PATHCONV="1")
    subprocess.run([ui_auto.ADB, "-s", ui_auto.DEV, "push", local_j, "/sdcard/00yw/tavern_import_test2.json"], check=True, capture_output=True, env=env)
    ui_auto.sh("chmod 666 /sdcard/00yw/tavern_import_test2.json")

    flow.restart()
    ui_auto.tap_label("导入酒馆角色卡", exact=True)
    time.sleep(2.5)
    picked = flow.saf_pick_in_00yw("tavern_import_test2.json")
    t0 = time.time()
    imp_id = None
    while time.time() - t0 < 20:
        rows = flow.q("SELECT id, name FROM characters WHERE name='酒馆验收角色Z'")
        if rows:
            imp_id = rows[0][0]
            break
        time.sleep(1.5)
    wrows = flow.q("SELECT count(*) FROM world_entries WHERE characterId=?", (imp_id,)) if imp_id else [(0,)]
    mrows = flow.q("SELECT text FROM messages WHERE characterId=? AND role='assistant'", (imp_id,)) if imp_id else []
    record("酒馆角色卡 JSON 导入（含世界书+开场白）", bool(imp_id) and wrows[0][0] >= 1 and len(mrows) >= 1, f"id={imp_id} wb={wrows[0][0]} first_mes={mrows[:1]}")
except Exception as e:
    record("酒馆角色卡 JSON 导入", False, str(e)[:200])

# --- Import exported PNG card (roundtrip) ---
try:
    local_png = r"D:/workroom/yuwen/test_out/exported_card_v2.png"
    env = dict(os.environ, MSYS_NO_PATHCONV="1")
    subprocess.run([ui_auto.ADB, "-s", ui_auto.DEV, "push", local_png, "/sdcard/00yw/roundtrip_card.png"], check=True, capture_output=True, env=env)
    ui_auto.sh("chmod 666 /sdcard/00yw/roundtrip_card.png")
    flow.restart()
    ui_auto.tap_label("导入酒馆角色卡", exact=True)
    time.sleep(2.5)
    picked = flow.saf_pick_in_00yw("roundtrip_card.png")
    before_cnt = flow.q("SELECT count(*) FROM characters WHERE name='小林'")[0][0]
    t0 = time.time()
    ok_png_imp = False
    detail = ""
    while time.time() - t0 < 25:
        rows = flow.q("SELECT id, name FROM characters WHERE name='小林' ORDER BY createdAt DESC")
        if len(rows) >= 2:
            new_id = rows[0][0]
            wb = flow.q("SELECT count(*) FROM world_entries WHERE characterId=?", (new_id,))[0][0]
            detail = f"total 小林={len(rows)} newest_wb_entries={wb}"
            ok_png_imp = wb >= 1
            break
        time.sleep(1.5)
    record("酒馆角色卡 PNG 内嵌卡回导（世界书同步导入）", ok_png_imp, detail or f"小林 count={before_cnt} picked={picked}")
except Exception as e:
    record("酒馆角色卡 PNG 导入", False, str(e)[:200])

# --- Dark mode visual verification ---
try:
    flow.restart()
    flow.ensure_tab("角色")
    ns = ui_auto.nodes()
    dk = [n for n in ns if n["desc"] == "切换深浅色" or n["text"] == "切换深浅色"]
    # find parent clickable bounds by tapping icon center (icon desc is child of clickable View)
    if dk:
        ui_auto.tap(dk[0]["cx"], dk[0]["cy"])
        time.sleep(1.2)
    s_dark = flow.get_settings()
    print("dark theme settings:", {k: s_dark.get(k) for k in ["darkMode", "themeDark", "themeMode", "followSystemTheme", "darkTheme"] if k in s_dark or True})
    print("theme fields in settings:", {k: v for k, v in s_dark.items() if "dark" in k.lower() or "theme" in k.lower()})
    flow.shot("p2c_home_dark.png")
    flow.open_chat("小林")
    flow.shot("p2c_chat_dark.png")
    # back home and toggle back to light
    ui_auto.tap_label("返回", exact=True)
    time.sleep(1.2)
    dk2 = [n for n in ui_auto.nodes() if n["desc"] == "切换深浅色" or n["text"] == "切换深浅色"]
    if dk2:
        ui_auto.tap(dk2[0]["cx"], dk2[0]["cy"])
        time.sleep(1.2)
    flow.shot("p2c_home_light_restored.png")
    s_light = flow.get_settings()
    print("restored theme fields:", {k: v for k, v in s_light.items() if "dark" in k.lower() or "theme" in k.lower()})
except Exception as e:
    record("深色模式切换", False, str(e)[:200])

print("\n===== SUMMARY =====")
for n, ok, d in results:
    print(f"{'PASS' if ok else 'FAIL'} | {n} | {d}")
