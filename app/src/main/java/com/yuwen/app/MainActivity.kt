package com.yuwen.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import com.yuwen.app.data.ImportParser
import com.yuwen.app.data.IncomingShare
import com.yuwen.app.data.SettingsRepo
import com.yuwen.app.ui.AppRoot
import com.yuwen.app.ui.Nav
import com.yuwen.app.ui.WatchBus
import com.yuwen.app.ui.WatchParams
import com.yuwen.app.watch.ScreenWatchService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {

    private val captureLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            ScreenWatchService.start(
                this,
                res.resultCode,
                res.data!!,
                WatchParams.charId,
                WatchParams.alpha,
                WatchParams.lightText,
                WatchParams.intervalSec,
                WatchParams.autoScene
            )
            SettingsRepo.toastMessage.value = "已开始屏幕陪看，切换到抖音即可（长按气泡结束）"
        } else {
            SettingsRepo.toastMessage.value = "你取消了屏幕共享授权，陪看未开启"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        splash.setOnExitAnimationListener { splashView ->
            // 立即干净移除系统闪屏，避免自定义慢退场与首帧 SurfaceSyncGroup 互等
            splashView.remove()
        }
        super.onCreate(savedInstanceState)
        SettingsRepo.init(this)
        try {
            com.yuwen.app.data.ProactiveEngine.scheduleDailyDiary(this)
            com.yuwen.app.data.ProactiveEngine.scheduleNextProactive(this)
        } catch (_: Exception) {}

        WatchBus.onRequestCapture = {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            try {
                captureLauncher.launch(mpm.createScreenCaptureIntent())
            } catch (e: Exception) {
                SettingsRepo.toastMessage.value = "无法发起系统屏幕共享：" + (e.message ?: "未知错误")
            }
        }

        if (Build.VERSION.SDK_INT >= 33) {
            // 等 1.95s 品牌开屏结束后再弹系统权限框，避免遮住 solace. 动画
            lifecycleScope.launch {
                kotlinx.coroutines.delay(2600)
                if (!isFinishing && ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
                }
            }
        }

        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        forceHighRefreshRate()
        setContent { AppRoot() }
        handleShareIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        forceHighRefreshRate()
        lifecycleScope.launch(Dispatchers.IO) {
            try { com.yuwen.app.data.DiaryEngine.catchUpIfNeeded(this@MainActivity) } catch (_: Exception) {}
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) forceHighRefreshRate()
    }

    /** 强制请求屏幕支持的最高刷新率模式（120Hz/144Hz/165Hz 屏幕不再被默认锁 60Hz）。 */
    private fun forceHighRefreshRate() {
        try {
            val disp = if (Build.VERSION.SDK_INT >= 30) display else window.decorView.display
            if (disp != null) {
                val modes = disp.supportedModes
                if (modes != null && modes.isNotEmpty()) {
                    val bestRate = modes.maxOf { it.refreshRate }
                    val target = modes.filter { it.physicalWidth == disp.width && it.physicalHeight == disp.height }.maxByOrNull { it.refreshRate }
                        ?: modes.maxByOrNull { it.refreshRate }
                    if (target != null) {
                        val lp = window.attributes
                        lp.preferredDisplayModeId = target.modeId
                        lp.preferredRefreshRate = bestRate
                        window.attributes = lp
                    }
                }
            }
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        WatchBus.onRequestCapture = null
        super.onDestroy()
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        val cid = intent.getStringExtra("char_id")
        if (!cid.isNullOrBlank()) {
            val route = intent.getStringExtra("open_route") ?: "chat"
            intent.removeExtra("char_id")
            SettingsRepo.updateSettings { it.copy(onboardDone = true) }
            Nav.go(if (route == "diary") "diary" else "chat", cid)
            return
        }
        val action = intent.action ?: return
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE && action != Intent.ACTION_VIEW) return

        SettingsRepo.updateSettings { it.copy(onboardDone = true) }

        if (action == Intent.ACTION_SEND || action == Intent.ACTION_SEND_MULTIPLE) {
            val extraParts = mutableListOf<String>()
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.let { extraParts.add(it) }
            if (action == Intent.ACTION_SEND_MULTIPLE) {
                val list: ArrayList<CharSequence>? = try {
                    @Suppress("DEPRECATION")
                    intent.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT)
                } catch (_: Exception) { null }
                if (!list.isNullOrEmpty()) list.map { it.toString() }.let { extraParts.clear(); extraParts.addAll(it) }
            }
            val subject = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString()?.trim().orEmpty()
            val rawBody = extraParts.joinToString("\n").trim()
            val body = when {
                rawBody.isNotBlank() -> rawBody
                subject.isNotBlank() -> subject
                else -> ""
            }
            if (body.isNotBlank()) {
                val lines = try { ImportParser.parseText("微信文本", body) } catch (_: Exception) { emptyList() }
                if (lines.size >= 2) {
                    enqueueShare(IncomingShare("来自分享的聊天记录", lines, "text"))
                    Nav.tab("tab_import")
                } else {
                    SettingsRepo.pendingShareText.value = body
                }
                return
            }
        }

        val uri: Uri? = when {
            intent.data != null && action == Intent.ACTION_VIEW -> intent.data
            Build.VERSION.SDK_INT >= 33 -> intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else -> @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }

        if (uri == null) {
            SettingsRepo.toastMessage.value = "收到了分享，但没读到文件内容（微信临时授权可能已失效，请重发一次）"
            Nav.tab("tab_import")
            return
        }

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val name = queryDisplayName(uri) ?: "share_${System.currentTimeMillis()}.zip"
                    val bytes = contentResolver.openInputStream(uri)?.use { input ->
                        val buf = java.io.ByteArrayOutputStream()
                        val tmp = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val n = input.read(tmp)
                            if (n <= 0) break
                            total += n
                            if (total > 80 * 1024 * 1024) throw IllegalStateException("文件超过 80MB 上限")
                            buf.write(tmp, 0, n)
                        }
                        buf.toByteArray()
                    } ?: throw IllegalStateException("无法打开分享文件流")

                    // 立即落一份到私有目录，防止微信临时 URI 权限过期后重试失败
                    val dir = File(filesDir, "imports").apply { mkdirs() }
                    File(dir, "${System.currentTimeMillis()}_$name").writeBytes(bytes)

                    val lines = ImportParser.parseBytes(name, bytes)
                    Pair(name, lines)
                } catch (e: Exception) {
                    Pair("读取失败：" + (e.message ?: "格式不支持"), emptyList())
                }
            }

            if (result.second.isEmpty()) {
                SettingsRepo.toastMessage.value = "没有解析出对话：" + result.first + "（可在导入页试粘贴或截图 OCR）"
            } else {
                val cleanLabel = if (result.first.startsWith("读取失败")) "导入失败" else result.first
                enqueueShare(IncomingShare(cleanLabel, result.second, result.first))
            }
            if (SettingsRepo.characters.value.isEmpty()) {
                SettingsRepo.toastMessage.value = "已解析 ${result.second.size} 条，先点「+」新建一个角色再收下"
            }
            Nav.tab("tab_import")
        }
    }

    private fun enqueueShare(share: IncomingShare) {
        SettingsRepo.incomingShares.value = listOf(share) + SettingsRepo.incomingShares.value
        SettingsRepo.toastMessage.value = "收到「${share.label}」共 ${share.lines.size} 条，请在导入页确认归属"
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) { null }
    }
}
