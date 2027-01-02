package app.conduit.android.data

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Which new plugin versions Conduit asks about (iOS `NotifierPluginNoticeChannel`). */
enum class PluginNoticeChannel(private val titleEn: String) {
    EveryVersion("Every new version"),
    StableOnly("Stable versions only"),
    Never("Never"),
    ;

    val title: String get() = tr(titleEn)
}

/** What the host's own nightly plugin update installs (iOS `NotifierPluginHostChannel`). */
sealed interface PluginHostChannel {
    data object Unset : PluginHostChannel
    data object Latest : PluginHostChannel
    data class Stable(val version: String) : PluginHostChannel

    companion object {
        fun parse(report: JsonObject?): PluginHostChannel? {
            if (report == null) return null
            return when ((report["channel"] as? JsonPrimitive)?.contentOrNull) {
                null -> Unset
                "latest" -> Latest
                "stable" -> (report["version"] as? JsonPrimitive)?.contentOrNull?.let(::Stable)
                else -> null
            }
        }
    }
}

/** What the host's plugin list says about a plugin whose own routes don't answer. */
enum class PluginHostCopy { Missing, Old, NotServed }

/**
 * The Conduit plugin on one dashboard's host, held against the published versions: what to offer and
 * what to say (iOS `NotifierPluginStatus`).
 */
data class PluginStatus(
    val caps: NotifierPluginCapabilities = NotifierPluginCapabilities(),
    val latest: String? = null,
    val stable: String? = null,
    val channel: PluginNoticeChannel = PluginNoticeChannel.StableOnly,
    val hostCopy: PluginHostCopy? = null,
    val managedBy: String? = caps.managedBy,
) {
    val isManaged: Boolean get() = managedBy != null
    val isReported: Boolean get() = caps.state is NotifierPluginCapabilities.State.Reported
    val isMissing: Boolean get() = caps.state == NotifierPluginCapabilities.State.PredatesCapabilities
    val isNotServed: Boolean get() = isMissing && hostCopy == PluginHostCopy.NotServed
    val offersInstall: Boolean get() = !isManaged && isMissing && (hostCopy == null || hostCopy == PluginHostCopy.Missing)

    /** The new plugin is on the host and Hermes still runs the old one. */
    val restartPending: Boolean
        get() = if (caps.reportsRuntime) caps.restartNeeded else caps.version != null && !isOlder(caps.version, RUNTIME_VERSION)
    val runningVersion: String? get() = caps.loadedVersion ?: caps.version.takeUnless { restartPending }

    /** Too old to update from the app: the commands have to run on the host once. */
    val predatesOneTapUpdate: Boolean
        get() = !caps.reportsRuntime && (isMissing || (isReported && isOlder(caps.version, RUNTIME_VERSION)))

    /** The stable version this host stays on, when it was told to. */
    val heldVersion: String? get() = (caps.hostChannel as? PluginHostChannel.Stable)?.version
    val offeredVersion: String get() = heldVersion ?: atLeastRecommended(latest)
    val stableTarget: String get() = atLeastRecommended(stable)
    val noticeVersion: String
        get() = when {
            heldVersion != null || caps.hostChannel == PluginHostChannel.Latest || channel == PluginNoticeChannel.EveryVersion -> offeredVersion
            isOlder(offeredVersion, stableTarget) -> offeredVersion
            else -> stableTarget
        }

    val updateAvailable: Boolean get() = !isManaged && isUpdate(offeredVersion)
    val updateRecommended: Boolean
        get() = ((channel != PluginNoticeChannel.Never && !isManaged) || offersInstall) && isUpdate(noticeVersion)
    val needsUpdateOrRestart: Boolean get() = updateAvailable || restartPending

    /** The choice as this host follows it: another device may have told it something else. */
    val shownChannel: PluginNoticeChannel
        get() = when {
            channel == PluginNoticeChannel.Never -> channel
            caps.hostChannel is PluginHostChannel.Stable -> PluginNoticeChannel.StableOnly
            caps.hostChannel == PluginHostChannel.Latest -> PluginNoticeChannel.EveryVersion
            else -> channel
        }

    private fun isUpdate(target: String): Boolean = when (val state = caps.state) {
        NotifierPluginCapabilities.State.Unknown -> false
        NotifierPluginCapabilities.State.PredatesCapabilities -> !isNotServed
        is NotifierPluginCapabilities.State.Reported ->
            isOlder(state.version, target) || (!restartPending && !state.capabilities.containsAll(USED_CAPABILITIES))
    }

    /** Whether what the host reports now answers how an update ended. */
    fun settles(outcome: PluginUpdateState): Boolean = when (outcome) {
        is PluginUpdateState.NeedsRestart -> isReported && !updateAvailable && !restartPending
        is PluginUpdateState.Failed, is PluginUpdateState.ScanHeld, PluginUpdateState.RunningOnHost ->
            !restartPending && caps.loadedVersion != null && !isOlder(caps.loadedVersion, offeredVersion)
        else -> false
    }

    companion object {
        const val REPOSITORY = "kaishi00/hermes-conduit-notifier"
        private const val RECOMMENDED_VERSION = "0.48.0"
        private const val RUNTIME_VERSION = "0.24.0"
        private const val CAPABILITIES_VERSION = "0.4.0"
        private val PLUGIN_NAMES = setOf("conduit_push", "hermes-conduit-notifier")
        internal val USED_CAPABILITIES = setOf(
            "session-takeover", "voice-sessions", "voice-tags", "voice-summary", "personality", "memory", "web-search",
            "gemini-live", "qwen-live", "gpt-live", "grok-live", "e2e-notifications", "desktop-views", "hermes-calls",
            NotifierPluginCapabilities.CAPABILITY_DASHBOARD_PROFILES,
        )

        private fun atLeastRecommended(version: String?): String =
            if (isOlder(version, RECOMMENDED_VERSION)) RECOMMENDED_VERSION else version!!

        fun isConduitPlugin(row: AgentPluginRow): Boolean = row.name in PLUGIN_NAMES || row.folderName in PLUGIN_NAMES

        fun hostCopy(hub: JsonObject): PluginHostCopy? {
            if ("plugins" !in hub) return null
            val row = PluginsParse.installed(hub).firstOrNull(::isConduitPlugin) ?: return PluginHostCopy.Missing
            return if (isOlder(row.version, CAPABILITIES_VERSION)) PluginHostCopy.Old else PluginHostCopy.NotServed
        }

        /** An unreadable version counts as older. */
        fun isOlder(version: String?, other: String): Boolean {
            val left = parts(version) ?: return true
            val right = parts(other) ?: return true
            for (i in 0 until maxOf(left.size, right.size)) {
                val order = left.getOrElse(i) { 0 }.compareTo(right.getOrElse(i) { 0 })
                if (order != 0) return order < 0
            }
            return false
        }

        private fun parts(version: String?): List<Int>? =
            version?.substringBefore('-')?.split('.')?.map { it.toIntOrNull() ?: return null }
    }
}

/** The 13 things the plugin serves, in the page's order (iOS `NotifierPluginFeature`). */
enum class PluginFeature(private val titleEn: String, private vararg val capabilities: String) {
    ChatTakeover("Taking chats over from Hermes Desktop", "session-takeover", "desktop-views"),
    SavedCalls("Saved voice calls", "voice-sessions", "voice-tags", "voice-summary"),
    LiveVoiceContext("Memory, personality and web search in live voice", "memory", "personality", "web-search"),
    GeminiLive("Gemini Live", "gemini-live"),
    QwenLive("Qwen Live", "qwen-live"),
    GptLive("GPT-Live", "gpt-live"),
    GrokLive("Grok Live", "grok-live"),
    EncryptedNotifications("Encrypted notifications", "e2e-notifications"),
    Pairing("Pairing from Conduit", "pairing"),
    HermesCalls("Calls from Hermes", "hermes-calls"),
    AgentSettings("Let Hermes change settings", "conduit-settings"),
    HealthSync("Health data", "health-sync"),
    Updates("Updates from Conduit", PluginUpdater.SELF_RESTART),
    ;

    val title: String get() = tr(titleEn)
    fun servedBy(caps: NotifierPluginCapabilities): Boolean = capabilities.all(caps::reports)
}

/** The plugin's published changes (`CHANGELOG.md`, iOS `NotifierPluginChangelog`). */
data class PluginChangelog(val entries: List<Entry>) {
    enum class Kind(val heading: String) { Security("Security"), Fixes("Fixes"), New("New and improved") }
    data class Change(val version: String, val kind: Kind, val text: String)
    data class Entry(val version: String, val released: String?, val changes: List<Change>)

    /** What an update from [installed] to [target] brings, security fixes first. */
    fun changes(installed: String?, target: String): List<Change> = entries
        .filter { !PluginStatus.isOlder(target, it.version) && (installed == null || PluginStatus.isOlder(installed, it.version)) }
        .flatMap { it.changes }.sortedBy { it.kind }

    /** "Jan 2, 2027" for a version's own day, whatever the phone's time zone. */
    fun released(version: String): String? = entries.firstOrNull { it.version == version }?.released?.let { day ->
        val utc = TimeZone.getTimeZone("UTC")
        val date: Date = runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { timeZone = utc }.parse(day) }.getOrNull() ?: return null
        DateFormat.getDateInstance(DateFormat.MEDIUM).apply { timeZone = utc }.format(date)
    }

    companion object {
        private val HEADING = Regex("""## (\d+(?:\.\d+)*)(?: \(?(\d{4}-\d{2}-\d{2})\)?)?\s*""")

        fun parse(markdown: String): PluginChangelog? {
            val entries = mutableListOf<Entry>()
            var changes = mutableListOf<Change>()
            var kind: Kind? = null
            for (line in markdown.lineSequence()) {
                val version = entries.lastOrNull()?.version
                when {
                    line.startsWith("## ") -> {
                        kind = null
                        HEADING.matchEntire(line)?.let {
                            changes = mutableListOf()
                            entries += Entry(it.groupValues[1], it.groupValues[2].ifEmpty { null }, changes)
                        }
                    }
                    line.startsWith("### ") -> kind = Kind.entries.firstOrNull { it.heading == line.drop(4).trim() }
                    line.startsWith("- ") && kind != null && version != null -> changes += Change(version, kind, line.drop(2).trim())
                    line.startsWith("  ") && kind != null && changes.isNotEmpty() ->
                        changes[changes.lastIndex] = changes.last().let { it.copy(text = it.text + " " + line.trim()) }
                    line.isNotBlank() -> kind = null
                }
            }
            return entries.takeIf { it.isNotEmpty() }?.let(::PluginChangelog)
        }

        /** `version: 1.2.3` in a small YAML file. */
        fun yamlVersion(key: String, yaml: String): String? =
            Regex("""^\s*$key:\s*["']?(\d+(?:\.\d+)*)["']?\s*(?:#.*)?$""", RegexOption.MULTILINE).find(yaml)?.groupValues?.get(1)
    }
}
