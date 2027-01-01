import subprocess, os
ADB = r"D:/workroom/.toolchain/sdk/platform-tools/adb.exe"
env = dict(os.environ, MSYS_NO_PATHCONV="1")
s = subprocess.run([ADB, "-s", "emulator-5554", "shell", "dumpsys notification"], capture_output=True, text=True, env=env).stdout
for line in s.splitlines():
    if any(k in line for k in ("mListeners", "mEnabledListeners", "mEnabledListenerPackages", "mServices", "ConnectedListeners", "ManagedServices", "EnabledListeners")):
        print(line)
    if "com.yuwen" in line and "NotificationRecord" not in line:
        print("YUWEN:", line[:240])

s2 = subprocess.run([ADB, "-s", "emulator-5554", "shell", "dumpsys activity services com.yuwen.app.reply"], capture_output=True, text=True, env=env).stdout
print("services dump snippet:\n", s2[:2500])

s3 = subprocess.run([ADB, "-s", "emulator-5554", "logcat", "-d", "-t", "800"], capture_output=True, text=True, env=env).stdout
for line in s3.splitlines():
    if any(k in line for k in ("AndroidRuntime", "NotificationListener", "yuwen", "YuwenApp", "FATAL")):
        print("LOG:", line[:240])
