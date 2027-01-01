import sys, time, xml.etree.ElementTree as ET
sys.path.insert(0, r"D:/workroom/yuwen/test_out")
sys.argv = ["uix", "emulator-5554"]
import uix

def edits():
    root = ET.fromstring(uix.dump())
    res = []
    for n in root.iter("node"):
        if n.attrib.get("class", "").endswith("EditText"):
            res.append(n.attrib.get("text", ""))
            b = n.attrib.get("bounds", "")
            nums = [int(x) for x in __import__('re').findall(r"\d+", b)]
            cx, cy = (nums[0]+nums[2])//2, (nums[1]+nums[3])//2
            # store tap coords
    nodes = [n for n in root.iter("node") if n.attrib.get("class","").endswith("EditText")]
    out = []
    for n in nodes:
        import re
        nums = [int(x) for x in re.findall(r"-?\d+", n.attrib.get("bounds",""))]
        out.append((n.attrib.get("text",""), (nums[0]+nums[2])//2, (nums[1]+nums[3])//2))
    return out

def set_edit(idx, text):
    es = edits()
    log(f"edits count={len(es)}, want idx={idx}, existing={es[idx][0] if idx < len(es) else None}")
    if idx >= len(es): return False
    _, cx, cy = es[idx]
    uix.run("shell", "input", "tap", str(cx), str(cy))
    time.sleep(0.5)
    # select all + delete via keyevents
    uix.run("shell", "input", "keyevent", "KEYCODE_MOVE_END")
    for _ in range(60):
        uix.run("shell", "input", "keyevent", "KEYCODE_DEL")
    uix.run("shell", "input", "text", text.replace(" ", "%s"))
    time.sleep(0.5)
    return True

def log(*a): print(*a, flush=True)
def texts():
    out = []
    try:
        root = ET.fromstring(uix.dump())
        for n in root.iter("node"):
            t = n.attrib.get("text") or n.attrib.get("content-desc")
            if t: out.append(t)
    except Exception as e:
        out.append("ERR " + str(e))
    return out

# clean start on emulator
uix.shell("pm grant com.yuwen.warm.debug android.permission.POST_NOTIFICATIONS")
uix.launch()
time.sleep(2)
uix.click_text("稍后再填", timeout=4)
time.sleep(1.5)
uix.click_text("设定角色卡创建", timeout=4)
time.sleep(1.2)
log("edits in dialog:", edits())
set_edit(0, "Ling")
set_edit(3, "Hey, finally free today.")
time.sleep(0.5)
ok, m = uix.click_text("直接开聊", timeout=5)
log("click 直接开聊:", ok, m)
time.sleep(3)
ts = texts()
log("=== CHAT SCREEN ===")
log("\n".join(ts))
uix.shot("emu_chat_created")
