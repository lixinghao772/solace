import json
import os
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

OUT_DIR = r"D:/workroom/yuwen/test_out"
os.makedirs(OUT_DIR, exist_ok=True)
LOG_PATH = os.path.join(OUT_DIR, "mock_requests.jsonl")
lock = threading.Lock()
sum_counter = 0


def build_reply_body():
    obj = {
        "thought": "其实早看到他消息了，故意晾了几分钟才回。嘴角压不住地往上翘。",
        "segments": [
            {"type": "text", "text": "（抬起眼）怎么，终于想起我了"},
            {"type": "text", "text": "我还以为你今晚不打算说话了呢"},
            {"type": "voice", "text": "（轻笑）过来一点，有话小声跟你说", "emotion": "轻声调侃"},
            {"type": "sticker", "tag": "开心"}
        ]
    }
    return json.dumps(obj, ensure_ascii=False)


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def _send_json(self, obj, code=200):
        data = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.path.endswith("/models"):
            self._send_json({"object": "list", "data": [{"id": "mock-chat", "object": "model"}, {"id": "mock-lite", "object": "model"}]})
        else:
            self._send_json({"ok": True})

    def do_POST(self):
        global sum_counter
        if not self.path.endswith("/chat/completions"):
            self._send_json({"error": "not found"}, 404)
            return
        length = int(self.headers.get("Content-Length", "0"))
        raw = self.rfile.read(length).decode("utf-8", errors="replace")
        try:
            body = json.loads(raw)
        except Exception:
            body = {}
        stream = bool(body.get("stream"))
        msgs = body.get("messages", [])
        sys_txt = "\n".join(m.get("content", "") if isinstance(m.get("content"), str) else "" for m in msgs if m.get("role") == "system")
        user_msgs = [m.get("content", "") for m in msgs if m.get("role") == "user" and isinstance(m.get("content"), str)]
        last_user = user_msgs[-1] if user_msgs else ""
        all_txt = sys_txt + "\n" + "\n".join(user_msgs)

        pill_idx = sys_txt.find("<one_time_pill>")
        pill_text = ""
        if pill_idx >= 0:
            seg = sys_txt[pill_idx:pill_idx + 400]
            end = seg.find("</one_time_pill>")
            pill_text = seg[20:end] if end > 0 else seg[20:120]

        all_roles_txt = "\n".join(m.get("content", "") if isinstance(m.get("content"), str) else "" for m in msgs)
        entry = {
            "ts": round(time.time(), 3),
            "stream": stream,
            "last_user": last_user[-200:] if isinstance(last_user, str) else "",
            "has_wb_xz": "世界书标记XZ" in raw,
            "wb_in_sys": "世界书标记XZ" in sys_txt,
            "wb_in_user": "世界书标记XZ" in all_roles_txt and "世界书标记XZ" not in sys_txt,
            "has_time_reminder": "<time_reminder>" in raw,
            "has_pill": "<one_time_pill>" in raw,
            "pill_text": (raw.split("<one_time_pill>")[-1].split("</one_time_pill>")[0].strip()[:80] if "<one_time_pill>" in raw else ""),
        }
        with lock:
            with open(LOG_PATH, "a", encoding="utf-8") as f:
                f.write(json.dumps(entry, ensure_ascii=False) + "\n")

        if "写一篇私密的当日日记" in all_txt:
            content = json.dumps({
                "title": "嘴硬的一天",
                "mood": "窃喜",
                "content": "今天他主动来跟我说话了。我故意只回了短短几句，其实盯着屏幕看了三遍。明天不想先找他，怕他骄傲。"
            }, ensure_ascii=False)
            self._send_json({"choices": [{"message": {"role": "assistant", "content": content}}]})
            return

        if "你是对话剧情整理助手" in all_txt:
            sum_counter += 1
            content = f"剧情摘要V{sum_counter}：两人深夜聊到日常琐事，小林嘴硬心软，提醒对方别老熬夜。"
            self._send_json({"choices": [{"message": {"role": "assistant", "content": content}}]})
            return

        if stream or "\"segments\"" in all_txt:
            full = build_reply_body()
            # stream in small chunks so StreamJsonObjectScanner can progressively extract segments
            chunks = [full[i:i + 14] for i in range(0, len(full), 14)]
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream; charset=utf-8")
            self.send_header("Cache-Control", "no-cache")
            self.send_header("Connection", "close")
            self.end_headers()
            try:
                for ch in chunks:
                    payload = json.dumps({"choices": [{"delta": {"content": ch}}]}, ensure_ascii=False)
                    self.wfile.write(f"data: {payload}\n\n".encode("utf-8"))
                    self.wfile.flush()
                    time.sleep(0.09)
                self.wfile.write(b"data: [DONE]\n\n")
                self.wfile.flush()
            except Exception:
                pass
            return

        # proactive / other non-stream
        self._send_json({"choices": [{"message": {"role": "assistant", "content": "喂，睡了吗？刚路过奶茶店突然想到你。"}}]})


if __name__ == "__main__":
    server = ThreadingHTTPServer(("127.0.0.1", 18080), Handler)
    print("MOCK LLM listening on 127.0.0.1:18080", flush=True)
    server.serve_forever()
