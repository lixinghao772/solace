import json
import os
import sys
import time

sys.path.insert(0, r"D:/workroom/yuwen/tools")
import ui_auto
import db_verify

SHOTS = r"D:/workroom/yuwen/shots"
MOCK_LOG = r"D:/workroom/yuwen/test_out/mock_requests.jsonl"
CID = "char_vec_test"


def shot(name):
    ui_auto.sh("uiautomator dump /sdcard/ui.xml")  # no-op warm
    out = os.path.join(SHOTS, name)
    ui_auto.sh("screencap -p /sdcard/s.png")
    r = db_verify.subprocess.run([ui_auto.ADB, "-s", ui_auto.DEV, "pull", "/sdcard/s.png", out], capture_output=True)
    print("shot saved:", out, os.path.getsize(out) if os.path.exists(out) else 0, flush=True)


def read_mock():
    if not os.path.exists(MOCK_LOG):
        return []
    out = []
    with open(MOCK_LOG, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                try:
                    out.append(json.loads(line))
                except Exception:
                    pass
    return out


def enter_chat():
    ui_auto.sh("am force-stop com.yuwen.warm.debug")
    time.sleep(1.0)
    ui_auto.sh("am start -n com.yuwen.warm.debug/com.yuwen.app.MainActivity")
    time.sleep(2.5)
    ts = ui_auto.texts()
    if not any(n['text'] == "小林" for n in ui_auto.nodes()):
        for n in ui_auto.nodes():
            if n['text'] == "角色" and n['cy'] > 2800:
                ui_auto.tap(n['cx'], n['cy'])
                time.sleep(1.2)
                break
    for n in ui_auto.nodes():
        if n['text'] == "小林":
            ui_auto.tap(n['cx'], n['cy'])
            time.sleep(1.5)
            break
    if "更多" not in ui_auto.texts():
        raise RuntimeError("failed to enter 小林 chat: " + str(ui_auto.texts()[:15]))


def send_text(text):
    ed = None
    for n in ui_auto.nodes():
        if n['cls'] == "android.widget.EditText" and n['cy'] > 2500:
            ed = n
            break
    if not ed:
        raise RuntimeError("chat EditText not found: " + str(ui_auto.texts()[-12:]))
    ui_auto.tap(ed['cx'], ed['cy'])
    time.sleep(0.6)
    ui_auto.sh("input text " + text)
    time.sleep(0.5)
    # clear focus via title area (non-interactive)
    ui_auto.tap(720, 190)
    time.sleep(0.4)
    cur = [n['text'] for n in ui_auto.nodes() if n['cls'] == "android.widget.EditText"]
    print("input box now:", cur, flush=True)
    ui_auto.tap_label("发送", exact=True)
    print("sent:", text, flush=True)


def wait_reply_done(before_cnt, timeout=70):
    t0 = time.time()
    last_sig = None
    while time.time() - t0 < timeout:
        rows = db_verify.query(
            "SELECT kind, text, COALESCE(imagePath,''), length(COALESCE(innerThought,'')) FROM messages WHERE characterId=? AND role='assistant' ORDER BY createdAt ASC",
            (CID,), name="w.db")
        new_rows = rows[before_cnt:] if len(rows) > before_cnt else []
        # complete when expected 4 kinds all present and no "typing" notice (or stable across 2 checks after 18s)
        kinds = [r[0] for r in new_rows]
        sig = len(new_rows)
        if len(new_rows) >= 4 and "sticker" in kinds and "voice" in kinds:
            time.sleep(3)
            return new_rows
        time.sleep(1.5)
    rows = db_verify.query(
        "SELECT kind, text, COALESCE(imagePath,''), length(COALESCE(innerThought,'')) FROM messages WHERE characterId=? AND role='assistant' ORDER BY createdAt ASC",
        (CID,), name="w_timeout.db")
    return rows[before_cnt:]


if __name__ == "__main__":
    enter_chat()
    print("entered chat ok", flush=True)

    # 1. World book preview UI
    ui_auto.tap_label("更多", exact=True)
    time.sleep(0.8)
    ui_auto.tap_label("世界书与触发设定")
    time.sleep(1.5)
    print("WB page contains entry:", any("体检嘴硬梗" in t for t in ui_auto.texts()))
    for n in ui_auto.nodes():
        if n['cls'] == "android.widget.EditText":
            ui_auto.tap(n['cx'], n['cy'])
            break
    time.sleep(0.4)
    ui_auto.sh("input text 明天要去体检了")
    time.sleep(0.4)
    ui_auto.tap(700, 260)  # clear focus via title
    time.sleep(0.3)
    ui_auto.tap_label("看看会命中哪些条目")
    time.sleep(1.2)
    wb_res = [t for t in ui_auto.texts() if t.startswith("·")]
    print("WB preview result:", wb_res, flush=True)
    shot("r_wb_preview.png")
    ui_auto.sh("input keyevent KEYCODE_BACK")
    time.sleep(1.2)
    enter_chat()

    # baseline assistant count
    base_rows = db_verify.query("SELECT count(*) FROM messages WHERE characterId=? AND role='assistant'", (CID,), name="b0.db")
    base_cnt = base_rows[0][0]
    m0 = len(read_mock())

    # 2. Send 1 with world book keyword
    send_text("今天去体检啦")
    appeared = []
    t0 = time.time()
    while time.time() - t0 < 40:
        ts = [t for t in ui_auto.texts() if any(k in t for k in ["怎么，终于想起我了", "今晚不打算说话", "过来一点", "内心戏"])]
        appeared.append((round(time.time() - t0, 1), len(ts), ts))
        if len(ts) >= 2 and any("内心戏" in x for x in ts):
            break
        time.sleep(0.7)
    print("bubble appearance timeline (first 8):", appeared[:8], flush=True)
    print("bubble appearance tail:", appeared[-3:], flush=True)
    new_msgs = wait_reply_done(base_cnt)
    print("Send1 new assistant msgs:", [(r[0], r[1][:20], os.path.basename(r[2]) if r[2] else "", r[3]) for r in new_msgs], flush=True)

    # expand inner thought
    try:
        ui_auto.tap_label("内心戏", exact=False)
        time.sleep(0.8)
    except Exception as e:
        print("thought expand err:", e)
    shot("r_chat_bubbles_thought.png")

    m1 = read_mock()[m0:]
    wb_reqs = [x for x in m1 if x['stream']]
    print("Send1 stream reqs wb triggered:", [x['wb_in_sys'] for x in wb_reqs], flush=True)

    # 3. Pill: tap last text bubble (我还以为你今晚不打算说话了呢)
    ui_auto.tap_label("我还以为你今晚不打算说话", exact=False)
    time.sleep(1.0)
    print("action dialog open:", "挂一颗纠偏药丸（只管下一条）" in ui_auto.texts())
    ui_auto.tap_label("挂一颗纠偏药丸（只管下一条）")
    time.sleep(0.8)
    for n in ui_auto.nodes():
        if n['cls'] == "android.widget.EditText":
            ui_auto.tap(n['cx'], n['cy'])
            ui_auto.sh("input text 请带一点撒娇语气")
            break
    time.sleep(0.4)
    ui_auto.tap_label("挂上药丸")
    time.sleep(0.8)
    print("pill banner visible:", any("纠偏药丸（下一条生效）" in t for t in ui_auto.texts()), flush=True)
    shot("r_pill_banner.png")

    base_cnt2 = db_verify.query("SELECT count(*) FROM messages WHERE characterId=? AND role='assistant'", (CID,), name="b1.db")[0][0]
    m_idx = len(read_mock())
    send_text("喵一下我听听")
    new_msgs2 = wait_reply_done(base_cnt2)
    time.sleep(3)
    reqs2 = [x for x in read_mock()[m_idx:] if x['stream']]
    print("Send2 pill in stream reqs:", [(x['has_pill'], x['pill_text'], x['wb_in_sys']) for x in reqs2], flush=True)
    print("pill banner still visible after reply:", any("纠偏药丸（下一条生效）" in t for t in ui_auto.texts()), flush=True)

    # 4. Send 3: verify pill gone (single-turn) and world book cooldown active
    base_cnt3 = db_verify.query("SELECT count(*) FROM messages WHERE characterId=? AND role='assistant'", (CID,), name="b2.db")[0][0]
    m_idx3 = len(read_mock())
    send_text("随便聊聊别的")
    wait_reply_done(base_cnt3)
    reqs3 = [x for x in read_mock()[m_idx3:] if x['stream']]
    print("Send3 pill/wb in stream reqs:", [(x['has_pill'], x['wb_in_sys']) for x in reqs3], flush=True)
    shot("r_chat_after_pill.png")
