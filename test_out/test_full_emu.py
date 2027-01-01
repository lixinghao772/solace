import sys, time, subprocess
sys.path.insert(0, r"D:/workroom/yuwen/test_out")
sys.argv = ["uix", "emulator-5554"]
import uix

def all_texts():
    out = []
    import xml.etree.ElementTree as ET
    try:
        root = ET.fromstring(uix.dump())
        for n in root.iter("node"):
            t = n.attrib.get("text") or n.attrib.get("content-desc")
            if t: out.append(t)
    except Exception as e:
        out.append("ERR " + str(e))
    return out

def tap_xy(x, y):
    uix.run("shell", "input", "tap", str(x), str(y))
    time.sleep(1)

def input_ascii(s):
    uix.run("shell", "input", "text", s.replace(" ", "%s"))
    time.sleep(0.5)
    uix.run("shell", "input", "keyevent", "111") # close keyboard (ESC)
    time.sleep(0.5)

def log(*a): print(*a, flush=True)

# Create character with opening message
uix.launch()
time.sleep(1)
uix.click_text("设定角色卡创建", timeout=3)
time.sleep(1)
uix.click_text("例如：阿林", timeout=3)
input_ascii("Ling")
uix.click_text("例如：刚下班", timeout=3)
input_ascii("Hey, finally free today.")
tap_xy(540, 2300) # hide keyboard if still up? better use back key
uix.run("shell", "input", "keyevent", "4")
time.sleep(0.8)
uix.click_text("直接开聊", timeout=4)
time.sleep(2.5)
log("=== AFTER CREATE (expect chat screen) ===")
ts = all_texts()
log("\n".join(ts))
uix.shot("chat_after_create")

# Open more menu in chat
log("=== OPEN MORE MENU ===")
log(uix.click_text("更多", timeout=4))
time.sleep(1)
log("\n".join(all_texts()))

# Test world book via menu
log(uix.click_text("世界书", timeout=3))
time.sleep(1.5)
log("=== WORLD BOOK SCREEN ===")
log("\n".join(all_texts()[:30]))
uix.shot("world_book")
