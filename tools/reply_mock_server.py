import json, os, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

OUT = r"D:/workroom/yuwen/test_out/reply_mock.jsonl"
os.makedirs(os.path.dirname(OUT), exist_ok=True)

class Handler(BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_POST(self):
        ln = int(self.headers.get("Content-Length", "0"))
        body = json.loads(self.rfile.read(ln).decode("utf-8", "ignore"))
        with open(OUT, "a", encoding="utf-8") as f:
            f.write(json.dumps(body, ensure_ascii=False) + "\n")
        content = "今晚七点老地方，我请你吃面，别迟到。"
        data = json.dumps({"choices": [{"message": {"role": "assistant", "content": content}}], "usage": {"prompt_tokens": 20, "completion_tokens": 12}}).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)
    def do_GET(self):
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(b'{"object":"list","data":[]}')

if __name__ == "__main__":
    print("Reply mock listening on 18080", flush=True)
    ThreadingHTTPServer(("127.0.0.1", 18080), Handler).serve_forever()
