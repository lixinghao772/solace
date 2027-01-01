import { spawn } from 'node:child_process';
import fs from 'node:fs';

const FPS = 60;
const DUR = 38.0;
const FRAMES = FPS * DUR;
const FF = 'D:/workroom/ustc_video/ffmpeg.exe';
const MUSIC = 'D:/workroom/yuwen/film_v2/Heartbreaking.mp3';
const PAGE_URL = 'file:///D:/workroom/yuwen/film_v2/film.html';
const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
const WORKERS = 6;
const sleep = ms => new Promise(r => setTimeout(r, ms));

async function renderOne(W, H) {
  const tag = W > H ? '16x9' : '9x16';
  const dir = `D:/workroom/yuwen/film_v2/frames_${tag}`;
  if (fs.existsSync(dir)) fs.renameSync(dir, `D:/Temp/old_frames_${tag}_${Date.now()}`);
  fs.mkdirSync(dir, { recursive: true });
  let done = 0;
  const t0 = Date.now();

  async function worker(wi) {
    const port = 9650 + wi + (W > H ? 0 : 20);
    const edge = spawn(EDGE, [
      '--headless=new', '--allow-file-access-from-files', '--hide-scrollbars',
      '--disable-frame-rate-limit', '--disable-gpu-vsync',
      `--remote-debugging-port=${port}`, `--window-size=${W},${H}`,
      `--user-data-dir=D:/Temp/edge-film-${Date.now()}-${wi}-${W}`, 'about:blank'
    ], { stdio: 'ignore' });
    try {
      let wsUrl;
      for (let i = 0; i < 80; i++) {
        try {
          const j = await (await fetch(`http://127.0.0.1:${port}/json`)).json();
          const p = j.find(x => x.type === 'page');
          if (p) { wsUrl = p.webSocketDebuggerUrl; break; }
        } catch {}
        await sleep(200);
      }
      if (!wsUrl) throw new Error('CDP connect failed');
      const ws = new WebSocket(wsUrl);
      await new Promise(r => { ws.onopen = r; });
      let id = 0;
      const pend = new Map();
      ws.onmessage = e => {
        const m = JSON.parse(e.data);
        if (m.id && pend.has(m.id)) { pend.get(m.id)(m); pend.delete(m.id); }
      };
      ws.onclose = () => { for (const [k, r] of pend) { pend.delete(k); r({ __closed: true }); } };
      const send = (method, params = {}) => new Promise(r => {
        const i = ++id; pend.set(i, r);
        ws.send(JSON.stringify({ id: i, method, params }));
      });

      await send('Emulation.setDeviceMetricsOverride', { width: W, height: H, deviceScaleFactor: 1, mobile: false });
      await send('Page.navigate', { url: PAGE_URL });
      await sleep(2600);
      const chk = await send('Runtime.evaluate', {
        expression: `(async()=>{ await document.fonts.ready; await document.fonts.load('600 100px OutfitB'); await document.fonts.load('400 30px InsSerif'); window.setupStage(${W},${H}); return { ok: typeof window.setFrame === 'function', href: location.href }; })()`,
        awaitPromise: true, returnByValue: true
      });
      const val = chk.result?.result?.value;
      console.log(`[${tag} w${wi}] page check:`, JSON.stringify(val));
      if (!val || !val.ok || !val.href.includes('film_v2/film.html')) {
        throw new Error('film.html not loaded correctly: ' + JSON.stringify(val));
      }

      const start = Math.floor(FRAMES * wi / WORKERS);
      const end = Math.floor(FRAMES * (wi + 1) / WORKERS);
      for (let f = start; f < end; f++) {
        await send('Runtime.evaluate', { expression: `window.setFrame(${(f / FPS).toFixed(6)})`, returnByValue: true });
        const s = await send('Page.captureScreenshot', { format: 'jpeg', quality: 96 });
        if (!s.result || !s.result.data) throw new Error('CDP screenshot failed/closed at frame ' + f + ': ' + JSON.stringify(s).slice(0, 200));
        const buf = Buffer.from(s.result.data, 'base64');
        if (buf.length < 12000) throw new Error(`Suspicious tiny frame ${f}: ${buf.length} bytes`);
        fs.writeFileSync(`${dir}/f_${String(f).padStart(5, '0')}.jpg`, buf);
        done++;
        if (done % 300 === 0) console.log(`[${tag}] ${done}/${FRAMES} frames (${((Date.now() - t0) / 1000).toFixed(1)}s)`);
      }
      ws.close();
    } finally {
      edge.kill();
    }
  }

  await Promise.all(Array.from({ length: WORKERS }, (_, i) => worker(i)));
  console.log(`[${tag}] frames complete in ${((Date.now() - t0) / 1000).toFixed(1)}s, encoding...`);

  const silent = `D:/workroom/yuwen/film_v2/silent_${tag}.mp4`;
  await new Promise((resolve, reject) => {
    const ff = spawn(FF, ['-y', '-v', 'error', '-framerate', String(FPS), '-start_number', '0', '-i', `${dir}/f_%05d.jpg`, '-c:v', 'libx264', '-preset', 'medium', '-crf', '18', '-pix_fmt', 'yuv420p', '-profile:v', 'high', silent], { stdio: 'inherit' });
    ff.on('close', c => c === 0 ? resolve() : reject(new Error('ffmpeg encode failed ' + c)));
  });

  const finalOut = tag === '16x9' ? 'D:/workroom/yuwen/solace_promo.mp4' : 'D:/workroom/yuwen/solace_promo_9x16.mp4';
  await new Promise((resolve, reject) => {
    const ff = spawn(FF, [
      '-y', '-v', 'error', '-i', silent, '-ss', '1.2', '-i', MUSIC,
      '-map', '0:v:0', '-map', '1:a:0', '-t', String(DUR),
      '-c:v', 'copy', '-c:a', 'aac', '-b:a', '256k',
      '-af', 'loudnorm=I=-15:TP=-1.5:LRA=11,afade=t=in:st=0:d=0.4,afade=t=out:st=35.4:d=2.6',
      '-movflags', '+faststart', finalOut
    ], { stdio: 'inherit' });
    ff.on('close', c => c === 0 ? resolve() : reject(new Error('ffmpeg mux failed ' + c)));
  });
  console.log(`[${tag}] final video -> ${finalOut}`);

  const posterJpg = tag === '16x9' ? 'D:/workroom/yuwen/website/assets/film_poster.jpg' : 'D:/workroom/yuwen/film_v2/cover_type_9x16.jpg';
  await new Promise(r => {
    const p = spawn(FF, ['-y', '-v', 'error', '-ss', '12.45', '-i', finalOut, '-frames:v', '1', '-q:v', '2', posterJpg]);
    p.on('close', r);
  });
  fs.renameSync(dir, `D:/Temp/solace_done_frames_${tag}_${Date.now()}`);
}

try {
  if (!process.argv[2] || process.argv[2] === '16x9') await renderOne(1920, 1080);
  if (!process.argv[2] || process.argv[2] === '9x16') await renderOne(1080, 1920);
  console.log('ALL RENDERS DONE');
} catch (e) { console.error('RENDER FAILED', e); process.exit(1); }

process.on('unhandledRejection', e => { console.error('FATAL:', e); process.exit(1); });
