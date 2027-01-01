#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
solace Studio · 电脑一站式音色克隆、调音、翻唱与推送手机工作台（纯 Python 标准库，无需 pip 安装依赖）

功能：
  1. 多引擎克隆合成：GPT-SoVITS（v1~v5，支持一键启动与权重切换）/ Fish Speech / CosyVoice2 FastAPI /
     OpenAI 兼容 TTS / 自定义命令行模型。
  2. 参考声线库：导入录音、MP3/M4A/FLAC 音频、MP4 录屏视频，自动提取音轨、去静音并裁剪最清晰人声片段。
  3. 后期调音台：ffmpeg 变调不变速、EQ 明亮度/厚度、房间混响、EBU R128 响度标准化、FFT 降噪、防爆音限幅；
     每次合成保存「原始干声」以便无损反复微调，生成版本卡片支持 A/B 对比、波形显示。
  4. AI 翻唱唱歌：接电脑本地 RVC / so-vits 命令行或 HTTP 服务，把歌曲换成 TA 的音色。
  5. 与手机 App 深度打通：
     - 手机 App「电脑 GPU 声线」直接连本软件（同一端口 8765，兼容 /health /set_ref /tts /sing），
       手机聊天里发的语音条直接使用桌面软件选定的引擎、权重与调音效果。
     - 桌面调好的语音点「传回手机」，手机 App 内「电脑推送收件箱」即可拉取播放、
       直接发进角色聊天框当 TA 发来的语音条，或保存参考声线给角色。
"""

import argparse
import base64
import json
import math
import os
import re
import shutil
import socket
import struct
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import wave
from array import array
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
DATA_DIR = os.path.join(BASE_DIR, "data")
REF_DIR = os.path.join(DATA_DIR, "refs")
TAKE_DIR = os.path.join(DATA_DIR, "takes")
UPLOAD_DIR = os.path.join(DATA_DIR, "uploads")
WEB_DIR = os.path.join(BASE_DIR, "web")
BIN_DIR = os.path.join(BASE_DIR, "bin")
for d in (DATA_DIR, REF_DIR, TAKE_DIR, UPLOAD_DIR):
    os.makedirs(d, exist_ok=True)

CONFIG_PATH = os.path.join(DATA_DIR, "config.json")
META_PATH = os.path.join(DATA_DIR, "meta.json")

DEFAULT_CONFIG = {
    "active_engine": "gpt_sovits",          # gpt_sovits | fish | cosyvoice | openai_tts | custom_cmd
    "active_ref_id": "",
    "gpt_url": "http://127.0.0.1:9880",
    "gpt_dir": "",                          # GPT-SoVITS 整合包根目录（用于一键启动与扫描权重）
    "gpt_python": "",                       # 留空自动找 gpt_dir/runtime/python.exe
    "gpt_weights_path": "",
    "sovits_weights_path": "",
    "fish_url": "http://127.0.0.1:8080",
    "cosy_url": "http://127.0.0.1:50000",
    "openai_tts_url": "http://127.0.0.1:8000/v1",
    "openai_tts_key": "",
    "openai_tts_model": "kokoro",
    "openai_tts_voice": "default",
    "custom_cmd": "",                       # 占位符 {text_file} {text} {ref} {ref_text} {output} {speed}
    "rvc_command": "",                      # 占位符 {input} {output} {pitch}
    "rvc_http_url": "",
    "ffmpeg_path": os.path.join(BIN_DIR, "ffmpeg.exe"),
    "default_params": {
        "speed": 1.0,          # 引擎语速 0.5~2.0
        "pitch_semi": 0.0,     # 后期变调（半音）不变时长
        "temperature": 1.0,    # GPT-SoVITS / Fish
        "top_p": 1.0,
        "top_k": 5,
        "presence": 0.0,       # 高频明亮度 dB (-6 ~ +6)
        "bass": 0.0,           # 低频厚度 dB (-6 ~ +6)
        "reverb": 0.0,         # 空间混响 0 ~ 1
        "loudnorm": True,      # 响度标准化
        "denoise": False,      # FFT 轻度降噪（默认关，避免削掉气声变金属音）
    },
}

ENGINE_LABELS = {
    "gpt_sovits": "GPT-SoVITS",
    "fish": "Fish Speech",
    "cosyvoice": "CosyVoice2",
    "openai_tts": "OpenAI 兼容 TTS",
    "custom_cmd": "自定义命令行",
}

STATE_LOCK = threading.RLock()
PICK_LOCK = threading.Lock()
GPT_PROC = None
HEALTH_CACHE = {"ts": 0.0, "data": None}


def read_json_file(path, default):
    try:
        if os.path.exists(path):
            with open(path, "r", encoding="utf-8") as f:
                return json.load(f)
    except Exception as e:
        print("[WARN] 读取 JSON 失败 %s: %s" % (path, e))
    return default


def write_json_file(path, obj):
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(obj, f, ensure_ascii=False, indent=2)
    os.replace(tmp, path)


def load_config():
    cfg = dict(DEFAULT_CONFIG)
    user_cfg = read_json_file(CONFIG_PATH, {})
    if isinstance(user_cfg, dict):
        for k, v in user_cfg.items():
            if k == "default_params" and isinstance(v, dict):
                merged = dict(DEFAULT_CONFIG["default_params"])
                merged.update(v)
                cfg["default_params"] = merged
            else:
                cfg[k] = v
    return cfg


CFG = load_config()
META = read_json_file(META_PATH, {"refs": [], "takes": [], "inbox": []})
META.setdefault("refs", [])
META.setdefault("takes", [])
META.setdefault("inbox", [])


def save_config():
    write_json_file(CONFIG_PATH, CFG)


def save_meta():
    write_json_file(META_PATH, META)


def uid(prefix):
    return "%s_%d_%03d" % (prefix, int(time.time() * 1000), int(os.urandom(1)[0]) % 1000)


def ffmpeg_bin():
    p = (CFG.get("ffmpeg_path") or "").strip()
    if p and os.path.isfile(p):
        return p
    bundled = os.path.join(BIN_DIR, "ffmpeg.exe")
    if os.path.isfile(bundled):
        return bundled
    found = shutil.which("ffmpeg")
    return found or "ffmpeg"


def run_cmd(cmd, timeout=600):
    kwargs = dict(capture_output=True, timeout=timeout)
    if sys.platform.startswith("win"):
        kwargs["creationflags"] = 0x08000000  # CREATE_NO_WINDOW，后台跑 ffmpeg 不闪黑窗
    proc = subprocess.run(cmd, **kwargs)
    if proc.returncode != 0:
        err = (proc.stderr or b"").decode("utf-8", "ignore")
        if not err.strip():
            err = (proc.stderr or b"").decode("gbk", "ignore")
        raise RuntimeError("命令执行失败 (code=%d)：%s" % (proc.returncode, err[-500:].strip()))
    return proc


def http_bytes(req, timeout=120):
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    with opener.open(req, timeout=timeout) as r:
        return r.status, (r.headers.get("Content-Type") or ""), r.read()


def wav_info_and_peaks(path, bins=110):
    """纯标准库读取 WAV 的时长、采样率与波形峰值数组（供前端画波形）。"""
    try:
        with wave.open(path, "rb") as w:
            sr = w.getframerate() or 24000
            ch = w.getnchannels() or 1
            sw = w.getsampwidth()
            frames = w.getnframes()
            raw = w.readframes(frames)
        dur = frames / float(sr) if sr else 0.0
        if sw != 2 or frames == 0:
            return round(dur, 2), sr, []
        samples = array("h")
        samples.frombytes(raw)
        step_frame = max(1, frames // (bins * 12))
        peaks = []
        for b in range(bins):
            start = int(frames * b / bins)
            end = int(frames * (b + 1) / bins)
            mx = 0
            i = start
            while i < end:
                off = i * ch
                if off < len(samples):
                    v = abs(samples[off])
                    if v > mx:
                        mx = v
                i += step_frame
            peaks.append(round(mx / 32768.0, 3))
        return round(dur, 2), sr, peaks
    except Exception:
        # 非标准 wav（如 24bit/32bit float 或 mp3）用 ffmpeg 转一遍临时 16bit 再测
        try:
            tmp = path + ".probe.wav"
            convert_to_wav(path, tmp, 24000)
            info = wav_info_and_peaks(tmp, bins)
            try:
                os.remove(tmp)
            except Exception:
                pass
            return info
        except Exception:
            return 0.0, 24000, []


def convert_to_wav(src_path, dst_path, sample_rate=32000, afilters=None):
    af = list(afilters or [])
    cmd = [ffmpeg_bin(), "-y", "-hide_banner", "-loglevel", "error", "-i", src_path, "-vn"]
    if af:
        cmd += ["-af", ",".join(af)]
    cmd += ["-ac", "1", "-ar", str(sample_rate), "-c:a", "pcm_s16le", dst_path]
    run_cmd(cmd, timeout=180)
    if not os.path.isfile(dst_path) or os.path.getsize(dst_path) < 44:
        raise RuntimeError("音频转码失败（文件可能损坏、无音轨或加密）")


def trim_silence_and_pick(pcm, sr, max_sec=25.0):
    """重采样已由 ffmpeg 做好；这里做去首尾静音 + 超长时挑能量最饱满的片段。"""
    n = len(pcm)
    if n == 0:
        raise RuntimeError("提取出的音频为空（视频可能是无声录屏）")
    peak = max(abs(x) for x in pcm[::max(1, n // 40000)])
    if peak < 150:
        raise RuntimeError("检测不到人声（音量接近静音），请换一段有清晰说话的音频/录屏")
    thr = max(120, int(peak * 0.05))
    first = 0
    while first < n and abs(pcm[first]) < thr:
        first += 1
    last = n - 1
    while last > first and abs(pcm[last]) < thr:
        last -= 1
    pad = int(sr * 0.15)
    first = max(0, first - pad)
    last = min(n - 1, last + pad)
    if last - first < int(sr * 0.8):
        raise RuntimeError("有效人声不足 0.8 秒，请选一段人声更完整的片段")
    seg = pcm[first:last + 1]
    max_len = int(max_sec * sr)
    if len(seg) > max_len:
        win = int(sr * 0.5)
        hop = win
        prefix = [0.0] * (len(seg) + 1)
        acc = 0.0
        for i, v in enumerate(seg):
            acc += v * v
            prefix[i + 1] = acc
        best_start = 0
        best_e = -1.0
        s = 0
        limit = len(seg) - max_len
        while s <= limit:
            e = prefix[min(s + max_len, len(seg))] - prefix[s]
            if e > best_e:
                best_e = e
                best_start = s
            s += hop
        seg = seg[best_start:best_start + max_len]
    return seg, sr


def write_wav16(path, pcm_list, sr):
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(sr)
        w.writeframes(pcm_list.tobytes() if isinstance(pcm_list, array) else bytes(pcm_list))


def import_media_to_ref(raw_bytes, filename, name, ref_text, max_sec=20.0, trim=True):
    rid = uid("ref")
    ext = os.path.splitext(filename or "")[1].lower() or ".wav"
    if ext not in (".wav", ".mp3", ".m4a", ".mp4", ".flac", ".aac", ".ogg", ".opus", ".webm", ".mkv", ".mov"):
        ext = ".wav"
    src_tmp = os.path.join(UPLOAD_DIR, "%s_src%s" % (rid, ext))
    with open(src_tmp, "wb") as f:
        f.write(raw_bytes)
    raw_wav = os.path.join(UPLOAD_DIR, "%s_full.wav" % rid)
    convert_to_wav(src_tmp, raw_wav, sample_rate=32000, afilters=["highpass=f=35"])
    try:
        os.remove(src_tmp)
    except Exception:
        pass

    final_wav = os.path.join(REF_DIR, "%s.wav" % rid)
    sr = 32000
    if trim:
        with wave.open(raw_wav, "rb") as w:
            sr = w.getframerate()
            pcm = array("h")
            pcm.frombytes(w.readframes(w.getnframes()))
        seg, sr = trim_silence_and_pick(pcm, sr, max_sec=float(max_sec or 20.0))
        write_wav16(final_wav, seg, sr)
    else:
        shutil.move(raw_wav, final_wav)
    try:
        if os.path.exists(raw_wav):
            os.remove(raw_wav)
    except Exception:
        pass

    dur, sr, peaks = wav_info_and_peaks(final_wav)
    item = {
        "id": rid,
        "name": (name or os.path.splitext(os.path.basename(filename or "声线"))[0])[:60],
        "ref_text": (ref_text or "").strip(),
        "path": final_wav,
        "duration": dur,
        "peaks": peaks,
        "created_at": int(time.time()),
        "is_system": False,
    }
    with STATE_LOCK:
        META["refs"].insert(0, item)
        if not CFG.get("active_ref_id"):
            CFG["active_ref_id"] = rid
        save_meta()
        save_config()
    return item


def get_ref_by_id(ref_id):
    with STATE_LOCK:
        for r in META["refs"]:
            if r["id"] == ref_id:
                return r
        active = CFG.get("active_ref_id") or ""
        for r in META["refs"]:
            if r["id"] == active:
                return r
        return META["refs"][0] if META["refs"] else None


# ---------------- 后期调音 DSP（基于原始干声无损处理，不叠加损伤） ----------------

def build_dsp_filter(params, src_sr=32000):
    p = params or {}
    af = ["highpass=f=28"]
    pitch_semi = float(p.get("pitch_semi") or 0.0)
    if abs(pitch_semi) > 0.01:
        factor = 2.0 ** (pitch_semi / 12.0)
        # asetrate 改音高同时改变时长，atempo=1/factor 把时长恢复回去 -> 只变调不变语速
        af.append("asetrate=%d*%.6f" % (int(src_sr), factor))
        af.append("aresample=%d" % int(src_sr))
        af.append("atempo=%.6f" % (1.0 / factor))
    if p.get("denoise"):
        af.append("afftdn=nr=10:nf=-32")
    pres = float(p.get("presence") or 0.0)
    if abs(pres) >= 0.2:
        af.append("equalizer=f=3600:t=q:w=1.1:g=%.2f" % max(-6.0, min(6.0, pres)))
    bass = float(p.get("bass") or 0.0)
    if abs(bass) >= 0.2:
        af.append("equalizer=f=180:t=q:w=0.9:g=%.2f" % max(-6.0, min(6.0, bass)))
    speed_post = float(p.get("speed_post") or 1.0)
    if abs(speed_post - 1.0) > 0.005:
        s_rem = speed_post
        while s_rem < 0.5:
            af.append("atempo=0.5")
            s_rem /= 0.5
        while s_rem > 2.0:
            af.append("atempo=2.0")
            s_rem /= 2.0
        af.append("atempo=%.4f" % s_rem)
    reverb = float(p.get("reverb") or 0.0)
    if reverb >= 0.05:
        r = min(1.0, reverb)
        decay = 0.06 + r * 0.22
        delay = int(32 + r * 48)
        af.append("aecho=0.82:0.55:%d:%.3f" % (delay, decay))
    if p.get("loudnorm", True):
        af.append("loudnorm=I=-16:TP=-1.5:LRA=11")
    else:
        af.append("alimiter=limit=0.92:level=false")
    return af


def process_take_dsp(raw_wav, out_wav, out_mp3, params):
    with wave.open(raw_wav, "rb") as w:
        src_sr = w.getframerate() or 32000
    af = build_dsp_filter(params, src_sr)
    run_cmd([
        ffmpeg_bin(), "-y", "-hide_banner", "-loglevel", "error", "-i", raw_wav,
        "-af", ",".join(af), "-ar", "44100", "-ac", "1", "-c:a", "pcm_s16le", out_wav
    ], timeout=180)
    run_cmd([
        ffmpeg_bin(), "-y", "-hide_banner", "-loglevel", "error", "-i", out_wav,
        "-codec:a", "libmp3lame", "-q:a", "2", out_mp3
    ], timeout=120)
    return wav_info_and_peaks(out_wav)


# ---------------- 多模型引擎适配 ----------------

def build_multipart(fields, file_field, filename, file_bytes, content_type="audio/wav"):
    boundary = "----SolaceStudioBoundary%08x" % int(time.time() * 1000)
    lines = []
    for k, v in fields.items():
        lines.append(("--" + boundary).encode())
        lines.append(('Content-Disposition: form-data; name="%s"' % k).encode("utf-8"))
        lines.append(b"")
        lines.append(str(v).encode("utf-8"))
    lines.append(("--" + boundary).encode())
    lines.append(('Content-Disposition: form-data; name="%s"; filename="%s"' % (file_field, filename)).encode("utf-8"))
    lines.append(("Content-Type: " + content_type).encode())
    lines.append(b"")
    lines.append(file_bytes)
    lines.append(("--" + boundary + "--").encode())
    body = b"\r\n".join(lines)
    return body, "multipart/form-data; boundary=" + boundary


def synth_with_engine(engine, text, ref, emotion, speed, params):
    """调用真实后端返回 PCM WAV bytes；任何失败抛出明确原因，绝不伪造成功。"""
    text = (text or "").strip()
    if not text:
        raise RuntimeError("合成文本为空")

    if engine == "gpt_sovits":
        if not ref or not os.path.isfile(ref["path"]):
            raise RuntimeError("请先选择一个参考声线（GPT-SoVITS 需要参考音频）")
        base = (CFG.get("gpt_url") or "http://127.0.0.1:9880").rstrip("/")
        qs = {
            "text": text,
            "text_lang": "zh",
            "ref_audio_path": os.path.abspath(ref["path"]),
            "prompt_text": (ref.get("ref_text") or "").strip(),
            "prompt_lang": "zh",
            "speed_factor": round(float(speed or 1.0), 2),
            "temperature": float(params.get("temperature") or 1.0),
            "top_p": float(params.get("top_p") or 1.0),
            "top_k": int(params.get("top_k") or 5),
            "parallel_infer": "true",
            "repetition_penalty": "1.35",
            "streaming_mode": "0",
        }
        if emotion:
            # GPT-SoVITS v3/v4/v5 部分版本支持情绪提示；不支持时会忽略或由 api 返回错误时去掉重试
            qs["prompt_text"] = (qs["prompt_text"] + " " + emotion).strip() if False else qs["prompt_text"]
        url = base + "/tts?" + urllib.parse.urlencode(qs)
        req = urllib.request.Request(url, headers={"User-Agent": "Solace-Studio/1.0"})
        try:
            code, ctype, body = http_bytes(req, timeout=180)
        except urllib.error.HTTPError as e:
            msg = e.read().decode("utf-8", "ignore")[:300]
            raise RuntimeError("GPT-SoVITS 返回 HTTP %d：%s（请确认 api_v2.py 已启动且已加载模型权重）" % (e.code, msg))
        except Exception as e:
            raise RuntimeError("连不上 GPT-SoVITS（%s）：请点下方「一键启动 GPT-SoVITS」或在「引擎与设置」检查地址" % e)
        if body[:4] != b"RIFF":
            raise RuntimeError("GPT-SoVITS 没有返回有效 WAV 音频：%s" % body[:200].decode("utf-8", "ignore"))
        return body

    if engine == "fish":
        if not ref or not os.path.isfile(ref["path"]):
            raise RuntimeError("请先选择一个参考声线")
        base = (CFG.get("fish_url") or "http://127.0.0.1:8080").rstrip("/")
        url = base if base.endswith("/v1/tts") else base + "/v1/tts"
        b64 = base64.b64encode(open(ref["path"], "rb").read()).decode("ascii")
        payload = {
            "text": text,
            "format": "wav",
            "references": [{"audio": b64, "text": (ref.get("ref_text") or "").strip()}],
            "temperature": float(params.get("temperature") or 0.7),
            "top_p": float(params.get("top_p") or 0.7),
            "normalize": True,
        }
        req = urllib.request.Request(
            url, data=json.dumps(payload).encode("utf-8"), method="POST",
            headers={"Content-Type": "application/json"}
        )
        try:
            code, ctype, body = http_bytes(req, timeout=300)
        except urllib.error.HTTPError as e:
            raise RuntimeError("Fish Speech 返回 HTTP %d：%s" % (e.code, e.read().decode("utf-8", "ignore")[:300]))
        except Exception as e:
            raise RuntimeError("连不上 Fish Speech（%s），请确认本地服务已启动且地址正确" % e)
        if body[:4] != b"RIFF":
            raise RuntimeError("Fish Speech 返回的内容不是 WAV：%s" % body[:200].decode("utf-8", "ignore"))
        return body

    if engine == "cosyvoice":
        if not ref or not os.path.isfile(ref["path"]):
            raise RuntimeError("请先选择一个参考声线")
        base = (CFG.get("cosy_url") or "http://127.0.0.1:50000").rstrip("/")
        url = base + "/inference_zero_shot"
        with open(ref["path"], "rb") as f:
            fb = f.read()
        body_b, ctype = build_multipart(
            {"tts_text": text, "prompt_text": (ref.get("ref_text") or "").strip()},
            "prompt_wav", "prompt.wav", fb
        )
        req = urllib.request.Request(url, data=body_b, method="POST", headers={"Content-Type": ctype})
        try:
            code, rctype, body = http_bytes(req, timeout=300)
        except urllib.error.HTTPError as e:
            raise RuntimeError("CosyVoice 返回 HTTP %d：%s（确认启动的是 runtime/python/fastapi/server.py）" % (e.code, e.read().decode("utf-8", "ignore")[:200]))
        except Exception as e:
            raise RuntimeError("连不上 CosyVoice FastAPI 服务（%s）" % e)
        # CosyVoice fastapi 直接流式返回 wav（可能流式分段，多段 wav 头需 ffmpeg 兜底）
        tmp_out = os.path.join(UPLOAD_DIR, uid("cv_raw") + ".wav")
        with open(tmp_out, "wb") as f:
            f.write(body)
        try:
            # 尝试直接读；若非标准单头 wav 则 ffmpeg 统一转码修复
            if not body.startswith(b"RIFF") or b"fmt " not in body[:44]:
                fixed = tmp_out + ".fixed.wav"
                convert_to_wav(tmp_out, fixed, 24000)
                os.replace(fixed, tmp_out)
            elif body.count(b"RIFF") > 1:
                fixed = tmp_out + ".fixed.wav"
                convert_to_wav(tmp_out, fixed, 24000)
                os.replace(fixed, tmp_out)
            with open(tmp_out, "rb") as f:
                return f.read()
        finally:
            try:
                os.remove(tmp_out)
            except Exception:
                pass

    if engine == "openai_tts":
        base = (CFG.get("openai_tts_url") or "").rstrip("/")
        if base.endswith("/audio/speech"):
            url = base
        elif base.endswith("/v1"):
            url = base + "/audio/speech"
        else:
            url = base + "/v1/audio/speech"
        v_name = CFG.get("openai_tts_voice") or "alloy"
        if v_name == "ref_name" and ref:
            v_name = ref.get("name") or v_name
        payload = {
            "model": CFG.get("openai_tts_model") or "tts-1",
            "voice": v_name,
            "input": text,
            "speed": float(speed or 1.0),
            "response_format": "wav",
        }
        headers = {"Content-Type": "application/json"}
        if CFG.get("openai_tts_key"):
            headers["Authorization"] = "Bearer " + CFG["openai_tts_key"]
        req = urllib.request.Request(url, data=json.dumps(payload).encode("utf-8"), method="POST", headers=headers)
        try:
            code, ctype, body = http_bytes(req, timeout=180)
        except Exception as e:
            raise RuntimeError("OpenAI 兼容 TTS 请求失败（%s）：请检查「引擎与设置」里的地址与模型名" % e)
        if body[:4] != b"RIFF":
            raise RuntimeError("接口未返回 WAV（可能默认返回 MP3，请服务端设置 response_format=wav）：%s" % body[:120])
        return body

    if engine == "custom_cmd":
        tpl = (CFG.get("custom_cmd") or "").strip()
        if not tpl:
            raise RuntimeError("还没配置自定义命令行模板，请到「引擎与设置」填写")
        if not ref or not os.path.isfile(ref["path"]):
            raise RuntimeError("请先选择一个参考声线")
        tid = uid("cmd")
        text_file = os.path.join(UPLOAD_DIR, tid + ".txt")
        out_wav = os.path.join(UPLOAD_DIR, tid + "_out.wav")
        with open(text_file, "w", encoding="utf-8") as f:
            f.write(text)
        cmd = (tpl.replace("{text_file}", '"%s"' % text_file)
                  .replace("{text}", text.replace('"', "'"))
                  .replace("{ref}", '"%s"' % os.path.abspath(ref["path"]))
                  .replace("{ref_text}", (ref.get("ref_text") or "").replace('"', "'"))
                  .replace("{output}", '"%s"' % out_wav)
                  .replace("{speed}", str(float(speed or 1.0))))
        try:
            run_shell(cmd, 600)
            if not os.path.isfile(out_wav) or os.path.getsize(out_wav) < 44:
                raise RuntimeError("自定义命令跑完但没生成 {output} 文件")
            fixed = out_wav + ".f.wav"
            convert_to_wav(out_wav, fixed, 24000)
            with open(fixed, "rb") as f:
                return f.read()
        finally:
            for p in (text_file, out_wav, out_wav + ".f.wav"):
                try:
                    if os.path.exists(p):
                        os.remove(p)
                except Exception:
                    pass

    raise RuntimeError("未知的引擎：" + engine)


def run_shell(cmd_str, timeout=600):
    kwargs = dict(shell=True, capture_output=True, timeout=timeout)
    if sys.platform.startswith("win"):
        kwargs["creationflags"] = 0x08000000
    proc = subprocess.run(cmd_str, **kwargs)
    if proc.returncode != 0:
        err = (proc.stderr or b"").decode("utf-8", "ignore") or (proc.stderr or b"").decode("gbk", "ignore")
        raise RuntimeError("命令返回错误码 %d：%s" % (proc.returncode, err[-400:]))
    return proc


def create_take(text, engine, ref, emotion, params, kind="tts", sing_source_path=None, sing_pitch=0.0):
    """完整流水线：引擎/翻唱生成原始干声 -> ffmpeg 后期调音台 -> WAV + MP3 + 波形。"""
    tid = uid("take")
    raw_wav = os.path.join(TAKE_DIR, tid + "_raw.wav")
    out_wav = os.path.join(TAKE_DIR, tid + ".wav")
    out_mp3 = os.path.join(TAKE_DIR, tid + ".mp3")

    if kind == "sing":
        if not sing_source_path or not os.path.isfile(sing_source_path):
            raise RuntimeError("请先选择要翻唱的歌曲音频或视频文件")
        conv_in = os.path.join(UPLOAD_DIR, tid + "_conv_in.wav")
        convert_to_wav(sing_source_path, conv_in, 44100)
        rvc_cmd = (CFG.get("rvc_command") or "").strip()
        rvc_http = (CFG.get("rvc_http_url") or "").strip()
        if rvc_http:
            b64 = base64.b64encode(open(conv_in, "rb").read()).decode("ascii")
            body_b = json.dumps({"audio_base64": b64, "pitch": float(sing_pitch or 0.0)}).encode("utf-8")
            req = urllib.request.Request(rvc_http, data=body_b, method="POST", headers={"Content-Type": "application/json"})
            try:
                code, ctype, body = http_bytes(req, timeout=600)
            except urllib.error.HTTPError as e:
                raise RuntimeError("翻唱服务返回 HTTP %d：%s" % (e.code, e.read().decode("utf-8", "ignore")[:250]))
            if body[:1] == b"{":
                obj = json.loads(body.decode("utf-8", "ignore"))
                body = base64.b64decode(obj.get("audio_base64") or "")
            if len(body) < 44:
                raise RuntimeError("翻唱接口返回内容不是有效音频")
            with open(raw_wav, "wb") as f:
                f.write(body)
            fixed = raw_wav + ".fix.wav"
            convert_to_wav(raw_wav, fixed, 44100)
            os.replace(fixed, raw_wav)
        elif rvc_cmd:
            if "{input}" not in rvc_cmd or "{output}" not in rvc_cmd:
                raise RuntimeError("rvc_command 必须包含 {input} 和 {output} 占位符")
            cmd = (rvc_cmd.replace("{input}", '"%s"' % conv_in)
                          .replace("{output}", '"%s"' % raw_wav)
                          .replace("{pitch}", str(float(sing_pitch or 0.0))))
            run_shell(cmd, 900)
            if not os.path.isfile(raw_wav) or os.path.getsize(raw_wav) < 44:
                raise RuntimeError("翻唱命令执行完没有生成输出文件，请检查模板里的 {output} 路径是否正确")
        else:
            raise RuntimeError("还没配置翻唱后端：请到「引擎与设置」底部填写 rvc_command 或 rvc_http_url")
        try:
            os.remove(conv_in)
        except Exception:
            pass
        eng_name = "AI 翻唱 (RVC)"
    else:
        eng_name = ENGINE_LABELS.get(engine, engine)
        wav_bytes = synth_with_engine(engine, text, ref, emotion, float(params.get("speed") or 1.0), params)
        with open(raw_wav, "wb") as f:
            f.write(wav_bytes)
        # 统一转成标准 wav（部分引擎输出 16bit/32bit/多声道）
        tmp_norm = raw_wav + ".norm.wav"
        convert_to_wav(raw_wav, tmp_norm, 32000)
        os.replace(tmp_norm, raw_wav)

    dur, sr, peaks = process_take_dsp(raw_wav, out_wav, out_mp3, params)
    ref_name = ref.get("name") if ref else ""
    item = {
        "id": tid,
        "kind": kind,
        "title": ((text[:22] + ("…" if len(text) > 22 else "")) if kind != "sing" else ("翻唱 · " + os.path.splitext(os.path.basename(sing_source_path or ""))[0][:18])),
        "text": text if kind != "sing" else "",
        "source_file": os.path.basename(sing_source_path) if sing_source_path else "",
        "engine": engine if kind != "sing" else "rvc_sing",
        "engine_label": eng_name,
        "ref_id": ref["id"] if ref else "",
        "ref_name": ref_name,
        "ref_text": (ref.get("ref_text") or "") if ref else "",
        "emotion": emotion or "",
        "params": dict(params),
        "sing_pitch": sing_pitch,
        "duration": dur,
        "peaks": peaks,
        "starred": False,
        "pushed_count": 0,
        "created_at": int(time.time()),
    }
    with STATE_LOCK:
        META["takes"].insert(0, item)
        META["takes"] = META["takes"][:300]
        save_meta()
    return item


def public_take(t):
    d = {k: v for k, v in t.items()}
    d["wav_url"] = "/media/take_wav?id=" + t["id"]
    d["mp3_url"] = "/media/take_mp3?id=" + t["id"]
    return d


def public_ref(r):
    return {
        "id": r["id"], "name": r["name"], "ref_text": r.get("ref_text") or "",
        "duration": r.get("duration") or 0, "peaks": r.get("peaks") or [],
        "created_at": r.get("created_at"), "is_system": bool(r.get("is_system")),
        "wav_url": "/media/ref_wav?id=" + r["id"],
    }


# ---------------- 手机 App 收件箱（推送下发） ----------------

def push_take_to_phone(take_id):
    with STATE_LOCK:
        take = next((t for t in META["takes"] if t["id"] == take_id), None)
        if not take:
            raise RuntimeError("找不到这条语音记录")
        push_id = uid("push")
        entry = {
            "id": push_id,
            "take_id": take["id"],
            "title": take["title"],
            "text": take.get("text") or "",
            "duration": take.get("duration") or 0,
            "engine_label": take.get("engine_label") or "",
            "ref_id": take.get("ref_id") or "",
            "ref_text": take.get("ref_text") or "",
            "ts": int(time.time()),
        }
        META["inbox"].insert(0, entry)
        META["inbox"] = META["inbox"][:100]
        take["pushed_count"] = int(take.get("pushed_count") or 0) + 1
        save_meta()
    return entry


# ---------------- 引擎健康检测与 GPT-SoVITS 管理 ----------------

def detect_lan_ips():
    ips = []
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ips.append(s.getsockname()[0])
        s.close()
    except Exception:
        pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if ip not in ips and not ip.startswith("127."):
                ips.append(ip)
    except Exception:
        pass
    # 优先真实局域网 192.168/10.x 排前面
    ips.sort(key=lambda x: (0 if (x.startswith("192.168.") or x.startswith("10.")) else 1, x))
    return ips


def engine_status(force=False):
    now = time.time()
    if not force and HEALTH_CACHE["data"] is not None and now - HEALTH_CACHE["ts"] < 5.0:
        return HEALTH_CACHE["data"]
    from concurrent.futures import ThreadPoolExecutor
    res = {}

    def probe_one(args):
        key, u = args
        try:
            req = urllib.request.Request(u, headers={"User-Agent": "Solace-Studio/1.0"})
            code, ctype, body = http_bytes(req, timeout=1.5)
            detail = "HTTP %d" % code
            try:
                o = json.loads(body.decode("utf-8", "ignore"))
                if isinstance(o, dict):
                    detail = str(o.get("msg") or o.get("message") or o.get("status") or detail)[:40]
            except Exception:
                pass
            return key, {"ok": (200 <= code < 500), "detail": detail}
        except Exception:
            return key, {"ok": False, "detail": "未连接"}

    targets = [
        ("gpt_sovits", (CFG.get("gpt_url") or "http://127.0.0.1:9880").rstrip("/") + "/docs"),
        ("fish", (CFG.get("fish_url") or "http://127.0.0.1:8080").rstrip("/") + "/v1/health"),
        ("cosyvoice", (CFG.get("cosy_url") or "http://127.0.0.1:50000").rstrip("/") + "/docs"),
        ("openai_tts", (CFG.get("openai_tts_url") or "http://127.0.0.1:8000/v1").rstrip("/") + "/models"),
    ]
    with ThreadPoolExecutor(max_workers=4) as ex:
        for k, v in ex.map(probe_one, targets):
            res[k] = v
    rvc_ok = bool((CFG.get("rvc_command") or "").strip() or (CFG.get("rvc_http_url") or "").strip())
    res["rvc"] = {"ok": rvc_ok, "detail": "已配置" if rvc_ok else "未配置"}
    HEALTH_CACHE["data"] = res
    HEALTH_CACHE["ts"] = now
    return res


def launch_gpt_sovits():
    global GPT_PROC
    gd = (CFG.get("gpt_dir") or "").strip().strip('"')
    if not gd or not os.path.isdir(gd):
        raise RuntimeError("请先在「引擎与设置」里填写 GPT-SoVITS 整合包所在的文件夹路径")
    api_py = None
    for cand in ("api_v2.py", os.path.join("GPT_SoVITS", "api_v2.py"), os.path.join("api", "api_v2.py")):
        p = os.path.join(gd, cand)
        if os.path.isfile(p):
            api_py = p
            break
    if not api_py:
        raise RuntimeError("在该目录没找到 api_v2.py（已查找根目录与 GPT_SoVITS/ 子目录）：" + gd)
    py = (CFG.get("gpt_python") or "").strip().strip('"')
    if not py or not os.path.isfile(py):
        for cand in (os.path.join(gd, "runtime", "python.exe"), os.path.join(gd, "runtime", "pythonw.exe"), os.path.join(gd, "venv", "Scripts", "python.exe")):
            if os.path.isfile(cand):
                py = cand
                break
    if not py or not os.path.isfile(py):
        py = sys.executable
    log_path = os.path.join(DATA_DIR, "gptsovits_api.log")
    lf = open(log_path, "ab")
    # 工作目录设为 GPT-SoVITS 整合包根目录，保证相对模型路径正确
    cwd = gd if api_py == os.path.join(gd, "api_v2.py") else os.path.dirname(api_py)
    env = dict(os.environ)
    env["PYTHONUNBUFFERED"] = "1"
    proc = subprocess.Popen(
        [py, "-u", api_py, "-a", "127.0.0.1", "-p", "9880"],
        cwd=gd, stdout=lf, stderr=subprocess.STDOUT, env=env,
        creationflags=0x00000010 | 0x08000000 if sys.platform.startswith("win") else 0  # CREATE_NEW_CONSOLE (独立窗口看日志)
    )
    GPT_PROC = proc
    return {"pid": proc.pid, "python": py, "script": api_py, "log": log_path}


def scan_gpt_weights():
    gd = (CFG.get("gpt_dir") or "").strip().strip('"')
    out = {"gpt": [], "sovits": []}
    if not gd or not os.path.isdir(gd):
        return out
    for root, dirs, files in os.walk(gd):
        rel = os.path.relpath(root, gd).lower()
        depth = 0 if rel == "." else rel.count(os.sep) + 1
        if depth > 3:
            dirs[:] = []
            continue
        for fn in files:
            low = fn.lower()
            full = os.path.join(root, fn)
            if low.endswith(".ckpt") and ("gpt_weights" in root.lower() or True):
                if low.endswith(".ckpt") and "s2" not in low[:2]:
                    out["gpt"].append(full)
            elif low.endswith(".pth") and ("sovits_weights" in root.lower() or "s2" in low[:3]):
                out["sovits"].append(full)
    out["gpt"] = sorted(set(out["gpt"]))[:200]
    out["sovits"] = sorted(set(out["sovits"]))[:200]
    return out


def switch_gpt_weight(kind, weights_path):
    if not weights_path or not os.path.isfile(weights_path):
        raise RuntimeError("权重文件不存在：" + weights_path)
    base = (CFG.get("gpt_url") or "http://127.0.0.1:9880").rstrip("/")
    ep = "/set_gpt_weights" if kind == "gpt" else "/set_sovits_weights"
    url = base + ep + "?" + urllib.parse.urlencode({"weights_path": os.path.abspath(weights_path)})
    req = urllib.request.Request(url, headers={"User-Agent": "Solace-Studio/1.0"})
    code, ctype, body = http_bytes(req, timeout=120)
    if not (200 <= code < 300):
        raise RuntimeError("切换权重失败 HTTP %d：%s" % (code, body[:200].decode("utf-8", "ignore")))
    with STATE_LOCK:
        if kind == "gpt":
            CFG["gpt_weights_path"] = weights_path
        else:
            CFG["sovits_weights_path"] = weights_path
        save_config()
    return {"ok": True, "detail": body[:150].decode("utf-8", "ignore")}


# ---------------- HTTP 服务 ----------------

MIME_MAP = {".html": "text/html; charset=utf-8", ".js": "application/javascript; charset=utf-8", ".css": "text/css; charset=utf-8", ".png": "image/png", ".svg": "image/svg+xml", ".ico": "image/x-icon"}


class StudioHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        # 静音健康轮询日志，避免刷屏
        msg = fmt % args
        if "/health" in msg or "/api/health" in msg:
            return
        sys.stdout.write("[%s] %s\n" % (time.strftime("%H:%M:%S"), msg))
        sys.stdout.flush()

    def _cors(self):
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Headers", "Content-Type, X-Filename")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Connection", "close")
        self.close_connection = True

    def _send_json(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        try:
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self._cors()
            self.end_headers()
            self.wfile.write(body)
            self.wfile.flush()
        except OSError:
            pass

    def _send_bytes(self, code, data, ctype):
        try:
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(data)))
            self._cors()
            self.end_headers()
            self.wfile.write(data)
            self.wfile.flush()
        except OSError:
            pass

    def _send_file_range(self, path, download_name=None):
        if not os.path.isfile(path):
            self._send_json(404, {"error": "文件不存在"})
            return
        size = os.path.getsize(path)
        ext = os.path.splitext(path)[1].lower()
        ctype = "audio/wav" if ext == ".wav" else ("audio/mpeg" if ext == ".mp3" else "application/octet-stream")
        rng = self.headers.get("Range")
        start, end = 0, size - 1
        code = 200
        if rng and rng.startswith("bytes="):
            try:
                part = rng[6:].split("-")
                start = int(part[0] or 0)
                if len(part) > 1 and part[1]:
                    end = min(end, int(part[1]))
                code = 206
            except Exception:
                start, end = 0, size - 1
        length = max(0, end - start + 1)
        try:
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Length", str(length))
            if download_name:
                self.send_header("Content-Disposition", 'attachment; filename="%s"' % download_name)
            self._cors()
            self.end_headers()
            with open(path, "rb") as f:
                f.seek(start)
                rem = length
                while rem > 0:
                    chunk = f.read(min(65536, rem))
                    if not chunk:
                        break
                    self.wfile.write(chunk)
                    rem -= len(chunk)
            self.wfile.flush()
        except OSError:
            pass

    def do_OPTIONS(self):
        self._send_json(200, {"ok": True})

    def do_GET(self):
        try:
            parsed = urllib.parse.urlparse(self.path)
            path = parsed.path
            qs = {k: v[0] for k, v in urllib.parse.parse_qs(parsed.query).items()}

            if path in ("/", "/index.html"):
                idx = os.path.join(WEB_DIR, "index.html")
                with open(idx, "rb") as f:
                    self._send_bytes(200, f.read(), "text/html; charset=utf-8")
                return
            if path.startswith("/static/"):
                rel = path[len("/static/"):].replace("..", "")
                fp = os.path.join(WEB_DIR, rel)
                if os.path.isfile(fp):
                    self._send_file_range(fp)
                else:
                    self._send_json(404, {"error": "not found"})
                return

            # ---- 手机 App 兼容接口 ----
            if path == "/health":
                ref = get_ref_by_id(CFG.get("active_ref_id"))
                st = engine_status()
                eng = CFG.get("active_engine") or "gpt_sovits"
                rvc_ready = st.get("rvc", {}).get("ok", False)
                self._send_json(200, {
                    "status": "ok",
                    "backend": "Solace Studio · " + ENGINE_LABELS.get(eng, eng),
                    "ref_loaded": bool(ref and os.path.isfile(ref["path"])),
                    "device": "PC GPU (RTX 2070 Super / 本机)",
                    "sing_ready": rvc_ready,
                    "studio": True,
                })
                return

            if path == "/solace/inbox":
                with STATE_LOCK:
                    items = list(META["inbox"][:60])
                out = []
                for it in items:
                    ref_id = it.get("ref_id") or ""
                    has_ref = bool(ref_id and get_ref_by_id(ref_id))
                    out.append({
                        "id": it["id"], "title": it["title"], "text": it.get("text") or "",
                        "duration": it.get("duration") or 0, "engine_label": it.get("engine_label") or "",
                        "ref_id": ref_id, "ref_text": it.get("ref_text") or "", "ts": it["ts"],
                        "has_ref": has_ref,
                    })
                self._send_json(200, {"studio": True, "items": out})
                return

            if path == "/solace/inbox_wav":
                pid = qs.get("id") or ""
                with STATE_LOCK:
                    ent = next((e for e in META["inbox"] if e["id"] == pid), None)
                    t = next((t for t in META["takes"] if ent and t["id"] == ent["take_id"]), None) if ent else None
                if not t:
                    self._send_json(404, {"error": "找不到该语音"})
                    return
                self._send_file_range(os.path.join(TAKE_DIR, t["id"] + ".wav"))
                return

            if path == "/solace/ref_wav":
                rid = qs.get("id") or ""
                r = None
                with STATE_LOCK:
                    r = next((x for x in META["refs"] if x["id"] == rid), None)
                if r and os.path.isfile(r["path"]):
                    self._send_file_range(r["path"])
                else:
                    self._send_json(404, {"error": "找不到该参考音"})
                return

            # ---- 音频媒体流（网页播放器用） ----
            if path in ("/media/take_wav", "/media/take_mp3"):
                tid = qs.get("id") or ""
                with STATE_LOCK:
                    t = next((x for x in META["takes"] if x["id"] == tid), None)
                if not t:
                    self._send_json(404, {"error": "语音不存在"})
                    return
                ext = ".wav" if path.endswith("take_wav") else ".mp3"
                dl = qs.get("dl")
                self._send_file_range(os.path.join(TAKE_DIR, t["id"] + ext), download_name=(("solace_%s%s" % (t["id"][-6:], ext)) if dl else None))
                return

            if path == "/media/ref_wav":
                rid = qs.get("id") or ""
                with STATE_LOCK:
                    r = next((x for x in META["refs"] if x["id"] == rid), None)
                if not r or not os.path.isfile(r["path"]):
                    self._send_json(404, {"error": "参考音不存在"})
                    return
                self._send_file_range(r["path"])
                return

            if path == "/media/sing_source":
                fn = os.path.basename(qs.get("f") or "")
                fp = os.path.join(UPLOAD_DIR, fn)
                self._send_file_range(fp)
                return

            # ---- Studio 数据 API ----
            if path == "/api/state":
                force = qs.get("refresh") == "1"
                st = engine_status(force)
                with STATE_LOCK:
                    refs = [public_ref(r) for r in META["refs"]]
                    takes = [public_take(t) for t in META["takes"]]
                    pushed = list(META["inbox"][:40])
                ips = detect_lan_ips()
                phone_urls = ["http://%s:8765" % ip for ip in ips if ip.startswith("192.168.") or ip.startswith("10.") or ip.startswith("172.")]
                if not phone_urls and ips:
                    phone_urls = ["http://%s:8765" % ips[0]]
                self._send_json(200, {
                    "studio": "solace-studio",
                    "config": {k: v for k, v in CFG.items()},
                    "refs": refs,
                    "takes": takes,
                    "pushed": pushed,
                    "engines": st,
                    "engine_labels": ENGINE_LABELS,
                    "lan_ips": ips,
                    "phone_urls": phone_urls,
                    "port": PORT,
                })
                return

            if path == "/api/weights":
                self._send_json(200, scan_gpt_weights())
                return

            self._send_json(404, {"error": "not found"})
        except Exception as e:
            self._send_json(500, {"error": str(e)})

    def _read_body(self):
        length = int(self.headers.get("Content-Length") or 0)
        if length > 500 * 1024 * 1024:
            raise RuntimeError("上传文件过大（上限 500MB）")
        return self.rfile.read(length) if length > 0 else b""

    def do_POST(self):
        try:
            parsed = urllib.parse.urlparse(self.path)
            path = parsed.path
            qs = {k: v[0] for k, v in urllib.parse.parse_qs(parsed.query).items()}
            ctype = (self.headers.get("Content-Type") or "").lower()
            raw_body = self._read_body()

            def jbody():
                return json.loads(raw_body.decode("utf-8") or "{}")

            # ---- 手机 App 兼容写入接口 ----
            if path == "/set_ref":
                o = jbody()
                b64 = o.get("audio_base64") or ""
                if not b64:
                    self._send_json(400, {"error": "audio_base64 为空"})
                    return
                item = import_media_to_ref(base64.b64decode(b64), "phone_ref.wav", "手机传来的参考音", o.get("ref_text") or "", max_sec=20.0, trim=True)
                item["is_system"] = True
                with STATE_LOCK:
                    # 标记为手机当前专用样本，排在最前作为电脑当前声线
                    for r in META["refs"]:
                        if r["id"] == item["id"]:
                            r["is_system"] = True
                    CFG["active_ref_id"] = item["id"]
                    save_meta()
                    save_config()
                self._send_json(200, {"ok": True, "ref_loaded": True, "id": item["id"]})
                return

            if path == "/tts":
                o = jbody()
                text = (o.get("text") or "").strip()
                emotion = (o.get("emotion") or "").strip()
                speed = float(o.get("speed") or CFG["default_params"]["speed"] or 1.0)
                ref = get_ref_by_id(CFG.get("active_ref_id"))
                t = create_take(text, CFG.get("active_engine"), ref, emotion, dict(CFG["default_params"], speed=speed), kind="tts")
                self._send_file_range(os.path.join(TAKE_DIR, t["id"] + ".wav"))
                return

            if path == "/sing":
                o = jbody()
                b64 = o.get("audio_base64") or ""
                if not b64:
                    self._send_json(400, {"error": "audio_base64 为空"})
                    return
                src = os.path.join(UPLOAD_DIR, uid("sing_in") + ".wav")
                with open(src, "wb") as f:
                    f.write(base64.b64decode(b64))
                t = create_take("", "rvc_sing", None, "", dict(CFG["default_params"]), kind="sing", sing_source_path=src, sing_pitch=float(o.get("pitch") or 0.0))
                self._send_file_range(os.path.join(TAKE_DIR, t["id"] + ".wav"))
                return

            # ---- Studio GUI API ----
            if path == "/api/config":
                o = jbody()
                allowed = set(DEFAULT_CONFIG.keys())
                with STATE_LOCK:
                    for k, v in o.items():
                        if k not in allowed:
                            continue
                        if k == "default_params" and isinstance(v, dict):
                            CFG["default_params"].update(v)
                        else:
                            CFG[k] = v
                    save_config()
                HEALTH_CACHE["ts"] = 0.0
                self._send_json(200, {"ok": True})
                return

            if path == "/api/engine_status":
                self._send_json(200, engine_status(force=True))
                return

            if path == "/api/refs/upload":
                filename = urllib.parse.unquote(qs.get("filename") or "audio.wav")
                item = import_media_to_ref(
                    raw_body, filename,
                    urllib.parse.unquote(qs.get("name") or ""),
                    urllib.parse.unquote(qs.get("ref_text") or ""),
                    max_sec=float(qs.get("max_sec") or 20.0),
                    trim=(qs.get("trim") != "0"),
                )
                self._send_json(200, {"ok": True, "ref": public_ref(item)})
                return

            if path == "/api/audio/upload":
                # 翻唱用的歌曲/伴奏上传（不裁剪人声、不改名进参考库）
                filename = urllib.parse.unquote(qs.get("filename") or "song.wav")
                ext = os.path.splitext(filename)[1].lower() or ".wav"
                saved = os.path.join(UPLOAD_DIR, uid("song") + ext)
                with open(saved, "wb") as f:
                    f.write(raw_body)
                wav_probe = os.path.join(UPLOAD_DIR, os.path.splitext(os.path.basename(saved))[0] + "_p.wav")
                convert_to_wav(saved, wav_probe, 44100)
                dur, sr, peaks = wav_info_and_peaks(wav_probe)
                try:
                    os.remove(wav_probe)
                except Exception:
                    pass
                self._send_json(200, {"ok": True, "file": os.path.basename(saved), "filename": filename, "duration": dur, "peaks": peaks, "url": "/media/sing_source?f=" + os.path.basename(saved)})
                return

            if path == "/api/refs/update":
                o = jbody()
                rid = o.get("id")
                with STATE_LOCK:
                    for r in META["refs"]:
                        if r["id"] == rid:
                            if "name" in o:
                                r["name"] = str(o["name"]).strip()[:60] or r["name"]
                            if "ref_text" in o:
                                r["ref_text"] = str(o["ref_text"]).strip()
                            break
                    if o.get("set_active"):
                        CFG["active_ref_id"] = rid
                    save_meta()
                    save_config()
                self._send_json(200, {"ok": True})
                return

            if path == "/api/refs/delete":
                o = jbody()
                rid = o.get("id")
                with STATE_LOCK:
                    r = next((x for x in META["refs"] if x["id"] == rid), None)
                    META["refs"] = [x for x in META["refs"] if x["id"] != rid]
                    if r and not r.get("is_system"):
                        try:
                            os.remove(r["path"])
                        except Exception:
                            pass
                    if CFG.get("active_ref_id") == rid:
                        CFG["active_ref_id"] = META["refs"][0]["id"] if META["refs"] else ""
                    save_meta()
                    save_config()
                self._send_json(200, {"ok": True})
                return

            if path == "/api/synth":
                o = jbody()
                engine = o.get("engine") or CFG.get("active_engine") or "gpt_sovits"
                ref = get_ref_by_id(o.get("ref_id") or CFG.get("active_ref_id"))
                params = dict(CFG["default_params"])
                params.update(o.get("params") or {})
                text = (o.get("text") or "").strip()
                lines = [l.strip() for l in text.splitlines() if l.strip()]
                if not lines:
                    raise RuntimeError("请输入要合成的文本")
                takes = []
                for ln in (lines if o.get("split_lines") else [text]):
                    t = create_take(ln, engine, ref, o.get("emotion") or "", params, kind="tts")
                    takes.append(public_take(t))
                self._send_json(200, {"ok": True, "takes": takes})
                return

            if path == "/api/retune":
                o = jbody()
                with STATE_LOCK:
                    src_t = next((t for t in META["takes"] if t["id"] == (o.get("id") or "")), None)
                if not src_t:
                    raise RuntimeError("找不到原语音版本")
                raw_wav = os.path.join(TAKE_DIR, src_t["id"] + "_raw.wav")
                if not os.path.isfile(raw_wav):
                    raise RuntimeError("该版本的原始干声文件不存在，无法重新调音")
                tid = uid("take")
                out_wav = os.path.join(TAKE_DIR, tid + ".wav")
                out_mp3 = os.path.join(TAKE_DIR, tid + ".mp3")
                params = dict(src_t.get("params") or CFG["default_params"])
                params.update(o.get("params") or {})
                dur, sr, peaks = process_take_dsp(raw_wav, out_wav, out_mp3, params)
                new_item = dict(src_t)
                new_item.update({
                    "id": tid, "title": src_t["title"][:20] + " · 微调",
                    "params": params, "duration": dur, "peaks": peaks,
                    "pushed_count": 0, "created_at": int(time.time()), "starred": False,
                })
                shutil.copyfile(raw_wav, os.path.join(TAKE_DIR, tid + "_raw.wav"))
                with STATE_LOCK:
                    META["takes"].insert(0, new_item)
                    save_meta()
                self._send_json(200, {"ok": True, "take": public_take(new_item)})
                return

            if path == "/api/sing":
                o = jbody()
                fn = os.path.basename(o.get("file") or "")
                src = os.path.join(UPLOAD_DIR, fn)
                params = dict(CFG["default_params"])
                params.update(o.get("params") or {})
                t = create_take("", "rvc_sing", None, "", params, kind="sing", sing_source_path=src, sing_pitch=float(o.get("pitch") or 0.0))
                self._send_json(200, {"ok": True, "take": public_take(t)})
                return

            if path == "/api/takes/star":
                o = jbody()
                with STATE_LOCK:
                    for t in META["takes"]:
                        if t["id"] == o.get("id"):
                            t["starred"] = bool(o.get("starred"))
                    save_meta()
                self._send_json(200, {"ok": True})
                return

            if path == "/api/takes/rename":
                o = jbody()
                with STATE_LOCK:
                    for t in META["takes"]:
                        if t["id"] == o.get("id"):
                            t["title"] = str(o.get("title") or "").strip()[:60] or t["title"]
                    save_meta()
                self._send_json(200, {"ok": True})
                return

            if path == "/api/takes/delete":
                o = jbody()
                tid = o.get("id")
                with STATE_LOCK:
                    META["takes"] = [t for t in META["takes"] if t["id"] != tid]
                    for ext in (".wav", ".mp3", "_raw.wav"):
                        try:
                            os.remove(os.path.join(TAKE_DIR, tid + ext))
                        except Exception:
                            pass
                    save_meta()
                self._send_json(200, {"ok": True})
                return

            if path == "/api/push":
                o = jbody()
                ent = push_take_to_phone(o.get("take_id") or "")
                with STATE_LOCK:
                    pushed = list(META["inbox"][:40])
                    takes = [public_take(t) for t in META["takes"]]
                self._send_json(200, {"ok": True, "entry": ent, "pushed": pushed, "takes": takes})
                return

            if path == "/api/push/delete":
                o = jbody()
                with STATE_LOCK:
                    META["inbox"] = [e for e in META["inbox"] if e["id"] != o.get("id")]
                    save_meta()
                self._send_json(200, {"ok": True})
                return

            if path == "/api/gptsovits/launch":
                info = launch_gpt_sovits()
                self._send_json(200, {"ok": True, "info": info})
                return

            if path == "/api/gptsovits/weights":
                self._send_json(200, {"ok": True, **scan_gpt_weights()})
                return

            if path == "/api/gptsovits/set_weight":
                o = jbody()
                r = switch_gpt_weight(o.get("kind") or "sovits", o.get("path") or "")
                self._send_json(200, {"ok": True, "result": r})
                return

            if path == "/api/browse_folder":
                # 在电脑桌面上弹原生 Windows 文件夹选择框（PowerShell 内置 WinForms，无需第三方库）
                with PICK_LOCK:
                    ps_cmd = (
                        "Add-Type -AssemblyName System.Windows.Forms; "
                        "$f = New-Object System.Windows.Forms.FolderBrowserDialog; "
                        "$f.Description = '请选择文件夹'; "
                        "if ($f.ShowDialog() -eq 'OK') { [Console]::Out.Write($f.SelectedPath) }"
                    )
                    kwargs = dict(capture_output=True, timeout=120)
                    proc = subprocess.run(["powershell.exe", "-NoProfile", "-STA", "-Command", ps_cmd], **kwargs)
                    out = proc.stdout.decode("utf-8", "ignore") or proc.stdout.decode("gbk", "ignore")
                    self._send_json(200, {"ok": True, "path": out.strip()})
                return

            self._send_json(404, {"error": "not found"})
        except Exception as e:
            self._send_json(400, {"error": str(e)})


PORT = 8765


def open_app_window(port):
    url = "http://127.0.0.1:%d/" % port
    edge_paths = [
        r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
        r"C:\Program Files\Microsoft\Edge\Application\msedge.exe",
    ]
    for ep in edge_paths:
        if os.path.isfile(ep):
            subprocess.Popen([ep, "--app=" + url, "--window-size=1380,900"])
            return
    try:
        os.startfile(url)
    except Exception:
        print("请用浏览器打开：", url)


def main():
    global PORT
    ap = argparse.ArgumentParser(description="solace Studio 电脑一站式音色工作台")
    ap.add_argument("--port", type=int, default=int(os.environ.get("SOLACE_STUDIO_PORT") or 8765))
    ap.add_argument("--no-open", action="store_true", help="启动后不自动弹出桌面窗口")
    args = ap.parse_args()
    PORT = args.port

    # 如果本软件已经在运行，直接再开一个窗口，不重复占用端口
    if args.port == 8765:
        try:
            code, _, body = http_bytes(urllib.request.Request("http://127.0.0.1:8765/api/state"), timeout=2)
            if code == 200 and b"solace-studio" in body:
                print("检测到 solace Studio 已在运行，直接打开窗口…")
                if not args.no_open:
                    open_app_window(args.port)
                return
        except Exception:
            pass

    httpd = ThreadingHTTPServer(("0.0.0.0", args.port), StudioHandler)
    httpd.daemon_threads = True
    lan = detect_lan_ips()
    print("=" * 68, flush=True)
    print("  solace Studio · 电脑一站式音色克隆与调音工作台已启动", flush=True)
    print("  电脑桌面窗口  : http://127.0.0.1:%d" % args.port, flush=True)
    for ip in lan:
        if ip.startswith("192.168.") or ip.startswith("10.") or ip.startswith("172."):
            print("  手机连接地址  : http://%s:%d  （填到手机 App 的「电脑地址」里）" % (ip, args.port), flush=True)
    print("  提示          : 手机 App「我的 → 声音克隆与音色工坊」可直接连本软件，", flush=True)
    print("                 手机聊天发语音条也会自动使用本软件当前引擎、权重和调音参数！", flush=True)
    print("=" * 68, flush=True)

    if not args.no_open:
        threading.Timer(0.8, lambda: open_app_window(args.port)).start()
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        print("\n正在关闭 solace Studio…")
    finally:
        httpd.server_close()


if __name__ == "__main__":
    main()
