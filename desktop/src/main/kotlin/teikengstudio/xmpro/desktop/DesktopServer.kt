package teikengstudio.xmpro.desktop

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import teikengstudio.xmpro.data.AccountSummary
import teikengstudio.xmpro.data.PlaySession
import teikengstudio.xmpro.model.Album
import teikengstudio.xmpro.model.HistoryRecord
import teikengstudio.xmpro.model.HomeAlbumStats
import teikengstudio.xmpro.model.RankingListInfo
import teikengstudio.xmpro.model.ResolvedAudio
import teikengstudio.xmpro.model.Track
import teikengstudio.xmpro.model.XmlyException
import teikengstudio.xmpro.model.episodeHint
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DesktopServer(
    private val container: DesktopContainer,
    private val onShutdown: () -> Unit,
) {
    private data class CachedAudio(val audio: ResolvedAudio, val cachedAt: Long)

    private val audioCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, CachedAudio>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedAudio>?): Boolean = size > 24
        },
    )

    private val mediaClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private var server: HttpServer? = null
    var port: Int = 0
        private set

    fun start(preferredPort: Int = 18923): Int {
        val bindAddress = InetAddress.getByName("127.0.0.1")
        val httpServer = runCatching {
            HttpServer.create(InetSocketAddress(bindAddress, preferredPort), 0)
        }.getOrElse {
            HttpServer.create(InetSocketAddress(bindAddress, 0), 0)
        }
        httpServer.executor = Executors.newFixedThreadPool(8) { r ->
            Thread(r, "xmpro-http").apply { isDaemon = true }
        }
        httpServer.createContext("/") { ex -> handleStatic(ex) }
        httpServer.createContext("/api/") { ex -> handleApi(ex) }
        httpServer.start()
        server = httpServer
        port = httpServer.address.port
        return port
    }

    fun stop() {
        server?.stop(0)
        server = null
        mediaClient.dispatcher.executorService.shutdown()
        mediaClient.connectionPool.evictAll()
    }

    // ------------------------------------------------------------------ static

    private fun handleStatic(ex: HttpExchange) {
        try {
            if (ex.requestMethod.uppercase() != "GET") {
                sendText(ex, 405, "text/plain; charset=utf-8", "Method Not Allowed")
                return
            }
            val rawPath = ex.requestURI.path ?: "/"
            val resourcePath = when (rawPath) {
                "/", "/index.html" -> "/web/index.html"
                "/app.css" -> "/web/app.css"
                "/app.js" -> "/web/app.js"
                else -> null
            }
            if (resourcePath == null) {
                sendText(ex, 404, "text/plain; charset=utf-8", "Not Found")
                return
            }
            val bytes = javaClass.getResourceAsStream(resourcePath)?.use { it.readBytes() }
            if (bytes == null) {
                sendText(ex, 404, "text/plain; charset=utf-8", "Asset missing: $resourcePath")
                return
            }
            val contentType = when {
                resourcePath.endsWith(".html") -> "text/html; charset=utf-8"
                resourcePath.endsWith(".css") -> "text/css; charset=utf-8"
                resourcePath.endsWith(".js") -> "application/javascript; charset=utf-8"
                else -> "application/octet-stream"
            }
            ex.responseHeaders.set("Content-Type", contentType)
            ex.responseHeaders.set("Cache-Control", "no-store")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        } catch (_: Exception) {
            runCatching { ex.close() }
        }
    }

    // --------------------------------------------------------------------- api

    private fun handleApi(ex: HttpExchange) {
        val path = ex.requestURI.path.removePrefix("/api")
        val method = ex.requestMethod.uppercase()
        val query = parseQuery(ex.requestURI.rawQuery)
        try {
            if (method == "GET" && path == "/audio") {
                handleAudioProxy(ex, query)
                return
            }
            if (method == "GET" && path == "/backup/export") {
                val includeCreds = query["includeCredentials"] != "false"
                val json = container.exportBackup(includeCreds)
                val bytes = json.toByteArray(StandardCharsets.UTF_8)
                ex.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
                ex.responseHeaders.set("Content-Disposition", "attachment; filename=\"xmpro-backup.json\"")
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
                return
            }

            val result: Any = when ("$method $path") {
                "GET /health" -> JSONObject().put("ok", true).put("port", port)
                "GET /bootstrap" -> buildBootstrap()

                // Accounts
                "POST /accounts/import" -> {
                    val body = readJsonBody(ex)
                    val cookie = body.optString("cookie").trim()
                    val makePrimary = body.optBoolean("makePrimary", true)
                    val id = container.signIn(cookie, makePrimary)
                    JSONObject().put("identity", id).put("accounts", accountsJson()).put("activeAccount", container.activeAccount)
                }
                "POST /accounts/switch" -> {
                    val body = readJsonBody(ex)
                    container.switchAccount(body.getString("identity"))
                    audioCache.clear()
                    buildBootstrap()
                }
                "POST /accounts/primary" -> {
                    val body = readJsonBody(ex)
                    container.setPrimaryAccount(body.getString("identity"))
                    audioCache.clear()
                    buildBootstrap()
                }
                "POST /accounts/remove" -> {
                    val body = readJsonBody(ex)
                    container.removeAccount(body.getString("identity"))
                    audioCache.clear()
                    buildBootstrap()
                }
                "POST /accounts/rename" -> {
                    val body = readJsonBody(ex)
                    container.renameAccount(body.getString("identity"), body.optString("nickname"))
                    JSONObject().put("accounts", accountsJson())
                }
                "GET /accounts/export-cookie" -> {
                    val identity = query["identity"] ?: container.activeAccount
                        ?: throw XmlyException("missing_account", "请先选择账号", definitive = true)
                    JSONObject().put("cookie", container.exportCookie(identity))
                }
                "POST /accounts/quota" -> {
                    val body = readJsonBody(ex)
                    val identity = body.optString("identity").ifEmpty { container.activeAccount ?: "" }
                    val q = container.refreshQuota(identity)
                    JSONObject().put("quota", JSONObject().put("remainingSeconds", q.remainingSeconds).put("newDevice", q.newDevice))
                        .put("accounts", accountsJson())
                }
                "POST /accounts/claim" -> {
                    val body = readJsonBody(ex)
                    val identity = body.optString("identity").ifEmpty { container.activeAccount ?: "" }
                    val q = container.claimOnce(identity)
                    JSONObject().put("quota", JSONObject().put("remainingSeconds", q.remainingSeconds).put("newDevice", q.newDevice))
                        .put("accounts", accountsJson())
                }
                "POST /accounts/resume-rewards" -> {
                    val body = readJsonBody(ex)
                    val identity = body.optString("identity").ifEmpty { container.activeAccount ?: "" }
                    container.resumeRewards(identity)
                    JSONObject().put("accounts", accountsJson())
                }

                // Home & Browse
                "GET /home/channels" -> {
                    val list = container.experience().channels()
                    val arr = JSONArray()
                    list.forEach { ch -> arr.put(JSONObject().put("pageId", ch.pageId).put("title", ch.title)) }
                    JSONObject().put("channels", arr)
                }
                "GET /home/content" -> {
                    val pageId = query["pageId"]?.toIntOrNull() ?: throw IllegalArgumentException("缺少 pageId")
                    val tabId = query["tabId"]?.toIntOrNull()
                    val content = container.experience().home(pageId, tabId)
                    JSONObject().apply {
                        put("tabs", JSONArray().apply {
                            content.tabs.forEach { t -> put(JSONObject().put("tabId", t.tabId).put("title", t.title)) }
                        })
                        put("sections", JSONArray().apply {
                            content.sections.forEach { s ->
                                put(JSONObject().apply {
                                    put("title", s.title)
                                    put("isRanking", s.isRanking)
                                    put("albums", JSONArray().apply {
                                        s.albums.forEach { a -> put(albumToJson(a, s.stats[a.id])) }
                                    })
                                })
                            }
                        })
                    }
                }
                "GET /home/rankings" -> {
                    val lists = container.experience().rankingLists()
                    JSONObject().put("rankings", JSONArray().apply {
                        lists.forEach { r ->
                            put(JSONObject().apply {
                                put("id", r.id)
                                put("key", r.key)
                                put("title", r.title)
                                put("subtitle", r.subtitle)
                                put("coverUrl", r.coverUrl ?: JSONObject.NULL)
                            })
                        }
                    })
                }
                "GET /home/ranking-albums" -> {
                    val id = query["id"]?.toIntOrNull() ?: throw IllegalArgumentException("缺少榜单 id")
                    val key = query["key"] ?: throw IllegalArgumentException("缺少榜单 key")
                    val title = query["title"] ?: ""
                    val page = query["page"]?.toIntOrNull() ?: 1
                    val info = RankingListInfo(id = id, key = key, title = title)
                    val res = container.experience().rankingAlbums(info, page = page, pageSize = 20)
                    JSONObject().apply {
                        put("albums", JSONArray().apply { res.albums.forEach { a -> put(albumToJson(a, res.stats[a.id])) } })
                        put("total", res.total)
                        put("hasMore", res.hasMore)
                    }
                }

                // Search & Album
                "GET /search" -> {
                    val q = query["q"] ?: ""
                    val kind = query["kind"] ?: "album"
                    val page = query["page"]?.toIntOrNull() ?: 1
                    val res = container.client().search(q, kind = kind, page = page, pageSize = 20)
                    JSONObject().apply {
                        put("kind", res.kind)
                        put("page", res.page)
                        put("pageSize", res.pageSize)
                        put("total", res.total)
                        put("albums", JSONArray().apply { res.albums.forEach { put(albumToJson(it)) } })
                        put("tracks", JSONArray().apply { res.tracks.forEach { put(trackToJson(it)) } })
                    }
                }
                "GET /album" -> {
                    val albumId = query["id"] ?: throw IllegalArgumentException("缺少专辑 id")
                    val page = query["page"]?.toIntOrNull() ?: 1
                    val pageSize = (query["pageSize"]?.toIntOrNull() ?: 100).coerceIn(1, 200)
                    val asc = query["asc"] != "false"
                    val res = container.client().album(albumId, page = page, pageSize = pageSize, ascending = asc)
                    val albumObj = albumToJson(res.album)
                    if (albumObj.optInt("total", 0) <= 0) albumObj.put("total", res.total)
                    JSONObject().apply {
                        put("album", albumObj)
                        put("page", res.page)
                        put("pageSize", res.pageSize)
                        put("total", res.total)
                        put("tracks", JSONArray().apply { res.tracks.forEach { put(trackToJson(it)) } })
                    }
                }
                "GET /album/context" -> {
                    val albumId = query["albumId"] ?: throw IllegalArgumentException("缺少专辑 id")
                    val trackId = query["trackId"] ?: throw IllegalArgumentException("缺少声音 id")
                    val title = query["title"] ?: ""
                    val hint = episodeHint(title)
                    val res = container.client().albumPageWith(albumId, trackId, hintOrdinal = hint)
                        ?: throw XmlyException("track_not_found", "未在专辑中找到该集")
                    val wanted = "xmly:${trackId.substringAfter(':')}"
                    val idx = res.tracks.indexOfFirst { it.id == wanted }.coerceAtLeast(0)
                    JSONObject().apply {
                        put("album", albumToJson(res.album))
                        put("page", res.page)
                        put("pageSize", res.pageSize)
                        put("total", res.total)
                        put("index", idx)
                        put("tracks", JSONArray().apply { res.tracks.forEach { put(trackToJson(it)) } })
                    }
                }

                // Playback & Usage
                "GET /track/resolve" -> {
                    val trackId = query["id"] ?: throw IllegalArgumentException("缺少声音 id")
                    val quality = query["quality"] ?: container.playbackQuality()
                    val resolved = resolveWithCache(trackId, quality)
                    JSONObject().apply {
                        put("track", trackToJson(resolved.track))
                        put("actualQuality", resolved.actualQuality)
                        put("requiresReward", resolved.requiresReward)
                        put("audioUrl", "/api/audio?id=${resolved.track.number}&quality=${resolved.actualQuality}")
                    }
                }
                "POST /usage/tick" -> {
                    val body = readJsonBody(ex)
                    val seconds = body.optDouble("seconds", 0.0)
                    val identity = container.activeAccount
                    var settled = 0
                    if (identity != null && seconds > 0) {
                        container.ledger.addDebt(identity, seconds)
                        if (container.ledger.debt(identity) >= 60.0) {
                            runCatching { settled = container.ledger.settle(identity) }
                        }
                    }
                    JSONObject().put("ok", true).put("settled", settled)
                }

                // Listening Shelf & Sync
                "GET /listening/subscriptions" -> {
                    val page = query["page"]?.toIntOrNull() ?: 1
                    val res = container.experience().subscriptions(page = page, pageSize = 30)
                    JSONObject().apply {
                        put("hasMore", res.hasMore)
                        put("items", JSONArray().apply {
                            res.items.forEach { item ->
                                put(JSONObject().apply {
                                    put("album", albumToJson(item.album))
                                    put("latestTitle", item.latestTitle)
                                    put("unreadCount", item.unreadCount)
                                    put("updatedAt", item.updatedAt)
                                })
                            }
                        })
                    }
                }
                "GET /listening/updates" -> {
                    val before = query["timeline"]?.toLongOrNull()
                    val res = container.experience().updates(before = before, pageSize = 30)
                    JSONObject().apply {
                        put("hasMore", res.hasMore)
                        put("nextTimeline", res.nextTimeline ?: JSONObject.NULL)
                        put("items", JSONArray().apply {
                            res.items.forEach { item ->
                                put(JSONObject().apply {
                                    put("track", trackToJson(item.track))
                                    put("publishedAt", item.publishedAt)
                                })
                            }
                        })
                    }
                }
                "GET /listening/favorites" -> {
                    val page = query["page"]?.toIntOrNull() ?: 1
                    val res = container.experience().favorites(page = page, pageSize = 30)
                    JSONObject().apply {
                        put("hasMore", res.hasMore)
                        put("items", JSONArray().apply { res.items.forEach { put(trackToJson(it)) } })
                    }
                }
                "GET /listening/history" -> {
                    val limit = (query["limit"]?.toIntOrNull() ?: 80).coerceIn(1, 200)
                    val rows = container.history().newest(limit)
                    JSONObject().put("items", JSONArray().apply {
                        rows.forEach { rec ->
                            put(JSONObject().apply {
                                put("track", trackToJson(rec.track))
                                put("positionSeconds", rec.positionSeconds)
                                put("updatedAt", rec.updatedAt)
                            })
                        }
                    })
                }
                "POST /listening/subscribe" -> {
                    val body = readJsonBody(ex)
                    container.experience().setSubscribed(body.getString("albumId"), body.getBoolean("subscribed"))
                    JSONObject().put("ok", true)
                }
                "POST /listening/favorite" -> {
                    val body = readJsonBody(ex)
                    val track = trackFromJson(body.getJSONObject("track"))
                    container.experience().setFavorite(track, body.getBoolean("favorite"))
                    JSONObject().put("ok", true)
                }
                "POST /listening/sync" -> {
                    val body = readJsonBody(ex)
                    val track = trackFromJson(body.getJSONObject("track"))
                    val posSec = body.optDouble("positionSeconds", 0.0)
                    val startedAt = body.optLong("startedAtMs", System.currentTimeMillis() - 5000L)
                    val endedAt = body.optLong("endedAtMs", System.currentTimeMillis())
                    container.rememberPosition(track, posSec)
                    var cloudSynced = false
                    if (container.activeAccount != null && track.albumKey.isNotEmpty()) {
                        cloudSynced = runCatching {
                            container.history().sync(track, posSec, startedAt, endedAt)
                            true
                        }.getOrDefault(false)
                    }
                    JSONObject().put("ok", true).put("cloudSynced", cloudSynced)
                }
                "POST /listening/history-delete" -> {
                    val body = readJsonBody(ex)
                    val track = trackFromJson(body.getJSONObject("track"))
                    val updatedAt = body.optLong("updatedAt", System.currentTimeMillis())
                    container.history().delete(HistoryRecord(track, 0.0, updatedAt))
                    JSONObject().put("ok", true)
                }
                "POST /listening/session" -> {
                    val body = readJsonBody(ex)
                    if (body.optBoolean("clear", false)) {
                        container.savePlaySession(null)
                    } else {
                        val session = PlaySession.fromJson(body)
                        container.savePlaySession(session)
                    }
                    JSONObject().put("ok", true)
                }

                // Bookmarks
                "GET /bookmarks" -> JSONObject().put("bookmarks", bookmarksJson())
                "POST /bookmarks/add" -> {
                    val body = readJsonBody(ex)
                    val track = trackFromJson(body.getJSONObject("track"))
                    val posMs = body.optLong("positionMs", 0L)
                    container.addBookmark(track, posMs)
                    JSONObject().put("bookmarks", bookmarksJson())
                }
                "POST /bookmarks/remove" -> {
                    val body = readJsonBody(ex)
                    container.removeBookmark(body.getString("trackId"))
                    JSONObject().put("bookmarks", bookmarksJson())
                }

                // Settings & Backup
                "POST /settings" -> {
                    val body = readJsonBody(ex)
                    if (body.has("themeMode")) container.setThemeMode(body.getString("themeMode"))
                    if (body.has("quality")) container.setPlaybackQuality(body.getString("quality"))
                    if (body.has("speed")) container.setPlaySpeed(body.getDouble("speed"))
                    if (body.has("volume")) container.setPlayVolume(body.getDouble("volume"))
                    if (body.has("autoClaim")) container.setAutoClaim(body.getBoolean("autoClaim"))
                    if (body.has("skipTrim") || body.has("introSeconds") || body.has("outroSeconds")) {
                        container.setSkipTrim(
                            enabled = body.optBoolean("skipTrim", container.skipTrimEnabled()),
                            intro = body.optInt("introSeconds", container.introSkipSeconds()),
                            outro = body.optInt("outroSeconds", container.outroSkipSeconds()),
                        )
                    }
                    JSONObject().put("settings", container.settingsJson())
                }
                "POST /backup/import" -> {
                    val text = readRawBody(ex)
                    val res = container.importBackup(text)
                    audioCache.clear()
                    JSONObject().put("result", res).put("bootstrap", buildBootstrap())
                }
                "POST /shutdown" -> {
                    sendJson(ex, 200, JSONObject().put("ok", true))
                    Thread {
                        Thread.sleep(150)
                        onShutdown()
                    }.start()
                    return
                }
                else -> {
                    sendJson(ex, 404, JSONObject().put("error", "not_found").put("message", "接口不存在: $method $path"))
                    return
                }
            }
            sendJson(ex, 200, result)
        } catch (err: XmlyException) {
            sendJson(ex, 400, JSONObject().put("error", err.code).put("message", err.message))
        } catch (err: IllegalArgumentException) {
            sendJson(ex, 400, JSONObject().put("error", "bad_request").put("message", err.message ?: "参数错误"))
        } catch (err: Exception) {
            sendJson(ex, 500, JSONObject().put("error", "internal").put("message", err.message ?: "服务内部错误"))
        }
    }

    private fun resolveWithCache(trackNumber: String, quality: String): ResolvedAudio {
        val key = "${container.activeAccount ?: "anon"}:$trackNumber:$quality"
        val now = System.currentTimeMillis()
        val cached = audioCache[key]
        if (cached != null && now - cached.cachedAt < 10 * 60 * 1000L) {
            return cached.audio
        }
        val resolved = container.client().resolve(trackNumber, quality)
        audioCache[key] = CachedAudio(resolved, now)
        return resolved
    }

    private fun handleAudioProxy(ex: HttpExchange, query: Map<String, String>) {
        val trackId = query["id"] ?: query["track"]
        if (trackId.isNullOrBlank()) {
            sendText(ex, 400, "text/plain; charset=utf-8", "Missing id")
            return
        }
        val quality = query["quality"] ?: container.playbackQuality()
        val resolved = resolveWithCache(trackId, quality)
        val reqBuilder = Request.Builder().url(resolved.url)
        resolved.headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        val range = ex.requestHeaders.getFirst("Range")
        if (!range.isNullOrBlank()) {
            reqBuilder.header("Range", range)
        }
        mediaClient.newCall(reqBuilder.build()).execute().use { upstream ->
            val code = upstream.code
            val body = upstream.body
            if (body == null) {
                sendText(ex, 502, "text/plain; charset=utf-8", "Empty audio response")
                return
            }
            val contentType = upstream.header("Content-Type") ?: "audio/mp4"
            ex.responseHeaders.set("Content-Type", contentType)
            ex.responseHeaders.set("Accept-Ranges", upstream.header("Accept-Ranges") ?: "bytes")
            upstream.header("Content-Range")?.let { ex.responseHeaders.set("Content-Range", it) }
            val len = upstream.header("Content-Length")?.toLongOrNull() ?: body.contentLength()
            ex.sendResponseHeaders(code, if (len > 0) len else 0L)
            ex.responseBody.use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------- serializers

    private fun buildBootstrap(): JSONObject = JSONObject().apply {
        put("activeAccount", container.activeAccount ?: JSONObject.NULL)
        put("accounts", accountsJson())
        put("settings", container.settingsJson())
        put("playSession", container.playSession()?.toJson() ?: JSONObject.NULL)
        put("bookmarks", bookmarksJson())
        put("positions", JSONArray().apply { container.positions().forEach { put(it) } })
    }

    private fun accountsJson(): JSONArray = JSONArray().apply {
        container.accounts().forEach { a: AccountSummary ->
            put(JSONObject().apply {
                put("identity", a.identity)
                put("uid", a.uid)
                put("deviceHint", a.deviceHint)
                put("nickname", a.nickname)
                put("avatarUrl", a.avatarUrl ?: JSONObject.NULL)
                put("primary", a.primary)
                put("active", a.active)
                put("paused", a.paused)
                put("quotaRejected", a.quotaRejected)
                put("remainingSeconds", a.balance?.remainingSeconds ?: -1)
                put("newDevice", a.balance?.newDevice ?: false)
                put("subscriptionCount", a.subscriptionCount ?: -1)
            })
        }
    }

    private fun bookmarksJson(): JSONArray = JSONArray().apply {
        container.bookmarks().forEach { b -> put(b.toJson()) }
    }

    private fun albumToJson(a: Album, stats: HomeAlbumStats? = null): JSONObject = JSONObject().apply {
        put("id", a.id)
        put("title", a.title)
        put("artist", a.artist)
        put("intro", a.intro)
        put("coverUrl", a.coverUrl ?: JSONObject.NULL)
        put("total", a.total)
        if (stats != null) {
            put("playCount", stats.playCount ?: JSONObject.NULL)
            put("score", stats.score ?: JSONObject.NULL)
            put("finished", stats.finished)
        }
    }

    private fun trackToJson(t: Track): JSONObject = JSONObject().apply {
        put("id", t.id)
        put("number", t.number)
        put("title", t.title)
        put("artist", t.artist)
        put("album", t.album)
        put("album_id", t.albumKey)
        put("duration", t.duration)
        put("order_no", t.orderNo ?: JSONObject.NULL)
        put("episode", t.episode ?: JSONObject.NULL)
        put("is_paid", t.isPaid ?: JSONObject.NULL)
        put("is_authorized", t.isAuthorized ?: JSONObject.NULL)
        put("cover_url", t.coverUrl ?: JSONObject.NULL)
    }

    private fun trackFromJson(obj: JSONObject): Track {
        val number = obj.optString("number").ifEmpty { obj.optString("id").substringAfter(':') }
        return Track(
            rawId = number,
            title = obj.optString("title"),
            artist = obj.optString("artist"),
            album = obj.optString("album"),
            albumId = obj.optString("album_id").ifEmpty { obj.optString("albumId") },
            duration = obj.optDouble("duration", 0.0),
            orderNo = obj.optInt("order_no", -1).takeIf { it >= 0 },
            episode = obj.optInt("episode", -1).takeIf { it >= 0 },
            coverUrl = obj.optString("cover_url").ifEmpty { obj.optString("coverUrl") }.takeIf { it.isNotEmpty() },
        )
    }

    // ----------------------------------------------------------------- helpers

    private fun parseQuery(raw: String?): Map<String, String> {
        if (raw.isNullOrEmpty()) return emptyMap()
        val map = linkedMapOf<String, String>()
        for (pair in raw.split('&')) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            val key = URLDecoder.decode(if (idx >= 0) pair.substring(0, idx) else pair, StandardCharsets.UTF_8)
            val value = if (idx >= 0) URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8) else ""
            map[key] = value
        }
        return map
    }

    private fun readRawBody(ex: HttpExchange): String {
        val out = ByteArrayOutputStream()
        ex.requestBody.use { input ->
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > 16 * 1024 * 1024) throw IllegalArgumentException("请求体过大")
                out.write(buf, 0, n)
            }
        }
        return out.toString(StandardCharsets.UTF_8)
    }

    private fun readJsonBody(ex: HttpExchange): JSONObject {
        val raw = readRawBody(ex).trim()
        return if (raw.isEmpty()) JSONObject() else JSONObject(raw)
    }

    private fun sendJson(ex: HttpExchange, code: Int, payload: Any) {
        val bytes = payload.toString().toByteArray(StandardCharsets.UTF_8)
        ex.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
        ex.responseHeaders.set("Cache-Control", "no-store")
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun sendText(ex: HttpExchange, code: Int, type: String, text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        ex.responseHeaders.set("Content-Type", type)
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }
}
