import sys, time, uuid
sys.path.insert(0, r"D:/workroom/yuwen/tools")
import ui_auto, flow, db_verify

CID = flow.CID

def open_memory():
    for _ in range(3):
        ts = ui_auto.texts()
        if "冻结当前摘要" in ts and "记忆库" in ts:
            return
        if "返回" in ts and "更多" not in ts:
            ui_auto.tap_label("返回", exact=True)
            time.sleep(1.2)
        else:
            break
    flow.open_chat("小林")
    # if menu already expanded handle gracefully
    ns = ui_auto.nodes()
    if not any("记忆库（含滚动摘要" in n["text"] for n in ns):
        ui_auto.tap_label("更多", exact=True)
        time.sleep(0.8)
    ui_auto.tap_label("记忆库（含滚动摘要", exact=False)
    time.sleep(1.6)
    assert "冻结当前摘要" in ui_auto.texts() or flow.scroll_to("冻结当前摘要", max_swipes=2), "memory page not open"

def active_sum():
    r = flow.q("SELECT id, content, lastMsgTime FROM summaries WHERE characterId=? AND active=1 ORDER BY createdAt DESC LIMIT 1", (CID,))
    return r[0] if r else None

def sum_count():
    return flow.q("SELECT count(*) FROM summaries WHERE characterId=?", (CID,))[0][0]

if "--skip-setup" not in sys.argv:
    print("== setup clean summary state ==")
    def setup_db(con):
        con.execute("DELETE FROM summaries WHERE characterId=?", (CID,))
        con.execute("DELETE FROM memories WHERE content LIKE '%香菜验收%'")
        con.execute("DELETE FROM memory_blacklist WHERE content LIKE '%香菜验收%'")
    db_verify.offline_update(setup_db)
    flow.restart()
    
    # --- 2. Local sticker library UI ---
    flow.open_chat("小林")
    ui_auto.tap_label("更多", exact=True)
    time.sleep(0.8)
    ui_auto.tap_label("表情包库（导入图+标签）")
    time.sleep(1.5)
    ts = ui_auto.texts()
    print("Sticker page visible texts sample:", [t for t in ts if "表情" in t or "开心" in t or "导入" in t][:12])
    assert any("开心" in t for t in ts), "imported sticker tag 开心 not visible in sticker library"
    flow.shot("p2a_sticker_library.png")
    ui_auto.tap_label("返回", exact=True)
    time.sleep(1.2)
    
    # --- 5. Summary update / freeze / version rollback ---
open_memory()
sA = active_sum()
if sA is None or "--skip-setup" not in sys.argv:
    flow.scroll_and_tap("立即更新滚动摘要", exact=True)
    time.sleep(4)
    sA = active_sum()
print("Summary A after manual update:", sA)
assert sA is not None

# freeze ON
flow.toggle_row("冻结当前摘要", want=True)
frz = flow.q("SELECT summaryFrozen FROM characters WHERE id=?", (CID,))[0][0]
print("summaryFrozen in DB after freeze ON:", frz)
flow.scroll_and_tap("立即更新滚动摘要", exact=True)
time.sleep(3)
cnt_frozen = sum_count()
assert active_sum()[0] == sA[0] and cnt_frozen == 1, f"frozen summary changed! count={cnt_frozen} active={active_sum()}"
print("Freeze blocks update OK, summary count still:", cnt_frozen)
flow.shot("p2a_summary_frozen.png")
flow.toggle_row("冻结当前摘要", want=False)
print("summaryFrozen in DB after unfreeze:", flow.q("SELECT summaryFrozen FROM characters WHERE id=?", (CID,))[0][0])

# --- Generate more messages after sA so V2 can be summarized ---
flow.ui_auto.tap_label("返回", exact=True)
time.sleep(1.2)
base_cnt = len(flow.assistant_rows())
flow.send_chat("摘要测试第二条消息")
flow.wait_new_replies(base_cnt, timeout=60, min_new=1)
open_memory()
flow.scroll_and_tap("立即更新滚动摘要", exact=True)
time.sleep(5)
sB = active_sum()
print("Summary B after new chat + update:", sB)
assert sB and sB[0] != sA[0] and sB[2] > sA[2], f"V2 not created: sA={sA} sB={sB}"

# history rollback via UI tap on sA version entry
flow.scroll_to("历史版本（点一下回滚到该版本）：")
ns = ui_auto.nodes()
cands = [n for n in ns if "○ 点我回滚" in n["text"] and sA[1][:14] in n["text"]]
if not cands:
    # scroll a tiny bit to reveal rows below header
    flow.swipe_up()
    ns = ui_auto.nodes()
    cands = [n for n in ns if "○ 点我回滚" in n["text"]]
print("history rollback candidates:", [n["text"][:50] for n in cands])
# prefer matching sA text
cands.sort(key=lambda n: 0 if sA[1][:14] in n["text"] else 1)
ui_auto.tap(cands[0]["cx"], cands[0]["cy"])
time.sleep(1.5)
s_after_roll = active_sum()
print("Active summary after UI history rollback:", s_after_roll)
assert s_after_roll[0] == sA[0], f"rollback failed: {s_after_roll} != {sA}"

# switch active back to sB so edit cutoff rolls back from sB -> sA
candsB = [n for n in ui_auto.nodes() if "○ 点我回滚" in n["text"] and sB[1][:14] in n["text"]]
if not candsB:
    flow.swipe_up()
    candsB = [n for n in ui_auto.nodes() if "○ 点我回滚" in n["text"] and sB[1][:14] in n["text"]]
ui_auto.tap(candsB[0]["cx"], candsB[0]["cy"])
time.sleep(1.5)
print("Active summary switched to sB before edit:", active_sum()[0] == sB[0])

# --- 3b. Edit user message -> summary auto rollback + delete subsequent + re-answer ---
flow.ui_auto.tap_label("返回", exact=True)
time.sleep(1.2)
flow.open_chat("小林")
# scroll chat to bottom (user msg may be just above latest bubbles); find text on screen or scroll
found_user = False
for _ in range(6):
    ns = [n for n in ui_auto.nodes() if n["text"] == "摘要测试第二条消息"]
    if ns:
        ui_auto.tap(ns[-1]["cx"], ns[-1]["cy"])
        found_user = True
        break
    ui_auto.sh("input swipe 720 1400 720 2100 350")  # scroll towards bottom
    time.sleep(0.8)
if not found_user:
    # scroll up to older messages
    for _ in range(8):
        flow.swipe_up()
        ns = [n for n in ui_auto.nodes() if n["text"] == "摘要测试第二条消息"]
        if ns:
            ui_auto.tap(ns[-1]["cx"], ns[-1]["cy"])
            found_user = True
            break
print("tapped target user bubble:", found_user)
time.sleep(1.0)
print("edit option visible:", "编辑这条并从这里重聊" in ui_auto.texts())
flow.shot("p2a_user_actions.png")
ui_auto.tap_label("编辑这条并从这里重聊")
time.sleep(1.0)
print("edit dialog title present:", "编辑并重聊" in ui_auto.texts())
d_ets = [n for n in ui_auto.nodes() if n["cls"] == "android.widget.EditText" and n["cy"] < 2400]
ui_auto.type_unicode(d_ets[0], "摘要测试改过的句子", clear=True)
ui_auto.hide_kb()
ui_auto.tap_label("保存并重聊", exact=True)
t_ed = time.time()
while time.time() - t_ed < 60:
    rows_u = flow.q("SELECT count(*) FROM messages WHERE characterId=? AND text='摘要测试改过的句子'", (CID,))
    old_u = flow.q("SELECT count(*) FROM messages WHERE characterId=? AND text='摘要测试第二条消息'", (CID,))
    if rows_u[0][0] >= 1 and old_u[0][0] == 0:
        break
    time.sleep(1.5)
time.sleep(3)
cur_s = active_sum()
print("After edit: old user msg count =", old_u, "active summary id:", cur_s[0] if cur_s else None, "expected sA id:", sA[0])
assert cur_s and cur_s[0] == sA[0], f"summary did not rollback to sA on edit! cur={cur_s}"
print("Summary auto-rollback on edit OK!")

# --- 3c. Regenerate single assistant message (delete subsequent + re-answer) ---
flow.wait_new_replies(len(flow.assistant_rows()) - 5, timeout=40, min_new=1)  # give current reply a moment
time.sleep(4)
all_msgs = flow.q("SELECT id, role, kind, substr(text,1,24), createdAt FROM messages WHERE characterId=? AND kind != 'notice' ORDER BY createdAt DESC LIMIT 10", (CID,))
print("Recent messages before regenerate:", all_msgs[:4])
# pick a visible assistant bubble (last visible text bubble with （抬起眼） or mock reply)
target_txt = None
for _ in range(6):
    for n in ui_auto.nodes():
        if "怎么，终于想起我了" in n["text"]:
            target_txt = n
            break
    if target_txt:
        break
    ui_auto.sh("input swipe 720 1400 720 2100 350")
    time.sleep(0.8)
if target_txt:
    # capture createdAt of this bubble text (latest one matching)
    cands_db = flow.q("SELECT createdAt FROM messages WHERE characterId=? AND text LIKE '%怎么，终于想起我了%' ORDER BY createdAt ASC", (CID,))
    total_before = flow.q("SELECT count(*) FROM messages WHERE characterId=?", (CID,))[0][0]
    # count how many messages AFTER the tapped bubble (use last matching if multiple on screen? use bubble bounds vs DB approx — just check subsequent deletion happened by comparing count)
    ui_auto.tap(target_txt["cx"], target_txt["cy"])
    time.sleep(1.0)
    print("regen option visible:", "重新生成这句（删后续重答）" in ui_auto.texts())
    ui_auto.tap_label("重新生成这句（删后续重答）")
    time.sleep(6)
    total_after = flow.q("SELECT count(*) FROM messages WHERE characterId=?", (CID,))[0][0]
    print(f"Regenerate: msg total before={total_before}, after={total_after} (deleted tail then inserted new batch)")
else:
    print("regenerate bubble not visible on screen, skipped")

# --- 5b. Memory add -> delete -> anti-revival blacklist ---
open_memory()
flow.scroll_and_tap("+ 添加", exact=True)
time.sleep(1.0)
d_ets = [n for n in ui_auto.nodes() if n["cls"] == "android.widget.EditText" and n["cy"] < 2400]
ui_auto.type_unicode(d_ets[0], "他不吃香菜验收测试", clear=True)
ui_auto.hide_kb()
ui_auto.tap_label("保存", exact=True)
time.sleep(1.5)
print("memory inserted count:", flow.q("SELECT count(*) FROM memories WHERE content LIKE '%他不吃香菜验收测试%'")[0][0])

# use search field to isolate our memory card
q_ets = []
for n in ui_auto.nodes():
    if n["cls"] == "android.widget.EditText":
        q_ets.append(n)
if q_ets:
    ui_auto.type_unicode(q_ets[0], "香菜", clear=True)
    ui_auto.hide_kb()
    time.sleep(1.0)
del_icons = [n for n in ui_auto.nodes() if n["desc"] == "删除"]
print("delete icons visible after filter:", len(del_icons))
ui_auto.tap(del_icons[0]["cx"], del_icons[0]["cy"])
time.sleep(1.0)
ui_auto.tap_label("删除并防复活", exact=True)
time.sleep(1.5)
mem_left = flow.q("SELECT count(*) FROM memories WHERE content LIKE '%他不吃香菜验收测试%'")[0][0]
bl_rows = flow.q("SELECT content FROM memory_blacklist WHERE content LIKE '%他不吃香菜验收测试%'")
print(f"After delete: memory remaining={mem_left}, blacklist rows={bl_rows}")
assert mem_left == 0 and len(bl_rows) == 1
# clear search to see blacklist section
if q_ets:
    ui_auto.type_unicode(q_ets[0], "", clear=True)
    ui_auto.hide_kb()
    time.sleep(0.8)
flow.scroll_to("防复活黑名单")
flow.shot("p2a_blacklist.png")
print("ALL DONE part2a")
