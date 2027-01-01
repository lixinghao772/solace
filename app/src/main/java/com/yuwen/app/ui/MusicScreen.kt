package com.yuwen.app.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yuwen.app.data.SettingsRepo
import com.yuwen.app.music.LocalMusicPlayer
import com.yuwen.app.music.MediaSyncService
import kotlinx.coroutines.delay

@Composable
fun MusicTabContent(onOpenWatch: () -> Unit) {
    val p = LocalPalette.current
    val ctx = LocalContext.current
    val chars = SettingsRepo.characters.value
    val firstChar = chars.firstOrNull()

    var notifPerm by remember { mutableStateOf(MediaSyncService.isEnabled(ctx)) }
    val snap by MediaSyncService.current.collectAsState()
    val localState by LocalMusicPlayer.state.collectAsState()
    var positionMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            MediaSyncService.instance?.refreshNow()
            notifPerm = MediaSyncService.isEnabled(ctx)
            positionMs = LocalMusicPlayer.tick().positionMs
            delay(1200)
        }
    }

    var searchQuery by remember { mutableStateOf("") }
    var showGuide by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf("") }

    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            val added = LocalMusicPlayer.addUris(ctx, uris)
            statusMsg = "已导入 $added 首本机歌曲（共 ${LocalMusicPlayer.state.value.tracks.size} 首），可以直接点名播放。"
        }
    }

    fun openUrl(u: String) {
        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } catch (_: Exception) { statusMsg = "打不开链接：请确认系统里有浏览器" }
    }

    fun chatAboutMusic(prefill: String) {
        if (firstChar == null) {
            SettingsRepo.toastMessage.value = "先去「角色」页建一个角色，让它陪你听歌"
        } else {
            SettingsRepo.pendingDraft.value = firstChar.id to prefill
            Nav.go("chat", firstChar.id)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 155.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Column(modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(top = 10.dp, bottom = 4.dp)) {
                Text("一起听", color = p.sub, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Text("一起听歌 · 一起刷", color = p.ink, fontSize = 27.sp, fontWeight = FontWeight.SemiBold)
                Text("不要账号密码，也能知道你在放什么、陪你看同一屏。", color = p.sub, fontSize = 12.5.sp)
            }
        }

        // 抖音共看入口
        item {
            GlassSurface(onClick = onOpenWatch, tint = p.accentSoft, tintAlphaOverride = if (p.isDark) null else 0.7f) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.OndemandVideo, contentDescription = null, tint = p.accent, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("一起刷抖音 · 透明气泡陪看", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, color = p.ink)
                        Text("你在手机上自己滑，TA 隔着透明气泡看图随口吐槽，不碰你的抖音号。", fontSize = 12.sp, color = p.sub, lineHeight = 18.sp)
                    }
                    Icon(Icons.Outlined.KeyboardArrowRight, contentDescription = null, tint = p.accent)
                }
            }
        }

        item { SectionHeader("Music · External", "外部播放器陪听（网易云 / QQ / 汽水）", "一次开启系统「通知使用权」，就能读歌名、切歌暂停") }

        item {
            GlassSurface {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(if (notifPerm) "✓ 媒体感知已连接" else "未开启「通知使用权」", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = if (notifPerm) p.ink else p.accent)
                            Text(if (notifPerm) "正在读取系统当前播放会话" else "开启后才能知道你在网易云/QQ放什么歌、帮你切歌。", fontSize = 11.5.sp, color = p.sub)
                        }
                        SolidButton(if (notifPerm) "重新检测" else "去开启权限", onClick = {
                            if (notifPerm) { MediaSyncService.instance?.refreshNow() }
                            else MediaSyncService.openSettings(ctx)
                        }, small = true, accent = !notifPerm)
                    }

                    if (snap != null) {
                        val s = snap!!
                        Spacer(Modifier.height(14.dp))
                        Text(s.appLabel, fontSize = 10.5.sp, color = p.accent)
                        Text(s.title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = p.ink, maxLines = 1)
                        Text(s.artist.ifBlank { "未知歌手" }, fontSize = 13.sp, color = p.sub)
                        Spacer(Modifier.height(8.dp))
                        val prog = if (s.durationMs > 0) (s.positionMs.toFloat() / s.durationMs).coerceIn(0f, 1f) else 0f
                        LinearProgressIndicator(progress = { prog }, modifier = Modifier.fillMaxWidth().height(3.dp), color = p.ink, trackColor = p.hairline)
                        Row(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                            Text(fmtMs(s.positionMs), fontSize = 10.sp, color = p.faint, modifier = Modifier.weight(1f))
                            Text(fmtMs(s.durationMs), fontSize = 10.sp, color = p.faint)
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { MediaSyncService.instance?.control("prev") }) { Icon(Icons.Outlined.SkipPrevious, contentDescription = "上一首", tint = p.ink, modifier = Modifier.size(28.dp)) }
                            Spacer(Modifier.width(16.dp))
                            GlassSurface(shape = androidx.compose.foundation.shape.CircleShape, onClick = { MediaSyncService.instance?.control(if (s.isPlaying) "pause" else "play") }, contentPadding = PaddingValues(14.dp)) {
                                Icon(if (s.isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow, contentDescription = "播放暂停", tint = p.ink, modifier = Modifier.size(26.dp))
                            }
                            Spacer(Modifier.width(16.dp))
                            IconButton(onClick = { MediaSyncService.instance?.control("next") }) { Icon(Icons.Outlined.SkipNext, contentDescription = "下一首", tint = p.ink, modifier = Modifier.size(28.dp)) }
                        }
                        SolidButton(
                            text = "让 ${firstChar?.name ?: "TA"} 陪你聊这首《${s.title}》",
                            onClick = { chatAboutMusic("我又在听《${s.title}》${if (s.artist.isNotBlank()) " - ${s.artist}" else ""}，陪我听会儿或者聊聊这首歌吧。") },
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                        )
                    } else if (notifPerm) {
                        Spacer(Modifier.height(10.dp))
                        Text("现在还没读到播放会话。去网易云或 QQ 音乐放一首歌，再回到这里就能看到歌名并切歌。", fontSize = 12.sp, color = p.faint)
                    }
                }
            }
        }

        // 指定点歌
        item {
            GlassSurface {
                Column {
                    Text("指定点一首歌", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = p.ink)
                    Text("不用接音乐付费 API：优先让当前播放器按歌名搜放；不支持就一键跳到搜索结果页，点一下即播。", fontSize = 11.5.sp, color = p.sub, lineHeight = 17.sp)
                    Spacer(Modifier.height(8.dp))
                    YuwenTextField(searchQuery, { searchQuery = it }, placeholder = "输入歌名，最好带上歌手，例如：晴天 周杰伦", singleLine = true)
                    Spacer(Modifier.height(8.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SolidButton("让播放器直接搜放", onClick = {
                            if (searchQuery.isBlank()) { statusMsg = "先输入歌名"; return@SolidButton }
                            val ok = MediaSyncService.instance?.control("search", searchQuery) == true
                            statusMsg = if (ok) "已发送搜放指令给音乐 App（部分版本不支持此指令，请观察是否已播放；没反应就点右边跳搜索）" else "没读到正在运行的播放器会话，请先打开网易云/QQ音乐，或用右侧按钮跳搜索。"
                        }, small = true, modifier = Modifier.weight(1f))
                        SolidButton("网易云搜索", onClick = { if (searchQuery.isNotBlank()) openUrl("https://music.163.com/#/search/m/?s=${Uri.encode(searchQuery)}&type=1") }, small = true, accent = false)
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("QQ 音乐搜索 →", fontSize = 12.sp, color = p.accent, modifier = Modifier.clickable { if (searchQuery.isNotBlank()) openUrl("https://y.qq.com/portal/search.html?t=song&w=${Uri.encode(searchQuery)}") })
                        Text("·  汽水音乐搜索 →", fontSize = 12.sp, color = p.sub, modifier = Modifier.clickable { if (searchQuery.isNotBlank()) openUrl("https://www.douyin.com/search/${Uri.encode(searchQuery)}?type=general") })
                    }
                    if (statusMsg.isNotBlank()) { Spacer(Modifier.height(8.dp)); Text(statusMsg, fontSize = 11.5.sp, color = p.accent, lineHeight = 17.sp) }
                }
            }
        }

        // 本地曲库同播
        item {
            GlassSurface {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("本机曲库 · 100% 指定点歌", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = p.ink, modifier = Modifier.weight(1f))
                        SolidButton("选歌导入", onClick = { audioPicker.launch(arrayOf("audio/*")) }, small = true, accent = false)
                    }
                    Text("导入你手机里的音乐文件后，聊天里直接发「放晴天」TA 就会找出来播，还能精确定位秒数。", fontSize = 11.5.sp, color = p.sub, lineHeight = 17.sp)
                    if (localState.tracks.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        val current = localState.tracks.getOrNull(localState.index)
                        if (current != null) {
                            Box(modifier = Modifier.fillMaxWidth().background(p.accentSoft.copy(alpha = 0.5f), androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).padding(12.dp)) {
                                Column {
                                    Text("正在本机播放", fontSize = 10.sp, color = p.accent)
                                    Text(current.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = p.ink, maxLines = 1)
                                    Spacer(Modifier.height(4.dp))
                                    val dur = localState.durationMs.coerceAtLeast(current.durationMs)
                                    Slider(
                                        value = if (dur > 0) (positionMs.toFloat() / dur).coerceIn(0f, 1f) else 0f,
                                        onValueChange = { ratio -> if (dur > 0) LocalMusicPlayer.seekTo((ratio * dur).toLong()) },
                                        colors = SliderDefaults.colors(thumbColor = p.ink, activeTrackColor = p.ink)
                                    )
                                    Row {
                                        SolidButton(if (localState.isPlaying) "暂停" else "继续", onClick = { LocalMusicPlayer.toggle() }, small = true, accent = false)
                                        Spacer(Modifier.width(8.dp))
                                        SolidButton("切下一首", onClick = { LocalMusicPlayer.next() }, small = true, accent = false)
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                        localState.tracks.take(30).forEachIndexed { idx, t ->
                            Row(modifier = Modifier.fillMaxWidth().clickable { LocalMusicPlayer.playAt(idx) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(if (idx == localState.index && localState.isPlaying) Icons.Outlined.VolumeUp else Icons.Outlined.MusicNote, contentDescription = null, tint = if (idx == localState.index) p.accent else p.sub, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(t.title, fontSize = 13.sp, color = p.ink, maxLines = 1)
                                    if (t.artist.isNotBlank()) Text(t.artist, fontSize = 11.sp, color = p.sub, maxLines = 1)
                                }
                                Text("删除", fontSize = 11.sp, color = p.faint, modifier = Modifier.clickable { LocalMusicPlayer.removeAt(idx) }.padding(6.dp))
                            }
                        }
                    }
                }
            }
        }

        item {
            GlassSurface(onClick = { showGuide = !showGuide }, contentPadding = PaddingValues(12.dp)) {
                Column {
                    Text(if (showGuide) "收起听歌原理说明" else "为什么这样能控制网易云/QQ？（原理说明）", fontSize = 12.sp, color = p.sub)
                    if (showGuide) {
                        Spacer(Modifier.height(6.dp))
                        Text("安卓系统的 MediaSession 就像音乐播放器对外的标准遥控器：下拉通知栏的音乐卡片用的就是它。solace通过你已授予的「通知使用权」读到歌曲标题与进度，并按下它的播放/暂停/下一首按钮。没有破解任何 App，也不会下载流媒体歌曲文件。AI 说话时建议戴耳机，避免它的声音干扰外部录音。", fontSize = 11.5.sp, color = p.sub, lineHeight = 18.sp)
                    }
                }
            }
        }
    }
}

private fun fmtMs(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "${s / 60}:%02d".format(s % 60)
}
