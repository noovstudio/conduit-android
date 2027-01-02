package app.conduit.android.data

import app.conduit.android.net.DashboardHttpException
import app.conduit.android.net.dashboardErrorMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * A request to the one dashboard it was made for, with the time a plugin update's routes need. Once this phone
 * has left that dashboard it cancels instead.
 */
fun interface PluginRequest {
    suspend fun send(method: String, path: String, query: List<Pair<String, String>>, body: JsonObject?): JsonObject
}

/** Where a plugin update stands (iOS `NotifierPluginUpdateState`). */
sealed interface PluginUpdateState {
    data object Idle : PluginUpdateState
    data class Updating(val step: PluginUpdateStep) : PluginUpdateState
    data class Updated(val version: String?, val stashedEdits: Boolean = false) : PluginUpdateState

    /** The new plugin is on the host and waits for a restart. [gatewayRestarted]: only the dashboard is left. */
    data class NeedsRestart(val detail: String?, val gatewayRestarted: Boolean = true) : PluginUpdateState
    data class Failed(val detail: String?) : PluginUpdateState

    /** Hermes' install scan waits for the person's OK. */
    data class ScanHeld(val findings: List<String>, val count: Int) : PluginUpdateState
    data object RunningOnHost : PluginUpdateState
    data object Unsupported : PluginUpdateState
}

sealed class PluginUpdateStep(val number: Int) {
    data object Downloading : PluginUpdateStep(1)
    data object Installing : PluginUpdateStep(1)
    data class RestartingGateway(val draining: Boolean = false) : PluginUpdateStep(2)
    data class WaitingForChats(val count: Int) : PluginUpdateStep(3)
    data object RestartingDashboard : PluginUpdateStep(3)
    data object Reconnecting : PluginUpdateStep(4)

    companion object { const val COUNT = 4 }
}

/**
 * Updates the Conduit plugin on a host and follows it through the restarts of its gateway and dashboard
 * (iOS `NotifierPluginUpdater`). A dashboard that doesn't answer while it restarts is waited for, never a failure.
 * A plugin that can does the whole update on the host, so it goes on without the app; an older one is
 * updated and restarted from here step by step.
 */
class PluginUpdater(
    private val request: PluginRequest,
    private val install: Boolean = false,
    private val onHost: Boolean = false,
    /** The host keeps the plugin up to date itself: only the restarts are left to do. */
    private val restartOnly: Boolean = false,
    private val acceptScan: Boolean = false,
    private val heldVersion: String? = null,
    private val profileQuery: List<Pair<String, String>> = emptyList(),
    private val now: () -> Long,
    private val progress: (PluginUpdateStep) -> Unit,
) {
    private val firstStep = if (restartOnly) PluginUpdateStep.RestartingGateway() else PluginUpdateStep.Downloading

    suspend fun run(): PluginUpdateState = run(restartedForHermes = false)

    private suspend fun run(restartedForHermes: Boolean): PluginUpdateState {
        if (restartOnly) report()?.takeIf { it.reportsRuntime && !it.restartNeeded }?.let { return PluginUpdateState.Updated(it.loadedVersion) }
        if (onHost && !install) runOnHost(restartedForHermes)?.let { return it }
        if (!restartOnly) {
            try {
                pull()
            } catch (e: DashboardHttpException) {
                val detail = e.detail.takeIf { e.status == 400 }
                if (!ranMixedHermes(detail)) return outcomeOf(e)
                if (restartedForHermes) return PluginUpdateState.Failed(explained(detail))
                return restartForUpdatedHermes(detail) { run(restartedForHermes = true) } ?: PluginUpdateState.Failed(explained(detail))
            }
        }
        restartGateway()?.let { return it }
        val before = askReport() ?: return PluginUpdateState.NeedsRestart(null)
        if (!before.reportsRuntime) return PluginUpdateState.NeedsRestart(null)
        if (!before.restartNeeded) return PluginUpdateState.Updated(before.loadedVersion)
        if (!before.reports(SELF_RESTART)) return PluginUpdateState.NeedsRestart(null)
        restartDashboard(before.bootId)?.let { return it }
        return ended(report())
    }

    /** Hermes' own plugin update, or an install where there is none to update. */
    private suspend fun pull() {
        progress(if (install) PluginUpdateStep.Installing else PluginUpdateStep.Downloading)
        var replaces = false
        if (!install) {
            try {
                return checked(send("POST", UPDATE_PATH))
            } catch (e: DashboardHttpException) {
                if (e.status != 400) throw e
                replaces = needsReinstall(e.detail)
                if (!replaces && !isNotInstalled(e.detail)) throw e
            }
            progress(PluginUpdateStep.Installing)
        }
        checked(send("POST", INSTALL_PATH, body = buildJsonObject {
            put("identifier", PluginStatus.REPOSITORY)
            put("enable", true)
            if (replaces) put("force", true)
        }))
    }

    private fun checked(response: JsonObject) {
        if (response.flag("ok") != false) return
        throw DashboardHttpException(400, response.text("error") ?: tr("Hermes didn't apply the update. Update the plugin from the Hermes dashboard."))
    }

    /** Follows the update the host runs by itself. Null when this host can't, so it is done from here. */
    private suspend fun runOnHost(restartedForHermes: Boolean): PluginUpdateState? {
        progress(firstStep)
        val query = profileQuery + listOfNotNull(if (acceptScan) "force" to "true" else null, heldVersion?.let { "version" to it })
        var job = try {
            send("POST", SELF_UPDATE_PATH, query)["job"] as? JsonObject ?: return null
        } catch (e: DashboardHttpException) {
            when (e.status) {
                401 -> return outcomeOf(e)
                409 -> {
                    if (!restartOnly) return PluginUpdateState.Failed(e.detail)
                    return report()?.takeIf { it.reportsRuntime && !it.restartNeeded }?.let { PluginUpdateState.Updated(it.loadedVersion) }
                }
                404, 405, 501 -> return managedRefusal()
                400, 403, 423, 429 -> return PluginUpdateState.Failed(dashboardErrorMessage(e))
                // The answer got lost on the way; the host may have started all the same.
                0 -> quietly { send("GET", SELF_UPDATE_PATH, query) }?.get("job")
                    .let { it as? JsonObject }?.takeIf { stepOf(it) != null || scanHold(it) != null } ?: return managedRefusal()
                else -> return managedRefusal() ?: PluginUpdateState.Failed(dashboardErrorMessage(e))
            }
        }
        val id = job.text("id") ?: return null
        val started = now()
        var answered = true
        while (true) {
            val step = stepOf(job)
            val outcome = if (step == null) outcomeOf(job) else null
            if (outcome != null) {
                val pullFailed = job.text("failed_step") == "downloading"
                val detail = (outcome as? PluginUpdateState.Failed)?.detail
                if (pullFailed && ranMixedHermes(detail)) {
                    if (restartedForHermes) return PluginUpdateState.Failed(explained(detail))
                    return restartForUpdatedHermes(detail) { runOnHost(restartedForHermes = true) }
                }
                if (pullFailed && job.flag("pull_only") != true && (isNotInstalled(detail) || needsReinstall(detail))) return null
                return outcome
            }
            if (answered) progress(if (step == null || (restartOnly && step == PluginUpdateStep.Downloading)) firstStep else step)
            if (now() - started >= HOST_FOLLOW_MS) return PluginUpdateState.RunningOnHost
            delay(POLL_MS)
            val latest = try {
                send("GET", SELF_UPDATE_PATH, query)
            } catch (e: DashboardHttpException) {
                if (e.status == 401) return outcomeOf(e)
                answered = false // Its dashboard restarts as part of the update.
                continue
            }
            answered = true
            job = (latest["job"] as? JsonObject)?.takeIf { it.text("id") == id } ?: return ended(report())
        }
    }

    private fun ended(report: NotifierPluginCapabilities?): PluginUpdateState = when {
        report?.reportsRuntime != true -> PluginUpdateState.Failed(dashboardNotBack())
        report.restartNeeded -> PluginUpdateState.NeedsRestart(null)
        else -> PluginUpdateState.Updated(report.loadedVersion)
    }

    private suspend fun managedRefusal(): PluginUpdateState? {
        if (restartOnly) return null
        return try {
            NotifierPluginCapabilities.parse(send("GET", NotifierPluginCapabilities.PATH)).managedBy?.let { PluginUpdateState.Failed(managedText(it)) }
        } catch (e: DashboardHttpException) {
            PluginUpdateState.Failed(dashboardErrorMessage(e))
        }
    }

    /** Hermes itself was updated under its running dashboard: one restart of the dashboard, then the update again. */
    private suspend fun restartForUpdatedHermes(detail: String?, again: suspend () -> PluginUpdateState?): PluginUpdateState? {
        val report = askReport()
        if (report?.reportsRuntime != true || !report.reports(SELF_RESTART) || restartDashboard(report.bootId) != null) {
            return PluginUpdateState.Failed(explained(detail))
        }
        return again()
    }

    /** Null once the dashboard is back as a new process. */
    private suspend fun restartDashboard(bootId: String?): PluginUpdateState? {
        val waited = now()
        while (true) {
            try {
                send("POST", SELF_RESTART_PATH)
                break
            } catch (e: DashboardHttpException) {
                when (e.status) {
                    409 -> {
                        val chats = runningChats(e.detail) ?: return PluginUpdateState.Failed(e.detail.ifBlank { dashboardErrorMessage(e) })
                        if (now() - waited >= CHATS_WAIT_MS) return PluginUpdateState.NeedsRestart(e.detail)
                        progress(PluginUpdateStep.WaitingForChats(chats))
                        delay(POLL_MS)
                    }
                    404, 405, 501 -> return PluginUpdateState.NeedsRestart(e.detail.ifBlank { null })
                    0 -> break // It went down before it answered.
                    else -> return PluginUpdateState.Failed(dashboardErrorMessage(e))
                }
            }
        }
        progress(PluginUpdateStep.RestartingDashboard)
        val restarted = now()
        while (now() - restarted < COME_BACK_MS) {
            delay(POLL_MS)
            val after = try {
                NotifierPluginCapabilities.parse(send("GET", NotifierPluginCapabilities.PATH))
            } catch (e: DashboardHttpException) {
                if (e.status == 401) return outcomeOf(e)
                continue
            }
            if (after.reportsRuntime && after.bootId != bootId) return null
        }
        return PluginUpdateState.Failed(dashboardNotBack())
    }

    /** Restarts the gateway and waits for the new one (iOS `GatewayRestarter`). Null when it is back, or this Hermes can't. */
    private suspend fun restartGateway(): PluginUpdateState? {
        progress(PluginUpdateStep.RestartingGateway())
        val before = quietly { send("GET", STATUS_PATH) }
        try {
            send("POST", GATEWAY_RESTART_PATH)
        } catch (e: DashboardHttpException) {
            return if (e.status in UNSUPPORTED) null else PluginUpdateState.Failed(dashboardErrorMessage(e))
        }
        val started = now()
        var sawDown = before?.flag("gateway_running") == false
        var childDone: Long? = null
        while (true) {
            delay(POLL_MS)
            val action = quietly { send("GET", GATEWAY_ACTION_PATH, listOf("lines" to "20")) }
            val gateway = quietly { send("GET", STATUS_PATH) }
            val elapsed = now() - started
            val exit = action?.takeIf { it.flag("running") == false }?.int("exit_code")
            if (exit != null && exit != 0) return PluginUpdateState.Failed(lastLine(action))
            if (exit != null && childDone == null) childDone = elapsed
            if (gateway?.flag("gateway_running") == false) sawDown = true
            val newProcess = before?.int("gateway_pid")?.let { old -> gateway?.int("gateway_pid")?.let { it != old } } == true
            if (gateway != null && serves(gateway) && (childDone != null || sawDown || newProcess || elapsed >= CHILD_GRACE_MS)) return null
            if (elapsed >= GATEWAY_LIMIT_MS || childDone?.let { elapsed - it >= GATEWAY_BACK_MS } == true) return PluginUpdateState.Failed(gatewayNotBack())
            val waits = !sawDown && childDone == null && gateway?.text("gateway_state")?.lowercase() == "draining"
            progress(PluginUpdateStep.RestartingGateway(draining = waits))
        }
    }

    private suspend fun send(method: String, path: String, query: List<Pair<String, String>> = emptyList(), body: JsonObject? = null) =
        request.send(method, path, query, body)

    private suspend fun report(): NotifierPluginCapabilities? =
        quietly { NotifierPluginCapabilities.parse(send("GET", NotifierPluginCapabilities.PATH)) }

    private suspend fun askReport(): NotifierPluginCapabilities? {
        repeat(3) { attempt ->
            report()?.let { return it }
            if (attempt < 2) delay(POLL_MS)
        }
        return null
    }

    companion object {
        const val SELF_RESTART = "self-restart"
        const val SELF_UPDATE = "self-update"
        private const val PREFIX = NotifierPluginCapabilities.CONDUIT_PUSH_PREFIX
        const val SELF_UPDATE_PATH = "${PREFIX}self/update"
        const val SELF_RESTART_PATH = "${PREFIX}self/restart"
        const val AGENT_PLUGINS_PATH = "/api/dashboard/agent-plugins/"
        const val UPDATE_PATH = "${AGENT_PLUGINS_PATH}conduit_push/update"
        const val INSTALL_PATH = "${AGENT_PLUGINS_PATH}install"
        const val GATEWAY_RESTART_PATH = "/api/gateway/restart"
        const val GATEWAY_ACTION_PATH = "/api/actions/gateway-restart/status"
        const val STATUS_PATH = "/api/status"

        private const val POLL_MS = 2_000L
        private const val HOST_FOLLOW_MS = 900_000L
        private const val CHATS_WAIT_MS = 600_000L
        private const val COME_BACK_MS = 120_000L
        private const val CHILD_GRACE_MS = 30_000L
        private const val GATEWAY_BACK_MS = 90_000L
        private const val GATEWAY_LIMIT_MS = 600_000L
        private val UNSUPPORTED = setOf(404, 405, 501)
        private val CHATS = Regex("""\b(chats?|turns?)\b""", RegexOption.IGNORE_CASE)

        fun stashedNote() = tr("Your own edits to the plugin conflicted with the update, so Hermes kept them in a git stash on the host.")
        fun gatewayNotBack() = tr("The plugin is updated, but the gateway didn't come back. Run hermes gateway status on the host.")
        private fun dashboardNotBack() = tr("The dashboard hasn't come back yet. Check that Hermes is running on the host.")

        fun managedText(managedBy: String): String =
            if (managedBy.isEmpty()) tr("This dashboard's host keeps the plugin up to date.") else trf("%s keeps the plugin up to date.", managedBy)

        /** Whether the gateway takes chats now; a Hermes that doesn't say counts as yes. */
        fun serves(status: JsonObject): Boolean = when (status.flag("gateway_running")) {
            null -> true
            false -> false
            true -> status.text("gateway_state")?.lowercase() !in setOf("starting", "stopped", "startup_failed", "draining")
        }

        private fun stepOf(job: JsonObject): PluginUpdateStep? = when (job.text("step")) {
            "downloading" -> PluginUpdateStep.Downloading
            "restarting_gateway" -> PluginUpdateStep.RestartingGateway(draining = job.text("gateway_stage") in setOf("waiting", "draining"))
            "waiting_for_chats" -> PluginUpdateStep.WaitingForChats(maxOf(1, job.int("running_chats") ?: 1))
            "restarting_dashboard" -> PluginUpdateStep.RestartingDashboard
            else -> null
        }

        private fun outcomeOf(job: JsonObject): PluginUpdateState? {
            val stashed = job.flag("local_edits_stashed") == true
            val detail = listOfNotNull(job.text("detail"), if (stashed) stashedNote() else null).joinToString(" ").ifEmpty { null }
            return when (job.text("step")) {
                "done" -> PluginUpdateState.Updated(job.text("loaded_version") ?: job.text("version"), stashed)
                "failed" -> when {
                    job.text("code") == "restart_needed" ->
                        PluginUpdateState.NeedsRestart(detail, gatewayRestarted = job.flag("restarts_skipped") != true)
                    else -> scanHold(job) ?: PluginUpdateState.Failed(detail)
                }
                else -> null
            }
        }

        private fun scanHold(job: JsonObject): PluginUpdateState.ScanHeld? {
            if (job.text("code") != "scan_blocked" || job.text("scan_verdict") != "caution") return null
            val findings = (job["scan_findings"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { finding ->
                val place = finding.text("file")?.let { file -> finding.int("line")?.let { "$file:$it" } ?: file }
                val head = listOfNotNull(finding.text("severity"), finding.text("category"), place).joinToString(" · ")
                listOf(head, finding.text("description").orEmpty()).filter { it.isNotEmpty() }.joinToString(": ").lines().joinToString(" ")
            }
            return PluginUpdateState.ScanHeld(findings, maxOf(job.int("scan_finding_count") ?: 0, findings.size))
        }

        private fun outcomeOf(error: DashboardHttpException): PluginUpdateState = when (error.status) {
            in UNSUPPORTED -> PluginUpdateState.Unsupported
            400 -> PluginUpdateState.Failed(error.detail.ifBlank { null })
            else -> PluginUpdateState.Failed(dashboardErrorMessage(error))
        }

        private fun isNotInstalled(detail: String?) = detail?.contains("not found", ignoreCase = true) == true
        private fun needsReinstall(detail: String?) = detail?.contains("no owned Git checkout", ignoreCase = true) == true
        private fun ranMixedHermes(detail: String?) =
            detail != null && ("has no attribute '" in detail || "cannot import name '" in detail)

        private fun explained(detail: String?) =
            tr("Hermes was updated on the host while its dashboard kept running. Restart the Hermes dashboard on the host, then update again.") + "\n\n" + detail

        /** "2 chats are running": how many, or null when the refusal is about something else. */
        private fun runningChats(detail: String): Int? =
            if (!CHATS.containsMatchIn(detail)) null else detail.trim().substringBefore(' ').toIntOrNull()?.takeIf { it > 0 } ?: 1

        private fun lastLine(action: JsonObject): String? = (action["lines"] as? JsonArray).orEmpty().asReversed()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("===") }?.take(240)

        internal suspend fun <T> quietly(block: suspend () -> T): T? = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

        internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }
        internal fun JsonObject.flag(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
        internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
    }
}
