import os
import shutil
import sqlite3
import subprocess
import time

os.environ["MSYS_NO_PATHCONV"] = "1"
ADB = r"D:/workroom/.toolchain/sdk/platform-tools/adb.exe"
DEV = os.environ.get("YW_DEV", "af165dd9")
PKG = "com.yuwen.warm.debug"
WORK = r"D:/workroom/.models_dl/dbverify"
os.makedirs(WORK, exist_ok=True)


def _exec_in(cmd: str) -> bytes:
    r = subprocess.run([ADB, "-s", DEV, "exec-out", cmd], capture_output=True)
    return r.stdout


def _shell(cmd: str) -> str:
    r = subprocess.run([ADB, "-s", DEV, "shell", cmd], capture_output=True, text=True)
    return r.stdout


def pull_db(name="live.db") -> str:
    local = os.path.join(WORK, name)
    for suffix in ("", "-wal", "-shm"):
        out = local + suffix
        if os.path.exists(out):
            os.remove(out)
        data = _exec_in(f"run-as {PKG} sh -c 'cat databases/yuwen.db{suffix} 2>/dev/null'")
        if data and (not suffix or len(data) > 0):
            with open(out, "wb") as f:
                f.write(data)
    # convert to clean checkpoint copy without wal leftovers
    con = sqlite3.connect(local)
    con.execute("PRAGMA wal_checkpoint(FULL)")
    con.commit()
    con.close()
    return local


def query(sql, args=(), name="live.db"):
    p = pull_db(name)
    con = sqlite3.connect(p)
    cur = con.execute(sql, args)
    rows = cur.fetchall()
    con.close()
    return rows


def offline_update(fn):
    """Force-stop app, edit DB safely, push back preserving owner/mode."""
    _shell(f"am force-stop {PKG}")
    time.sleep(1.0)
    src = os.path.join(WORK, "offline.db")
    for suffix in ("", "-wal", "-shm"):
        data = _exec_in(f"run-as {PKG} sh -c 'cat databases/yuwen.db{suffix} 2>/dev/null'")
        p = src + suffix
        if os.path.exists(p):
            os.remove(p)
        if data:
            with open(p, "wb") as f:
                f.write(data)
    con = sqlite3.connect(src)
    con.execute("PRAGMA wal_checkpoint(TRUNCATE)")
    fn(con)
    con.commit()
    con.close()
    # remove wal/shm locally if sqlite left them
    for s in ("-wal", "-shm"):
        p = src + s
        if os.path.exists(p):
            os.remove(p)
    tmp_remote = f"/data/local/tmp/yuwen_update_{int(time.time())}.db"
    env = dict(os.environ, MSYS_NO_PATHCONV="1")
    subprocess.run([ADB, "-s", DEV, "push", src, tmp_remote], check=True, capture_output=True, env=env)
    _shell(f"chmod 644 {tmp_remote}")
    _shell(f"run-as {PKG} sh -c 'cat {tmp_remote} > databases/yuwen.db'")
    _shell(f"run-as {PKG} rm -f databases/yuwen.db-wal databases/yuwen.db-shm")
    _shell(f"rm -f {tmp_remote}")
