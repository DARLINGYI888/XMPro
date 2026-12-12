package teikengstudio.xmpro.desktop

import org.json.JSONArray
import org.json.JSONObject
import teikengstudio.xmpro.api.XmlyClient
import teikengstudio.xmpro.api.XmlyExperience
import teikengstudio.xmpro.api.XmlyHistory
import teikengstudio.xmpro.api.XmlyHttp
import teikengstudio.xmpro.api.XmlyRewards
import teikengstudio.xmpro.data.AccountSummary
import teikengstudio.xmpro.data.AppStorage
import teikengstudio.xmpro.data.Bookmark
import teikengstudio.xmpro.data.PlaySession
import teikengstudio.xmpro.data.QuotaSource
import teikengstudio.xmpro.data.UsageLedger
import teikengstudio.xmpro.data.toJson
import teikengstudio.xmpro.model.Credentials
import teikengstudio.xmpro.model.PlayPosition
import teikengstudio.xmpro.model.Quota
import teikengstudio.xmpro.model.Track
import teikengstudio.xmpro.model.UserProfile
import teikengstudio.xmpro.model.XmlyException
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

const val MAX_SKIP_SECONDS = 180
const val DEFAULT_SKIP_SECONDS = 15
private const val MAX_POSITIONS_PER_ALBUM = 3
private const val MAX_POSITION_ROWS = 120

/**
 * Pure-JVM service container mirroring Android's AppContainer while keeping
 * `state.json` and backup payloads 100% compatible with XMPro Android.
 */
class DesktopContainer(val dataDir: File) {
    val store: AppStorage = AppStorage.open(dataDir.absolutePath)
    val credentials = DesktopCredentials(dataDir)
    val http = XmlyHttp()

    @Volatile
    var activeAccount: String? = loadActiveFromState()
        private set

    val quotaSource: QuotaSource = object : QuotaSource {
        override fun quota(identity: String) = client(identity).quota(identity)
        override fun debit(identity: String, seconds: Int, operationId: String) =
            client(identity).debit(identity, seconds, operationId)
    }

    val ledger = UsageLedger(store, quotaSource)

    private val scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "xmpro-autoclaim").apply { isDaemon = true }
    }

    init {
        runCatching { ledger.recoverAll() }
        scheduler.scheduleWithFixedDelay({
            runCatching {
                val id = activeAccount ?: return@runCatching
                if (autoClaim() && isSignedIn(id)) {
                    refreshRewards(id)
                }
            }
        }, 15, 30 * 60, TimeUnit.SECONDS)
    }

    private fun loadActiveFromState(): String? {
        val id = store.state().optString("activeAccountId")
        if (id.isNotEmpty() && credentials.load(id) != null) return id
        return credentials.identities().firstOrNull()
    }

    fun client(identity: String? = activeAccount): XmlyClient =
        if (identity == null) {
            XmlyClient(http = http)
        } else {
            val credential = credentials.load(identity)
                ?: throw XmlyException("missing_account", "请先登录原账号")
            XmlyClient(http = http, credentials = credential)
        }

    fun experience(identity: String? = activeAccount): XmlyExperience = XmlyExperience(client(identity))

    fun history(identity: String? = activeAccount): XmlyHistory = XmlyHistory(client(identity))

    fun isSignedIn(identity: String?): Boolean = identity != null && credentials.load(identity) != null

    // ---------------------------------------------------------------- accounts

    fun signIn(cookieInput: String, makePrimary: Boolean = true): String {
        val parsed = Credentials.parse(cookieInput)
        val quota = runCatching { XmlyClient(http = http, credentials = parsed).quota(parsed.identity) }.getOrNull()
        credentials.save(parsed)
        activeAccount = when {
            makePrimary -> parsed.identity
            activeAccount != null -> activeAccount
            else -> parsed.identity
        }
        store.transaction { state ->
            val accounts = state.optJSONObject("accounts")
                ?: JSONObject().also { state.put("accounts", it) }
            val record = accounts.optJSONObject(parsed.identity) ?: JSONObject()
            record.put("uid", parsed.uid)
            record.put("deviceHint", hint(parsed.deviceId))
            if (quota != null) {
                record.put("quota", quota.toJson())
                record.remove("quotaError")
            } else {
                record.remove("quota")
                record.put("quotaError", true)
            }
            record.put("rewardPaused", false)
            record.put("archived", false)
            if (!record.has("ledger")) record.put("ledger", JSONObject())
            accounts.put(parsed.identity, record)
            if (makePrimary || !state.has("primaryAccountId") || state.isNull("primaryAccountId")) {
                state.put("primaryAccountId", parsed.identity)
            }
            state.put("activeAccountId", activeAccount)
        }
        runCatching { ledger.recover(parsed.identity) }
        runCatching { refreshProfile(parsed.identity) }
        return parsed.identity
    }

    fun accounts(): List<AccountSummary> {
        val state = store.state()
        val records = state.optJSONObject("accounts") ?: return emptyList()
        val primary = state.optString("primaryAccountId").takeIf { it.isNotEmpty() }
        val active = activeAccount
        return records.keys().asSequence()
            .filter { credentials.load(it) != null }
            .map { identity ->
                val record = records.optJSONObject(identity) ?: JSONObject()
                AccountSummary(
                    identity = identity,
                    uid = record.optString("uid"),
                    deviceHint = record.optString("deviceHint", "****"),
                    quota = record.optJSONObject("quota"),
                    paused = record.optBoolean("rewardPaused", false),
                    primary = identity == primary,
                    active = identity == active,
                    quotaRejected = record.optBoolean("quotaError", false),
                    nickname = record.optString("localName").ifEmpty { record.optString("nickname") },
                    avatarUrl = record.optString("avatar").takeIf { it.isNotEmpty() },
                    mobile = record.optString("mobile"),
                    followers = record.optInt("followers", -1).takeIf { it >= 0 },
                    following = record.optInt("following", -1).takeIf { it >= 0 },
                    subscriptionCount = record.optInt("subscriptionCount", -1).takeIf { it >= 0 },
                )
            }
            .sortedWith(compareByDescending<AccountSummary> { it.primary }.thenByDescending { it.active })
            .toList()
    }

    fun exportCookie(identity: String): String {
        val credential = credentials.load(identity)
            ?: throw XmlyException("missing_account", "该账号的登录信息已失效，请重新登录")
        return credential.cookie
    }

    fun switchAccount(identity: String) {
        if (credentials.load(identity) == null) throw XmlyException("missing_account", "请先登录该账号")
        if (activeAccount == identity) return
        activeAccount = identity
        store.transaction { state -> state.put("activeAccountId", identity) }
    }

    fun setPrimaryAccount(identity: String) {
        if (credentials.load(identity) == null) throw XmlyException("missing_account", "请先登录该账号")
        activeAccount = identity
        store.transaction { state ->
            state.put("primaryAccountId", identity)
            state.put("activeAccountId", identity)
        }
    }

    fun removeAccount(identity: String) {
        credentials.remove(identity)
        if (activeAccount == identity) activeAccount = null
        store.transaction { state ->
            val accounts = state.optJSONObject("accounts") ?: return@transaction
            accounts.remove(identity)
            if (accounts.length() == 0) {
                state.put("primaryAccountId", JSONObject.NULL)
                state.put("activeAccountId", JSONObject.NULL)
                return@transaction
            }
            val next = accounts.keys().asSequence().firstOrNull { credentials.load(it) != null }
            if (state.optString("primaryAccountId") == identity) {
                state.put("primaryAccountId", next ?: JSONObject.NULL)
            }
            if (activeAccount == null) activeAccount = next
            state.put("activeAccountId", activeAccount ?: JSONObject.NULL)
        }
    }

    fun refreshProfile(identity: String): UserProfile {
        val profile = XmlyExperience(client(identity)).profile()
        store.transaction { state ->
            val record = state.optJSONObject("accounts")?.optJSONObject(identity) ?: return@transaction
            if (profile.nickname.isNotEmpty()) record.put("nickname", profile.nickname)
            profile.avatarUrl?.let { record.put("avatar", it) }
            if (profile.intro.isNotEmpty()) record.put("intro", profile.intro)
            profile.followers?.let { record.put("followers", it) }
            profile.following?.let { record.put("following", it) }
            profile.subscriptions?.let { record.put("subscriptionCount", it) }
        }
        return profile
    }

    fun renameAccount(identity: String, nickname: String) {
        store.transaction { state ->
            state.optJSONObject("accounts")?.optJSONObject(identity)?.put("localName", nickname.trim())
        }
    }

    fun refreshQuota(identity: String): Quota {
        val quota = client(identity).quota(identity)
        store.transaction { state ->
            val record = state.optJSONObject("accounts")?.optJSONObject(identity) ?: return@transaction
            record.put("quota", quota.toJson())
            record.remove("quotaError")
        }
        return quota
    }

    fun claimOnce(identity: String): Quota {
        return try {
            val c = client(identity)
            XmlyRewards(c).claim()
            val quota = c.quota(identity)
            store.transaction { state ->
                state.optJSONObject("accounts")?.optJSONObject(identity)?.put("quota", quota.toJson())
            }
            quota
        } catch (error: Exception) {
            val definitive = error is XmlyException && error.definitive
            if (!definitive) {
                store.transaction { state ->
                    state.optJSONObject("accounts")?.optJSONObject(identity)?.put("rewardPaused", true)
                }
            }
            throw error
        }
    }

    fun resumeRewards(identity: String) {
        store.transaction { state ->
            state.optJSONObject("accounts")?.optJSONObject(identity)?.put("rewardPaused", false)
        }
    }

    fun refreshRewards(identity: String): Quota {
        val c = client(identity)
        val rewards = XmlyRewards(c)
        val quota = rewards.refresh(autoClaim()) { c.quota(identity) }
        store.transaction { state ->
            val record = state.optJSONObject("accounts")?.optJSONObject(identity) ?: return@transaction
            record.put("quota", quota.toJson())
            if (rewards.lastError.isNotEmpty()) record.put("rewardPaused", true)
        }
        return quota
    }

    private fun hint(deviceId: String): String =
        if (deviceId.length <= 4) "****" else "…" + deviceId.takeLast(4)

    // --------------------------------------------------- bookmarks & positions

    fun bookmarks(): List<Bookmark> {
        val identity = activeAccount ?: return emptyList()
        val items = store.state().optJSONObject("library")?.optJSONObject(identity)?.optJSONArray("bookmarks")
            ?: return emptyList()
        return (0 until items.length()).mapNotNull { index ->
            items.optJSONObject(index)?.let { Bookmark.fromJson(it) }
        }.sortedByDescending { it.createdAt }
    }

    fun addBookmark(track: Track, positionMs: Long): List<Bookmark> {
        val identity = activeAccount ?: return emptyList()
        val position = positionMs.coerceAtLeast(0)
        store.transaction { state ->
            val library = state.optJSONObject("library") ?: JSONObject().also { state.put("library", it) }
            val account = library.optJSONObject(identity) ?: JSONObject().also { library.put(identity, it) }
            val existing = account.optJSONArray("bookmarks") ?: JSONArray()
            val kept = JSONArray()
            for (index in 0 until existing.length()) {
                val item = existing.optJSONObject(index) ?: continue
                if (Bookmark.fromJson(item)?.track?.id == track.id) continue
                kept.put(item)
            }
            kept.put(Bookmark(track, position, System.currentTimeMillis()).toJson())
            account.put("bookmarks", kept)
        }
        return bookmarks()
    }

    fun removeBookmark(trackId: String): List<Bookmark> {
        val identity = activeAccount ?: return emptyList()
        store.transaction { state ->
            val account = state.optJSONObject("library")?.optJSONObject(identity) ?: return@transaction
            val existing = account.optJSONArray("bookmarks") ?: return@transaction
            val kept = JSONArray()
            for (index in 0 until existing.length()) {
                val item = existing.optJSONObject(index) ?: continue
                if (Bookmark.fromJson(item)?.track?.id == trackId) continue
                kept.put(item)
            }
            account.put("bookmarks", kept)
        }
        return bookmarks()
    }

    fun positions(): List<JSONObject> {
        val identity = activeAccount ?: return emptyList()
        val items = store.state().optJSONObject("library")?.optJSONObject(identity)?.optJSONArray("positions")
            ?: return emptyList()
        return (0 until items.length()).mapNotNull { items.optJSONObject(it) }
    }

    fun rememberPosition(track: Track, positionSeconds: Double): List<JSONObject> {
        val identity = activeAccount ?: return emptyList()
        val album = track.albumKey
        if (album.isEmpty() || !positionSeconds.isFinite()) return positions()
        val position = positionSeconds.coerceIn(0.0, 2_147_483_647.0)
        val entry = PlayPosition(track = track, positionSeconds = position, at = System.currentTimeMillis()).toJson()
        store.transaction { state ->
            val library = state.optJSONObject("library") ?: JSONObject().also { state.put("library", it) }
            val account = library.optJSONObject(identity) ?: JSONObject().also { library.put(identity, it) }
            val existing = account.optJSONArray("positions") ?: JSONArray()
            val perAlbum = mutableMapOf<String, Int>()
            val kept = JSONArray()
            kept.put(entry)
            perAlbum[album] = 1
            for (index in 0 until existing.length()) {
                val row = existing.optJSONObject(index) ?: continue
                val rowAlbum = row.optString("album_id")
                if (rowAlbum == album && row.optString("number") == track.number) continue
                val count = perAlbum[rowAlbum] ?: 0
                if (count >= MAX_POSITIONS_PER_ALBUM) continue
                perAlbum[rowAlbum] = count + 1
                kept.put(row)
            }
            val trimmed = JSONArray()
            for (index in 0 until minOf(kept.length(), MAX_POSITION_ROWS)) {
                trimmed.put(kept.optJSONObject(index) ?: continue)
            }
            account.put("positions", trimmed)
        }
        return positions()
    }

    fun playSession(): PlaySession? = runCatching {
        PlaySession.fromJson(store.state().optJSONObject("queue"))
    }.getOrNull()

    fun savePlaySession(session: PlaySession?) {
        runCatching {
            store.transaction { state ->
                state.put("queue", session?.toJson() ?: JSONObject())
            }
        }
    }

    // ---------------------------------------------------------------- settings

    fun autoClaim(): Boolean = store.state().optJSONObject("settings")?.optBoolean("autoClaim", true) ?: true

    fun setAutoClaim(enabled: Boolean) {
        store.transaction { state ->
            val settings = state.optJSONObject("settings") ?: JSONObject().also { state.put("settings", it) }
            settings.put("autoClaim", enabled)
        }
    }

    fun themeMode(): String = store.state().optJSONObject("settings")
        ?.optJSONObject("appearance")?.optString("themeMode")?.takeIf { it.isNotEmpty() } ?: "system"

    fun setThemeMode(mode: String) {
        store.transaction { state ->
            val settings = state.optJSONObject("settings") ?: JSONObject().also { state.put("settings", it) }
            val appearance = settings.optJSONObject("appearance") ?: JSONObject().also { settings.put("appearance", it) }
            appearance.put("themeMode", mode)
        }
    }

    fun playbackQuality(): String = store.state().optJSONObject("settings")
        ?.optJSONObject("playback")?.optString("quality")?.takeIf { it.isNotEmpty() } ?: "auto"

    fun setPlaybackQuality(quality: String) {
        store.transaction { state ->
            val settings = state.optJSONObject("settings") ?: JSONObject().also { state.put("settings", it) }
            val playback = settings.optJSONObject("playback") ?: JSONObject().also { settings.put("playback", it) }
            playback.put("quality", quality)
        }
    }

    fun playSpeed(): Double = store.state().optJSONObject("settings")
        ?.optJSONObject("playback")?.optDouble("speed", 1.0)?.takeIf { it.isFinite() }?.coerceIn(0.5, 3.0) ?: 1.0

    fun setPlaySpeed(speed: Double) {
        store.transaction { state ->
            val settings = state.optJSONObject("settings") ?: JSONObject().also { state.put("settings", it) }
            val playback = settings.optJSONObject("playback") ?: JSONObject().also { settings.put("playback", it) }
            playback.put("speed", speed.coerceIn(0.5, 3.0))
        }
    }

    fun playVolume(): Double = store.state().optJSONObject("settings")
        ?.optJSONObject("playback")?.optDouble("volume", 1.0)?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 1.0

    fun setPlayVolume(volume: Double) {
        store.transaction { state ->
            val settings = state.optJSONObject("settings") ?: JSONObject().also { state.put("settings", it) }
            val playback = settings.optJSONObject("playback") ?: JSONObject().also { settings.put("playback", it) }
            playback.put("volume", volume.coerceIn(0.0, 1.0))
        }
    }

    fun skipTrimEnabled(): Boolean = store.state().optJSONObject("settings")
        ?.optJSONObject("playback")?.optBoolean("skipTrim", false) ?: false

    fun introSkipSeconds(): Int = (store.state().optJSONObject("settings")
        ?.optJSONObject("playback")?.optInt("introSeconds", DEFAULT_SKIP_SECONDS) ?: DEFAULT_SKIP_SECONDS)
        .coerceIn(0, MAX_SKIP_SECONDS)

    fun outroSkipSeconds(): Int = (store.state().optJSONObject("settings")
        ?.optJSONObject("playback")?.optInt("outroSeconds", DEFAULT_SKIP_SECONDS) ?: DEFAULT_SKIP_SECONDS)
        .coerceIn(0, MAX_SKIP_SECONDS)

    fun setSkipTrim(enabled: Boolean, intro: Int, outro: Int) {
        store.transaction { state ->
            val settings = state.optJSONObject("settings") ?: JSONObject().also { state.put("settings", it) }
            val playback = settings.optJSONObject("playback") ?: JSONObject().also { settings.put("playback", it) }
            playback.put("skipTrim", enabled)
            playback.put("skipMode", "manual")
            playback.put("introSeconds", intro.coerceIn(0, MAX_SKIP_SECONDS))
            playback.put("outroSeconds", outro.coerceIn(0, MAX_SKIP_SECONDS))
        }
    }

    fun settingsJson(): JSONObject = JSONObject().apply {
        put("themeMode", themeMode())
        put("quality", playbackQuality())
        put("speed", playSpeed())
        put("volume", playVolume())
        put("skipTrim", skipTrimEnabled())
        put("introSeconds", introSkipSeconds())
        put("outroSeconds", outroSkipSeconds())
        put("autoClaim", autoClaim())
    }

    // ------------------------------------------------------------------ backup

    /** Exact same JSON schema as Android's BackupManager for full compatibility. */
    fun exportBackup(includeCredentials: Boolean): String {
        val payload = JSONObject().apply {
            put("app", "XMPro")
            put("version", 1)
            put("exportedAt", System.currentTimeMillis())
            put("state", store.state())
            if (includeCredentials) {
                val accounts = JSONArray()
                for (identity in credentials.identities()) {
                    val cred = credentials.load(identity) ?: continue
                    accounts.put(
                        JSONObject().apply {
                            put("identity", identity)
                            put("token", cred.token)
                            put("deviceId", cred.deviceId)
                        },
                    )
                }
                put("accounts", accounts)
            }
        }
        return payload.toString(2)
    }

    fun importBackup(jsonText: String): JSONObject {
        val payload = runCatching { JSONObject(jsonText) }
            .getOrElse { throw IllegalArgumentException("备份文件不是有效的 JSON") }
        if (payload.optString("app") != "XMPro") throw IllegalArgumentException("不是 XMPro 的备份文件")
        val state = payload.optJSONObject("state") ?: throw IllegalArgumentException("备份缺少资料数据")
        if (state.optInt("schemaVersion", -1) != 1) throw IllegalArgumentException("备份版本不受支持")

        val accounts = payload.optJSONArray("accounts")
        var restoredAccounts = 0
        if (accounts != null) {
            for (index in 0 until accounts.length()) {
                val item = accounts.optJSONObject(index) ?: continue
                val token = item.optString("token")
                val device = item.optString("deviceId")
                if (token.isEmpty() || device.isEmpty()) continue
                val cred = runCatching { Credentials(token, device) }.getOrNull() ?: continue
                credentials.save(cred)
                restoredAccounts++
            }
        }

        store.transaction { current ->
            val keys = current.keys().asSequence().toList()
            for (key in keys) current.remove(key)
            for (key in state.keys()) current.put(key, state.get(key))
        }
        activeAccount = loadActiveFromState()
        return JSONObject().apply {
            put("accounts", restoredAccounts)
            put("subscriptions", state.optJSONObject("library")?.length() ?: 0)
        }
    }

    fun close() {
        scheduler.shutdownNow()
        store.close()
    }
}
