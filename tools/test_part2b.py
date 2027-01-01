import sys, time, os, json, subprocess, zipfile, base64, struct
sys.path.insert(0, r"D:/workroom/yuwen/tools")
import ui_auto, flow

CID = flow.CID
results = []

def record(name, ok, detail=""):
    print(f"[{'PASS' if ok else 'FAIL'}] {name}: {detail}", flush=True)
    results.append((name, ok, detail))

def go_me():
    flow.restart()
    flow.ensure_tab("我的")
    time.sleep(1.0)

def find_below(label_text, chip_text):
    lbl = flow.scroll_to(label_text)
    ns = ui_auto.nodes()
    cands = [n for n in ns if n["text"] == chip_text and n["cy"] > lbl["cy"] and n["cy"] - lbl["cy"] < 450]
    if not cands:
        flow.swipe_up()
        lbl = flow.scroll_to(label_text)
        ns = ui_auto.nodes()
        cands = [n for n in ns if n["text"] == chip_text and n["cy"] > lbl["cy"] and n["cy"] - lbl["cy"] < 450]
    return cands[0] if cands else None

def find_between(anchor_top, anchor_bottom, chip_text):
    ns = ui_auto.nodes()
    top = None; bot = None
    for n in ns:
        if anchor_top in n["text"]:
            top = n["cy"]
        if anchor_bottom in n["text"]:
            bot = n["cy"]
    for n in ns:
        if n["text"] == chip_text and (top is None or n["cy"] > top) and (bot is None or n["cy"] < bot):
            return n
    return None

# ============ 7. Vector recall ============
try:
    go_me()
    flow.scroll_to("测试召回（0 Token")
    time.sleep(0.6)
    # find 小林 chip inside vector card (below '测试召回' and above '测试语义召回' button)
    chip = find_between("测试召回（0 Token", "测试语义召回", "小林")
    if chip is None:
        flow.swipe_up()
        chip = find_between("测试召回（0 Token", "测试语义召回", "小林")
    print("vector card chip 小林:", chip)
    if chip:
        ui_auto.tap(chip["cx"], chip["cy"])
        time.sleep(0.8)
    # EditText inside vector card
    lbl = flow.scroll_to("测试召回（0 Token")
    ets = [n for n in ui_auto.nodes() if n["cls"] == "android.widget.EditText" and n["cy"] > lbl["cy"]]
    ed = ets[0]
    ui_auto.type_unicode(ed, "想买个相机拍人像，预算八千左右", clear=True)
    ui_auto.hide_kb()
    time.sleep(0.4)
    flow.scroll_and_tap("测试语义召回", exact=True)
    t0 = time.time()
    vec_out = ""
    while time.time() - t0 < 60:
        ts = ui_auto.texts()
        vec_out = next((t for t in ts if "编码耗时" in t or "已编码并检索" in t), "")
        if vec_out:
            break
        time.sleep(2)
    print("vector recall output:", vec_out)
    ok = ("命中" in vec_out) and ("相机" in vec_out)
    record("7 本地向量语义召回", ok, vec_out[:150])
    flow.shot("p2b_vector_recall.png")
except Exception as e:
    record("7 本地向量语义召回", False, str(e)[:200])

# ============ 8a. Proactive message simulation ============
try:
    flow.ensure_tab("我的")
    chip = find_below("模拟触发一条（选角色）：", "小林")
    print("proactive simulate chip:", chip)
    base_a = len(flow.q("SELECT id FROM messages WHERE characterId=? AND role='assistant'", (CID,)))
    ui_auto.tap(chip["cx"], chip["cy"])
    t0 = time.time()
    res_txt = ""
    while time.time() - t0 < 45:
        ts = ui_auto.texts()
        res_txt = next((t for t in ts if t.startswith("结果：") or t.startswith("失败：")), "")
        if res_txt:
            break
        time.sleep(1.5)
    time.sleep(1.5)
    rows = flow.q("SELECT text FROM messages WHERE characterId=? AND role='assistant' ORDER BY createdAt DESC LIMIT 3", (CID,))
    ok = "已主动发出" in res_txt and any("奶茶" in r[0] or "睡了吗" in r[0] for r in rows)
    record("8a 克制主动消息模拟", ok, f"{res_txt} latest={rows[:1]}")
    flow.shot("p2b_proactive_sim.png")
except Exception as e:
    record("8a 克制主动消息模拟", False, str(e)[:200])

# ============ 8b. Diary write + edit ============
try:
    flow.open_chat("小林")
    ui_auto.tap_label("更多", exact=True)
    time.sleep(0.8)
    ui_auto.tap_label("TA 的日记", exact=True)
    time.sleep(1.5)
    flow.scroll_and_tap("写今天的日记", exact=True)
    t0 = time.time()
    st = ""
    while time.time() - t0 < 40:
        st = next((t for t in ui_auto.texts() if t.startswith("✓ 已写好")), "")
        if st:
            break
        time.sleep(1.5)
    print("diary write status:", st)
    # find diary title 嘴硬的一天 and its 编辑 icon
    n_title = flow.scroll_to("嘴硬的一天", exact=True)
    ns = ui_auto.nodes()
    ed_icons = [x for x in ns if x["desc"] == "编辑" and -120 < (n_title["cy"] - x["cy"]) < 60]
    print("diary edit icons near title:", ed_icons)
    ui_auto.tap(ed_icons[0]["cx"], ed_icons[0]["cy"])
    time.sleep(1.0)
    ets = sorted([n for n in ui_auto.nodes() if n["cls"] == "android.widget.EditText" and n["cy"] < 2400], key=lambda x: x["cy"])
    ui_auto.type_unicode(ets[0], "嘴硬的一天（改）", clear=True)
    ui_auto.type_unicode(ets[1], "今天他主动来跟我说话了。改日记验收标记XYZ。", clear=True)
    ui_auto.hide_kb()
    ui_auto.tap_label("保存", exact=True)
    time.sleep(1.5)
    drow = flow.q("SELECT title, content FROM diaries WHERE characterId=? ORDER BY date DESC LIMIT 1", (CID,))[0]
    ok = drow[0] == "嘴硬的一天（改）" and "改日记验收标记XYZ" in drow[1]
    record("8b 每日日记生成与编辑保存", ok and bool(st), f"status={st} db={drow}")
    flow.shot("p2b_diary_edited.png")
except Exception as e:
    record("8b 每日日记生成与编辑保存", False, str(e)[:200])

# ============ 9. Full backup zip export + UI restore ============
try:
    go_me()
    flow.scroll_and_tap("导出备份包 (.zip)", exact=True)
    t0 = time.time()
    bmsg = ""
    while time.time() - t0 < 60:
        bmsg = next((t for t in ui_auto.texts() if t.startswith("✓ 已导出") or t.startswith("导出失败")), "")
        if bmsg:
            break
        time.sleep(2)
    time.sleep(1.5)
    flow.dismiss_share_sheet()
    print("backup export msg:", bmsg)
    # locate zip on device external files dir
    export_dir = "/sdcard/Android/data/com.yuwen.warm.debug/files/Documents/exports"
    ls_out = ui_auto.sh(f"ls -t {export_dir}")
    zips = [l.strip() for l in ls_out.splitlines() if l.strip().endswith(".zip")]
    local_zip = r"D:/workroom/yuwen/test_out/yw_backup_export.zip"
    remote_zip_path = f"{export_dir}/{zips[0]}"
    env = dict(os.environ, MSYS_NO_PATHCONV="1")
    subprocess.run([ui_auto.ADB, "-s", ui_auto.DEV, "exec-out", f"cat '{remote_zip_path}'"], capture_output=True, env=env) # unused check
    r = subprocess.run([ui_auto.ADB, "-s", ui_auto.DEV, "exec-out", f"cat '{remote_zip_path}'"], capture_output=True, env=env)
    with open(local_zip, "wb") as f:
        f.write(r.stdout)
    with zipfile.ZipFile(local_zip) as zf:
        names = zf.namelist()
        meta = json.loads(zf.read("backup.json").decode("utf-8"))
        tables = meta.get("tables", {})
        diaries_rows = tables.get("diaries", [])
        has_marker = any("改日记验收标记XYZ" in str(row) for row in diaries_rows)
        print("zip entries count:", len(names), "tables count:", len(tables), "keys:", list(tables.keys()), "sticker in zip:", any("st_happy.png" in n for n in names))
        ok_zip = meta.get("app") == "YuwenFullBackup" and len(tables) >= 9 and has_marker

    # Now change diary on device AFTER export so restore has something to revert
    flow.open_chat("小林")
    ui_auto.tap_label("更多", exact=True)
    time.sleep(0.8)
    ui_auto.tap_label("TA 的日记", exact=True)
    time.sleep(1.5)
    n_title = flow.scroll_to("嘴硬的一天（改）", exact=True)
    ed_icons = [x for x in ui_auto.nodes() if x["desc"] == "编辑" and -120 < (n_title["cy"] - x["cy"]) < 60]
    ui_auto.tap(ed_icons[0]["cx"], ed_icons[0]["cy"])
    time.sleep(1.0)
    ets = sorted([n for n in ui_auto.nodes() if n["cls"] == "android.widget.EditText" and n["cy"] < 2400], key=lambda x: x["cy"])
    ui_auto.type_unicode(ets[1], "备份后被改掉的临时内容", clear=True)
    ui_auto.hide_kb()
    ui_auto.tap_label("保存", exact=True)
    time.sleep(1.5)
    pre_restore = flow.q("SELECT content FROM diaries WHERE characterId=? ORDER BY date DESC LIMIT 1", (CID,))[0][0]
    print("diary before restore:", pre_restore)

    # push zip copy with ASCII name into Download for SAF picker
    dl_zip = r"D:/workroom/yuwen/test_out/yw_backup_restore_dl.zip"
    import shutil
    shutil.copyfile(local_zip, dl_zip)
    flow.push_download(dl_zip, "yw_backup_restore_dl.zip")

    # go to Me -> 从备份恢复
    ui_auto.tap_label("返回", exact=True)
    time.sleep(1.2)
    flow.ensure_tab("我的")
    flow.scroll_and_tap("从备份恢复", exact=True)
    time.sleep(2.5)
    picked = flow.saf_pick_by_name("yw_backup_restore_dl.zip")
    print("SAF restore picked:", picked)
    time.sleep(1.5)
    if "确认恢复" not in ui_auto.texts():
        print("after pick visible texts:", ui_auto.texts()[:25])
        flow.shot("p2b_restore_after_pick.png")
    ui_auto.tap_label("确认恢复", exact=True)
    t0 = time.time()
    rmsg = ""
    while time.time() - t0 < 60:
        rmsg = next((t for t in ui_auto.texts() if t.startswith("✓ ") or t.startswith("恢复失败")), "")
        if rmsg:
            break
        time.sleep(2)
    time.sleep(2)
    post_restore = flow.q("SELECT content FROM diaries WHERE characterId=? ORDER BY date DESC LIMIT 1", (CID,))[0][0]
    ok_restore = "改日记验收标记XYZ" in post_restore and "✓" in rmsg
    record("9a 全量备份 zip 导出与恢复", ok_zip and ok_restore, f"export_ok={ok_zip} export_msg={bmsg} restore_msg={rmsg} post_diary_has_marker={'改日记验收标记XYZ' in post_restore}")
    flow.shot("p2b_backup_restored.png")
except Exception as e:
    record("9a 全量备份 zip 导出与恢复", False, str(e)[:200])

# ============ Tavern card JSON/PNG export & import ============
try:
    flow.restart()
    flow.open_chat("小林")
    ui_auto.tap_label("更多", exact=True)
    time.sleep(0.8)
    ui_auto.tap_label("角色卡设定 / 酒馆卡导出", exact=True)
    time.sleep(1.8)
    flow.shot("p2b_card_edit.png")
    # PNG export (direct save to Documents/exports + share sheet)
    flow.scroll_and_tap("导出内嵌角色卡图片 (.png)", exact=True)
    time.sleep(4)
    flow.dismiss_share_sheet()
    export_dir = "/sdcard/Android/data/com.yuwen.warm.debug/files/Documents/exports"
    png_ls = ui_auto.sh(f"ls -t '{export_dir}'")
    pngs = [l.strip() for l in png_ls.splitlines() if l.strip().endswith(".png")]
    print("card png files:", pngs[:3])
    r = subprocess.run([ui_auto.ADB, "-s", ui_auto.DEV, "exec-out", f"cat '{export_dir}/{pngs[0]}'"], capture_output=True, env=dict(os.environ, MSYS_NO_PATHCONV="1"))
    png_bytes = r.stdout
    local_png = r"D:/workroom/yuwen/test_out/exported_card.png"
    with open(local_png, "wb") as f:
        f.write(png_bytes)
    # parse PNG tEXt chunks
    pos = 8
    chara_json = None
    while pos + 8 < len(png_bytes):
        ln = struct.unpack(">I", png_bytes[pos:pos+4])[0]
        ctype = png_bytes[pos+4:pos+8]
        data = png_bytes[pos+8:pos+8+ln]
        if ctype == b"tEXt" and data.startswith(b"chara\x00"):
            chara_json = json.loads(base64.b64decode(data[6:]).decode("utf-8"))
            break
        pos += 12 + ln
    ok_png = chara_json is not None and chara_json.get("spec") == "chara_card_v2" and chara_json.get("data", {}).get("name") == "小林"
    print("PNG embedded card spec/name:", chara_json.get("spec") if chara_json else None, chara_json.get("data", {}).get("name") if chara_json else None)
    record("角色卡 PNG 内嵌导出", ok_png, f"bytes={len(png_bytes)} spec={chara_json.get('spec') if chara_json else None}")

    # JSON export via SAF CreateDocument
    flow.scroll_and_tap("保存并导出角色卡 (.json)", exact=True)
    time.sleep(2.5)
    print("SAF save top pkg:", flow.top_pkg(), "texts:", ui_auto.texts()[:20])
    flow.shot("p2b_saf_save_json.png")
    # tap 保存 / Save button
    for lbl in ("保存", "Save"):
        ns = [n for n in ui_auto.nodes() if n["text"] == lbl or n["desc"] == lbl]
        if ns:
            ui_auto.tap(ns[-1]["cx"], ns[-1]["cy"])
            break
    time.sleep(3)
    # find json in /sdcard Download or Documents
    find_out = ui_auto.sh("find /sdcard/Download /sdcard/Documents /sdcard -maxdepth 3 -name '*角色卡*.json' 2>/dev/null")
    jfiles = list(dict.fromkeys([l.strip() for l in find_out.splitlines() if l.strip().endswith(".json")]))
    print("saved json candidates:", jfiles[:5])
    if jfiles:
        rj = subprocess.run([ui_auto.ADB, "-s", ui_auto.DEV, "exec-out", f"cat '{jfiles[0]}'"], capture_output=True, env=dict(os.environ, MSYS_NO_PATHCONV="1"))
        jmeta = json.loads(rj.stdout.decode("utf-8"))
        ok_j = jmeta.get("spec") == "chara_card_v2"
        record("角色卡 JSON 导出", ok_j, f"path={jfiles[0]} spec={jmeta.get('spec')}")
    else:
        record("角色卡 JSON 导出", False, "no json file found on sdcard")
except Exception as e:
    record("角色卡导出", False, str(e)[:200])

# Tavern import (JSON custom + PNG exported)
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
            "creator_notes": "",
            "system_prompt": "",
            "post_history_instructions": "",
            "alternate_greetings": [],
            "tags": ["图书管理员"],
            "creator": "yuwen-test",
            "character_version": "1",
            "extensions": {}
        }
    }
    local_j = r"D:/workroom/yuwen/test_out/tavern_import_test.json"
    with open(local_j, "w", encoding="utf-8") as f:
        json.dump(card_json, f, ensure_ascii=False)
    flow.push_download(local_j, "tavern_import_test.json")
    flow.push_download(r"D:/workroom/yuwen/test_out/exported_card.png", "tavern_card_exported.png")

    flow.restart()
    ui_auto.tap_label("导入酒馆角色卡", exact=True)
    time.sleep(2.5)
    picked = flow.saf_pick_by_name("tavern_import_test.json")
    print("SAF import json picked:", picked)
    t0 = time.time()
    imp_ok = False
    while time.time() - t0 < 20:
        rows = flow.q("SELECT id, name FROM characters WHERE name='酒馆验收角色Z'")
        if rows:
            imp_ok = True
            imp_id = rows[0][0]
            break
        time.sleep(1.5)
    record("酒馆角色卡 JSON 导入", imp_ok, f"imported={imp_ok}")

    # import PNG too
    flow.ui_auto.tap_label("返回", exact=True)
    time.sleep(1.2)
    if "导入酒馆角色卡" not in ui_auto.texts():
        flow.ensure_tab("角色")
    ui_auto.tap_label("导入酒馆角色卡", exact=True)
    time.sleep(2.5)
    picked2 = flow.saf_pick_by_name("tavern_card_exported.png")
    print("SAF import png picked:", picked2)
    time.sleep(5)
    # exported PNG has name 小林 so it creates a NEW character named 小林 with new id
    cids = flow.q("SELECT id, name FROM characters WHERE name='小林'")
    ok_png_imp = len(cids) >= 2
    record("酒馆角色卡 PNG 导入（带内嵌卡）", ok_png_imp, f"小林 rows={cids}")
except Exception as e:
    record("酒馆角色卡导入", False, str(e)[:200])

print("\n===== SUMMARY =====")
for n, ok, d in results:
    print(f"{'PASS' if ok else 'FAIL'} | {n} | {d}")
