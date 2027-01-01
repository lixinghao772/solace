import { spawn } from 'node:child_process';
import fs from 'node:fs';
const port = 9423;
const edge = spawn('C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe', ['--headless=new','--disable-gpu',`--remote-debugging-port=${port}`,'--window-size=1920,1080','--user-data-dir=D:/Temp/edge-film-prev','about:blank'], { stdio: 'ignore' });
const sleep = ms => new Promise(r => setTimeout(r, ms));
try {
  let wsUrl;
  for (let i=0;i<50;i++){ try { const j = await (await fetch(`http://127.0.0.1:${port}/json`)).json(); const p=j.find(x=>x.type==='page'); if(p){wsUrl=p.webSocketDebuggerUrl;break;} } catch{} await sleep(200); }
  const ws = new WebSocket(wsUrl); await new Promise(r=>ws.onopen=r);
  let id=0; const pend=new Map();
  ws.onmessage=e=>{const m=JSON.parse(e.data); if(m.id&&pend.has(m.id)){pend.get(m.id)(m);pend.delete(m.id);}};
  const send=(method,params={})=>new Promise(r=>{const i=++id;pend.set(i,r);ws.send(JSON.stringify({id:i,method,params}));});
  await send('Emulation.setDeviceMetricsOverride',{width:1920,height:1080,deviceScaleFactor:1,mobile:false});
  await send('Page.navigate',{url:'file:///D:/workroom/yuwen/film/film.html'});
  await sleep(2500);
  await send('Runtime.evaluate',{expression:'document.fonts.ready.then(()=>1)',awaitPromise:true});
  const times = [1.5, 3.2, 4.5, 6.5, 9.0, 11.2, 13.5, 15.0, 17.5, 19.4, 20.5, 23.3, 26.0, 27.5];
  fs.mkdirSync('D:/workroom/yuwen/film/preview', { recursive: true });
  for (let i=0;i<times.length;i++) {
    await send('Runtime.evaluate',{expression:`window.setFrame(${times[i]})`});
    await sleep(40);
    const s=await send('Page.captureScreenshot',{format:'jpeg',quality:90});
    fs.writeFileSync(`D:/workroom/yuwen/film/preview/f_${String(i).padStart(2,'0')}.jpg`,Buffer.from(s.result.data,'base64'));
  }
  console.log('preview frames saved');
  ws.close();
} finally { edge.kill(); }
