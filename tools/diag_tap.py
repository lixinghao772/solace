import sys, time
sys.path.insert(0, r"D:/workroom/yuwen/tools")
import ui_auto

ns = ui_auto.nodes()
print("node count:", len(ns), flush=True)
for n in ns:
    if n["text"] == "小林" or n["desc"] == "切换深浅色":
        print("found:", n, flush=True)
xl = [n for n in ns if n["text"] == "小林"]
if xl:
    n = xl[0]
    x, y = n["cx"], n["cy"]
    print("tapping", x, y, flush=True)
    ui_auto.sh(f"input tap {x} {y}")
    time.sleep(2.0)
    print("after tap first texts:", ui_auto.texts()[:12], flush=True)
