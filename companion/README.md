# 余温 · 电脑伴侣端（可选，不开电脑 App 照常聊天）

这台电脑的目录是 `D:\workroom\yuwen\companion`。里面有两个互相独立的东西：

| 脚本 | 干什么 | 手机没开电脑时会怎样 |
| --- | --- | --- |
| `voice_server.py` | 本地音色桥：把手机的文字转成克隆音色语音（桥接你自己的 GPT-SoVITS，不接任何第三方付费语音 API） | 自动降级到手机端本地 ZipVoice（或在音色工坊关掉自动语音） |
| `douyin_bot.py` | 抖音私用小号值守：扫码登录小号后，自动回白名单好友私信、看懂 @ 的视频并回一句评论 | 与手机 App 互不影响，纯粹是电脑上的独立程序 |

> **重要边界提醒**
> - `douyin_bot.py` 只适合你自己的私用小号测试，**不要放进公开上架的 App 里**。网页版抖音没有普通个人号的官方私信 API，批量自动发消息可能触发滑块、限流甚至封号；脚本已经内置每小时上限、随机停顿、白名单过滤和遇验证码自动停机，但不能保证零风险。
> - 克隆声音请务必先告知对方并取得同意（《民法典》第 1023 条保护声音权益）。App 内也设置了强制阅读 5 秒的警示页和常驻「AI 合成」标识。

---

## 一、本地音色桥 `voice_server.py`（零依赖，标准库直跑）

不需要 `pip install` 任何东西，直接用你电脑的 Python 3 运行。

### 第 1 步：先用 1 分钟测通手机到电脑的网络（强烈推荐）

1. 双击 `start_voice_mock.bat`（或命令行执行 `python voice_server.py --mock`）。
2. 手机和电脑连同一个 Wi-Fi。在电脑上按 `Win + R` 输入 `cmd` 回车，执行 `ipconfig`，找到「IPv4 地址」，例如 `192.168.1.23`。
3. 打开 App → 进入一个角色 → 「音色工坊」→「电脑 GPU 音色」：
   - 地址填 `http://192.168.1.23:8765`（注意带 `http://`）。
   - 点「测试电脑连接」。显示 `mock(提示音)` 就说明网络通了！
   - 点合成试听会听到一段柔和提示音——这是正常的，mock 模式只发提示音不发人声。
4. 第一次运行若 Windows 弹出防火墙窗口，请勾选「专用网络」并点「允许访问」。连不通时 90% 是防火墙拦了 8765 端口。

### 第 2 步：接真正的 GPT-SoVITS 克隆人声

1. 去 GPT-SoVITS 官方仓库（`https://github.com/RVC-Boss/GPT-SoVITS`）下载 Windows 整合包（你这台 RTX 2070 Super 8GB 完全跑得动）。
2. 解压后双击 `go-webui.bat` 启动 WebUI，在里面 1 键启动推理 API（`api_v2.py`，默认监听 `127.0.0.1:9880`），或者直接在整合包目录运行：
   ```
   runtime\python.exe api_v2.py -a 127.0.0.1 -p 9880
   ```
3. 回到本目录，双击 `start_voice_gptsovits.bat`（即 `python voice_server.py --port 8765`）。
4. 准备 3~10 秒干净的对方说话录音（最好无背景音乐、无杂音，并记下这句话一字不差的原话）：
   - **方式 A（推荐）**：在 App「音色工坊」里直接上传这段音频文件或现场录音，填好原话，点「同步到电脑」。App 会自动转成 16kHz 单声道 WAV 推给电脑。
   - **方式 B**：复制 `server_config.example.json` 为 `server_config.json`，把 `ref_wav` 改成你电脑上的 WAV 绝对路径，`ref_text` 填原话，然后重启 `voice_server.py`。
5. 回到 App 点「合成一句话试听」，就能听到克隆出来的声音了。

---

## 二、抖音私用小号全自动值守 `douyin_bot.py`

### 第 1 步：装环境（只需装一次）

在 `companion` 目录打开命令行执行：

```
pip install -r requirements.txt
python -m playwright install chromium
```

### 第 2 步：填配置

第一次随便运行一次（如 `python douyin_bot.py --help` 不会生成，运行 `python -c "import douyin_bot; douyin_bot.load_config()"` 或正式运行一次）会自动生成 `douyin_config.json`。打开它修改：

- `api.api_key`：填你在智谱 BigModel 申请的 API Key（`glm-4.6v-flash` 目前免费且支持看图），或者设置 Windows 环境变量 `ZHIPU_API_KEY`。
- `dm.whitelist`：填允许它自动回私信的好友昵称关键词，例如 `["张三", "我的小号"]`。
- `dm.allow_all_dm`：默认 `false`（只回白名单）。确认稳定后想全自动放开改成 `true`。
- `persona`：小号的人设和说话口吻。
- `selectors`：网页版抖音改版时，只需要改这里的选择器，不用动 Python 代码。

### 第 3 步：小号扫码登录

双击 `start_douyin_login.bat`。会弹出 Chromium 窗口：
- **用小号扫码登录，千万别扫大号。**
- 登录成功后回到黑色命令行窗口按一下回车，登录状态就永久保存在 `browser_profile` 文件夹里了。

### 第 4 步：开启全自动

双击 `start_douyin_bot.bat`。运行机制：

- **私信**：每 20 秒看一次未读会话。命中白名单后先等 8 秒把对方连发的消息合并成一段，再交给模型生成回复并自动发送。
- **@ 我的视频**：每 90 秒检查一次「提到我的」。发现没见过的 @ 会打开视频，按 0.65 秒间隔连抽 4 帧截图一起发给多模态模型，看懂内容后写一句 20~45 字的自然评论发出去。
- **安全护栏**：
  - 同一内容用 SQLite 永久去重，绝不重复回同一条；
  - 每小时最多自动回复 40 条，两条回复之间随机停 3.5~8 秒；
  - 一旦页面出现「滑块 / 安全验证 / 操作过于频繁」等字样，**立刻停机**并生成 `CAPTCHA_PAUSE.flag` 文件。你需要手动去浏览器里滑完验证码，删掉这个文件后再重启脚本。

---

## 外网也能用（出门不在同一个 Wi-Fi）

电脑和手机都安装免费开源组网工具 **Tailscale**（`https://tailscale.com`）并登录同一个账号，手机的「电脑音色桥地址」填电脑的 Tailscale 虚拟 IP（`100.x.x.x:8765`），出门在外也能随时调用家里电脑显卡跑音色克隆。**不建议直接把 8765 端口映射到公网路由器上**，它没有鉴权密码。
