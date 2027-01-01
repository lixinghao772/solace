import subprocess, sys, re, time, xml.etree.ElementTree as ET

ADB = r"D:/workroom/.toolchain/sdk/platform-tools/adb.exe"
SER = sys.argv[1] if len(sys.argv) > 1 else "af165dd9"

def run(*args):
    return subprocess.run([ADB, "-s", SER] + list(args), capture_output=True).stdout

def shell(cmd):
    return run("shell", cmd).decode("utf-8", errors="replace")

def launch():
    shell("am force-stop com.yuwen.warm.debug")
    time.sleep(0.5)
    shell("am start -n com.yuwen.warm.debug/com.yuwen.app.MainActivity")
    time.sleep(3)

def dump():
    shell("uiautomator dump /data/local/tmp/ui.xml")
    raw = run("exec-out", "cat", "/data/local/tmp/ui.xml").decode("utf-8", errors="replace")
    s = raw.find("<?xml")
    if s >= 0: raw = raw[s:]
    return raw

def bounds_of(node):
    b = node.attrib.get("bounds", "[0,0][0,0]")
    nums = [int(x) for x in re.findall(r"-?\d+", b)]
    return nums[:4]

def click_text(sub, index=0, timeout=12):
    t0 = time.time()
    while time.time() - t0 < timeout:
        xml = dump()
        try:
            root = ET.fromstring(xml)
            matches = []
            for n in root.iter("node"):
                txt = n.attrib.get("text", "") or n.attrib.get("content-desc", "")
                if sub in txt:
                    matches.append(n)
            exact = [m for m in matches if m.attrib.get('text', '') == sub or m.attrib.get('content-desc', '') == sub]
            if exact:
                matches = exact
            if len(matches) > index:
                x1, y1, x2, y2 = bounds_of(matches[index])
                cx, cy = (x1+x2)//2, (y1+y2)//2
                run("shell", "input", "tap", str(cx), str(cy))
                return True, f"tapped '{sub}' at ({cx},{cy}) text='{matches[index].attrib.get('text','')}'"
        except Exception as e:
            pass
        time.sleep(0.8)
    return False, f"not found '{sub}' (xml len {len(dump())})"

def texts():
    out = []
    try:
        root = ET.fromstring(dump())
        for n in root.iter("node"):
            t = n.attrib.get("text", "")
            if t: out.append(t)
    except Exception as e:
        out.append("ERR " + str(e))
    return out

def shot(name):
    data = run("exec-out", "screencap", "-p")
    p = f"D:/workroom/yuwen/test_out/{name}_{SER}.png"
    open(p, "wb").write(data)
    print("shot saved:", p, len(data))

if __name__ == "__main__":
    cmd = sys.argv[2]
    if cmd == "launch": launch()
    elif cmd == "tap":
        print(click_text(sys.argv[3], int(sys.argv[4]) if len(sys.argv) > 4 else 0))
        time.sleep(1.5)
    elif cmd == "texts":
        for t in texts(): print(t)
    elif cmd == "shot": shot(sys.argv[3])
    elif cmd == "sleep": time.sleep(float(sys.argv[3]))
