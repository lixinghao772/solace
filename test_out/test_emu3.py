import sys, time
sys.path.insert(0, r"D:/workroom/yuwen/test_out")
sys.argv = ["uix", "emulator-5554"]
import uix

uix.click_text("稍后再填", timeout=3)
time.sleep(1.5)
print(uix.click_text("设定角色卡创建"))
time.sleep(1.5)
for i, t in enumerate(uix.texts()):
    print(i, repr(t))
