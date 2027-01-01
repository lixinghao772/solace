import sys, time, subprocess
sys.argv = ["uix", "emulator-5554"]
import uix

ADB = uix.ADB
def shell(cmd): return uix.shell(cmd)
def input_text(s):
    # use ADBKeyboard-free input via `input text` for ascii
    uix.run("shell", "input", "text", s)

def type_into(label_sub, text):
    # click field by label text, then input text
    ok, msg = uix.click_text(label_sub)
    print("focus field", label_sub, ok, msg)
    time.sleep(0.6)
    input_text(text)
    time.sleep(0.4)
    uix.run("shell", "input", "keyevent", "66") # enter or done
    time.sleep(0.4)

uix.launch()
uix.click_text("稍后再填")
time.sleep(1)
print("=== HOME TEXTS ===")
print("\n".join(uix.texts()[:25]))

# 1. Create character via role card
print("=== CREATE CHARACTER ===")
print(uix.click_text("设定角色卡创建"))
time.sleep(1)
print("DIALOG TEXTS:")
print("\n".join(uix.texts()))
