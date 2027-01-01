import sys, time, os, json, subprocess, zipfile, shutil
sys.path.insert(0, r"D:/workroom/yuwen/tools")
import flow, ui_auto

flow.restart()
flow.ensure_tab("我的")
flow.scroll_and_tap("导出备份包 (.zip)", exact=True)
t0 = time.time()
bmsg = ""
while time.time() - t0 < 60:
    bmsg = next((t for t in ui_auto.texts() if t.startswith("✓ 已导出") or t.startswith("导出失败")), "")
    if bmsg:
        break
    time.sleep(2)
time.sleep(1.5)
print("backup export msg:", bmsg)
flow.dismiss_share_sheet()

export_dir = "/sdcard/Android/data/com.yuwen.warm.debug/files/Documents/exports"
ls_out = ui_auto.sh(f"ls -t '{export_dir}'")
zips = [l.strip() for l in ls_out.splitlines() if l.strip().endswith(".zip")]
print("zips in exports:", zips[:3])
local_zip = r"D:/workroom/yuwen/test_out/yw_backup_export.zip"
env = dict(os.environ, MSYS_NO_PATHCONV="1")
r = subprocess.run([ui_auto.ADB, "-s", ui_auto.DEV, "exec-out", f"cat '{export_dir}/{zips[0]}'"], capture_output=True, env=env)
open(local_zip, "wb").write(r.stdout)
print("local zip size:", os.path.getsize(local_zip))
with zipfile.ZipFile(local_zip) as zf:
    names = zf.namelist()
    meta = json.loads(zf.read("backup.json").decode("utf-8"))
    tables = meta.get("tables", {})
    print("tables count:", len(tables), "keys:", list(tables.keys()))
    print("sticker in zip:", any("st_happy.png" in n for n in names))
    print("diary marker in backup:", any("改日记验收标记XYZ" in str(row) for row in tables.get("diaries", [])))

# Modify diary after backup so restore must revert it
flow.open_chat("小林")
ui_auto.tap_label("更多", exact=True)
time.sleep(0.8)
ui_auto.tap_label("TA 的日记", exact=True)
time.sleep(1.5)
n_title = flow.scroll_to("嘴硬的一天", exact=False)
ed_icons = [x for x in ui_auto.nodes() if x["desc"] == "编辑" and -120 < (n_title["cy"] - x["cy"]) < 60]
ui_auto.tap(ed_icons[0]["cx"], ed_icons[0]["cy"])
time.sleep(1.0)
ets = sorted([n for n in ui_auto.nodes() if n["cls"] == "android.widget.EditText" and n["cy"] < 2400], key=lambda x: x["cy"])
ui_auto.type_unicode(ets[1], "备份后被改掉的临时内容", clear=True)
ui_auto.hide_kb()
ui_auto.tap_label("保存", exact=True)
time.sleep(1.5)
print("diary before restore:", flow.q("SELECT content FROM diaries WHERE characterId=? ORDER BY date DESC LIMIT 1", (flow.CID,))[0])

dl_zip = r"D:/workroom/yuwen/test_out/yw_backup_restore_dl.zip"
shutil.copyfile(local_zip, dl_zip)
flow.push_download(dl_zip, "yw_backup_restore_dl.zip")

ui_auto.tap_label("返回", exact=True)
time.sleep(1.2)
flow.ensure_tab("我的")
flow.scroll_and_tap("从备份恢复", exact=True)
time.sleep(2.5)
print("picker top:", flow.top_pkg())
# open roots
ns = ui_auto.nodes()
rt = [n for n in ns if (n["desc"] == "显示根目录" or n["text"] == "显示根目录")]
if rt:
    ui_auto.tap(rt[0]["cx"], rt[0]["cy"])
    time.sleep(1.2)
    print("roots drawer texts:", ui_auto.texts()[:30])
    flow.shot("saf_roots_drawer.png")
