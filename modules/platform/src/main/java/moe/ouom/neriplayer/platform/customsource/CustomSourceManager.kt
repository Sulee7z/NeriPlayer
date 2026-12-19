package moe.ouom.neriplayer.platform.customsource

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.core.customsource/CustomSourceManager
 * Created: 2026/7/26
 *
 * 自定义音源的高层门面:管理引擎生命周期,给播放链路提供 resolveNeteaseUrl,
 * 给 UI 提供导入/启用/删除/测试。
 */

import android.content.Context
import android.os.SystemClock
import moe.ouom.neriplayer.network.http.readTextBounded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import moe.ouom.neriplayer.network.http.awaitResponse

private const val TAG = "NERI-CustomSourceMgr"
/** LX Mobile 只在候选源之间切换，不对每个平台连续做长随机退避。 */
private const val MAX_RESOLVE_RETRIES = 0
private const val CUSTOM_SOURCE_TIMEOUT_MS = 15_000L
private const val OTHER_SOURCE_SEARCH_TIMEOUT_MS = 8_000L

/** 解析成功 URL 的内存缓存时长: 短 TTL 即可覆盖"同一首重播/seek 刷新"的热点场景 */
private const val URL_CACHE_TTL_MS = 15 * 60 * 1000L

class CustomSourceManager(
    private val appContext: Context,
    val repository: CustomSourceRepository,
    private val matchNetease: (suspend (SongItem) -> Long?)? = null
) {
    private val engineMutex = Mutex()
    // 多源共存:每个启用音源各持有一个引擎,按 id 缓存
    private val engines = HashMap<String, LxScriptEngine>()
    /** 对齐 LX Mobile 的 getOtherSourcePromises，避免预取和首播重复跑同一轮脚本。 */
    private val inFlightNetease = CustomSourceRequests()

    private data class CachedUrl(val url: String, val ts: Long)
    private val urlCache = ConcurrentHashMap<String, CachedUrl>()

    private fun readUrlCache(key: String): String? {
        val now = SystemClock.elapsedRealtime()
        val entry = urlCache[key] ?: return null
        if (now - entry.ts >= URL_CACHE_TTL_MS) {
            urlCache.remove(key)
            return null
        }
        return entry.url
    }

    private fun writeUrlCache(key: String, url: String) {
        if (urlCache.size >= 512) urlCache.clear()
        urlCache[key] = CachedUrl(url, SystemClock.elapsedRealtime())
    }

    /**
     * 是否存在已启用的音源。
     * 只要启用了音源就尝试(即使脚本没声明 wy,也可能通过其它平台"解锁"匹配)。
     */
    fun hasActiveNeteaseSource(): Boolean = repository.activeSources.isNotEmpty()

    /**
     * 只解析当前网易云源。
     *
     * LX Mobile 的行为是先请求当前源，当前源失败后才搜索其它平台。
     * 因此这里不能把同一个脚本声明的 tx/kg/kw/mg 当成首轮候选，否则首次播放
     * 会在一个脚本内串行搜索多个平台。
     * @param neteaseQualityKey NeriPlayer 的网易云音质 key
     * @return 可播放 URL,失败或无可用音源返回 null
     */
    suspend fun resolveNeteaseUrl(
        song: SongItem, neteaseQualityKey: String, forceRefresh: Boolean = false,
        rejectedUrls: Set<String> = emptySet()
    ): String? {
        repository.load()
        if (forceRefresh || rejectedUrls.isNotEmpty()) {
            return resolveNeteaseUrlInternal(song, neteaseQualityKey, forceRefresh = true, rejectedUrls = rejectedUrls)
        }
        val requestKey = "${repository.activeSources.map { it.id }}:${song.channelId}:${song.audioId}:${song.id}:$neteaseQualityKey"
        return inFlightNetease.resolve(requestKey) {
            resolveNeteaseUrlInternal(song, neteaseQualityKey, forceRefresh = false)
        }
    }

    private suspend fun resolveNeteaseUrlInternal(
        song: SongItem,
        neteaseQualityKey: String,
        forceRefresh: Boolean,
        rejectedUrls: Set<String> = emptySet()
    ): String? {
        repository.load()
        val actives = repository.activeSources
        if (actives.isEmpty()) return null

        val lxQuality = mapNeteaseQualityToLx(neteaseQualityKey)

        // 同一首歌短时间内重播/seek 刷新时, 直接复用上次解析结果, 不再跑脚本
        val songIdKey = "${actives.map { it.id }}:${song.channelId}:${song.audioId}:${song.id}:$neteaseQualityKey"
        if (forceRefresh) urlCache.remove(songIdKey)
        val cached = if (forceRefresh) null else readUrlCache(songIdKey)
        if (cached != null) {
            NPLogger.d(TAG, "自定义音源命中缓存: id=${song.id} quality=$neteaseQualityKey")
            return cached
        }

        val baseMusicInfo = buildLxMusicInfo(song)

        for (active in actives) {
            if (!supportsPlatform(active, CustomAudioSource.LX_SOURCE_NETEASE)) continue
            val eng = ensureEngine(active) ?: continue
            val url = resolveWithEngine(
                active = active,
                engine = eng,
                platform = CustomAudioSource.LX_SOURCE_NETEASE,
                quality = lxQuality,
                musicInfo = baseMusicInfo,
                timeoutMs = CUSTOM_SOURCE_TIMEOUT_MS,
                maxRetries = MAX_RESOLVE_RETRIES
            ) ?: continue
            if (url in rejectedUrls) continue
            writeUrlCache(songIdKey, url)
            NPLogger.i(TAG, "自定义音源命中: ${active.name}/wy quality=$lxQuality id=${song.id}")
            return url
        }
        NPLogger.w(TAG, "自定义音源全部失败: id=${song.id} name=${song.name} artist=${song.artist}")
        return null
    }

    /**
     * 直接解析一首 QQ 音乐歌曲的播放地址。
     *
     * 不经过跨平台搜索: [qqSongMid] 就是 QQ 音乐原生 ID, 直接交给脚本的 tx 平台解析。
     * 供 QQ 音乐曲目的播放链路使用(QQ 官方接口已不再对匿名请求下发播放地址)。
     */
    suspend fun resolveQqSongUrl(
        song: SongItem,
        qqSongMid: String,
        qualityKey: String
    ): String? {
        return resolveSongByPlatform(
            song = song,
            platformKey = CustomAudioSource.LX_SOURCE_TENCENT,
            nativeId = qqSongMid,
            extra = emptyMap(),
            qualityKey = qualityKey,
            cachePrefix = "qq"
        )
    }

    /**
     * 用指定平台的原生 ID 让自定义音源脚本解析播放地址。
     *
     * 与 LX Mobile 的 getOtherSource 思路一致: app 层负责搜索目标平台的原生 ID,
     * 脚本只负责用该 ID 解析 URL，候选限定在脚本 inited 声明的平台内。
     *
     * @param nativeId 目标平台的原生曲目 ID，旧酷狗收藏允许传 hash 后补全 Audioid。
     * @param extra 该平台解析可能需要的附加字段 (如酷狗的 hash / album_id)
     */
    suspend fun resolveSongByPlatform(
        song: SongItem,
        platformKey: String,
        nativeId: String,
        extra: Map<String, String> = emptyMap(),
        qualityKey: String,
        cachePrefix: String = "platform",
        forceRefresh: Boolean = false,
        platformMatch: PlatformMatch? = null,
        rejectedUrls: Set<String> = emptySet()
    ): String? {
        if (nativeId.isBlank()) return null
        repository.load()
        val actives = repository.activeSources
        if (actives.none { supportsPlatform(it, platformKey) }) return null

        val lxQuality = mapNeteaseQualityToLx(qualityKey)
        val cacheKey = "$cachePrefix:${actives.map { it.id }}:$nativeId:$platformKey:$qualityKey"
        if (forceRefresh || rejectedUrls.isNotEmpty()) urlCache.remove(cacheKey)
        else readUrlCache(cacheKey)?.let { return it }

        // Older saved platform songs contain only the native ID. Enrich only an exact ID match.
        val match = platformMatch ?: if (platformKey == "tx" || platformKey == "kg") {
            withTimeoutOrNull(OTHER_SOURCE_SEARCH_TIMEOUT_MS) {
                PlatformSongMatcher.findNativeId(platformKey, song.name, song.artist, song.durationMs, nativeId)
            }
        } else null
        val baseInfo = buildLxMusicInfo(song, platformKey, nativeId, match).apply {
            extra.forEach { (k, v) -> if (v.isNotBlank()) put(k, v) }
        }

        for (active in actives) {
            if (!supportsPlatform(active, platformKey)) continue
            val eng = ensureEngine(active) ?: continue
            val url = resolveWithEngine(
                active = active,
                engine = eng,
                platform = platformKey,
                quality = lxQuality,
                musicInfo = baseInfo,
                timeoutMs = CUSTOM_SOURCE_TIMEOUT_MS,
                maxRetries = MAX_RESOLVE_RETRIES
            ) ?: continue
            if (url in rejectedUrls) continue
            writeUrlCache(cacheKey, url)
            NPLogger.i(TAG, "自定义音源命中($platformKey): ${active.name} id=${song.id}")
            return url
        }
        NPLogger.w(TAG, "自定义音源 $platformKey 解析全部失败: id=${song.id} nativeId=$nativeId")
        return null
    }

    /**
     * 网易云歌曲自动切换其它音乐平台 (类似 LX 的 getOtherSource)。
     *
     * 按 酷我 -> 酷狗 -> QQ音乐 -> 咪咕 顺序, 用 [PlatformSongMatcher] 按歌名+歌手
     * 搜索目标平台的原生 ID, 再交给自定义音源脚本解析播放地址。任一平台命中即返回。
     *
     * @return 播放 URL; 全部失败或无可用脚本返回 null
     */
    suspend fun resolveNeteaseViaOtherPlatforms(
        song: SongItem,
        qualityKey: String,
        forceRefresh: Boolean = false,
        rejectedUrls: Set<String> = emptySet()
    ): String? = resolveOtherPlatforms(song, "wy", qualityKey, forceRefresh, rejectedUrls)

    suspend fun resolveOtherPlatforms(
        song: SongItem,
        originalPlatform: String,
        qualityKey: String,
        forceRefresh: Boolean,
        rejectedUrls: Set<String> = emptySet()
    ): String? {
        if (song.name.isBlank()) return null
        repository.load()
        val activeSources = repository.activeSources
        if (activeSources.isEmpty()) return null

        // LX Mobile 并发搜索其它平台，再按候选顺序逐个请求 musicUrl。
        // 搜索阶段只做一次，结果由 PlatformSongMatcher 自己缓存。
        val platformOrder = alternateLxPlatforms(originalPlatform, activeSources, matchNetease != null)
        val matches = searchCustomSourcePlatforms(platformOrder, OTHER_SOURCE_SEARCH_TIMEOUT_MS) { platform ->
            if (platform == CustomAudioSource.LX_SOURCE_NETEASE) {
                matchNetease?.invoke(song)?.takeIf { it > 0 }?.let { PlatformMatch(it.toString()) }
            } else {
                PlatformSongMatcher.findNativeId(platform, song.originalName?.takeIf(String::isNotBlank) ?: song.name,
                    song.originalArtist?.takeIf(String::isNotBlank) ?: song.artist, song.durationMs)
            }
        }

        for ((platform, match) in matches) {
            if (match == null) continue
            val url = resolveSongByPlatform(
                song = song,
                platformKey = platform,
                nativeId = match.songmid,
                extra = match.extra,
                qualityKey = qualityKey,
                cachePrefix = "auto",
                forceRefresh = forceRefresh,
                platformMatch = match,
                rejectedUrls = rejectedUrls
            )
            if (!url.isNullOrBlank()) {
                NPLogger.i(
                    TAG,
                    "自动切换平台成功: id=${song.id} $originalPlatform -> $platform"
                )
                return url
            }
        }
        NPLogger.w(TAG, "自动切换平台未命中: id=${song.id} source=$originalPlatform")
        return null
    }

    private fun supportsPlatform(source: CustomAudioSource, platform: String): Boolean {
        return source.supportedSources.isEmpty() || source.supportedSources.containsKey(platform)
    }

    private suspend fun resolveWithEngine(
        active: CustomAudioSource,
        engine: LxScriptEngine,
        platform: String,
        quality: String,
        musicInfo: JSONObject,
        timeoutMs: Long,
        maxRetries: Int
    ): String? {
        var attempt = 0
        while (true) {
            val startedAt = SystemClock.elapsedRealtime()
            val result = try {
                engine.resolve(
                    source = platform,
                    quality = quality,
                    musicInfo = musicInfo,
                    timeoutMs = timeoutMs
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(TAG, "自定义音源解析异常(${active.name}/$platform)", error)
                LxScriptEngine.ResolveResult(null, "异常: ${error.message}", transient = true)
            }
            NPLogger.d(
                TAG,
                "自定义音源阶段: source=${active.name}, platform=$platform, " +
                    "elapsedMs=${SystemClock.elapsedRealtime() - startedAt}, " +
                    "ok=${!result.url.isNullOrBlank()}, transient=${result.transient}"
            )
            if (!result.url.isNullOrBlank()) return result.url
            if (!result.transient || attempt >= maxRetries) return null
            attempt++
        }
    }

    /** Validate the LX header without executing the script or rejecting obfuscated code. */
    fun validateScriptContent(scriptContent: String): Boolean {
        return CustomSourceMetadataParser.isImportable(scriptContent)
    }

    /**
     * 从 URL 下载脚本内容(导入用)。返回 null 表示下载失败。
     */
    suspend fun fetchScriptFromUrl(url: String): String? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return@withContext null
        try {
            val client = okhttp3.OkHttpClient.Builder()
                .proxySelector(moe.ouom.neriplayer.network.security.CustomSourceProxySelector)
                .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                .callTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                .followRedirects(true)
                .build()
            val request = okhttp3.Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36")
                .build()
            client.newCall(request).awaitResponse { response ->
                if (!response.isSuccessful) return@awaitResponse null
                val body = response.body.readTextBounded(CustomSourceMetadataParser.MAX_SCRIPT_BYTES)
                body
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            NPLogger.w(TAG, "下载脚本失败: $url -> ${e.message}")
            null
        }
    }

    /**
     * 运行一段脚本并等待其 inited,返回解析出的支持平台。用于导入时探测与"测试"。
     * 使用一次性引擎,用完即销毁。
     */
    suspend fun probeScript(scriptContent: String): LxScriptEngine.InitResult {
        val probe = LxScriptEngine(appContext, scriptContent)
        return try {
            probe.start(timeoutMs = 22_000)
        } finally {
            probe.destroy()
        }
    }

    /**
     * 端到端诊断:用当前启用音源真实解析一首示例网易云歌曲,返回可读结果。
     * 供设置页"测试"按钮使用,无需 logcat 即可看到失败原因。
     */
    private val diagnosticSong = SongItem(186016L, "晴天", "周杰伦", "叶惠美", 18905L, 269000L, null)

    suspend fun diagnoseActiveNetease(): String {
        val active = repository.activeSource ?: return "请先启用一个音源"
        return diagnoseNetease(active)
    }

    /** 对指定音源做端到端测试(多音源时可在列表里逐个测试)。 */
    suspend fun diagnoseNetease(source: CustomAudioSource): String {
        val active = source

        // 复用已缓存的引擎(不再每次测试都重建 WebView);失败时才建一次性引擎拿错误详情
        val eng = ensureEngine(active)
        if (eng == null) {
            val script = repository.readScript(active) ?: return "脚本内容缺失"
            val probe = LxScriptEngine(appContext, script)
            return try {
                val init = probe.start()
                val log = probe.recentHttpLog()
                val logBlock = if (log.isEmpty()) "" else "\n③ 请求:\n" + log.joinToString("\n") { "   $it" }
                "① 初始化失败: ${init.error ?: "未知"}$logBlock"
            } finally {
                probe.destroy()
            }
        }

        val init = eng.initInfo() ?: return "引擎状态异常,请重试"
        val platforms = init.sources.entries.joinToString(" | ") { (k, v) ->
            "$k: ${v.joinToString(",")}"
        }.ifBlank { "(无)" }
        val hasNetease = init.sources.containsKey(CustomAudioSource.LX_SOURCE_NETEASE)
        var lastDetail = "未声明网易云平台"
        var success = false
        if (hasNetease) {
            val result = eng.resolve(source = CustomAudioSource.LX_SOURCE_NETEASE, quality = "320k",
                musicInfo = buildLxMusicInfo(diagnosticSong))
            lastDetail = result.detail
            success = result.url != null
        }

        // 对脚本声明的其它平台逐一跑一遍"搜索匹配原生ID + 解析"全链路,
        // 用几首常见热门歌验证跨平台切换是否真的能用,而不是静默跳过。
        val crossPlatformSamples = listOf("晴天" to "周杰伦", "光年之外" to "邓紫棋", "起风了" to "买辣椒也用券")
        val crossPlatformLines = mutableListOf<String>()
        for (platform in init.sources.keys) {
            if (platform == CustomAudioSource.LX_SOURCE_NETEASE) continue
            var matchedLine: String? = null
            for ((name, artist) in crossPlatformSamples) {
                val match = PlatformSongMatcher.findNativeId(platform, name, artist, -1L)
                if (match != null) {
                    val sample = SongItem(0L, name, artist, "", 0L, 0L, null)
                    val musicInfo = buildLxMusicInfo(sample, platform, match.songmid, match)
                    val result = eng.resolve(source = platform, quality = "320k", musicInfo = musicInfo)
                    if (result.url != null) success = true
                    matchedLine = if (result.url != null) {
                        "$platform: 搜到「$name」(原生id=${match.songmid}),解析成功"
                    } else {
                        "$platform: 搜到「$name」(原生id=${match.songmid}),但脚本解析失败: ${result.detail}"
                    }
                    break
                }
            }
            crossPlatformLines.add(
                matchedLine ?: "$platform: 跨平台搜索未命中测试曲目(接口可能被限流/失效,不代表所有歌都搜不到)"
            )
        }

        val httpLines = eng.recentHttpLog()
        val httpBlock = if (httpLines.isEmpty()) "③ 网络请求: (无)"
        else "③ 配置/解析请求:\n" + httpLines.takeLast(6).joinToString("\n") { "   $it" }

        val hint = buildString {
            when {
                success ->
                    append("\n测试曲目已取得播放地址。启用音源并打开「自定义音源优先」后，按声明的平台解析；当前平台失败时匹配其它平台。")
                !hasNetease ->
                    append("\n该源通过其它平台匹配网易云歌曲。本次测试未取得播放地址，失败原因见上方。")
                else ->
                    append("\n脚本已运行，但本次测试未取得播放地址。请核对上方服务响应与脚本解析错误。")
            }
        }

        val crossBlock = if (crossPlatformLines.isEmpty()) ""
        else "\n④ 跨平台匹配(自动切源):\n" + crossPlatformLines.joinToString("\n") { "   $it" }

        return "① 初始化成功(平台: $platforms)\n② 网易云示例解析: $lastDetail\n$httpBlock$crossBlock$hint"
    }

    /** 预热:提前构建/初始化所有启用音源的引擎,让首次播放不必等待配置拉取。 */
    suspend fun warmActive() {
        repository.load()
        repository.activeSources.forEach { active ->
            try { ensureEngine(active) } catch (error: CancellationException) { throw error }
            catch (error: Exception) { NPLogger.w(TAG, "音源预热失败: ${active.name}", error) }
        }
    }

    /** Enabling executes initialization once and keeps that same engine for playback. */
    suspend fun enableSource(id: String) {
        repository.load()
        val source = repository.sources.value.firstOrNull { it.id == id }
            ?: error("音源不存在，请重新导入")
        val engine = ensureEngine(source) ?: error("脚本初始化失败，请使用测试查看详情")
        try {
            val info = engine.initInfo() ?: error("脚本未完成初始化")
            check(info.sources.values.any { it.isNotEmpty() }) { "脚本未声明可用的音乐平台和音质" }
            repository.updateSupportedSources(id, info.sources)
            repository.setEnabled(id, true)
        } finally {
            onActiveSourceChanged()
        }
    }

    /**
     * 启用集合变化后调用:销毁不再启用的引擎,保留仍启用的(避免无谓重建)。
     */
    suspend fun onActiveSourceChanged() {
        urlCache.clear()
        engineMutex.withLock {
            val activeIds = repository.activeSources.mapTo(HashSet()) { it.id }
            val toRemove = engines.keys.filter { it !in activeIds }
            toRemove.forEach { id ->
                engines.remove(id)?.destroy()
            }
        }
    }

    private suspend fun ensureEngine(source: CustomAudioSource): LxScriptEngine? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        engineMutex.withLock {
            engines[source.id]?.let { return@withContext it }

            val script = repository.readScript(source)
            if (script.isNullOrBlank()) {
                NPLogger.w(TAG, "音源脚本内容缺失: ${source.id}")
                return@withContext null
            }
            val eng = LxScriptEngine(appContext, script)
            val init = try { eng.start() } catch (error: Throwable) {
                eng.destroy()
                throw error
            }
            if (!init.ok) {
                NPLogger.w(TAG, "音源引擎启动失败(${source.name}): ${init.error}")
                eng.destroy()
                return@withContext null
            }
            engines[source.id] = eng
            eng
        }
    }

    companion object {
        /**
         * NeriPlayer 网易云音质 -> LX 音质。
         * LX 常见音质: 128k / 320k / flac / flac24bit / master
         */
        fun mapNeteaseQualityToLx(qualityKey: String): String = when (qualityKey) {
            "standard" -> "128k"
            "exhigh" -> "320k"
            "lossless" -> "flac"
            "hires" -> "flac24bit"
            "jyeffect", "sky", "jymaster" -> "flac24bit"
            else -> "320k"
        }
    }
}
