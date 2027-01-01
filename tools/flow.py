import os
import subprocess
import sys
import time

sys.path.insert(0, r"D:/workroom/yuwen/tools")
import ui_auto
import db_verify

SHOTS = r"D:/workroom/yuwen/shots"
MOCK_LOG = r"D:/workroom/yuwen/test_out/mock_requests.jsonl"
PKG = "com.yuwen.warm.debug"
CID = "char_vec_test"


def shot(name):
    os.makedirs(SHOTS, exist_ok=True)
    out = os.path.join(SHOTS, name)
    r = subprocess.run([ui_auto.ADB, "-s", ui_auto.DEV, "exec-out", "screencap", "-p"], capture_output=True, env=dict(os.environ, MSYS_NO_PATHCONV="1"))
    with open(out, "wb") as f:
        f.write(r.stdout)
    print("shot:", name, len(r.stdout), flush=True)
    return out


def read_mock(since_idx=0):
    if not os.path.exists(MOCK_LOG):
        return []
    out = []
    with open(MOCK_LOG, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                try:
                    out.append(json_loads(line))
                except Exception:
                    pass
    return out[since_idx:]


import json
def json_loads(s):
    return json.loads(s)


def mock_len():
    if not os.path.exists(MOCK_LOG):
        return 0
    with open(MOCK_LOG, encoding="utf-8") as f:
        return sum(1 for l in f if l.strip())


def restart():
    ui_auto.sh(f"am force-stop {PKG}")
    time.sleep(1.0)
    ui_auto.sh(f"am start -n {PKG}/com.yuwen.app.MainActivity")
    time.sleep(2.8)
    ensure_tab("角色")


def ensure_tab(label):
    for n in ui_auto.nodes():
        if n["text"] == label and n["cy"] > 2700:
            ui_auto.tap(n["cx"], n["cy"])
            time.sleep(1.2)
            return True
    return False


def open_chat(name="小林"):
    # if already in chat for this character (top menu 更多 exists)
    ns = ui_auto.nodes()
    if any((n["text"] == "更多" or n["desc"] == "更多") and n["cy"] < 400 for n in ns):
        return True
    ensure_tab("角色")
    for n in ui_auto.nodes():
        if n["text"] == name:
            ui_auto.tap(n["cx"], n["cy"])
            time.sleep(1.8)
            break
    ok = any((n["text"] == "更多" or n["desc"] == "更多") and n["cy"] < 400 for n in ui_auto.nodes())
    if not ok:
        raise RuntimeError(f"open_chat failed; visible={ui_auto.texts()[:20]}")
    return True


def send_chat(text, char_name="小林"):
    open_chat(char_name)
    ed = None
    for n in ui_auto.nodes():
        if n["cls"] == "android.widget.EditText" and n["cy"] > 2400:
            ed = n
            break
    if not ed:
        raise RuntimeError("chat EditText not found: " + str(ui_auto.texts()[-15:]))
    ok = ui_auto.type_unicode(ed, text, clear=True, verify=True)
    ui_auto.hide_kb()
    time.sleep(0.4)
    # find 发送 by text or desc
    sent = False
    for n in ui_auto.nodes():
        if (n["text"] == "发送" or n["desc"] == "发送") and n["cy"] > 2400:
            ui_auto.tap(n["cx"], n["cy"])
            sent = True
            break
    if not sent:
        # maybe input bar moved after hide_kb; dump again
        for n in ui_auto.nodes():
            if (n["text"] == "发送" or n["desc"] == "发送"):
                ui_auto.tap(n["cx"], n["cy"])
                sent = True
                break
    if not sent:
        raise RuntimeError(f"send button not found after typing {text}: {ui_auto.texts()[-15:]}")
    print(f"sent_chat ok={ok}: {text}", flush=True)


def q(sql, args=()):
    return db_verify.query(sql, args, name="q_verify.db")


def assistant_rows(char_id=CID):
    return q("SELECT kind, text, COALESCE(imagePath,''), COALESCE(innerThought,''), createdAt, COALESCE(audioPath,'') FROM messages WHERE characterId=? AND role='assistant' ORDER BY createdAt ASC", (char_id,))


def wait_new_replies(base_cnt, timeout=75, min_new=1):
    t0 = time.time()
    while time.time() - t0 < timeout:
        rows = assistant_rows()
        if len(rows) >= base_cnt + min_new:
            # wait until no busy typing or text stabilized
            time.sleep(2.5)
            r2 = assistant_rows()
            if len(r2) == len(rows):
                return r2[base_cnt:]
        time.sleep(1.5)
    return assistant_rows()[base_cnt:]


if __name__ == "__main__":
    restart()
    open_chat("小林")
    print("chat texts sample:", ui_auto.texts()[:25])
    print("edit texts:", [(n['text'], n['bounds']) for n in ui_auto.nodes() if n['cls'] == 'android.widget.EditText'])


import html, re, sqlite3

SP_SETTINGS = "shared_prefs/yuwen_app_settings_v1.xml"


def pull_sp(name):
    r = db_verify.subprocess.run([ui_auto.ADB, "-s", ui_auto.DEV, "exec-out", f"run-as {PKG} cat {name}"], capture_output=True)
    return r.stdout.decode("utf-8", errors="replace")


def push_sp(name, content):
    # write via /data/local/tmp to preserve app ownership and FUSE perms
    local = r"D:/workroom/yuwen/test_out/_sp_tmp.xml"
    with open(local, "w", encoding="utf-8") as f:
        f.write(content)
    env = dict(os.environ, MSYS_NO_PATHCONV="1")
    remote_tmp = "/data/local/tmp/yw_sp_tmp.xml"
    subprocess.run([ui_auto.ADB, "-s", ui_auto.DEV, "push", local, remote_tmp], capture_output=True, env=env, check=True)
    ui_auto.sh(f"chmod 644 {remote_tmp}")
    ui_auto.sh(f"run-as {PKG} sh -c 'cat {remote_tmp} > {name}'")
    ui_auto.sh(f"run-as {PKG} rm -f {name}.bak")
    ui_auto.sh(f"rm -f {remote_tmp}")


def get_settings():
    xml = pull_sp(SP_SETTINGS)
    m = re.search(r'<string name="settings_json">(.*?)</string>', xml, re.S)
    return json.loads(html.unescape(m.group(1)))


def set_settings_offline(mutator):
    ui_auto.sh(f"am force-stop {PKG}")
    time.sleep(1.0)
    xml = pull_sp(SP_SETTINGS)
    m = re.search(r'(<string name="settings_json">)(.*?)(</string>)', xml, re.S)
    s = json.loads(html.unescape(m.group(2)))
    s2 = mutator(s)
    xml2 = xml[:m.start(2)] + html.escape(json.dumps(s2, ensure_ascii=False), quote=True) + xml[m.end(2):]
    push_sp(SP_SETTINGS, xml2)


def db_query_live(sql, args=()):
    return q(sql, args)


def swipe_up():
    ui_auto.sh("input swipe 24 2200 24 850 450")
    time.sleep(0.7)


def swipe_down():
    ui_auto.sh("input swipe 24 850 24 2200 450")
    time.sleep(0.7)


def scroll_to(substr, max_swipes=18, exact=False, min_y=200, max_y=2620):
    """Find a visible node containing substr (or exact match) with min_y <= cy <= max_y."""
    for i in range(max_swipes + 1):
        ns = ui_auto.nodes()
        for n in ns:
            t = n["text"] or n["desc"]
            ok = (t == substr) if exact else (substr in t)
            if ok and min_y <= n["cy"] <= max_y and t.strip():
                return n
        if i < max_swipes:
            swipe_up()
    raise RuntimeError(f"scroll_to not found: {substr}; visible tail={ui_auto.texts()[-20:]}")


def scroll_and_tap(substr, exact=False, max_swipes=18):
    n = scroll_to(substr, max_swipes=max_swipes, exact=exact)
    ui_auto.tap(n["cx"], n["cy"])
    time.sleep(0.8)
    return n


def push_download(local_path, remote_name=None):
    name = remote_name or os.path.basename(local_path)
    remote = f"/sdcard/Download/{name}"
    env = dict(os.environ, MSYS_NO_PATHCONV="1")
    subprocess.run([ui_auto.ADB, "-s", ui_auto.DEV, "push", local_path, remote], capture_output=True, env=env, check=True)
    ui_auto.sh(f"am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file://{remote}")
    time.sleep(1.5)
    return remote


def top_pkg():
    out = ui_auto.sh("dumpsys activity activities | grep topResumedActivity")
    parts = out.split("u0 ")
    if len(parts) > 1:
        return parts[1].split("/")[0].strip()
    return ""


def dismiss_share_sheet():
    time.sleep(1.2)
    pkg = top_pkg()
    if pkg != PKG:
        print("share/external foreground:", pkg, "-> back to app", flush=True)
        ui_auto.sh("input keyevent 4")
        time.sleep(1.5)
    return top_pkg()


def saf_pick_by_name(filename):
    """Assumes SAF documentsui is in foreground. Searches Recent (and roots Download if needed) for filename and taps it."""
    for attempt in range(8):
        ns = ui_auto.nodes()
        for n in ns:
            if n["text"] == filename:
                ui_auto.tap(n["cx"], n["cy"])
                time.sleep(1.8)
                return True
        # try search icon to locate deterministically
        if attempt == 2:
            try:
                ui_auto.tap_label("搜索", exact=True)
                time.sleep(0.8)
                eds = [n for n in ui_auto.nodes() if n["cls"] == "android.widget.EditText"]
                if eds:
                    ui_auto.type_unicode(eds[0], filename, clear=True)
                    ui_auto.hide_kb()
                    time.sleep(1.5)
            except Exception as e:
                print("saf search fallback err:", e)
        else:
            swipe_up()
            time.sleep(0.5)
    return False


def toggle_row(title, want=None):
    node = scroll_to(title, exact=True)
    ns = ui_auto.nodes()
    cands = [n for n in ns if (n["checkable"] or "Switch" in n["cls"]) and abs(n["cy"] - node["cy"]) < 110]
    if cands:
        sw = cands[0]
        cur = sw["checked"]
        if want is not None and cur == want:
            return True
        ui_auto.tap(sw["cx"], sw["cy"])
    else:
        ui_auto.tap(1245, node["cy"])
    time.sleep(0.8)
    return True


def saf_pick_download(filename, timeout=25):
    """In SAF documentsui picker: find filename, else open roots drawer -> 下载 (Downloads) -> find file."""
    t0 = time.time()
    while time.time() - t0 < timeout:
        ns = ui_auto.nodes()
        for n in ns:
            if n["text"] == filename:
                ui_auto.tap(n["cx"], n["cy"])
                time.sleep(1.8)
                return True
        # is drawer open? look for '下载' with cx < 500 and y around 1200..2000, or '一加12' text on left
        drawer_dl = [n for n in ns if n["text"] == "下载" and n["cx"] < 500]
        if drawer_dl:
            ui_auto.tap(drawer_dl[0]["cx"], drawer_dl[0]["cy"])
            time.sleep(1.8)
            continue
        # try opening roots drawer via '显示根目录'
        rt = [n for n in ns if n["desc"] == "显示根目录" or n["text"] == "显示根目录"]
        if rt:
            ui_auto.tap(rt[0]["cx"], rt[0]["cy"])
            time.sleep(1.5)
            continue
        # fallback scroll list
        swipe_up()
        time.sleep(0.5)
    return False

def saf_pick_in_00yw(filename):
    """Assumes SAF documentsui in foreground; navigates roots -> 一加12 -> 00yw -> filename."""
    for attempt in range(6):
        ts = ui_auto.texts()
        ns = ui_auto.nodes()
        direct = [n for n in ns if n["text"] == filename and n["cls"] != "android.widget.AutoCompleteTextView"]
        if direct:
            ui_auto.tap(direct[0]["cx"], direct[0]["cy"])
            time.sleep(2.0)
            return True
        # already inside 00yw?
        if any("00yw 中的文件" in t for t in ts):
            for n in ns:
                if n["text"] == filename and n["cls"] != "android.widget.AutoCompleteTextView":
                    ui_auto.tap(n["cx"], n["cy"])
                    time.sleep(2.0)
                    return True
            raise RuntimeError("inside 00yw but file not found: " + str(ts[:30]))
        # inside storage root?
        if any("一加12 上的文件" in t for t in ts):
            for _ in range(4):
                f = [n for n in ui_auto.nodes() if n["text"] == "00yw"]
                if f:
                    ui_auto.tap(f[0]["cx"], f[0]["cy"])
                    time.sleep(1.8)
                    break
                ui_auto.sh("input swipe 720 2000 720 900 350")
                time.sleep(0.6)
            continue
        # otherwise open roots drawer
        rt = [n for n in ns if n["desc"] == "显示根目录"]
        if rt:
            ui_auto.tap(rt[0]["cx"], rt[0]["cy"])
            time.sleep(1.5)
            ns2 = ui_auto.nodes()
            dev = [n for n in ns2 if n["text"] == "一加12" and n["cx"] < 700]
            if dev:
                ui_auto.tap(dev[0]["cx"], dev[0]["cy"])
                time.sleep(1.8)
                continue
        time.sleep(1.0)
    return False
