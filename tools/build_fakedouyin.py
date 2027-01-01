import subprocess, os, zipfile, shutil

env = dict(os.environ, MSYS_NO_PATHCONV="1", JAVA_HOME="D:/workroom/.toolchain/jdk-17.0.2")
BT = "D:/workroom/.toolchain/sdk/build-tools/36.0.0"
AJ = "D:/workroom/.toolchain/sdk/platforms/android-34/android.jar"
B = "D:/workroom/fakedouyin"
os.makedirs(B + "/dex", exist_ok=True)
for d in (B + "/dex",):
    for f in os.listdir(d): os.remove(d + "/" + f)
if os.path.exists(B + "/classes"):
    shutil.rmtree(B + "/classes")

def run(cmd):
    r = subprocess.run(cmd, env=env, capture_output=True, text=True)
    if r.returncode != 0:
        print("CMD FAILED:", cmd, "\n", r.stdout, r.stderr)
        raise SystemExit(1)
    return r.stdout

run([BT + "/aapt2.exe", "compile", "--dir", B + "/res", "-o", B + "/res.zip"])
run([BT + "/aapt2.exe", "link", "-o", B + "/unsigned.apk", "-I", AJ, "--manifest", B + "/AndroidManifest.xml", B + "/res.zip", "--java", B + "/gen", "--auto-add-overlay"])
run(["D:/workroom/.toolchain/jdk-17.0.2/bin/javac.exe", "-encoding", "UTF-8", "--release", "11", "-cp", AJ, "-d", B + "/classes",
     B + "/src/com/ss/android/ugc/aweme/FakeDouyinActivity.java", B + "/src/com/ss/android/ugc/aweme/ReplyReceiver.java"])
cls_files = [B + "/classes/com/ss/android/ugc/aweme/" + f for f in os.listdir(B + "/classes/com/ss/android/ugc/aweme") if f.endswith(".class")]
run([BT + "/d8.bat", "--lib", AJ, "--output", B + "/dex"] + cls_files)
shutil.copy(B + "/unsigned.apk", B + "/withdex.apk")
with zipfile.ZipFile(B + "/withdex.apk", "a") as z:
    z.write(B + "/dex/classes.dex", "classes.dex")
run([BT + "/apksigner.bat", "sign", "--ks", "C:/Users/NUC2070/.android/debug.keystore", "--ks-pass", "pass:android", "--key-pass", "pass:android", "--out", B + "/fakedouyin.apk", B + "/withdex.apk"])
run(["D:/workroom/.toolchain/sdk/platform-tools/adb.exe", "-s", "emulator-5554", "install", "-r", B + "/fakedouyin.apk"])
print("FakeDouyin installed OK, size =", os.path.getsize(B + "/fakedouyin.apk"))
