import subprocess, time, re, os
import xml.etree.ElementTree as ET
from pathlib import Path
ADB=r'D:/workroom/.toolchain/sdk/platform-tools/adb.exe'
FF=r'D:/workroom/ustc_video/ffmpeg.exe'
PKG='com.yuwen.warm.debug'
OUT=Path(r'D:/workroom/yuwen/shots_white'); OUT.mkdir(exist_ok=True)
WEB=Path(r'D:/workroom/yuwen/website/assets/screens')
env=dict(os.environ, MSYS2_ARG_CONV_EXCL='*')
def run(*a,timeout=60): return subprocess.run([ADB,'-s','emulator-5554']+list(a),capture_output=True,env=env,timeout=timeout).stdout
def dump():
    for _ in range(3):
        run('shell','uiautomator','dump','/sdcard/t.xml')
        raw=run('exec-out','cat','/sdcard/t.xml').decode('utf-8','ignore')
        try: return ET.fromstring(raw)
        except Exception: time.sleep(0.4)
    return None
def tap(text=None,contains=None,desc=None,wait=1.8):
    r=dump()
    if r is None: return False
    for el in r.iter('node'):
        t=el.get('text',''); d=el.get('content-desc','')
        if (desc and d==desc) or (text and t==text) or (contains and contains in t):
            b=[int(x) for x in re.findall(r'\d+',el.get('bounds'))]
            run('shell','input','tap',str((b[0]+b[2])//2),str((b[1]+b[3])//2)); time.sleep(wait); return True
    print('  miss', text or contains or desc); return False
def ensure_root():
    for _ in range(6):
        r=dump(); ts=[e.get('text') for e in r.iter('node') if e.get('text')] if r is not None else []
        if all(k in ts for k in ['角色','导入','听歌','我的']): return
        run('shell','input','keyevent','BACK'); time.sleep(1.2)
def go_tab(name):
    ensure_root(); tap(text=name,wait=2.2) or tap(desc=name,wait=2.2)
def save(name):
    p=OUT/f'{name}.png'; p.write_bytes(run('exec-out','screencap','-p'))
    subprocess.run([FF,'-y','-v','error','-i',str(p),'-vf','scale=900:2000:flags=lanczos','-q:v','3',str(WEB/f'{name}.jpg')],check=True)
    raw=p.read_bytes()
    data=subprocess.check_output([FF,'-v','error','-i',str(p),'-f','rawvideo','-pix_fmt','rgb24','pipe:1'])
    vals=[tuple(data[(y*1080+x)*3:(y*1080+x)*3+3]) for x,y in [(540,420),(540,1750),(540,2300)]]
    r=dump(); first=[e.get('text') for e in r.iter('node') if e.get('text')][:4] if r is not None else []
    print('saved',name, vals, first)

run('shell','settings','put','system','screen_off_timeout','600000')
run('shell','input','keyevent','KEYCODE_WAKEUP'); run('shell','wm','dismiss-keyguard')
print(run('install','-r',r'D:/workroom/yuwen/solace-v0.4.0-debug.apk',timeout=180).decode().strip())
run('shell','am','force-stop',PKG); time.sleep(1)
run('shell','am','start','-n',f'{PKG}/com.yuwen.app.MainActivity'); time.sleep(6)
ensure_root()

go_tab('角色'); save('s1_home')
go_tab('角色'); tap(text='小林',wait=2.5); save('s7_chat')
run('shell','input','tap','1015','120'); time.sleep(1.2)
tap(contains='记忆库',wait=2.5); time.sleep(0.8); save('s9_memory')
go_tab('导入'); save('s2_import')
go_tab('听歌'); save('s3_music')
go_tab('我的'); save('s4_me')
if not tap(contains='模型接口',wait=2.2):
    run('shell','input','swipe','540','1650','540','850','350'); time.sleep(1); tap(contains='模型接口',wait=2.2)
time.sleep(1); save('s5_api')
go_tab('我的')
if not tap(contains='液态玻璃',wait=2.2):
    run('shell','input','swipe','540','1650','540','850','350'); time.sleep(1); tap(contains='液态玻璃',wait=2.2)
time.sleep(1); save('s6_glass')
go_tab('我的')
if not tap(text='小号自动回复',wait=2.0): tap(contains='自动回复',wait=2.0)
save('s8_reply')
