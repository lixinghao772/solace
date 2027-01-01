import fs from 'node:fs';

const SR = 44100, DUR = 28.0, N = Math.floor(SR * DUR);
const L = new Float64Array(N), R = new Float64Array(N);
const midi = n => 440 * Math.pow(2, (n - 69) / 12);

function add(start, data, pan = 0, gain = 1) {
  const i0 = Math.floor(start * SR);
  const gl = Math.sqrt((1 - pan) * 0.5) * gain, gr = Math.sqrt((1 + pan) * 0.5) * gain;
  const len = Math.min(data.length, N - i0);
  for (let i = 0; i < len; i++) { L[i0 + i] += data[i] * gl; R[i0 + i] += data[i] * gr; }
}

function rhodes(freq, dur, bright = 1) {
  const len = Math.floor(SR * dur), out = new Float64Array(len);
  for (let i = 0; i < len; i++) {
    const t = i / SR;
    const env = (1 - Math.exp(-t * 120)) * Math.exp(-t * 2.4) + 0.20 * (1 - Math.exp(-t * 40)) * Math.exp(-t * 1.1);
    const s = Math.sin(2*Math.PI*freq*t) + 0.28*bright*Math.exp(-t*7)*Math.sin(2*Math.PI*freq*2*t) + 0.07*bright*Math.exp(-t*14)*Math.sin(2*Math.PI*freq*3.002*t);
    out[i] = s * env * (1 + 0.05 * Math.sin(2*Math.PI*4.2*t));
  }
  return out;
}

function bell(freq, dur) {
  const len = Math.floor(SR * dur), out = new Float64Array(len);
  for (let i = 0; i < len; i++) {
    const t = i / SR;
    out[i] = (1 - Math.exp(-t*200)) * Math.exp(-t*1.7) * (Math.sin(2*Math.PI*freq*t) + 0.24*Math.exp(-t*4)*Math.sin(2*Math.PI*freq*2.76*t) + 0.1*Math.exp(-t*8)*Math.sin(2*Math.PI*freq*5.4*t));
  }
  return out;
}

function kick() {
  const dur = 0.32, len = Math.floor(SR * dur), out = new Float64Array(len);
  let phase = 0;
  for (let i = 0; i < len; i++) {
    const t = i / SR;
    const f = 46 + 95 * Math.exp(-t * 38);
    phase += 2 * Math.PI * f / SR;
    out[i] = Math.sin(phase) * (1 - Math.exp(-t*400)) * Math.exp(-t*11);
  }
  return out;
}

function noiseBurst(dur, decay, hp = false, seed = 1) {
  const len = Math.floor(SR * dur), out = new Float64Array(len);
  let s = seed * 12345 + 7, prev = 0;
  for (let i = 0; i < len; i++) {
    s = (s * 1664525 + 1013904223) >>> 0;
    const n = (s / 4294967296) * 2 - 1;
    const t = i / SR;
    const val = hp ? (n - prev) : n;
    prev = n;
    out[i] = val * Math.exp(-t * decay) * (hp ? 1 : (1 - Math.exp(-t * 500)));
  }
  return out;
}

function pad(freqs, dur) {
  const len = Math.floor(SR * dur), out = new Float64Array(len);
  for (let i = 0; i < len; i++) {
    const t = i / SR;
    let v = 0;
    for (let k = 0; k < freqs.length; k++) {
      const f = freqs[k];
      v += Math.sin(2*Math.PI*f*t + k) + 0.25*Math.sin(2*Math.PI*f*1.003*t);
    }
    const env = Math.min(1, t / 0.8) * Math.min(1, (dur - t) / 0.9);
    out[i] = (v / (freqs.length * 1.3)) * env;
  }
  return out;
}

const chords = [
  [53, 57, 60, 64, 67],
  [55, 59, 62, 64, 67],
  [52, 55, 59, 62, 64],
  [48, 52, 55, 59, 64],
];

for (let bar = 0; bar < 14; bar++) {
  const st = bar * 2.0, ch = chords[bar % 4];
  add(st, pad(ch, 2.4), 0, (st < 4 || st >= 24) ? 0.065 : 0.09);
  if (st < 4.0) {
    add(st + 0.25, bell(midi(ch[2] + 12), 1.8), -0.2, 0.09);
    add(st + 1.25, bell(midi(ch[3] + 12), 1.6), 0.25, 0.07);
  }
}

for (let b = 8; b < 48; b++) {
  const t = b * 0.5, bi = b % 4;
  add(t, kick(), 0, bi === 0 || bi === 2 ? 0.34 : 0.24);
  add(t + 0.25, noiseBurst(0.05, 70, true, b), 0.15, t < 20 ? 0.045 : 0.075);
  if (t >= 20 && (bi === 1 || bi === 3)) add(t, noiseBurst(0.11, 32, false, b + 50), -0.1, 0.09);
  const ch = chords[Math.floor(t / 2) % 4];
  const pat = [0, 2, 1, 3, 2, 4, 3, 1];
  for (let e = 0; e < 2; e++) {
    const note = ch[pat[(b * 2 + e) % 8] % ch.length] + 12;
    add(t + e * 0.25, rhodes(midi(note), 0.72, (t >= 12 && t < 16) ? 1.2 : 1), e === 0 ? -0.35 : 0.35, t < 20 ? 0.12 : 0.14);
  }
  const root = ch[0] - 12;
  add(t, rhodes(midi(root), 0.85, 0.25), 0, 0.10);
}

const mel = [72, 76, 79, 83, 81, 79, 76, 74];
for (let i = 0; i < 8; i++) add(12 + i * 0.5, bell(midi(mel[i]), 1.2), -0.4 + (i % 3) * 0.4, 0.065);

const outCh = [48, 55, 60, 64, 67, 74];
outCh.forEach((n, i) => add(24 + i * 0.045, rhodes(midi(n), 4.0, 0.8), (i - 2.5) * 0.15, 0.15));
add(24.05, bell(midi(79), 3.6), 0.2, 0.07);

// soft echo (two clean taps)
for (const [ms, g] of [[120, 0.14], [270, 0.08]]) {
  const d = Math.floor(SR * ms / 1000);
  const cL = L.slice(), cR = R.slice();
  for (let i = d; i < N; i++) { L[i] += cR[i - d] * g; R[i] += cL[i - d] * g; }
}

let peak = 0;
for (let i = 0; i < N; i++) {
  const fi = Math.min(1, (i / SR) / 0.05), fo = Math.min(1, ((N - 1 - i) / SR) / 1.6);
  L[i] *= fi * fo; R[i] *= fi * fo;
  peak = Math.max(peak, Math.abs(L[i]), Math.abs(R[i]));
}
const g = Math.pow(10, -1.5 / 20) / peak;
let sumSq = 0;
for (let i = 0; i < N; i++) { L[i] *= g; R[i] *= g; sumSq += (L[i]*L[i] + R[i]*R[i]) / 2; }
console.log('RMS dBFS:', (20 * Math.log10(Math.sqrt(sumSq / N))).toFixed(2));

const dataSize = N * 4;
const buf = Buffer.alloc(44 + dataSize);
buf.write('RIFF', 0); buf.writeUInt32LE(36 + dataSize, 4); buf.write('WAVE', 8);
buf.write('fmt ', 12); buf.writeUInt32LE(16, 16); buf.writeUInt16LE(1, 20); buf.writeUInt16LE(2, 22);
buf.writeUInt32LE(SR, 24); buf.writeUInt32LE(SR * 4, 28); buf.writeUInt16LE(4, 32); buf.writeUInt16LE(16, 34);
buf.write('data', 36); buf.writeUInt32LE(dataSize, 40);
for (let i = 0; i < N; i++) {
  buf.writeInt16LE(Math.max(-32767, Math.min(32767, Math.round(L[i] * 32767))), 44 + i * 4);
  buf.writeInt16LE(Math.max(-32767, Math.min(32767, Math.round(R[i] * 32767))), 46 + i * 4);
}
fs.writeFileSync('D:/workroom/yuwen/film/bgm.wav', buf);
console.log('saved bgm.wav bytes', buf.length);
