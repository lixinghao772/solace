const GITHUB_AUTHOR = 'https://github.com/lixinghao772';
const GITHUB_REPO = 'https://github.com/lixinghao772/solace';

document.querySelectorAll('[data-gh]').forEach(a => { a.href = GITHUB_REPO || GITHUB_AUTHOR; });
document.querySelectorAll('[data-gh-repo]').forEach(a => { a.href = GITHUB_REPO || (GITHUB_AUTHOR + '?tab=repositories'); });

const SLIDES = [
  { src: 'assets/screens/s7_chat.jpg', tag: '聊天' },
  { src: 'assets/screens/s1_home.jpg', tag: '角色' },
  { src: 'assets/screens/s5_api.jpg', tag: '模型' },
  { src: 'assets/screens/s6_glass.jpg', tag: '玻璃' },
  { src: 'assets/screens/s3_music.jpg', tag: '听歌' }
];

let curSlide = 0;
let startAt = performance.now();
const DUR = 4600;

const icons = {
  '聊天': '<path d="M21 11.5a8.4 8.4 0 0 1-9 8.4 8.5 8.5 0 0 1-3.8-.9L3 20l1-4.9A8.4 8.4 0 1 1 21 11.5z"/>',
  '角色': '<circle cx="12" cy="8" r="4"/><path d="M4 21a8 8 0 0 1 16 0"/>',
  '模型': '<rect x="4" y="4" width="16" height="16" rx="4"/><path d="M9 9h6v6H9zM9 1v3m6-3v3M9 20v3m6-3v3"/>',
  '玻璃': '<path d="M12 3c4.5 5 7 8 7 11a7 7 0 1 1-14 0c0-3 2.5-6 7-11z"/>',
  '听歌': '<path d="M9 18V5l12-2v13"/><circle cx="6" cy="18" r="3"/><circle cx="18" cy="16" r="3"/>'
};

function renderPhone() {
  const body = document.getElementById('storyBody');
  body.innerHTML = SLIDES.map((s, i) =>
    `<div class="slide ${i === curSlide ? 'active' : ''}" data-i="${i}"><img class="shot" src="${s.src}" alt=""></div>`
  ).join('') + '<div class="story-tap-left"></div><div class="story-tap-right"></div>';

  body.querySelector('.story-tap-left').onclick = () => goSlide((curSlide - 1 + SLIDES.length) % SLIDES.length);
  body.querySelector('.story-tap-right').onclick = () => goSlide((curSlide + 1) % SLIDES.length);
  document.getElementById('storyDots').innerHTML = SLIDES.map((_, i) =>
    `<button class="${i === curSlide ? 'active' : ''}" onclick="goSlide(${i})" aria-label="第${i + 1}张"></button>`).join('');
}

function renderStoriesBar() {
  document.getElementById('storiesRow').innerHTML = SLIDES.map((s, i) => `
    <button class="story-bubble" onclick="goSlide(${i}, true)">
      <div class="ring"><div class="in"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6">${icons[s.tag]}</svg></div></div>
      <span>${s.tag}</span>
    </button>`).join('') + `
    <button class="story-bubble" onclick="document.getElementById('download').scrollIntoView({behavior:'smooth'})">
      <div class="ring"><div class="in"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6"><path d="M12 3v12m0 0 4-4m-4 4-4-4M5 20h14"/></svg></div></div>
      <span>下载</span>
    </button>`;
}

function tick(now) {
  if (now - startAt >= DUR) goSlide(curSlide + 1);
  requestAnimationFrame(tick);
}

function goSlide(i, scrollTop) {
  curSlide = ((i % SLIDES.length) + SLIDES.length) % SLIDES.length;
  startAt = performance.now();
  document.querySelectorAll('.slide').forEach(el => el.classList.toggle('active', Number(el.dataset.i) === curSlide));
  document.querySelectorAll('#storyDots button').forEach((b, idx) => b.classList.toggle('active', idx === curSlide));
  if (scrollTop) document.getElementById('top').scrollIntoView({ behavior: 'smooth' });
}

const POSTS = [
  { src: 'assets/screens/s7_chat.jpg', tag: '聊天', title: '像 TA 一样说话', text: '短句分段发送，学习聊天记录里的语气与口头禅。背景默认纯色，也可以换成你自己的图片。' },
  { src: 'assets/screens/s1_home.jpg', tag: '聊天', title: '角色与记忆都放在本机', text: '角色卡、聊天历史和记忆库只保存在你的手机里，随时可以导出备份。' },
  { src: 'assets/screens/s5_api.jpg', tag: '功能', title: '9 家模型接口一键填参', text: '智谱、DeepSeek、Kimi、混元、通义、豆包、硅基流动、Gemini 和自定义兼容接口，粘贴 Key 一键测通。' },
  { src: 'assets/screens/s6_glass.jpg', tag: '聊天', title: '液态玻璃工坊', text: '背景模糊、边缘折射、色散与底色浓度都能自己调，默认已经配好通透的一档。' },
  { src: 'assets/screens/s8_reply.jpg', tag: '功能', title: '本机小号代回', text: '不依赖电脑在线，手机后台监听通知直接代回，支持白名单与免打扰。' },
  { src: 'assets/screens/s2_import.jpg', tag: '功能', title: '导入你们的过去', text: '支持微信聊天记录 ZIP、TXT 和截图 OCR 导入，把以前说过的话变成 TA 记得的事。' },
  { src: 'assets/screens/s3_music.jpg', tag: '聊天', title: '一起听歌', text: '同步播放状态，和 TA 听同一首歌，聊当下的心情。' },
  { src: 'assets/screens/s9_memory.jpg', tag: '功能', title: '记忆库', text: '重要的话自动写入长期记忆，支持置顶、修改与删除，也可以每晚生成一篇共同日记。' },
  { src: 'assets/screens/s4_me.jpg', tag: '功能', title: '集中设置', text: '主题深浅、液态玻璃、模型接口、音色工坊和本机小号都集中在这里。' }
];
const visiblePosts = [...POSTS];

function renderGrid(filter) {
  const grid = document.getElementById('igGrid');
  visiblePosts.length = 0;
  POSTS.forEach(p => { if (filter === '全部' || p.tag === filter) visiblePosts.push(p); });
  grid.innerHTML = visiblePosts.map((p, i) => `
    <button class="ig-item" onclick="openPost(${i})">
      <img src="${p.src}" alt="${p.title}" loading="lazy">
      <span class="ig-overlay">${p.title}</span>
    </button>`).join('');
}

function filterGrid(btn, cat) {
  document.querySelectorAll('.filter-tabs button').forEach(b => b.classList.remove('active'));
  btn.classList.add('active');
  renderGrid(cat);
}

function openPost(i) {
  const p = visiblePosts[i];
  if (!p) return;
  document.getElementById('modalImgWrap').innerHTML = `<img src="${p.src}" alt="${p.title}">`;
  document.getElementById('modalDesc').innerHTML = `<h4>${p.title}</h4><p>${p.text}</p>`;
  document.getElementById('modalMask').classList.add('open');
  document.body.style.overflow = 'hidden';
}

function closePost(e) {
  if (e && e.target && e.target.closest && !e.target.closest('.modal-x') && e.target.id !== 'modalMask') return;
  document.getElementById('modalMask').classList.remove('open');
  document.body.style.overflow = '';
}
document.addEventListener('keydown', e => { if (e.key === 'Escape') closePost(); });

const OSS_SOURCES = [
  { name: 'Kyant0 / AndroidLiquidGlass', desc: 'App 液态玻璃透镜与折射渲染核心', url: 'https://github.com/Kyant0/AndroidLiquidGlass' },
  { name: 'androidx / androidx', desc: 'Jetpack Compose UI 与 SplashScreen', url: 'https://github.com/androidx/androidx' },
  { name: 'k2-fsa / sherpa-onnx', desc: '手机端离线声音克隆推理框架', url: 'https://github.com/k2-fsa/sherpa-onnx' },
  { name: 'k2-fsa / ZipVoice', desc: '零样本声音克隆模型', url: 'https://github.com/k2-fsa/ZipVoice' },
  { name: 'RVC-Boss / GPT-SoVITS', desc: '电脑端音色桥语音合成后端', url: 'https://github.com/RVC-Boss/GPT-SoVITS' },
  { name: 'microsoft / onnxruntime', desc: '端侧 ONNX 模型推理运行时', url: 'https://github.com/microsoft/onnxruntime' },
  { name: 'espeak-ng / espeak-ng', desc: 'ZipVoice 文本音素转换前端', url: 'https://github.com/espeak-ng/espeak-ng' },
  { name: 'square / okhttp', desc: '模型接口与音色桥网络请求', url: 'https://github.com/square/okhttp' },
  { name: 'googlesamples / mlkit', desc: '微信截图本地中文 OCR 识别', url: 'https://github.com/googlesamples/mlkit' },
  { name: 'Outfitio / Outfit-Fonts', desc: 'solace 字标使用的 Outfit 开源字体', url: 'https://github.com/Outfitio/Outfit-Fonts' }
];

function renderSources() {
  const ghSvg = '<svg viewBox="0 0 24 24" class="gh-ic" fill="currentColor"><path d="M12 .5C5.65.5.5 5.65.5 12c0 5.09 3.29 9.4 7.86 10.93.58.11.79-.25.79-.56v-2.15c-3.2.7-3.88-1.36-3.88-1.36-.52-1.33-1.28-1.69-1.28-1.69-1.04-.71.08-.7.08-.7 1.15.08 1.76 1.19 1.76 1.19 1.03 1.75 2.69 1.25 3.35.95.1-.74.4-1.25.72-1.54-2.55-.29-5.24-1.28-5.24-5.68 0-1.26.45-2.28 1.18-3.09-.12-.29-.51-1.46.11-3.05 0 0 .97-.31 3.17 1.18a11 11 0 0 1 5.78 0c2.2-1.49 3.16-1.18 3.16-1.18.63 1.59.24 2.76.12 3.05.74.81 1.18 1.83 1.18 3.09 0 4.41-2.69 5.38-5.26 5.66.41.36.78 1.06.78 2.14v3.17c0 .31.21.68.8.56A11.51 11.51 0 0 0 23.5 12C23.5 5.65 18.35.5 12 .5z"/></svg>';
  document.getElementById('ossGrid').innerHTML = OSS_SOURCES.map(s => `
    <a class="src-item" href="${s.url}" target="_blank" rel="noopener">
      ${ghSvg}<div><b>${s.name}</b><span>${s.desc}</span></div><span class="arr">↗</span>
    </a>`).join('');
}

function initWaves() {
  document.querySelectorAll('.wave-bars').forEach(el => {
    el.innerHTML = Array.from({ length: 26 }, (_, i) => `<i style="height:${7 + Math.abs(Math.sin(i * 1.7)) * 20 | 0}px"></i>`).join('');
  });
}

const SHA = '0f62e1c6156c546e91c2155f5a61a29702160bc1ab2df679229c0cbe3b9d8313';
function copyHash() {
  if (navigator.clipboard && navigator.clipboard.writeText) {
    navigator.clipboard.writeText(SHA).then(showToast).catch(() => fallbackCopy(SHA));
  } else fallbackCopy(SHA);
}
function fallbackCopy(text) {
  const ta = document.createElement('textarea');
  ta.value = text; document.body.appendChild(ta); ta.select();
  try { document.execCommand('copy'); } catch (_) {}
  ta.remove(); showToast();
}
let toastTimer = null;
function showToast() {
  const t = document.getElementById('toast');
  t.textContent = 'SHA-256 已复制';
  t.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => t.classList.remove('show'), 1800);
}

const stage = document.getElementById('lensStage');
const card = document.getElementById('lensCard');
const lensBg = document.getElementById('lensBg');
const streamEl = document.getElementById('lensStream');
const streamClone = document.getElementById('lensStreamClone');

const STREAM_MSGS = [
  ['ta', '下班路上看到晚霞了，粉紫色的特别好看'],
  ['me', '又忘了拍照吧你'],
  ['ta', '哼，光顾着拍给你看结果手滑了'],
  ['me', '那周末我陪你去看，补回来'],
  ['ta', '说定了！不许再临时加班'],
  ['me', '拉钩。晚上想吃什么我给你带'],
  ['ta', '想吃街口那家热乎乎的关东煮'],
  ['me', '好，萝卜和鱼豆腐都给你加上'],
];
let streamHTML = '';

let glassMode = 'liquid';
const MODES = {
  liquid: { power: 1.22 },
  prism: { power: 1.44 },
  frost: { power: 1.03 }
};
let lensPower = MODES.liquid.power;
let sceneMode = 'poster';
let lx = 28, ly = 32, dragging = false, lastDragEnd = 0, offX = 0, offY = 0;
let scrollY = 0, lastTick = performance.now();

function syncLens() {
  if (!stage || !card) return;
  const sw = stage.clientWidth, sh = stage.clientHeight;
  const cw = card.offsetWidth, ch = card.offsetHeight;
  const cx = lx + cw / 2, cy = ly + ch / 2;
  const m = 'matrix(' + lensPower + ', 0, 0, ' + lensPower + ', ' + ((1 - lensPower) * cx).toFixed(2) + ', ';
  card.style.left = lx + 'px';
  card.style.top = ly + 'px';
  const filt = glassMode === 'frost' ? 'blur(9px)' : (glassMode === 'prism' ? 'blur(0px) saturate(1.85)' : 'blur(0.4px) saturate(1.4)');
  lensBg.style.filter = filt;
  streamClone.style.filter = filt;
  const contentEl = card.querySelector('.lens-content');
  if (contentEl) contentEl.style.opacity = (sceneMode === 'stream') ? '0' : '1';
  if (sceneMode === 'poster') {
    lensBg.style.display = 'block';
    streamClone.style.display = 'none';
    lensBg.style.width = sw + 'px';
    lensBg.style.height = sh + 'px';
    lensBg.style.left = (-lx) + 'px';
    lensBg.style.top = (-ly) + 'px';
    lensBg.style.transform = m + '0px)';
  } else {
    lensBg.style.display = 'none';
    streamClone.style.display = 'flex';
    streamClone.style.left = (-lx) + 'px';
    streamClone.style.top = (-ly) + 'px';
    streamClone.style.width = sw + 'px';
    streamClone.style.height = (sh * 3) + 'px';
    streamClone.style.background = '#eef2fb';
    const ty = lensPower * scrollY + (1 - lensPower) * cy;
    streamClone.style.transform = m + ty.toFixed(2) + 'px)';
  }
}

function setGlassMode(mode, btn) {
  glassMode = mode;
  lensPower = MODES[mode].power;
  card.classList.remove('mode-prism', 'mode-frost');
  if (mode === 'prism') card.classList.add('mode-prism');
  if (mode === 'frost') card.classList.add('mode-frost');
  document.querySelectorAll('.glass-modes button[data-mode]').forEach(b => b.classList.toggle('on', b === btn));
  syncLens();
}

function toggleLensScene() {
  sceneMode = sceneMode === 'poster' ? 'stream' : 'poster';
  stage.classList.toggle('scene-stream', sceneMode === 'stream');
  streamEl.style.display = sceneMode === 'stream' ? 'flex' : 'none';
  syncLens();
}

function initLens() {
  if (!stage || !card) return;
  streamHTML = STREAM_MSGS.concat(STREAM_MSGS).map(m => `<div class="ms-row ${m[0] === 'me' ? 'right' : ''}"><div class="ms-b ${m[0]}">${m[1]}</div></div>`).join('');
  streamEl.innerHTML = streamHTML;
  streamClone.innerHTML = streamHTML;
  streamClone.style.cssText = 'position:absolute;left:0;top:0;flex-direction:column;gap:10px;padding:14px 16px;display:none;';

  stage.addEventListener('pointerdown', e => {
    dragging = true;
    offX = e.clientX - card.getBoundingClientRect().left;
    offY = e.clientY - card.getBoundingClientRect().top;
  });
  window.addEventListener('pointermove', e => {
    if (!dragging) return;
    const r = stage.getBoundingClientRect();
    lx = e.clientX - r.left - offX;
    ly = e.clientY - r.top - offY;
    lx = Math.max(-8, Math.min(r.width - card.offsetWidth + 8, lx));
    ly = Math.max(-8, Math.min(r.height - card.offsetHeight + 8, ly));
    syncLens();
  });
  window.addEventListener('pointerup', () => {
    if (dragging) { dragging = false; lastDragEnd = performance.now(); }
  });
  window.addEventListener('resize', syncLens);

  const loop = now => {
    const dt = Math.min(50, now - lastTick); lastTick = now;
    if (sceneMode === 'stream' && streamEl.scrollHeight > 0) {
      const half = streamEl.scrollHeight / 2;
      scrollY -= dt * 0.028;
      if (half > 0 && -scrollY >= half) scrollY += half;
      streamEl.style.transform = 'translateY(' + scrollY + 'px)';
    }
    if (!dragging && now - lastDragEnd > 3500) {
      const sw = stage.clientWidth, sh = stage.clientHeight;
      const t = now / 1000;
      lx = sw * 0.5 - card.offsetWidth * 0.5 + Math.sin(t * 0.85) * (sw * 0.22);
      ly = sh * 0.5 - card.offsetHeight * 0.5 + Math.cos(t * 1.15) * (sh * 0.18);
    }
    syncLens();
    requestAnimationFrame(loop);
  };
  syncLens();
  requestAnimationFrame(loop);
}

document.addEventListener('click', e => {
  const a = e.target.closest('a[download]');
  if (!a) return;
  const href = a.getAttribute('href');
  if (!href || href.startsWith('http')) return;
  e.preventDefault();
  const isLocal = location.hostname === '127.0.0.1' || location.hostname === 'localhost';
  const fallback = 'http://127.0.0.1:8765/' + href.replace(/^\.\//, '');
  fetch(href, { method: 'HEAD' }).then(r => {
    window.location.href = r.ok ? new URL(href, location.href).href : (isLocal ? fallback : new URL(href, location.href).href);
  }).catch(() => { window.location.href = isLocal ? fallback : new URL(href, location.href).href; });
});

renderPhone();
renderStoriesBar();
renderGrid('全部');
renderSources();
initWaves();
initLens();
requestAnimationFrame(tick);
