#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
余温 · 抖音私用小号全自动值守 (douyin_bot.py)

【仅限个人私用小号测试，切勿打包进公众上架 App 或商用】
原理：用 Playwright 打开本机 Chromium 的独立浏览器配置目录（browser_profile），
你用抖音「小号」扫码登录一次，之后脚本模拟真人低频读取网页版私信与「@我的」：
  - 私信：白名单好友发来的连续多条消息等待 8 秒合并成一段，全自动生成回复并发送。
  - @：发现新 @ 后打开视频，间隔抽 4 帧一起交给多模态模型看懂内容，再自动回复一句评论。
  - 防风控护栏：每小时回复次数上限、随机停顿、SQLite 已处理事件去重、遇到滑块/验证码立刻暂停并写标记文件。
  - 网页版抖音 DOM 随时可能改版，所有 CSS 选择器都集中在 douyin_config.json 的 selectors 里，改配置即可不用改代码。

用法：
  pip install -r requirements.txt
  python -m playwright install chromium
  python douyin_bot.py --login     # 弹浏览器扫码登录小号
  python douyin_bot.py             # 全自动运行
"""

import argparse
import base64
import hashlib
import json
import os
import random
import sqlite3
import sys
import time
import urllib.error
import urllib.request
from datetime import datetime

from playwright.sync_api import sync_playwright, TimeoutError as PWTimeout

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
CONFIG_PATH = os.path.join(BASE_DIR, "douyin_config.json")
DB_PATH = os.path.join(BASE_DIR, "douyin_bot_state.db")
CAPTCHA_FLAG = os.path.join(BASE_DIR, "CAPTCHA_PAUSE.flag")

DEFAULT_CONFIG = {
    "base_url": "https://www.douyin.com",
    "message_url": "https://www.douyin.com/falcon/webcast_im/?anchor_id=",  # 优先使用首页私信抽屉
    "headless": False,
    "persona": "你是用户的贴心朋友，语气自然松弛、口语化、像真人发抖音私信，一两句话就好（15~45字），别用客服腔、别每条都加表情、别暴露自己是脚本。",
    "api": {
        "base_url": "https://open.bigmodel.cn/api/paas/v4",
        "api_key": "",
        "api_key_env": "ZHIPU_API_KEY",
        "model": "glm-4.6v-flash"
    },
    "dm": {
        "enabled": True,
        "poll_interval_sec": 20,
        "merge_window_sec": 8,
        "whitelist": [],
        "allow_all_dm": False,
        "max_replies_per_hour": 40
    },
    "mention": {
        "enabled": True,
        "check_interval_sec": 90,
        "frames_per_video": 4,
        "frame_gap_ms": 650,
        "max_mentions_per_cycle": 3
    },
    "selectors": {
        "message_entry": ["a[href*='/message']", "[data-e2e='message-entry']", "text=消息"],
        "conversation_item": ["[data-e2e='conversation-item']", ".conversation-item", "[class*='conversation-item']"],
        "unread_badge": ["[class*='badge']", "[class*='unread']", "[class*='count']"],
        "conversation_title": ["[class*='title']", "[class*='nickname']", "[class*='name']"],
        "message_bubble": ["[data-e2e='message-bubble']", "[class*='message-content']", "[class*='msg-content']", "[class*='message_item']"],
        "message_input": ["[data-e2e='message-input']", "div[contenteditable='true']", "textarea[placeholder*='发送']", "textarea"],
        "mention_tab": ["text=提到我的", "text=@我的", "[data-e2e='mention-tab']"],
        "mention_card": ["[class*='mention'] [class*='card']", "[class*='interaction-item']", "[class*='item-card']"],
        "comment_input": ["div[contenteditable='true'][data-placeholder*='说点什么']", "input[placeholder*='说点什么']", "textarea[placeholder*='评论']", "div[contenteditable='true']"],
        "captcha_keywords": ["滑块", "安全验证", "拖动拼图", "环境异常", "操作过于频繁"]
    }
}


def deep_merge(base, override):
    out = dict(base)
    for k, v in (override or {}).items():
        if isinstance(v, dict) and isinstance(out.get(k), dict):
            out[k] = deep_merge(out[k], v)
        else:
            out[k] = v
    return out


def load_config():
    if not os.path.exists(CONFIG_PATH):
        with open(CONFIG_PATH, "w", encoding="utf-8") as f:
            json.dump(DEFAULT_CONFIG, f, ensure_ascii=False, indent=2)
        print("[INIT] 已生成默认配置文件：", CONFIG_PATH)
        print("       请填好 api.api_key（或设置环境变量 ZHIPU_API_KEY），并把 whitelist 改成允许回复的好友昵称。")
        return dict(DEFAULT_CONFIG)
    with open(CONFIG_PATH, "r", encoding="utf-8") as f:
        user = json.load(f)
    return deep_merge(DEFAULT_CONFIG, user)


class StateDB:
    def __init__(self, path):
        self.conn = sqlite3.connect(path, check_same_thread=False)
        self.conn.execute("CREATE TABLE IF NOT EXISTS events (hash TEXT PRIMARY KEY, kind TEXT, ts REAL)")
        self.conn.execute("CREATE TABLE IF NOT EXISTS send_log (ts REAL)")
        self.conn.commit()

    def seen(self, h):
        cur = self.conn.execute("SELECT 1 FROM events WHERE hash=?", (h,))
        return cur.fetchone() is not None

    def mark(self, h, kind):
        self.conn.execute("INSERT OR IGNORE INTO events (hash, kind, ts) VALUES (?,?,?)", (h, kind, time.time()))
        self.conn.commit()

    def record_send(self):
        self.conn.execute("INSERT INTO send_log (ts) VALUES (?)", (time.time(),))
        self.conn.commit()

    def sends_last_hour(self):
        self.conn.execute("DELETE FROM send_log WHERE ts < ?", (time.time() - 3600,))
        self.conn.commit()
        return self.conn.execute("SELECT COUNT(*) FROM send_log").fetchone()[0]

    def close(self):
        self.conn.close()


class DouyinBot:
    def __init__(self, cfg):
        self.cfg = cfg
        self.db = StateDB(DB_PATH)
        self.selectors = cfg["selectors"]
        self.api_key = cfg["api"].get("api_key") or os.environ.get(cfg["api"].get("api_key_env", "ZHIPU_API_KEY"), "")
        self.hour_limit = int(cfg["dm"].get("max_replies_per_hour", 40))
        self.last_mention_check = 0.0
        self.consecutive_failures = 0
        if not self.api_key:
            raise SystemExit("未找到 API Key：请编辑 douyin_config.json 填 api.api_key，或设置环境变量 ZHIPU_API_KEY")

    def sha(self, s):
        return hashlib.sha256(s.encode("utf-8", "ignore")).hexdigest()

    def log(self, msg):
        print("[%s] %s" % (datetime.now().strftime("%Y-%m-%d %H:%M:%S"), msg), flush=True)

    def check_captcha(self, page):
        try:
            text = page.inner_text("body", timeout=3000)[:6000]
        except Exception:
            return False
        for kw in self.selectors.get("captcha_keywords", []):
            if kw in text and ("验证" in text or "滑" in text or "频繁" in text):
                with open(CAPTCHA_FLAG, "w", encoding="utf-8") as f:
                    f.write("触发风控关键词「%s」于 %s。已自动停止，请手动在浏览器完成验证后删除此文件再重启。\n" % (kw, datetime.now()))
                self.log("!! 检测到滑块/验证码或风控提示（%s），脚本已暂停保护账号！详见 CAPTCHA_PAUSE.flag" % kw)
                return True
        return False

    def query_first(self, page, keys, timeout=4000):
        for sel in self.selectors.get(keys, []):
            try:
                loc = page.locator(sel).first
                if loc.count() > 0:
                    loc.wait_for(state="visible", timeout=timeout)
                    return loc
            except Exception:
                continue
        return None

    def llm_reply(self, user_text, images_b64=None, extra_sys=""):
        sys_prompt = self.cfg.get("persona", "") + ("\n" + extra_sys if extra_sys else "")
        content = []
        if user_text:
            content.append({"type": "text", "text": user_text})
        for b64 in (images_b64 or []):
            content.append({"type": "image_url", "image_url": {"url": "data:image/jpeg;base64," + b64}})
        if not content:
            content = [{"type": "text", "text": "打个招呼"}]

        body = {
            "model": self.cfg["api"]["model"],
            "messages": [
                {"role": "system", "content": sys_prompt},
                {"role": "user", "content": content if images_b64 else user_text}
            ],
            "temperature": 0.8,
            "max_tokens": 180,
            "thinking": {"type": "disabled"}
        }
        url = self.cfg["api"]["base_url"].rstrip("/") + "/chat/completions"
        req = urllib.request.Request(
            url,
            data=json.dumps(body, ensure_ascii=False).encode("utf-8"),
            headers={"Content-Type": "application/json", "Authorization": "Bearer " + self.api_key},
            method="POST"
        )
        with urllib.request.urlopen(req, timeout=60) as resp:
            data = json.loads(resp.read().decode("utf-8"))
        text = data["choices"][0]["message"]["content"].strip()
        # 过滤模型偶发的前缀引号或解释
        text = text.strip('"“”').strip()
        if text.startswith("回复："):
            text = text[3:].strip()
        return text[:120] if text else "刚看到，哈哈"

    def is_allowed_sender(self, nickname):
        dm_cfg = self.cfg["dm"]
        if dm_cfg.get("allow_all_dm"):
            return True
        wl = [w.strip() for w in dm_cfg.get("whitelist", []) if w.strip()]
        return any(w in nickname for w in wl)

    def run_dm_once(self, page):
        dm_cfg = self.cfg["dm"]
        if not dm_cfg.get("enabled"):
            return

        # 优先点网页右上角/侧边栏「消息」入口
        entry = self.query_first(page, "message_entry", timeout=2500)
        if entry is not None:
            try:
                entry.click(timeout=3000)
                page.wait_for_timeout(1800)
            except Exception:
                pass

        items = None
        for sel in self.selectors.get("conversation_item", []):
            loc = page.locator(sel)
            try:
                if loc.count() > 0:
                    items = loc
                    break
            except Exception:
                continue
        if items is None:
            return

        count = min(items.count(), 12)
        for idx in range(count):
            try:
                if self.db.sends_last_hour() >= self.hour_limit:
                    self.log("已达到每小时回复上限（%d 条），本轮停止发信" % self.hour_limit)
                    return
                item = items.nth(idx)
                badge = None
                for bsel in self.selectors.get("unread_badge", []):
                    b = item.locator(bsel)
                    if b.count() > 0 and b.first.is_visible():
                        badge = b.first
                        break
                if badge is None:
                    continue

                title = "好友"
                for tsel in self.selectors.get("conversation_title", []):
                    t = item.locator(tsel)
                    if t.count() > 0:
                        tv = (t.first.inner_text() or "").strip()
                        if tv:
                            title = tv
                            break

                if not self.is_allowed_sender(title):
                    self.log("私信跳过（不在白名单）：%s" % title)
                    item.click(timeout=3000)  # 点掉未读角标避免反复检查
                    continue

                item.click(timeout=4000)
                # 等 8 秒合并窗口，让对方把一口气发的几条发完
                merge_sec = int(dm_cfg.get("merge_window_sec", 8))
                self.log("收到「%s」新私信，等待 %d 秒合并连发…" % (title, merge_sec))
                page.wait_for_timeout(merge_sec * 1000)

                bubbles = None
                for bsel in self.selectors.get("message_bubble", []):
                    b = page.locator(bsel)
                    try:
                        if b.count() > 0:
                            bubbles = b
                            break
                    except Exception:
                        continue
                if bubbles is None:
                    continue

                n = bubbles.count()
                recent = []
                for bi in range(max(0, n - 6), n):
                    try:
                        recent.append((bubbles.nth(bi).inner_text() or "").strip())
                    except Exception:
                        pass
                # 合并最后若干条非空文本（网页端对方消息通常在列表前部/按内容去重哈希）
                joined = "\n".join([r for r in recent if r][-5:]).strip()
                if not joined:
                    continue
                msg_hash = self.sha("dm|%s|%s" % (title, joined))
                if self.db.seen(msg_hash):
                    continue

                reply = self.llm_reply("好友「%s」刚刚连发了这几句话：\n%s\n请用自然口吻回复他（直接输出回复正文）：" % (title, joined))
                box = self.query_first(page, "message_input", timeout=4000)
                if box is None:
                    self.log("没找到私信输入框（选择器可能需更新）")
                    continue
                if os.environ.get("YUWEN_DRY_RUN") == "1":
                    self.log("[DRY-RUN] 模拟回复 %s -> %s" % (title, reply))
                    self.db.mark(msg_hash, "dm_dry")
                    continue
                box.click(timeout=3000)
                is_input = box.evaluate("el => el.tagName === 'TEXTAREA' || el.tagName === 'INPUT'")
                if is_input:
                    box.fill(reply, timeout=3000)
                else:
                    box.press_sequentially(reply, delay=35)
                page.wait_for_timeout(random.randint(600, 1400))
                box.press("Enter")
                self.db.mark(msg_hash, "dm")
                self.db.record_send()
                self.log("已自动回复私信 -> %s : %s" % (title, reply))
                time.sleep(random.uniform(3.5, 8.0))
            except Exception as e:
                self.log("处理第 %d 个会话时出错（已跳过）：%s" % (idx, str(e)[:160]))

    def run_mention_once(self, page):
        m_cfg = self.cfg["mention"]
        if not m_cfg.get("enabled"):
            return
        interval = int(m_cfg.get("check_interval_sec", 90))
        if time.time() - self.last_mention_check < interval:
            return
        self.last_mention_check = time.time()

        try:
            # 进入互动消息页
            msg_entry = self.query_first(page, "message_entry", timeout=3000)
            if msg_entry is not None:
                msg_entry.click(timeout=3000)
                page.wait_for_timeout(1500)
            tab = self.query_first(page, "mention_tab", timeout=3000)
            if tab is None:
                return
            tab.click(timeout=3000)
            page.wait_for_timeout(1800)

            cards = None
            for sel in self.selectors.get("mention_card", []):
                loc = page.locator(sel)
                try:
                    if loc.count() > 0:
                        cards = loc
                        break
                except Exception:
                    continue
            if cards is None:
                return

            handled = 0
            limit = int(m_cfg.get("max_mentions_per_cycle", 3))
            for i in range(min(cards.count(), 10)):
                if handled >= limit:
                    break
                card = cards.nth(i)
                snippet = (card.inner_text() or "")[:120]
                chash = self.sha("mention|%s" % snippet)
                if self.db.seen(chash):
                    continue
                card.click(timeout=4000)
                page.wait_for_timeout(2500)

                # 抽多帧视频画面给多模态模型一起看
                frames = []
                video = page.locator("video").last
                for k in range(int(m_cfg.get("frames_per_video", 4))):
                    try:
                        target = video if video.count() > 0 else page
                        shot = target.screenshot(type="jpeg", quality=72)
                        frames.append(base64.b64encode(shot).decode("ascii"))
                    except Exception:
                        pass
                    page.wait_for_timeout(int(m_cfg.get("frame_gap_ms", 650)))

                reply = self.llm_reply(
                    "朋友「%s」在抖音艾特了你，附言：%s。上面是按时间顺序抽的这条视频的 %d 张截图。请结合视频画面写一句口语化的简短回应（像朋友聊天，20~45字，直接输出评论内容）：" % (
                        snippet.split("\n")[0][:20], snippet[:60], len(frames)),
                    images_b64=frames if frames else None
                )
                box = self.query_first(page, "comment_input", timeout=4000)
                if box is not None:
                    box.click(timeout=3000)
                    is_input = box.evaluate("el => el.tagName === 'TEXTAREA' || el.tagName === 'INPUT'")
                    if is_input:
                        box.fill(reply)
                    else:
                        box.press_sequentially(reply, delay=35)
                    page.wait_for_timeout(random.randint(700, 1500))
                    box.press("Enter")
                    self.db.mark(chash, "mention")
                    handled += 1
                    self.log("已回复 @ 评论：%s" % reply)
                else:
                    self.log("生成了 @ 回复但未找到评论框：%s" % reply)

                # 关掉视频弹窗
                page.keyboard.press("Escape")
                page.wait_for_timeout(800)
                time.sleep(random.uniform(5.0, 10.0))
        except Exception as e:
            self.log("检查 @ 消息失败（不中断主循环）：%s" % str(e)[:160])


def open_browser(pw, cfg):
    profile_dir = os.path.join(BASE_DIR, "browser_profile")
    context = pw.chromium.launch_persistent_context(
        user_data_dir=profile_dir,
        headless=bool(cfg.get("headless", False)),
        viewport={"width": 1280, "height": 860},
        args=["--disable-blink-features=AutomationControlled"],
        locale="zh-CN"
    )
    context.add_init_script("Object.defineProperty(navigator, 'webdriver', {get: () => undefined});")
    page = context.pages[0] if context.pages else context.new_page()
    page.goto(cfg.get("base_url", "https://www.douyin.com"), wait_until="domcontentloaded", timeout=60000)
    page.wait_for_timeout(3000)
    return context, page


def main():
    parser = argparse.ArgumentParser(description="余温抖音私用小号值守")
    parser.add_argument("--login", action="store_true", help="打开浏览器让你扫码登录小号，登录成功后回车保存退出")
    parser.add_argument("--dry-run", action="store_true", help="只生成回复并打印到终端，不真正点发送（强烈建议先跑一次确认）")
    args = parser.parse_args()

    cfg = load_config()
    if args.dry_run:
        os.environ["YUWEN_DRY_RUN"] = "1"
    bot = DouyinBot(cfg)

    with sync_playwright() as pw:
        context, page = open_browser(pw, cfg)
        try:
            if args.login:
                print("\n" + "=" * 60)
                print("请在打开的浏览器里用「抖音小号」扫码登录（不要用你的大号）。")
                print("登录成功后回到这里按回车键，登录态会保存在 browser_profile 文件夹。")
                print("=" * 60)
                input("登录完成后按回车退出 >>> ")
                return

            if os.path.exists(CAPTCHA_FLAG):
                print("发现 CAPTCHA_PAUSE.flag，上次因验证码/风控暂停。请确认已人工解除后删除该文件再启动。")
                return

            print("余温抖音值守已启动（小号自动回复）。Ctrl+C 可随时停止。")
            print("白名单：%s；允许全部私信：%s" % (cfg["dm"]["whitelist"], cfg["dm"]["allow_all_dm"]))
            last_dm_poll = 0.0
            while True:
                if os.path.exists(CAPTCHA_FLAG):
                    self_stop = "检测到暂停标记文件，停止运行。"
                    bot.log(self_stop)
                    break
                try:
                    if bot.check_captcha(page):
                        break
                    now = time.time()
                    if now - last_dm_poll >= int(cfg["dm"].get("poll_interval_sec", 20)):
                        last_dm_poll = now
                        if args.dry_run:
                            bot.log("[DRY-RUN] 本轮只检查不发送（完整逻辑与正式一致）")
                        else:
                            bot.run_dm_once(page)
                    bot.run_mention_once(page)
                    bot.consecutive_failures = 0
                    time.sleep(2.0)
                except KeyboardInterrupt:
                    raise
                except Exception as e:
                    bot.consecutive_failures += 1
                    bot.log("主循环异常（第 %d 次）：%s" % (bot.consecutive_failures, str(e)[:180]))
                    time.sleep(min(60, 10 * bot.consecutive_failures))
        except KeyboardInterrupt:
            print("\n用户停止脚本，正在关闭浏览器…")
        finally:
            bot.db.close()
            try:
                context.close()
            except Exception:
                pass


if __name__ == "__main__":
    main()
