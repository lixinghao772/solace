#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
余温 · 电脑本地音色桥 (voice_server.py)

只使用 Python 标准库，不需要 pip install 任何东西即可启动：
  1) 测链路模式（不需要显卡、不需要模型）：
       python voice_server.py --mock
  2) 正式桥接 GPT-SoVITS（先启动 GPT-SoVITS 的 api_v2.py，默认 http://127.0.0.1:9880）：
       python voice_server.py --port 8765
  3) 指定自定义参考音作为默认声线（手机 App 上传参考音会自动覆盖当前参考音）：
       编辑同目录 server_config.json 的 ref_wav 与 ref_text

接口（与手机 App 内 PcVoiceBridge 一一对应）：
  GET  /health       -> {"status":"ok","backend":..., "ref_loaded":..., "device":...}
  POST /set_ref      -> JSON {"audio_base64": "...", "ref_text": "..."}
  POST /tts          -> JSON {"text": "...", "emotion": "...", "speed": 1.0}  => audio/wav
"""

import argparse
import base64
import json
import math
import os
import struct
import sys
import time
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
REF_DIR = os.path.join(BASE_DIR, "refs")
REF_WAV_PATH = os.path.join(REF_DIR, "current_ref.wav")
REF_TEXT_PATH = os.path.join(REF_DIR, "current_ref.txt")
CONFIG_PATH = os.path.join(BASE_DIR, "server_config.json")

DEFAULT_CONFIG = {
    "host": "0.0.0.0",
    "port": 8765,
    "gpt_sovits_url": "http://127.0.0.1:9880",
    "text_lang": "zh",
    "prompt_lang": "zh",
    "ref_wav": "",
    "ref_text": "",
    "request_timeout_sec": 120
}


def load_config():
    cfg = dict(DEFAULT_CONFIG)
    if os.path.exists(CONFIG_PATH):
        try:
            with open(CONFIG_PATH, "r", encoding="utf-8") as f:
                user_cfg = json.load(f)
            if isinstance(user_cfg, dict):
                cfg.update(user_cfg)
        except Exception as e:
            print("[WARN] server_config.json 读取失败，使用默认配置：", e)
    return cfg


CFG = load_config()
STATE = {"mock": False, "started_at": time.time(), "synth_count": 0}


def ensure_default_ref():
    if os.path.exists(REF_WAV_PATH) and os.path.exists(REF_TEXT_PATH):
        return
    custom_wav = (CFG.get("ref_wav") or "").strip()
    if custom_wav and os.path.isfile(custom_wav):
        with open(custom_wav, "rb") as src, open(REF_WAV_PATH, "wb") as dst:
            dst.write(src.read())
        with open(REF_TEXT_PATH, "w", encoding="utf-8") as f:
            f.write(CFG.get("ref_text") or "")
        print("[INFO] 已载入配置文件默认参考音：", custom_wav)


def ref_status():
    wav_ok = os.path.isfile(REF_WAV_PATH) and os.path.getsize(REF_WAV_PATH) > 44
    txt = ""
    if os.path.isfile(REF_TEXT_PATH):
        with open(REF_TEXT_PATH, "r", encoding="utf-8") as f:
            txt = f.read().strip()
    return wav_ok, txt


def save_ref_wav(wav_bytes, ref_text):
    os.makedirs(REF_DIR, exist_ok=True)
    tmp = REF_WAV_PATH + ".tmp"
    with open(tmp, "wb") as f:
        f.write(wav_bytes)
    os.replace(tmp, REF_WAV_PATH)
    with open(REF_TEXT_PATH, "w", encoding="utf-8") as f:
        f.write((ref_text or "").strip())


def make_mock_wav(text, speed=1.0):
    """合成带基频起伏的柔和双音提示声，用来验证链路通不通（不是人声克隆）。"""
    sample_rate = 24000
    clean_len = max(4, min(len(text.strip()), 40))
    dur = min(6.0, max(1.0, clean_len * 0.11)) / max(0.5, min(2.0, float(speed or 1.0)))
    total = int(sample_rate * dur)
    out = bytearray()
    phase = 0.0
    seed = sum(ord(c) for c in text) % 97
    base_f0 = 185.0 + (seed % 50)
    for i in range(total):
        t = i / sample_rate
        # 轻微基频滑动 + 4Hz 音调颤动，听感像一段柔和哼唱
        f0 = base_f0 * (1.0 + 0.06 * math.sin(2 * math.pi * 3.0 * t) + 0.03 * math.cos(2 * math.pi * 0.9 * t))
        phase += 2 * math.pi * f0 / sample_rate
        val = 0.42 * math.sin(phase) + 0.18 * math.sin(2 * phase) + 0.08 * math.sin(3 * phase)
        # 起音/收音淡入淡出，避免爆音
        fade = min(1.0, t / 0.04, (dur - t) / 0.08)
        env = max(0.0, fade) * (0.75 + 0.25 * math.sin(2 * math.pi * 7 * t) ** 2)
        sample = int(max(-1.0, min(1.0, val * env)) * 32767)
        out += struct.pack("<h", sample)
    data = bytes(out)
    header = struct.pack(
        "<4sI4s4sIHHIIHH4sI",
        b"RIFF", 36 + len(data), b"WAVE",
        b"fmt ", 16, 1, 1, sample_rate, sample_rate * 2, 2, 16,
        b"data", len(data)
    )
    return header + data


def call_gpt_sovits(text, emotion, speed):
    wav_ok, ref_text = ref_status()
    if not wav_ok:
        raise RuntimeError("还没有参考音频：请先在手机 App「音色工坊」上传参考音和原话，或在 server_config.json 配置 ref_wav")
    gs_url = (CFG.get("gpt_sovits_url") or "http://127.0.0.1:9880").rstrip("/")
    params = {
        "text": text,
        "text_lang": CFG.get("text_lang", "zh"),
        "ref_audio_path": REF_WAV_PATH,
        "prompt_text": ref_text,
        "prompt_lang": CFG.get("prompt_lang", "zh"),
        "speed_factor": float(speed or 1.0),
    }
    if emotion:
        params["emotion"] = emotion
    # GPT-SoVITS api_v2.py 支持 GET 查询参数
    url = gs_url + "/tts?" + urllib.parse.urlencode(params)
    req = urllib.request.Request(url, headers={"User-Agent": "Yuwen-Voice-Bridge/1.0"})
    timeout = float(CFG.get("request_timeout_sec") or 120)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        content_type = (resp.headers.get("Content-Type") or "").lower()
        data = resp.read()
        if resp.status != 200 or ("json" in content_type and not data.startswith(b"RIFF")):
            raise RuntimeError("GPT-SoVITS 返回错误：" + data[:300].decode("utf-8", "ignore"))
        if len(data) < 45:
            raise RuntimeError("GPT-SoVITS 返回的音频为空，请检查它的终端日志")
        return data


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        sys.stdout.write("[%s] %s\n" % (time.strftime("%H:%M:%S"), fmt % args))

    def _send_json(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _send_bytes(self, code, data, content_type):
        self.send_response(code)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        path = urllib.parse.urlparse(self.path).path
        if path == "/health":
            wav_ok, _ = ref_status()
            self._send_json(200, {
                "status": "ok",
                "backend": "mock(提示音)" if STATE["mock"] else "GPT-SoVITS",
                "ref_loaded": wav_ok,
                "device": "CPU(mock)" if STATE["mock"] else "GPU(GPT-SoVITS)",
                "uptime_sec": int(time.time() - STATE["started_at"])
            })
        else:
            self._send_json(404, {"error": "not found"})

    def do_POST(self):
        path = urllib.parse.urlparse(self.path).path
        try:
            length = int(self.headers.get("Content-Length") or 0)
            raw = self.rfile.read(length) if length > 0 else b"{}"
            payload = json.loads(raw.decode("utf-8", "ignore") or "{}")
        except Exception as e:
            self._send_json(400, {"error": "JSON 解析失败: %s" % e})
            return

        try:
            if path == "/set_ref":
                b64 = payload.get("audio_base64") or ""
                if not b64:
                    self._send_json(400, {"error": "audio_base64 为空"})
                    return
                wav = base64.b64decode(b64)
                if len(wav) < 100:
                    self._send_json(400, {"error": "音频数据太短"})
                    return
                ref_text = (payload.get("ref_text") or "").strip()
                save_ref_wav(wav, ref_text)
                print("[INFO] 收到新参考音：%.1f KB，原话：%s" % (len(wav) / 1024.0, ref_text[:40]))
                self._send_json(200, {"ok": True, "ref_loaded": True})
                return

            if path == "/tts":
                text = (payload.get("text") or "").strip()
                emotion = (payload.get("emotion") or "").strip()
                speed = float(payload.get("speed") or 1.0)
                if not text:
                    self._send_json(400, {"error": "text 为空"})
                    return
                t0 = time.time()
                if STATE["mock"]:
                    wav = make_mock_wav(text, speed)
                else:
                    wav = call_gpt_sovits(text, emotion, speed)
                STATE["synth_count"] += 1
                print("[TTS] 第 %d 次合成：%d 字，耗时 %.2fs，%d bytes" % (
                    STATE["synth_count"], len(text), time.time() - t0, len(wav)))
                self._send_bytes(200, wav, "audio/wav")
                return

            self._send_json(404, {"error": "not found"})
        except urllib.error.URLError as e:
            self._send_json(502, {"error": "连不上 GPT-SoVITS（%s）：请确认 GPT-SoVITS api_v2.py 已启动并监听 %s" % (
                e, CFG.get("gpt_sovits_url"))})
        except Exception as e:
            self._send_json(500, {"error": str(e)})


def main():
    parser = argparse.ArgumentParser(description="余温电脑本地音色桥")
    parser.add_argument("--mock", action="store_true", help="不连 GPT-SoVITS，用合成提示音测通手机网络")
    parser.add_argument("--host", default=None, help="监听地址，默认 0.0.0.0（允许同一 Wi-Fi 下的手机访问）")
    parser.add_argument("--port", type=int, default=None, help="监听端口，默认 8765")
    parser.add_argument("--gpt-url", default=None, help="GPT-SoVITS api_v2 地址，默认 http://127.0.0.1:9880")
    args = parser.parse_args()

    STATE["mock"] = args.mock
    host = args.host or CFG.get("host") or "0.0.0.0"
    port = args.port or int(CFG.get("port") or 8765)
    if args.gpt_url:
        CFG["gpt_sovits_url"] = args.gpt_url

    ensure_default_ref()
    server = ThreadingHTTPServer((host, port), Handler)
    wav_ok, _ = ref_status()
    print("=" * 62)
    print("余温 · 电脑本地音色桥已启动")
    print("  模式      :", "MOCK 测链路（只发提示音）" if args.mock else "GPT-SoVITS 桥接 -> " + CFG["gpt_sovits_url"])
    print("  监听地址  : http://%s:%d" % (host, port))
    print("  默认参考音:", "已加载" if wav_ok else "未加载（可在 App 内上传参考音和原话）")
    print("  提示      : 手机 App「音色工坊」填电脑的局域网 IP，如 http://192.168.1.5:%d" % port)
    print("              首次运行若弹出 Windows 防火墙提示，请勾选「专用网络」并允许访问")
    print("=" * 62)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\n正在关闭音色桥…")
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
