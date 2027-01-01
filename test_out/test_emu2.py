import sys, time
sys.argv = ["uix", "emulator-5554"]
import uix

def tap_allow():
    ok, _ = uix.click_text("Allow", timeout=2)
    if ok: time.sleep(1)

uix.launch()
time.sleep(1)
uix.click_text("Allow", timeout=2)
uix.click_text("稍后再填", timeout=3)
time.sleep(1.5)

# Open create dialog
print(uix.click_text("设定角色卡创建"))
time.sleep(1.5)
ts = uix.texts()
print("\n".join(ts))
