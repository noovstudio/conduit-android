package app.conduit.android.data

import android.content.SharedPreferences
import android.os.SystemClock
import app.conduit.android.data.PluginUpdater.Companion.flag
import app.conduit.android.data.PluginUpdater.Companion.int
import app.conduit.android.data.PluginUpdater.Companion.quietly
import app.conduit.android.data.PluginUpdater.Companion.text
import app.conduit.android.net.SocketState
import app.conduit.android.net.dashboardErrorMessage
import app.conduit.android.ui.ConduitConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request

/** One dashboard whose plugin is read and updated: [link] is the connection that reaches it. */
class PluginTarget(val id: String, val link: ConduitConnection)

/** The published plugin versions. */
data class PluginPublished(val latest: String? = null, val stable: String? = null, val changelog: PluginChangelog? = null)

/** What is known and under way for one dashboard's plugin. */
data class PluginEntry(
    val update: PluginUpdateState = PluginUpdateState.Idle,
    /** [SystemClock.elapsedRealtime] of the update's start. */
    val startedAt: Long = 0,
    val checking: Boolean = false,
    val hostCopy: PluginHostCopy? = null,
    /** Restart now is stopping the running tasks. */
    val restartingNow: Boolean = false,
    val restartFailure: String? = null,
)

/** What a gateway restart waits for (iOS `GatewayWork`). [startedAt] is [SystemClock.elapsedRealtime]. */
data class GatewayWork(val units: List<Unit>, val count: Int, val restartsBy: Long?) {
    data class Unit(val kind: String, val bot: String?, val title: String?, val sessionId: String?, val startedAt: Long?)

    companion object {
        const val CAPABILITY = "gateway-work"
        const val PATH = "${NotifierPluginCapabilities.CONDUIT_PUSH_PREFIX}self/gateway-work"
        const val RESTART_NOW_PATH = "$PATH/restart-now"

        fun parse(json: JsonObject, now: Long): GatewayWork? {
            val units = (json["units"] as? JsonArray ?: return null).mapNotNull { it as? JsonObject }.map { unit ->
                Unit(
                    kind = unit.text("kind") ?: "work",
                    bot = unit.text("bot"),
                    title = unit.text("title") ?: unit.text("job_id"),
                    sessionId = unit.text("session_id"),
                    startedAt = (unit["elapsed_s"] as? JsonPrimitive)?.doubleOrNull?.let { now - (it * 1000).toLong() },
                )
            }
            return GatewayWork(units, maxOf(units.size, json.int("count") ?: 0), (json["restarts_by"] as? JsonPrimitive)?.doubleOrNull?.let { (it * 1000).toLong() })
        }
    }
}

/**
 * Settings > Conduit plugin: follows each dashboard's plugin update for as long as the app lives, whatever
 * screen is open (iOS `AppState+NotifierPluginUpdate`, `AppState+OtherDashboardsPlugin`).
 */
class ConduitPluginController(
    private val prefs: SharedPreferences,
    private val http: OkHttpClient,
    private val scope: CoroutineScope,
    private val callActive: () -> Boolean,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private val _entries = MutableStateFlow<Map<String, PluginEntry>>(emptyMap())
    val entries: StateFlow<Map<String, PluginEntry>> = _entries.asStateFlow()
    private val _published = MutableStateFlow(PluginPublished())
    val published: StateFlow<PluginPublished> = _published.asStateFlow()
    private val _channel = MutableStateFlow(
        PluginNoticeChannel.entries.firstOrNull { it.name == prefs.getString(CHANNEL, null) } ?: PluginNoticeChannel.StableOnly,
    )
    val channel: StateFlow<PluginNoticeChannel> = _channel.asStateFlow()
    private val _dismissed = MutableStateFlow(prefs.getStringSet(DISMISSED, null).orEmpty())
    val dismissed: StateFlow<Set<String>> = _dismissed.asStateFlow()
    private val jobs = HashMap<String, Job>()
    private val publishedLock = Mutex()
    private val channelLock = Mutex()
    private var versionsAt: Long? = null
    private var changelogAt: Long? = null

    fun status(id: String, caps: NotifierPluginCapabilities): PluginStatus {
        val missing = caps.state == NotifierPluginCapabilities.State.PredatesCapabilities
        return PluginStatus(
            caps = caps, latest = published.value.latest, stable = published.value.stable, channel = channel.value,
            hostCopy = entries.value[id]?.hostCopy.takeIf { missing },
            // A managed host whose plugin doesn't answer can't say so itself.
            managedBy = caps.managedBy ?: if (missing) prefs.getString(MANAGED + id, null) else null,
        )
    }

    /** Asks the dashboard for its plugin's report again. */
    suspend fun refresh(target: PluginTarget) {
        edit(target.id) { it.copy(checking = true) }
        try {
            val caps = target.link.refreshPluginCapabilities()
            val copy = if (caps.state != NotifierPluginCapabilities.State.PredatesCapabilities) null else {
                quietly { target.link.pluginRequest()?.send("GET", HUB_PATH, emptyList(), null) }?.let(PluginStatus::hostCopy)
                    ?: entries.value[target.id]?.hostCopy
            }
            edit(target.id) { it.copy(hostCopy = copy) }
            if (caps.state is NotifierPluginCapabilities.State.Reported) {
                prefs.edit().putString(MANAGED + target.id, caps.managedBy).apply()
                syncChannel(target, caps)
                settleOutcome(target, caps)
            }
        } finally {
            edit(target.id) { it.copy(checking = false) }
        }
    }

    /** Reads the published versions, at most once an hour; [withChangelog] also what each brought. */
    suspend fun refreshPublished(withChangelog: Boolean) = publishedLock.withLock {
        fun due(at: Long?) = at == null || now() - at >= PUBLISHED_EVERY_MS
        if (due(versionsAt)) {
            val latest = read("plugin.yaml")?.let { PluginChangelog.yamlVersion("version", it) }
            val stable = read("channels.yaml")?.let { PluginChangelog.yamlVersion("stable", it) }
            _published.update { it.copy(latest = latest ?: it.latest, stable = stable ?: it.stable) }
            if (latest != null) versionsAt = now()
        }
        if (withChangelog && due(changelogAt)) {
            read("CHANGELOG.md")?.let(PluginChangelog::parse)?.let { log ->
                _published.update { it.copy(changelog = log) }
                changelogAt = now()
            }
        }
    }

    private suspend fun read(file: String): String? = withContext(Dispatchers.IO) {
        quietly {
            http.newCall(Request.Builder().url(PUBLISHED_URL + file).build()).execute().use { answer ->
                answer.body?.takeIf { answer.isSuccessful }?.source()?.let { source ->
                    source.request(MAX_PUBLISHED_BYTES + 1)
                    source.buffer.takeIf { it.size <= MAX_PUBLISHED_BYTES }?.readUtf8()
                }
            }
        }
    }

    /** Why no update can start now. */
    fun blocker(target: PluginTarget): String? = when {
        target.link.state.value != SocketState.Open -> tr("Connect to this dashboard first.")
        callActive() -> tr("End the call first: Hermes restarts during the update.")
        else -> null
    }

    fun update(target: PluginTarget, acceptScan: Boolean = false) {
        val id = target.id
        val request = target.link.pluginRequest() ?: return
        if (blocker(target) != null) return
        val status = status(id, target.link.pluginCapabilities.value)
        val install = status.offersInstall
        val restartOnly = status.isManaged && !install
        synchronized(jobs) {
            if (jobs[id]?.isActive == true) return
            val first = if (restartOnly) PluginUpdateStep.RestartingGateway() else PluginUpdateStep.Downloading
            edit(id) { it.copy(update = PluginUpdateState.Updating(first), startedAt = now(), restartFailure = null) }
            val profile = target.link.savedCredentials()?.profile.orEmpty()
            val updater = PluginUpdater(
                request = request, install = install, onHost = status.caps.reports(PluginUpdater.SELF_UPDATE),
                restartOnly = restartOnly, acceptScan = acceptScan, heldVersion = status.heldVersion,
                profileQuery = BotWorkApi.profileQuery(profile, status.caps.reports(CAPABILITY_UPDATE_PROFILES)),
                now = now, progress = { step -> edit(id) { it.copy(update = PluginUpdateState.Updating(step)) } },
            )
            jobs[id] = scope.launch {
                val ended = try {
                    settle(updater.run(), request, target)
                } catch (e: CancellationException) {
                    // Not stopped by [cancel]: this phone left the dashboard meanwhile. The host goes on by itself.
                    if (isActive) edit(id) { it.copy(update = PluginUpdateState.Idle) }
                    throw e
                } catch (e: Exception) {
                    PluginUpdateState.Failed(dashboardErrorMessage(e))
                }
                edit(id) { it.copy(update = ended) }
                quietly { refresh(target) }
            }
        }
    }

    /** An update is over once the connection, the plugin and the gateway are all back. */
    private suspend fun settle(outcome: PluginUpdateState, request: PluginRequest, target: PluginTarget): PluginUpdateState {
        if (outcome !is PluginUpdateState.Updated && outcome !is PluginUpdateState.Failed && outcome != PluginUpdateState.RunningOnHost) return outcome
        edit(target.id) { it.copy(update = PluginUpdateState.Updating(PluginUpdateStep.Reconnecting)) }
        withTimeoutOrNull(SOCKET_WAIT_MS) { target.link.state.first { it == SocketState.Open } }
        suspend fun report() = quietly { NotifierPluginCapabilities.parse(request.send("GET", NotifierPluginCapabilities.PATH, emptyList(), null)) }
        var status = status(target.id, waitFor { report() } ?: return outcome)
        val stashed = (outcome as? PluginUpdateState.Updated)?.stashedEdits == true
        if (outcome is PluginUpdateState.Updated) {
            if (status.restartPending) {
                delay(3_000)
                status = status(target.id, report() ?: return outcome)
            }
            if (status.restartPending) return PluginUpdateState.NeedsRestart(if (stashed) PluginUpdater.stashedNote() else null)
        } else if (!status.settles(outcome) || status.updateAvailable) {
            return outcome
        }
        if (waitFor { true.takeIf { gatewayServes(request) } } == null) {
            return PluginUpdateState.Failed(listOfNotNull(PluginUpdater.gatewayNotBack(), if (stashed) PluginUpdater.stashedNote() else null).joinToString(" "))
        }
        return PluginUpdateState.Updated((outcome as? PluginUpdateState.Updated)?.version ?: status.runningVersion, stashed)
    }

    private suspend fun <T : Any> waitFor(read: suspend () -> T?): T? = withTimeoutOrNull(COME_BACK_MS) {
        var found = read()
        while (found == null) {
            delay(POLL_MS)
            found = read()
        }
        found
    }

    private suspend fun gatewayServes(request: PluginRequest): Boolean =
        quietly { request.send("GET", PluginUpdater.STATUS_PATH, emptyList(), null) }?.let(PluginUpdater::serves) == true

    /** An outcome the host has moved past since, such as a restart done on the host, no longer stands. */
    private suspend fun settleOutcome(target: PluginTarget, caps: NotifierPluginCapabilities) {
        val outcome = entries.value[target.id]?.update ?: return
        val status = status(target.id, caps)
        if (!status.settles(outcome) || status.updateAvailable) return
        if (outcome !is PluginUpdateState.NeedsRestart && target.link.pluginRequest()?.let { gatewayServes(it) } != true) return
        edit(target.id) { if (it.update == outcome) it.copy(update = PluginUpdateState.Updated(status.runningVersion)) else it }
    }

    /** Stops following the update; what the host does by itself goes on there. */
    fun cancel(target: PluginTarget) {
        synchronized(jobs) { jobs.remove(target.id) }?.cancel()
        edit(target.id) { it.copy(update = PluginUpdateState.Idle) }
        scope.launch { quietly { refresh(target) } }
    }

    fun dismissOutcome(id: String) = edit(id) { if (it.update is PluginUpdateState.Updating) it else it.copy(update = PluginUpdateState.Idle) }

    // ------------------------------------------------------------- What the restart waits for

    suspend fun gatewayWork(target: PluginTarget): GatewayWork? =
        quietly { target.link.pluginRequest()?.send("GET", GatewayWork.PATH, emptyList(), null) }?.let { GatewayWork.parse(it, now()) }

    /** Stops the running tasks and restarts the gateway without waiting for them (iOS `GatewayRestartNow`). */
    fun restartNow(target: PluginTarget) {
        val request = target.link.pluginRequest() ?: return
        if (entries.value[target.id]?.restartingNow == true) return
        edit(target.id) { it.copy(restartingNow = true, restartFailure = null) }
        scope.launch {
            val failure = try {
                request.send("POST", GatewayWork.RESTART_NOW_PATH, emptyList(), null)
                coroutineScope {
                    gatewayWork(target)?.units.orEmpty().filter { it.kind == "chat" }.mapNotNull { it.sessionId }
                        .map { session -> async { quietly { withTimeoutOrNull(STOP_MS) { target.link.interrupt(session) } } } }.awaitAll()
                }
                var idle = false
                repeat(5) {
                    if (!idle) {
                        delay(POLL_MS)
                        idle = gatewayWork(target)?.count == 0
                    }
                }
                if (!idle) request.send("POST", GatewayWork.RESTART_NOW_PATH, listOf("force" to "true"), null)
                null
            } catch (e: CancellationException) {
                edit(target.id) { it.copy(restartingNow = false) }
                throw e
            } catch (e: Exception) {
                dashboardErrorMessage(e)
            }
            edit(target.id) { it.copy(restartingNow = false, restartFailure = failure) }
        }
    }

    // ------------------------------------------------------------- Update notices

    /** The choice also tells each of [targets] which versions its own nightly update may install. */
    fun setChannel(choice: PluginNoticeChannel, targets: List<PluginTarget>) {
        _channel.value = choice
        prefs.edit().putString(CHANNEL, choice.name).putStringSet(UNTOLD, targets.map { it.id }.toSet()).apply()
        for (target in targets) scope.launch {
            syncChannel(target, target.link.pluginCapabilities.value)
            quietly { target.link.refreshPluginCapabilities() }
        }
    }

    /**
     * ponytail: unlike iOS, a host that was never told keeps its own nightly update as it is until the person
     * picks here; only a stable version it already holds is moved forward.
     */
    private suspend fun syncChannel(target: PluginTarget, caps: NotifierPluginCapabilities): Unit = channelLock.withLock {
        val host = caps.hostChannel ?: return
        val untold = target.id in prefs.getStringSet(UNTOLD, null).orEmpty()
        val stable = published.value.stable?.let { status(target.id, caps).stableTarget }
        val version = when {
            caps.managedBy != null || channel.value == PluginNoticeChannel.Never -> null
            channel.value == PluginNoticeChannel.EveryVersion -> "latest".takeIf { untold && host != PluginHostChannel.Latest }
            host is PluginHostChannel.Stable -> stable?.takeIf { PluginStatus.isOlder(host.version, it) }
            else -> stable?.takeIf { untold }
        }
        if (version != null) {
            val body = buildJsonObject {
                put("channel", if (version == "latest") version else "stable")
                if (version != "latest") put("version", version)
            }
            quietly { target.link.pluginRequest()?.send("POST", CHANNEL_PATH, emptyList(), body) } ?: return
        } else if (channel.value == PluginNoticeChannel.StableOnly && stable == null) {
            return // Told once the stable version is known.
        }
        if (untold) prefs.edit().putStringSet(UNTOLD, prefs.getStringSet(UNTOLD, null).orEmpty() - target.id).apply()
    }

    /** Whether Chats shows the notice for this dashboard now. */
    fun showsNotice(id: String, status: PluginStatus): Boolean =
        (entries.value[id]?.update ?: PluginUpdateState.Idle) != PluginUpdateState.Idle ||
            ((status.restartPending || status.updateRecommended) && noticeToken(id, status) !in dismissed.value)

    fun dismissNotice(id: String, status: PluginStatus) {
        dismissOutcome(id)
        _dismissed.update { old -> old.filterNot { it.startsWith("$id|") }.toSet() + noticeToken(id, status) }
        prefs.edit().putStringSet(DISMISSED, _dismissed.value).apply()
    }

    private fun noticeToken(id: String, status: PluginStatus) = "$id|" + if (status.restartPending) "restart ${status.caps.version}" else status.noticeVersion

    private fun edit(id: String, change: (PluginEntry) -> PluginEntry) = _entries.update { it + (id to change(it[id] ?: PluginEntry())) }

    private companion object {
        const val PUBLISHED_URL = "https://raw.githubusercontent.com/${PluginStatus.REPOSITORY}/main/"
        const val HUB_PATH = "/api/dashboard/plugins/hub"
        const val CHANNEL_PATH = "${NotifierPluginCapabilities.CONDUIT_PUSH_PREFIX}self/channel"
        const val CAPABILITY_UPDATE_PROFILES = "update-dashboard-profiles"
        const val PUBLISHED_EVERY_MS = 3_600_000L
        const val MAX_PUBLISHED_BYTES = 4_000_000L
        const val COME_BACK_MS = 180_000L
        const val SOCKET_WAIT_MS = 30_000L
        const val STOP_MS = 10_000L
        const val POLL_MS = 2_000L
        const val CHANNEL = "notice_channel"
        const val UNTOLD = "untold_dashboards"
        const val DISMISSED = "dismissed_notices"
        const val MANAGED = "managed_by:"
    }
}
