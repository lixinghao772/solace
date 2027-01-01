import subprocess, xml.etree.ElementTree as ET, sys, time, re, os
ENV = dict(os.environ, MSYS_NO_PATHCONV="1")
ADB = r"D:/workroom/.toolchain/sdk/platform-tools/adb.exe"
DEV = "af165dd9"
def sh(*args):
    return subprocess.check_output([ADB, "-s", DEV] + list(args), env=ENV).decode("utf-8", "ignore")
def dump():
    sh("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    out = subprocess.check_output([ADB, "-s", DEV, "shell", "cat", "/sdcard/ui.xml"], env=ENV).decode("utf-8", "ignore")
    s = out.find("<hierarchy")
    if s < 0: return []
    root = ET.fromstring(out[s:])
    nodes = []
    for n in root.iter("node"):
        b = n.attrib.get("bounds", "")
        m = re.findall(r"\d+", b)
        if len(m) == 4:
            x1, y1, x2, y2 = map(int, m)
            nodes.append({"text": n.attrib.get("text", ""), "desc": n.attrib.get("content-desc", ""), "cx": (x1+x2)//2, "cy": (y1+y2)//2, "bounds": b})
    return nodes
def click_text(t, contains=True):
    for n in dump():
        val = n["text"] or n["desc"]
        if (contains and t in val) or (not contains and t == val):
            sh("shell", "input", "tap", str(n["cx"]), str(n["cy"]))
            time.sleep(1.2)
            return True
    print("NOT FOUND:", t, [n["text"] for n in dump() if n["text"]][:30])
    return False
def shot(name):
    out = subprocess.check_output([ADB, "-s", DEV, "exec-out", "screencap", "-p"])
    open(rf"D:/workroom/yuwen/shots/{name}.png", "wb").write(out)
if __name__ == "__main__":
    cmd = sys.argv[1]
    if cmd == "click":
        click_text(sys.argv[2])
    elif cmd == "shot":
        shot(sys.argv[2])
    elif cmd == "back":
        sh("shell", "input", "keyevent", "4"); time.sleep(1)
    elif cmd == "texts":
        for n in dump():
            if n["text"] or n["desc"]: print(n["text"] or n["desc"], n["cx"], n["cy"])
