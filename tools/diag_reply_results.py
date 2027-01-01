import sys, time, subprocess, os
sys.path.insert(0, r"D:/workroom/yuwen/tools")
import ui_auto

ADB = ui_auto.ADB
DEV = ui_auto.DEV
PKG = "com.yuwen.warm.debug"

def adb(cmd):
    r = subprocess.run([ADB, "-s", DEV] + cmd, capture_output=True, text=True, env=dict(os.environ, MSYS_NO_PATHCONV="1"))
    return r.stdout + r.stderr

# 0. 测试 -c 参数为什么失败
print("test -c syntax:", adb(["shell", "cmd", "notification", "post", "-t", "测试大号", "-c", f"activity -n {PKG}/com.yuwen.app.MainActivity", "diag_c1", "晚上去吃什么好呢？"]).strip())

# 1. 回到 App 当前自动回复页并往下滚，看自测结果横幅
adb(["shell", "am", "start", "-n", PKG + "/com.yuwen.app.MainActivity"])
time.sleep(2.0)
for _ in range(3):
    ui_auto.sh("input swipe 24 1900 24 1100 200")
    time.sleep(0.8)
ts = ui_auto.texts()
print("after scrolling down texts tail:", ts[-18:], flush=True)
for t in ts:
    if any(k in t for k in ("验证", "自测", "回调", "失败", "超时", "ACK")):
        print("MATCH TEXT:", t, flush=True)
