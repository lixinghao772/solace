import { spawn } from 'node:child_process';
import fs from 'node:fs';

const port = 9427;
const FPS = 30, DUR = 28.0, FRAMES = FPS * DUR;
const OUT_VIDEO = 'D:/workroom/yuwen/film/solace_film_silent.mp4';
const FINAL_VIDEO = 'D:/workroom/yuwen/solace_promo.mp4';
const FF = 'D:/workroom/ustc_video/ffmpeg.exe';

const edge = spawn('C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe', [
  '--headless=new', '--disable-gpu', `--remote-debugging-port=${port}`,
  '--window-size=1920,1080', '--user-data-dir=D:/Temp/edge-film-render', '--hide-scrollbars', 'about:blank'
], { stdio: 'ignore' });
const sleep = ms => new Promise(r => setTimeout(r, ms));

try {
  let wsUrl;
  for (let i=0;i<60;i++){ try { const j = await (await fetch(`http://127.0.0.1:${port}/json`)).json(); const p=j.find(x=>x.type==='page'); if(p){wsUrl=p.webSocketDebuggerUrl;break;} } catch{} await sleep(200); }
  const ws = new WebSocket(wsUrl); await new Promise(r=>ws.onopen=r);
  let id=0; const pend=new Map();
  ws.onmessage=e=>{const m=JSON.parse(e.data); if(m.id&&pend.has(m.id)){pend.get(m.id)(m);pend.delete(m.id);}};
  const send=(method,params={})=>new Promise(r=>{const i=++id;pend.set(i,r);ws.send(JSON.stringify({id:i,method,params}));});
  await send('Emulation.setDeviceMetricsOverride',{width:1920,height:1080,deviceScaleFactor:1,mobile:false});
  await send('Page.navigate',{url:'file:///D:/workroom/yuwen/film/film.html'});
  await sleep(2800);
  await send('Runtime.evaluate',{expression:'Promise.all([document.fonts.ready, ...Array.from(document.images).map(i=>i.complete?1:new Promise(r=>{i.onload=r;i.onerror=r;}))]).then(()=>1)', awaitPromise:true});
  await sleep(500);

  const ff = spawn(FF, ['-y','-v','error','-f','image2pipe','-framerate',String(FPS),'-i','pipe:0','-c:v','libx264','-preset','medium','-crf','18','-pix_fmt','yuv420p',OUT_VIDEO], { stdio: ['pipe','inherit','inherit'] });
  const t0 = Date.now();
  for (let f = 0; f < FRAMES; f++) {
    const t = (f / FPS).toFixed(5);
    await send('Runtime.evaluate',{expression:`window.setFrame(${t})`});
    const s = await send('Page.captureScreenshot',{format:'jpeg',quality:96});
    const buf = Buffer.from(s.result.data, 'base64');
    if (!ff.stdin.write(buf)) await new Promise(r => ff.stdin.once('drain', r));
    if ((f+1) % 120 === 0 || f === FRAMES-1) console.log(`rendered ${f+1}/${FRAMES} (${((Date.now()-t0)/1000).toFixed(1)}s)`);
  }
  ff.stdin.end();
  await new Promise(r => ff.on('close', r));
  ws.close();
  console.log('silent video done');
} finally { edge.kill(); }
