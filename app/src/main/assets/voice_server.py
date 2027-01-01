#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
solace · 电脑本地音色与翻唱桥（voice_server.py，纯 Python 标准库）

启动方式：
  1) 只测手机连接（不用显卡、不用模型，返回提示音）：
       python voice_server.py --mock --port 8765
  2) 正式「说话克隆」（先启动 GPT-SoVITS 官方 api_v2.py，默认 http://127.0.0.1:9880）：
       python voice_server.py --port 8765
  3) 「TA 唱歌 / AI 翻唱」（可选配置，同目录 server_config.json）：
     方式 A（推荐）：在 server_config.json 里填 "rvc_command" 命令行模板，占位符：
       {input}  = 输入歌曲/干声 wav 路径
       {output} = 输出转换后 wav 路径
       {pitch}  = 半音升降（如 -12 ~ 12）
       例如 RVC / so-vits-svc 自带的命令行推理脚本。
     方式 B：填 "rvc_http_url"，指向一个接收 JSON {"audio_base64":..., "pitch":...}
             并返回 wav 二进制（或 {"audio_base64":...}）的本地翻唱服务。
     配置好后重启 voice_server.py 生效。

接口：
  GET  /health  -> {"status":"ok","backend":...,"ref_loaded":...,"sing_ready":true/false,...}
  POST /set_ref -> JSON {"audio_base64":"...", "ref_text":"..."}
  POST /tts     -> JSON {"text":"...", "emotion":"...", "speed":1.0}  => audio/wav
  POST /sing    -> JSON {"audio_base64":"...", "pitch":0.0}           => audio/wav
"""

import argparse
import base64
import json
import math
import os
import shutil
import struct
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
REF_DIR = os.path.join(BASE_DIR, "refs")
SING_TMP_DIR = os.path.join(BASE_DIR, "sing_tmp")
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
    "request_timeout_sec": 120,
    "rvc_command": "",
    "rvc_http_url": "",
    "sing_timeout_sec": 300,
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
    if os.environ.get("SOLACE_RVC_COMMAND"):
        cfg["rvc_command"] = os.environ["SOLACE_RVC_COMMAND"]
    if os.environ.get("SOLACE_RVC_HTTP_URL"):
        cfg["rvc_http_url"] = os.environ["SOLACE_RVC_HTTP_URL"]
    return cfg


CFG = load_config()
STATE = {"mock": False, "started_at": time.time(), "synth_count": 0, "sing_count": 0}


def ensure_default_ref():
    if os.path.exists(REF_WAV_PATH) and os.path.exists(REF_TEXT_PATH):
        return
    custom_wav = (CFG.get("ref_wav") or "").strip()
    if custom_wav and os.path.isfile(custom_wav):
        os.makedirs(REF_DIR, exist_ok=True)
        with open(custom_wav, "rb") as src, open(REF_WAV_PATH, "wb") as dst:
            shutil.copyfileobj(src, dst)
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
    """测链路用的柔和提示音（不是人声克隆，仅用于验证手机↔电脑网络是否打通）。"""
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
        f0 = base_f0 * (1.0 + 0.06 * math.sin(2 * math.pi * 3.0 * t) + 0.03 * math.cos(2 * math.pi * 0.9 * t))
        phase += 2 * math.pi * f0 / sample_rate
        val = 0.42 * math.sin(phase) + 0.18 * math.sin(2 * phase) + 0.08 * math.sin(3 * phase)
        fade = min(1.0, t / 0.04, (dur - t) / 0.08)
        env = max(0.0, fade) * (0.75 + 0.25 * math.sin(2 * math.pi * 7 * t) ** 2)
        sample = int(max(-1.0, min(1.0, val * env)) * 32767)
        out += struct.pack("<h", sample)
    data = bytes(out)
    header = struct.pack(
        "<4sI4s4sIHHIIHH4sI",
        b"RIFF", 36 + len(data), b"WAVE",
        b"fmt ", 16, 1, 1, sample_rate, sample_rate * 2, 2, 16,
        b"data", len(data),
    )
    return header + data


def call_gpt_sovits(text, emotion, speed):
    wav_ok, ref_text = ref_status()
    if not wav_ok:
        raise RuntimeError("还没有参考音频：请先在手机 App「声音与音色」上传参考音和原话，或在 server_config.json 配置 ref_wav")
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
    url = gs_url + "/tts?" + urllib.parse.urlencode(params)
    req = urllib.request.Request(url, headers={"User-Agent": "Solace-Voice-Bridge/2.0"})
    timeout = float(CFG.get("request_timeout_sec") or 120)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        content_type = (resp.headers.get("Content-Type") or "").lower()
        data = resp.read()
        if resp.status != 200 or ("json" in content_type and not data.startswith(b"RIFF")):
            raise RuntimeError("GPT-SoVITS 返回错误：" + data[:300].decode("utf-8", "ignore"))
        if len(data) < 45:
            raise RuntimeError("GPT-SoVITS 返回的音频为空，请检查它的终端日志")
        return data


def sing_ready():
    return bool((CFG.get("rvc_command") or "").strip() or (CFG.get("rvc_http_url") or "").strip())


def call_sing(wav_bytes, pitch):
    cmd_tpl = (CFG.get("rvc_command") or "").strip()
    http_url = (CFG.get("rvc_http_url") or "").strip()
    if not cmd_tpl and not http_url:
        raise RuntimeError(
            "电脑还没配置翻唱（RVC / so-vits）后端：请在 voice_server.py 同目录的 server_config.json 里填 "
            "rvc_command（带 {input} {output} {pitch} 占位符的命令行模板）或 rvc_http_url，保存后重启 voice_server.py"
        )
    os.makedirs(SING_TMP_DIR, exist_ok=True)
    stamp = str(int(time.time() * 1000))
    in_path = os.path.join(SING_TMP_DIR, "in_%s.wav" % stamp)
    out_path = os.path.join(SING_TMP_DIR, "out_%s.wav" % stamp)
    try:
        with open(in_path, "wb") as f:
            f.write(wav_bytes)
        timeout = float(CFG.get("sing_timeout_sec") or 300)
        if http_url:
            payload = json.dumps({
                "audio_base64": base64.b64encode(wav_bytes).decode("ascii"),
                "pitch": float(pitch or 0.0),
            }).encode("utf-8")
            req = urllib.request.Request(http_url, data=payload, headers={"Content-Type": "application/json"}, method="POST")
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                body = resp.read()
                ctype = (resp.headers.get("Content-Type") or "").lower()
                if "json" in ctype or body[:1] == b"{":
                    obj = json.loads(body.decode("utf-8", "ignore"))
                    b64 = obj.get("audio_base64") or ""
                    body = base64.b64decode(b64) if b64 else b""
                if len(body) < 45:
                    raise RuntimeError("rvc_http_url 返回的内容不是有效音频")
                return body
        else:
            if "{input}" not in cmd_tpl or "{output}" not in cmd_tpl:
                raise RuntimeError("rvc_command 必须同时包含 {input} 和 {output} 占位符，{pitch} 可选")
            cmd = cmd_tpl.replace("{input}", '"%s"' % in_path).replace("{output}", '"%s"' % out_path).replace("{pitch}", str(float(pitch or 0.0)))
            print("[SING] 执行翻唱命令：", cmd[:200])
            proc = subprocess.run(cmd, shell=True, capture_output=True, timeout=timeout)
            if proc.returncode != 0:
                err = (proc.stderr or b"").decode("utf-8", "ignore")[-400:]
                raise RuntimeError("翻唱命令返回错误码 %s：%s" % (proc.returncode, err))
            if not os.path.isfile(out_path) or os.path.getsize(out_path) < 45:
                raise RuntimeError("翻唱命令执行完但没有生成输出文件，请检查命令模板里的 {output}")
            with open(out_path, "rb") as f:
                return f.read()
    finally:
        for p in (in_path, out_path):
            try:
                if os.path.isfile(p):
                    os.remove(p)
            except Exception:
                pass


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        sys.stdout.write("[%s] %s\n" % (time.strftime("%H:%M:%S"), fmt % args))

    def _send_json(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        try:
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Connection", "close")
            self.end_headers()
            self.wfile.write(body)
            self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError):
            pass
        finally:
            self.close_connection = True

    def _send_bytes(self, code, data, content_type):
        try:
            self.send_response(code)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Connection", "close")
            self.end_headers()
            self.wfile.write(data)
            self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError):
            pass
        finally:
            self.close_connection = True

    def handle(self):
        try:
            super().handle()
        except (ConnectionResetError, BrokenPipeError, TimeoutError):
            self.close_connection = True

    def do_GET(self):
        path = urllib.parse.urlparse(self.path).path
        if path == "/health":
            wav_ok, _ = ref_status()
            self._send_json(200, {
                "status": "ok",
                "backend": "mock(提示音)" if STATE["mock"] else "GPT-SoVITS",
                "ref_loaded": wav_ok,
                "device": "CPU(mock)" if STATE["mock"] else "GPU(GPT-SoVITS)",
                "sing_ready": sing_ready(),
                "uptime_sec": int(time.time() - STATE["started_at"]),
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
                wav = make_mock_wav(text, speed) if STATE["mock"] else call_gpt_sovits(text, emotion, speed)
                STATE["synth_count"] += 1
                print("[TTS] 第 %d 次合成：%d 字，耗时 %.2fs，%d bytes" % (STATE["synth_count"], len(text), time.time() - t0, len(wav)))
                self._send_bytes(200, wav, "audio/wav")
                return

            if path == "/sing":
                b64 = payload.get("audio_base64") or ""
                if not b64:
                    self._send_json(400, {"error": "audio_base64 为空"})
                    return
                src_wav = base64.b64decode(b64)
                if len(src_wav) < 1000:
                    self._send_json(400, {"error": "歌曲音频太短，请提供至少 5 秒的清晰人声/歌曲片段"})
                    return
                pitch = float(payload.get("pitch") or 0.0)
                t0 = time.time()
                out_wav = call_sing(src_wav, pitch)
                STATE["sing_count"] += 1
                print("[SING] 第 %d 次翻唱完成，pitch=%.1f，耗时 %.2fs" % (STATE["sing_count"], pitch, time.time() - t0))
                self._send_bytes(200, out_wav, "audio/wav")
                return

            self._send_json(404, {"error": "not found"})
        except urllib.error.URLError as e:
            self._send_json(502, {"error": "连不上本机语音后端（%s）：请确认对应服务已启动" % e})
        except Exception as e:
            self._send_json(500, {"error": str(e)})


def main():
    parser = argparse.ArgumentParser(description="solace 电脑本地音色与翻唱桥")
    parser.add_argument("--mock", action="store_true", help="不连 GPT-SoVITS，用合成提示音测通手机连接")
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
    print("solace · 电脑本地音色桥已启动")
    print("  说话模式  :", "MOCK 测链路（只发提示音）" if args.mock else "GPT-SoVITS 桥接 -> " + CFG["gpt_sovits_url"])
    print("  翻唱唱歌  :", "已配置后端（sing_ready=True）" if sing_ready() else "未配置 RVC 后端（在 server_config.json 配 rvc_command / rvc_http_url）")
    print("  监听地址  : http://%s:%d" % (host, port))
    print("  默认参考音:", "已加载" if wav_ok else "未加载（可在 App 内上传参考音和原话）")
    print("  提示      : 手机 App「我的 → 声音克隆与音色工坊」填电脑的局域网 IP，如 http://192.168.1.5:%d" % port)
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
