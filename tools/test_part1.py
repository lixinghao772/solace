import sys, time, re
sys.path.insert(0, r"D:/workroom/yuwen/tools")
import ui_auto, flow

def wb_state():
    xml = flow.pull_sp("shared_prefs/yuwen_world_runtime_v1.xml")
    return re.findall(r'name="([^"]+)"[^>]*value="([^"]+)"', xml) or re.findall(r'<string name="([^"]+)">(.*?)</string>', xml)

print("== reset world runtime ==")
ui_auto.sh(f"am force-stop {flow.PKG}")
time.sleep(1)
flow.push_sp("shared_prefs/yuwen_world_runtime_v1.xml", '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map />\n')
ui_auto.sh(f"am start -n {flow.PKG}/com.yuwen.app.MainActivity")
time.sleep(3)
flow.open_chat("小林")

# --- 4a. World book preview UI ---
ui_auto.tap_label("更多", exact=True)
time.sleep(0.8)
ui_auto.tap_label("世界书与触发设定")
time.sleep(1.5)
print("WB entry visible:", any("体检嘴硬梗" in t for t in ui_auto.texts()))
ed = [n for n in ui_auto.nodes() if n['cls'] == 'android.widget.EditText'][0]
ui_auto.type_unicode(ed, "明天要去体检了", clear=True)
ui_auto.hide_kb()
time.sleep(0.4)
ui_auto.tap_label("看看会命中哪些条目", exact=True)
time.sleep(1.5)
wb_res = [t for t in ui_auto.texts() if t.startswith("·") and "扫描深度" not in t and "粘性" not in t and "冷却" not in t and "插入深度" not in t]
print("WB preview result lines:", wb_res, flush=True)
flow.shot("p1_wb_preview_hit.png")
ui_auto.tap_label("返回", exact=True)
time.sleep(1.2)
flow.open_chat("小林")

# --- Send 1: trigger WB + short bubbles + thought + voice + sticker ---
base0 = len(flow.assistant_rows())
m0 = flow.mock_len()
flow.send_chat("今天去体检啦")
t_send = time.time()

# poll DB for progressive insertions + voice ready + inner thought attached
prog = []
deadline = time.time() + 90
while time.time() < deadline:
    rows = flow.q("SELECT kind, COALESCE(imagePath,''), COALESCE(audioPath,''), length(COALESCE(innerThought,'')) FROM messages WHERE characterId=? AND role='assistant' AND createdAt > (SELECT MAX(createdAt) FROM messages WHERE characterId=? AND role='user' AND text='今天去体检啦') - 5000 ORDER BY createdAt ASC", (flow.CID, flow.CID))
    prog.append((round(time.time() - t_send, 1), [(r[0], r[2] != '' or r[1] != '') for r in rows]))
    has_voice_done = any(r[0] == 'voice' and r[2] != '' for r in rows)
    has_thought = any(r[3] > 0 for r in rows)
    if len(rows) >= 4 and has_voice_done and has_thought:
        break
    time.sleep(1.5)

for s in prog[::2][:8] + prog[-2:]:
    print("  prog:", s)
new1 = flow.assistant_rows()[base0:]
u_ts = flow.q("SELECT MAX(createdAt) FROM messages WHERE characterId=? AND role='user' AND text='今天去体检啦'", (flow.CID,))[0][0]
print("Send1 new assistant count:", len(new1), "createdAt offsets after user msg(s):", [round((r[4]-u_ts)/1000.0, 2) for r in new1])
import os
for r in new1:
    print("  msg kind=%s text=%r img=%s audio=%s innerThought=%r" % (r[0], r[1][:24], os.path.basename(r[2]) if r[2] else "", os.path.basename(r[5]) if r[5] else "", r[3][:30]))
m1 = flow.read_mock(m0)
stream1 = [x for x in m1 if x['stream']]
print("Send1 WB hit:", [x['has_wb_xz'] for x in stream1], "time_reminder:", [x['has_time_reminder'] for x in stream1])
print("WB runtime after Send1:", wb_state())

# expand inner thought
try:
    ui_auto.tap_label("内心戏", exact=False)
    time.sleep(1.0)
except Exception as e:
    print("thought tap err:", e)
flow.shot("p1_chat_bubbles_thought.png")

# --- 3a. Pill attach to last text bubble ---
ui_auto.tap_label("我还以为你今晚不打算说话", exact=False)
time.sleep(1.2)
print("action dialog visible:", "挂一颗纠偏药丸（只管下一条）" in ui_auto.texts())
flow.shot("p1_bubble_actions.png")
ui_auto.tap_label("挂一颗纠偏药丸（只管下一条）")
time.sleep(1.0)
dial_ets = [n for n in ui_auto.nodes() if n['cls'] == 'android.widget.EditText' and n['cy'] < 2400]
if not dial_ets:
    dial_ets = [n for n in ui_auto.nodes() if n['cls'] == 'android.widget.EditText']
ui_auto.type_unicode(dial_ets[0], "请带一点撒娇语气", clear=True)
ui_auto.hide_kb()
time.sleep(0.4)
ui_auto.tap_label("挂上药丸", exact=True)
time.sleep(1.0)
banner_vis = any("纠偏药丸（下一条生效）" in t for t in ui_auto.texts())
print("pill banner visible after attach:", banner_vis)
flow.shot("p1_pill_banner.png")

# --- Send 2: pill active + sticky turn 2 ---
base2 = len(flow.assistant_rows())
m_idx2 = flow.mock_len()
flow.send_chat("喵一下我听听")
new2 = flow.wait_new_replies(base2, timeout=75, min_new=3)
reqs2 = [x for x in flow.read_mock(m_idx2) if x['stream']]
print("Send2 pill:", [(x['has_pill'], x['pill_text']) for x in reqs2], "wb(sticky):", [x['has_wb_xz'] for x in reqs2])
print("pill banner visible after reply:", any("纠偏药丸（下一条生效）" in t for t in ui_auto.texts()))
print("WB runtime after Send2:", wb_state())

# --- Send 3: pill gone + cooldown ---
base3 = len(flow.assistant_rows())
m_idx3 = flow.mock_len()
flow.send_chat("随便聊聊别的")
flow.wait_new_replies(base3, timeout=75, min_new=3)
reqs3 = [x for x in flow.read_mock(m_idx3) if x['stream']]
print("Send3 pill:", [x['has_pill'] for x in reqs3], "wb(cooldown1):", [x['has_wb_xz'] for x in reqs3])
print("WB runtime after Send3:", wb_state())

# --- Send 4: cooldown continues ---
base4 = len(flow.assistant_rows())
m_idx4 = flow.mock_len()
flow.send_chat("再聊两句日常")
flow.wait_new_replies(base4, timeout=75, min_new=3)
reqs4 = [x for x in flow.read_mock(m_idx4) if x['stream']]
print("Send4 wb(cooldown2):", [x['has_wb_xz'] for x in reqs4])
print("WB runtime after Send4:", wb_state())
flow.shot("p1_chat_after_sends.png")
print("ALL DONE part1")
