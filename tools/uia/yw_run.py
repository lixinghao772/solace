import os, subprocess, sys, time
sys.path.insert(0, r"D:/workroom/yuwen/tools")
import ui_auto

def run_steps(steps, timeout=120):
    """steps: list of strings or tuples, joined by |"""
    script = "\n".join(s if isinstance(s, str) else "|".join(str(x) for x in s) for s in steps) + "\n"
    with open(r"D:/workroom/yuwen/tools/uia/yw_script.txt", "w", encoding="utf-8") as f:
        f.write(script)
    env = dict(os.environ, MSYS_NO_PATHCONV="1")
    subprocess.run([ui_auto.ADB, "-s", ui_auto.DEV, "push", r"D:/workroom/yuwen/tools/uia/yw_script.txt", "/data/local/tmp/yw_script.txt"], capture_output=True, env=env, check=True)
    r = subprocess.run([ui_auto.ADB, "-s", ui_auto.DEV, "shell", "uiautomator runtest ywui.jar -c YwUi"], cwd=None, capture_output=True, text=True, timeout=timeout, env=env)
    # note: runtest needs jar path on device or relative? pass full path
    if "not found" in (r.stdout + r.stderr).lower() or "unable to find" in (r.stdout + r.stderr).lower() or r.returncode != 0:
        r = subprocess.run([ui_auto.ADB, "-s", ui_auto.DEV, "shell", "uiautomator runtest /data/local/tmp/ywui.jar -c YwUi"], capture_output=True, text=True, timeout=timeout, env=env)
    out = r.stdout + r.stderr
    lines = [l for l in out.splitlines() if any(k in l for k in ("OK ", "ERR ", "EXC ", "YES ", "NO ", "WARN "))]
    return lines, out

if __name__ == "__main__":
    lines, raw = run_steps([("exists", "text", "返回"), ("sleep", 200)])
    print("\n".join(lines))
    if not lines:
        print("RAW:", raw[-1500:])
