package app.conduit.android.ui

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.conduit.android.data.CombinedDashboard
import app.conduit.android.data.ConduitPluginController
import app.conduit.android.data.GatewayWork
import app.conduit.android.data.KeptStatus
import app.conduit.android.data.NotifierPluginCapabilities
import app.conduit.android.data.PluginChangelog
import app.conduit.android.data.PluginEntry
import app.conduit.android.data.PluginFeature
import app.conduit.android.data.PluginHostChannel
import app.conduit.android.data.PluginHostCopy
import app.conduit.android.data.PluginNoticeChannel
import app.conduit.android.data.PluginStatus
import app.conduit.android.data.PluginTarget
import app.conduit.android.data.PluginUpdateState
import app.conduit.android.data.PluginUpdateStep
import app.conduit.android.data.PluginUpdater
import app.conduit.android.data.countedUnit
import app.conduit.android.data.tr
import app.conduit.android.data.trf
import app.conduit.android.net.SocketState
import app.conduit.android.ui.theme.ConduitChatCard
import app.conduit.android.ui.theme.ConduitColors
import app.conduit.android.ui.theme.ConfirmationDialog
import app.conduit.android.ui.theme.SettingsSubpageScaffold
import kotlinx.coroutines.delay
import java.util.Date
import kotlin.math.roundToLong

/** One dashboard's plugin as the screens draw it. */
private class ShownPlugin(val status: PluginStatus, val entry: PluginEntry) {
    val update get() = entry.update
    val inProgress get() = update is PluginUpdateState.Updating
    val offersAction get() = status.needsUpdateOrRestart && !inProgress && update !is PluginUpdateState.ScanHeld
}

@Composable
private fun shownPlugin(controller: ConduitPluginController, target: PluginTarget): ShownPlugin {
    val caps by target.link.pluginCapabilities.collectAsStateWithLifecycle()
    val entries by controller.entries.collectAsStateWithLifecycle()
    val published by controller.published.collectAsStateWithLifecycle()
    val channel by controller.channel.collectAsStateWithLifecycle()
    return remember(target.id, caps, entries, published, channel) {
        ShownPlugin(controller.status(target.id, caps), entries[target.id] ?: PluginEntry())
    }
}

/** The line under Conduit plugin in Settings (iOS `NotifierPluginSummary`). */
@Composable
internal fun conduitPluginDetail(controller: ConduitPluginController?, target: PluginTarget): String {
    if (controller == null) return tr("Not checked yet")
    val shown = shownPlugin(controller, target)
    val socket by target.link.state.collectAsStateWithLifecycle()
    CheckPlugin(controller, target, shown, connected = socket == SocketState.Open)
    return pluginSummary(shown.status, shown.update)
}

/** Asks again on every visit and reconnect, as iOS does: the plugin may have been updated since, or a newer one published. */
@Composable
private fun CheckPlugin(controller: ConduitPluginController, target: PluginTarget, shown: ShownPlugin, connected: Boolean) {
    LaunchedEffect(target, connected) {
        if (!connected) return@LaunchedEffect
        controller.refreshPublished(withChangelog = false)
        if (!shown.inProgress) controller.refresh(target)
    }
}

internal fun pluginSummary(status: PluginStatus, update: PluginUpdateState): String {
    val version = status.runningVersion ?: status.caps.version ?: "?"
    return when {
        update is PluginUpdateState.Updating -> tr("Updating…")
        status.isMissing -> if (status.isNotServed || status.isManaged) tr("Installed but not running") else tr("Not installed or out of date")
        !status.isReported -> tr("Not checked yet")
        status.updateAvailable -> trf("%s · Update available", version)
        status.restartPending -> trf("%s · Restart to finish updating", version)
        status.isManaged -> trf("%s · Managed by the host", version)
        else -> trf("%s · Up to date", version)
    }
}

/**
 * Settings > Conduit plugin (iOS `ConduitPluginSettingsDetail`): the version each dashboard runs, its update
 * with every restart on the way, which versions to ask about, and the commands for a host the app can't update.
 */
@Composable
internal fun ConduitPluginScreen(
    controller: ConduitPluginController,
    target: PluginTarget,
    /** Named when more than one dashboard is saved. */
    dashboardLabel: String?,
    /** The other combined dashboards, each reached over its own connection. */
    others: List<CombinedDashboard>,
    onBack: () -> Unit,
) {
    val shown = shownPlugin(controller, target)
    val status = shown.status
    val socket by target.link.state.collectAsStateWithLifecycle()
    val published by controller.published.collectAsStateWithLifecycle()
    var checked by remember(target) { mutableStateOf(false) }
    LaunchedEffect(target, socket) {
        controller.refreshPublished(withChangelog = false)
        if (!shown.inProgress) controller.refresh(target)
        checked = true
        controller.refreshPublished(withChangelog = true)
    }
    val needsCommands = status.isNotServed || (status.isManaged && status.isMissing) || shown.update == PluginUpdateState.Unsupported ||
        (shown.update is PluginUpdateState.Failed && status.predatesOneTapUpdate)
    var showsCommands by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(needsCommands) { if (needsCommands) showsCommands = true }
    BackHandler(onBack = onBack)
    SettingsSubpageScaffold(
        title = tr("Conduit plugin"),
        onBack = onBack,
        anchorItemKeys = mapOf(
            tr("Conduit plugin") to "plugin",
            tr("Update notices") to "plugin-notices",
            tr("Do it manually") to "plugin-manual",
        ),
    ) {
        item(key = "plugin") {
            InfoSection(tr("Conduit plugin")) {
                Footnote(tr("The plugin on your Hermes host serves Conduit's notifications, live voice, calls from Hermes and more. Each dashboard's host has its own copy."))
                dashboardLabel?.let { MetricRow(tr("Dashboard"), it) }
                MetricRow(
                    tr("Version"), status.runningVersion ?: "—",
                    valueColor = if (status.updateRecommended || status.restartPending) ConduitColors.Attention else ConduitColors.TextPrimary,
                )
                Footnote(pluginStatusText(status, shown.update, checking = !checked || shown.entry.checking, connected = socket == SocketState.Open))
                DegradedLines(status)
                if (status.updateAvailable) ReleaseNotes(published.changelog, status)
                PluginAction(controller, target, shown)
                PluginOutcome(controller, target, shown)
            }
        }
        if (others.isNotEmpty()) item(key = "plugin-others") { OtherDashboards(controller, target, shown, others) }
        item(key = "plugin-notices") { UpdateNotices(controller, target, status, others) }
        if (status.isReported) {
            item(key = "plugin-features") {
                InfoSection(tr("What it does here")) {
                    PluginFeature.entries.forEach { feature ->
                        val served = feature.servedBy(status.caps)
                        val state = if (served) tr("Supported") else if (status.isManaged) tr("Not on this host") else tr("Update needed")
                        Row(
                            modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) { stateDescription = state },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                if (served) Icons.Rounded.CheckCircle else Icons.Rounded.RemoveCircleOutline, contentDescription = null,
                                tint = if (served) ConduitColors.Success else ConduitColors.TextSecondary, modifier = Modifier.size(20.dp),
                            )
                            Text(feature.title, style = MaterialTheme.typography.bodyMedium, color = ConduitColors.TextPrimary)
                        }
                    }
                }
            }
        }
        if (!status.isManaged || status.isMissing) {
            item(key = "plugin-manual") {
                InfoSection(tr("Do it manually")) {
                    Disclosure(
                        tr("Run these on the dashboard's host when Conduit can't update it, such as on an older Hermes."),
                        showsCommands, { showsCommands = !showsCommands }, strong = false,
                    ) {
                        when {
                            status.isNotServed || status.isManaged -> SetupCommand(1, tr("Turn on the notifier"), "hermes plugins enable conduit_push")
                            status.offersInstall -> SetupCommand(1, tr("Install the notifier"), "hermes plugins install ${PluginStatus.REPOSITORY} --enable")
                            else -> SetupCommand(1, tr("Update the notifier"), "hermes plugins update conduit_push")
                        }
                        SetupCommand(2, tr("Restart the gateway"), "hermes gateway restart")
                        Footnote(tr("Then restart the Hermes dashboard, so it serves the new plugin."))
                    }
                }
            }
        }
    }
}

internal fun pluginStatusText(status: PluginStatus, update: PluginUpdateState, checking: Boolean, connected: Boolean): String = when {
    status.isMissing ->
        if (status.isNotServed || status.isManaged) {
            tr("Installed on this dashboard's host, but the dashboard doesn't run it. Turn it on in Hermes, then restart the gateway and the dashboard.")
        } else {
            tr("Missing or out of date on this dashboard's host, so features like taking chats over from Hermes Desktop won't work.")
        }
    !status.isReported -> when {
        !connected -> tr("Connect to this dashboard to check its notifier.")
        checking -> tr("Checking this dashboard's notifier…")
        else -> tr("Couldn't reach this dashboard's notifier. Open this page again to retry.")
    }
    status.updateAvailable -> trf("Version %s is available.", status.offeredVersion)
    status.restartPending -> if ((update as? PluginUpdateState.NeedsRestart)?.gatewayRestarted == true) onlyDashboardLeft() else restartNeeded()
    status.managedBy != null -> PluginUpdater.managedText(status.managedBy)
    else -> tr("Up to date on this dashboard's host")
}

private fun restartNeeded() = tr("The new plugin is on the host. Hermes needs a restart to use it.")
private fun onlyDashboardLeft() = tr("The new plugin is on the host, and only the dashboard still runs the old one. Restart the dashboard on the host once.")

@Composable
private fun DegradedLines(status: PluginStatus) {
    if (status.isReported) status.caps.degraded.forEach { code ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Rounded.Warning, contentDescription = null, tint = ConduitColors.Attention, modifier = Modifier.size(18.dp))
            Text(
                when (code) {
                    "workstream-recovery" -> tr("A workstream that a Hermes restart stops stays interrupted instead of picking up again, because the plugin couldn't find how this Hermes stops its turns.")
                    "workspace-files" -> tr("The Folder is closed: Hermes couldn't say which folder it keeps files in. Check the files settings on the host.")
                    else -> trf("The plugin reports a limit on this host that this version of Conduit doesn't know (%s).", code)
                },
                style = MaterialTheme.typography.bodySmall, color = ConduitColors.Attention,
            )
        }
    }
}

/** What the offered version brings, security fixes first. */
@Composable
private fun ReleaseNotes(changelog: PluginChangelog?, status: PluginStatus) {
    if (changelog == null) return
    val version = status.offeredVersion
    val changes = remember(changelog, status) { changelog.changes(status.runningVersion ?: status.caps.version, version) }
    releaseSummary(changelog, version, changes)?.let { (text, security) ->
        Text(text, style = MaterialTheme.typography.bodySmall, color = if (security) ConduitColors.Attention else ConduitColors.TextSecondary)
    }
    if (changes.isEmpty()) return
    var open by rememberSaveable(version) { mutableStateOf(false) }
    Disclosure(trf("What's new in %s", version), open, { open = !open }) {
        changes.groupBy { it.kind }.forEach { (kind, items) ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    when (kind) {
                        PluginChangelog.Kind.Security -> tr("Security fixes")
                        PluginChangelog.Kind.Fixes -> tr("Fixes")
                        PluginChangelog.Kind.New -> tr("New and improved")
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = if (kind == PluginChangelog.Kind.Security) ConduitColors.Attention else ConduitColors.TextPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                items.forEach { change ->
                    Row(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(change.version, style = MaterialTheme.typography.labelSmall, color = ConduitColors.TextSecondary)
                        Text(change.text, style = MaterialTheme.typography.bodySmall, color = ConduitColors.TextPrimary)
                    }
                }
            }
        }
    }
}

/** "Released Jan 2, 2027 · Includes security fixes", and whether it does. */
private fun releaseSummary(changelog: PluginChangelog, version: String, changes: List<PluginChangelog.Change>): Pair<String, Boolean>? {
    val security = changes.any { it.kind == PluginChangelog.Kind.Security }
    return listOfNotNull(changelog.released(version)?.let { trf("Released %s", it) }, if (security) tr("Includes security fixes") else null)
        .takeIf { it.isNotEmpty() }?.let { it.joinToString(" · ") to security }
}

@Composable
private fun Disclosure(title: String, open: Boolean, onToggle: () -> Unit, strong: Boolean = true, content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(onClick = onToggle)
            .semantics { stateDescription = if (open) tr("Expanded") else tr("Collapsed") },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title, modifier = Modifier.weight(1f),
            style = if (strong) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodySmall,
            color = if (strong) ConduitColors.TextPrimary else ConduitColors.TextSecondary,
        )
        Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null, tint = ConduitColors.TextSecondary)
    }
    if (open) Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
}

/** The update button with the question it asks first, or why it can't start now. */
@Composable
private fun PluginAction(controller: ConduitPluginController, target: PluginTarget, shown: ShownPlugin) {
    val status = shown.status
    target.link.state.collectAsStateWithLifecycle().value // The blocker follows the connection.
    val blocker = controller.blocker(target)
    var confirming by remember { mutableStateOf(false) }
    if (shown.offersAction) {
        val restartOnly = status.restartPending && !status.updateAvailable
        ActionButton(
            when {
                status.offersInstall -> tr("Install or Update")
                restartOnly -> tr("Finish Update")
                else -> trf("Update to %s", status.offeredVersion)
            },
            ConduitColors.Accent, enabled = blocker == null,
        ) { confirming = true }
        if (confirming) {
            ConfirmationDialog(
                title = if (restartOnly) tr("Finish the update?") else tr("Update the Conduit plugin?"),
                message = when {
                    restartOnly -> tr("The new plugin is already on the host. Hermes restarts its gateway and dashboard to run it, once running chats finish.")
                    status.caps.reports(PluginUpdater.SELF_UPDATE) -> tr("Hermes updates the plugin on the host, then restarts its gateway and dashboard once running chats finish. You can close Conduit: you'll get a notification when it's done.")
                    else -> updatesFromHere()
                },
                confirmLabel = if (restartOnly) tr("Restart Hermes") else tr("Update and Restart Hermes"),
                onConfirm = { confirming = false; controller.update(target) },
                onDismiss = { confirming = false },
            )
        }
    }
    if (blocker != null && (shown.offersAction || shown.update is PluginUpdateState.ScanHeld)) Footnote(blocker)
}

private fun updatesFromHere() = tr("Hermes updates the plugin, then restarts its gateway and dashboard once running chats finish. Chats and messaging channels reconnect by themselves.")

/** How an update stands or ended, in words. [icon] is null while it runs. */
internal class PluginOutcomeText(val title: String, val detail: String? = null, val icon: ImageVector? = null, val tint: Color = ConduitColors.TextSecondary)

internal fun pluginOutcomeText(update: PluginUpdateState, status: PluginStatus): PluginOutcomeText? = when (update) {
    PluginUpdateState.Idle -> null
    is PluginUpdateState.Updating -> PluginOutcomeText(
        when (val step = update.step) {
            PluginUpdateStep.Downloading -> tr("Downloading the plugin…")
            PluginUpdateStep.Installing -> tr("Installing the plugin…")
            is PluginUpdateStep.RestartingGateway -> if (step.draining) tr("Letting running tasks finish…") else tr("Restarting the gateway…")
            is PluginUpdateStep.WaitingForChats ->
                trf(if (step.count == 1) "Waiting for %s running chat to finish…" else "Waiting for %s running chats to finish…", step.count)
            PluginUpdateStep.RestartingDashboard -> tr("Restarting the dashboard…")
            PluginUpdateStep.Reconnecting -> tr("Reconnecting…")
        },
    )
    is PluginUpdateState.Updated -> PluginOutcomeText(
        update.version?.let { trf("Conduit plugin %s is ready", it) } ?: tr("The Conduit plugin is up to date"),
        if (update.stashedEdits) PluginUpdater.stashedNote() else null, Icons.Rounded.CheckCircle, ConduitColors.Success,
    )
    is PluginUpdateState.NeedsRestart ->
        if (update.gatewayRestarted) {
            PluginOutcomeText(
                tr("Restart the Hermes dashboard to finish"),
                update.detail?.let { tr("The gateway restarted and runs the new plugin. Only the dashboard still runs the old one.") + " " + it } ?: onlyDashboardLeft(),
                Icons.Rounded.Schedule, ConduitColors.Attention,
            )
        } else {
            PluginOutcomeText(tr("Restart Hermes"), listOfNotNull(restartNeeded(), update.detail).joinToString(" "), Icons.Rounded.Schedule, ConduitColors.Attention)
        }
    is PluginUpdateState.Failed ->
        if (status.predatesOneTapUpdate) firstManualUpdate(status, update.detail)
        else PluginOutcomeText(tr("Couldn't update the Conduit plugin"), update.detail, Icons.Rounded.Warning, ConduitColors.Destructive)
    is PluginUpdateState.ScanHeld -> {
        val hidden = update.count - update.findings.size
        PluginOutcomeText(
            tr("Hermes held the update for your OK"),
            buildList {
                add(
                    if (update.count == 0) tr("Hermes' install scan on the host asks you to confirm this update.")
                    else trf("Hermes' install scan on the host asks you to confirm this update. Findings: %s", update.count),
                )
                update.findings.forEach { add("• $it") }
                if (hidden > 0 && update.findings.isNotEmpty()) add(trf("Not shown here: %s", hidden))
                add(tr("An older Hermes' scan often flags the plugin's own tests. Update Anyway accepts the scan for this update only; updating Hermes clears it for good."))
            }.joinToString("\n"),
            Icons.Rounded.Error, ConduitColors.Attention,
        )
    }
    PluginUpdateState.RunningOnHost -> PluginOutcomeText(
        tr("Still updating on the host"), tr("The update is still running on the host. You'll get a notification when it's done."), Icons.Rounded.Schedule,
    )
    PluginUpdateState.Unsupported ->
        if (status.predatesOneTapUpdate) firstManualUpdate(status, null)
        else PluginOutcomeText(
            tr("This Hermes can't update plugins from Conduit"), tr("Update Hermes, or run the commands under Do it manually."), Icons.Rounded.Error, ConduitColors.Attention,
        )
}

private fun firstManualUpdate(status: PluginStatus, hermesSaid: String?) = PluginOutcomeText(
    tr("Update the plugin on the host this once"),
    listOfNotNull(
        status.caps.version?.let { trf("This dashboard's plugin (version %s) is older than one-tap updates. Run the steps under Do it manually on the host once. After that, Conduit updates it for you.", it) }
            ?: tr("This dashboard's plugin is missing or older than one-tap updates. Run the steps under Do it manually on the host once. After that, Conduit updates it for you."),
        hermesSaid?.takeIf { it.isNotEmpty() }?.let { trf("Hermes said: %s", it) },
    ).joinToString("\n\n"),
    Icons.Rounded.Terminal, ConduitColors.Attention,
)

@Composable
private fun PluginOutcome(controller: ConduitPluginController, target: PluginTarget, shown: ShownPlugin) {
    val row = pluginOutcomeText(shown.update, shown.status) ?: return
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (row.icon == null) CircularProgressIndicator(Modifier.padding(top = 2.dp).size(18.dp), color = ConduitColors.Accent, strokeWidth = 2.dp)
        else Icon(row.icon, contentDescription = null, tint = row.tint, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                row.title, style = MaterialTheme.typography.titleSmall, color = ConduitColors.TextPrimary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            (shown.update as? PluginUpdateState.Updating)?.let { UpdateProgress(it.step, shown.entry.startedAt) }
            row.detail?.takeIf { it.isNotEmpty() }?.let { SelectionContainer { Footnote(it) } }
            when (val update = shown.update) {
                is PluginUpdateState.Updating -> {
                    if ((update.step as? PluginUpdateStep.RestartingGateway)?.draining == true) GatewayWait(controller, target, shown)
                    TextButton(onClick = { controller.cancel(target) }) { Text(tr("Cancel"), color = ConduitColors.Accent) }
                }
                is PluginUpdateState.ScanHeld -> ActionButton(tr("Update Anyway"), ConduitColors.Accent, enabled = controller.blocker(target) == null) {
                    controller.update(target, acceptScan = true)
                }
                else -> Unit
            }
        }
        if (row.icon != null) {
            IconButton(onClick = { controller.dismissOutcome(target.id) }) {
                Icon(Icons.Rounded.Close, contentDescription = tr("Dismiss"), tint = ConduitColors.TextSecondary)
            }
        }
    }
}

@Composable
private fun UpdateProgress(step: PluginUpdateStep, startedAt: Long) {
    var now by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            now = android.os.SystemClock.elapsedRealtime()
        }
    }
    LinearProgressIndicator(
        progress = { step.number / PluginUpdateStep.COUNT.toFloat() },
        color = ConduitColors.Accent, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).clearAndSetSemantics {},
    )
    val seconds = ((now - startedAt) / 1000).coerceAtLeast(0)
    Footnote(trf("Step %s of %s · %s", step.number, PluginUpdateStep.COUNT, "%d:%02d".format(seconds / 60, seconds % 60)))
}

/** What the gateway's restart waits for, and Restart Now (iOS `GatewayWaitView`). */
@Composable
private fun GatewayWait(controller: ConduitPluginController, target: PluginTarget, shown: ShownPlugin) {
    if (!shown.status.caps.reports(GatewayWork.CAPABILITY)) return
    val context = LocalContext.current
    var work by remember(target) { mutableStateOf<GatewayWork?>(null) }
    LaunchedEffect(target) {
        while (true) {
            controller.gatewayWork(target)?.let { work = it }
            delay(5_000)
        }
    }
    work?.let { running ->
        running.units.forEach { Footnote(gatewayWorkLine(it, android.os.SystemClock.elapsedRealtime())) }
        if (running.units.isEmpty() && running.count > 0) Footnote(tr("Hermes doesn't say what's running."))
        running.restartsBy?.let { Footnote(trf("Restarts on its own by %s", DateFormat.getTimeFormat(context).format(Date(it)))) }
    }
    shown.entry.restartFailure?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = ConduitColors.Destructive) }
    if (!shown.status.isManaged || shown.status.restartPending) {
        TextButton(onClick = { controller.restartNow(target) }, enabled = !shown.entry.restartingNow) {
            Text(if (shown.entry.restartingNow) tr("Stopping running tasks…") else tr("Restart Now"))
        }
    }
}

internal fun gatewayWorkLine(unit: GatewayWork.Unit, now: Long): String {
    val bot = unit.bot ?: "Hermes"
    val name = when (unit.kind) {
        "chat" -> unit.title?.let { trf("%s: %s", bot, it) } ?: trf("%s: a chat", bot)
        "cron" -> trf("Scheduled job %s", unit.title ?: "?")
        else -> tr("A background task")
    }
    val minutes = ((now - (unit.startedAt ?: return name)) / 60_000.0).roundToLong().coerceAtLeast(1)
    val span = listOfNotNull(
        (minutes / 60).takeIf { it > 0 }?.let { countedUnit(it, "hour") }, (minutes % 60).takeIf { it > 0 }?.let { countedUnit(it, "minute") },
    ).joinToString(" ")
    return trf("%s, running %s", name, span)
}

@Composable
private fun UpdateNotices(controller: ConduitPluginController, target: PluginTarget, status: PluginStatus, others: List<CombinedDashboard>) {
    val channel = status.shownChannel
    InfoSection(tr("Update notices")) {
        SettingsPickerRow(tr("Ask to update for"), channel.title, PluginNoticeChannel.entries.map { it.title }) { picked ->
            controller.setChannel(PluginNoticeChannel.entries[picked], listOf(target) + others.map { PluginTarget(it.id, it.link) })
        }
        Footnote(
            when {
                status.isManaged -> tr("This dashboard's host keeps the plugin up to date, so Conduit doesn't ask to update it here. This choice is for your other dashboards.")
                channel == PluginNoticeChannel.Never -> tr("Conduit doesn't ask you to update, even for security fixes. An update you start still asks for its restart.")
                status.heldVersion != null -> tr("Conduit asks you to update only to the stable plugin version.")
                channel == PluginNoticeChannel.EveryVersion -> tr("Conduit asks you to update whenever a new plugin version is out.")
                else -> tr("Conduit asks you to update only when a plugin version is marked stable, or this app needs a newer one. You can still update here any time.")
            },
        )
        when (val host = status.caps.hostChannel) {
            is PluginHostChannel.Stable -> Footnote(trf("On this dashboard, Hermes' own nightly plugin update stops at %s until you update Conduit.", host.version))
            PluginHostChannel.Latest -> Footnote(tr("On this dashboard, Hermes' own nightly plugin update brings the newest version."))
            else -> if (!status.isManaged) {
                Footnote(tr("This choice is only about Conduit's notices. Hermes may also update its plugins by itself, to the newest version. To turn that off, run hermes plugins auto-update off on the dashboard's host."))
            }
        }
    }
}

/** Every other combined dashboard's plugin, updated here without switching (iOS `OtherDashboardsPluginSection`). */
@Composable
private fun OtherDashboards(controller: ConduitPluginController, target: PluginTarget, shown: ShownPlugin, others: List<CombinedDashboard>) {
    val targets = others.map { remember(it.id, it.link) { PluginTarget(it.id, it.link) } }
    val plugins = targets.map { shownPlugin(controller, it) }
    fun due(plugin: ShownPlugin, at: PluginTarget) =
        plugin.offersAction && plugin.status.isReported && !plugin.status.predatesOneTapUpdate && controller.blocker(at) == null
    val allDue = (listOf(target to shown) + targets.zip(plugins)).filter { (at, plugin) -> due(plugin, at) }
    var confirmingAll by remember { mutableStateOf(false) }
    InfoSection(tr("Other dashboards")) {
        Footnote(tr("Your combined dashboards, each with its own copy of the plugin. Update them here without switching."))
        others.forEachIndexed { index, dashboard ->
            val plugin = plugins[index]
            val status = plugin.status
            val connection = dashboard.kept?.status?.collectAsStateWithLifecycle()?.value ?: KeptStatus.Live
            LaunchedEffect(dashboard.id, connection) {
                if (connection == KeptStatus.Live && !plugin.inProgress) controller.refresh(targets[index])
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MetricRow(
                    dashboard.mark.name, status.runningVersion ?: "—",
                    valueColor = if (status.needsUpdateOrRestart) ConduitColors.Attention else ConduitColors.TextPrimary,
                )
                Footnote(
                    when {
                        connection != KeptStatus.Live -> connection.label
                        status.isReported && !status.predatesOneTapUpdate ->
                            if (status.needsUpdateOrRestart || status.isManaged) pluginStatusText(status, plugin.update, checking = false, connected = true) else tr("Up to date")
                        status.managedBy != null -> PluginUpdater.managedText(status.managedBy)
                        status.isReported || status.isMissing -> tr("Missing or out of date on this host. Open this dashboard to install it.")
                        plugin.entry.checking -> tr("Checking this dashboard's notifier…")
                        else -> tr("Couldn't reach this dashboard's notifier.")
                    },
                )
                if (connection == KeptStatus.Live) {
                    DegradedLines(status)
                    if (status.isReported && !status.predatesOneTapUpdate) PluginAction(controller, targets[index], plugin)
                }
                PluginOutcome(controller, targets[index], plugin)
            }
        }
        if (allDue.size > 1) ActionButton(trf("Update All (%s)", allDue.size), ConduitColors.Accent) { confirmingAll = true }
    }
    if (confirmingAll) {
        ConfirmationDialog(
            title = tr("Update the plugin on every dashboard that needs it?"),
            message = if (allDue.all { it.second.status.caps.reports(PluginUpdater.SELF_UPDATE) }) {
                tr("Each host updates its plugin, then restarts its gateway and dashboard once running chats finish. You'll get a notification as each one is done.")
            } else {
                updatesFromHere()
            },
            confirmLabel = tr("Update All"),
            onConfirm = { confirmingAll = false; allDue.forEach { controller.update(it.first) } },
            onDismiss = { confirmingAll = false },
        )
    }
}

/**
 * The notice on Chats while a plugin update is offered, runs or has ended (iOS `NotifierPluginUpdateBanner`),
 * or null while there is nothing to say.
 */
@Composable
internal fun conduitPluginNotice(
    controller: ConduitPluginController,
    target: PluginTarget,
    connected: Boolean,
    onOpen: () -> Unit,
): (@Composable () -> Unit)? {
    val shown = shownPlugin(controller, target)
    val dismissed by controller.dismissed.collectAsStateWithLifecycle()
    CheckPlugin(controller, target, shown, connected)
    val shows = remember(shown, dismissed) { controller.showsNotice(target.id, shown.status) }
    return if (shows) ({ PluginNotice(controller, target, shown, onOpen) }) else null
}

@Composable
private fun PluginNotice(controller: ConduitPluginController, target: PluginTarget, shown: ShownPlugin, onOpen: () -> Unit) {
    val status = shown.status
    val published by controller.published.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { controller.refreshPublished(withChangelog = true) }
    ConduitChatCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (shown.update == PluginUpdateState.Idle) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Rounded.Extension, contentDescription = null, tint = ConduitColors.AuraText, modifier = Modifier.size(20.dp))
                    Column(Modifier.weight(1f).clickable(onClick = onOpen).padding(vertical = 6.dp)) {
                        Text(
                            when {
                                status.offersInstall ->
                                    if (status.hostCopy == PluginHostCopy.Missing) trf("%s · Not installed", tr("Conduit plugin"))
                                    else trf("%s · Not installed or out of date", tr("Conduit plugin"))
                                status.updateAvailable -> trf("Conduit plugin %s is available", status.offeredVersion)
                                else -> trf("%s · Restart to finish updating", tr("Conduit plugin"))
                            },
                            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = ConduitColors.TextPrimary,
                        )
                        if (status.updateAvailable) published.changelog?.let { log ->
                            val changes = remember(log, status) { log.changes(status.runningVersion ?: status.caps.version, status.offeredVersion) }
                            releaseSummary(log, status.offeredVersion, changes)?.let { Footnote(it.first) }
                        }
                    }
                    IconButton(onClick = { controller.dismissNotice(target.id, status) }) {
                        Icon(Icons.Rounded.Close, contentDescription = tr("Dismiss"), tint = ConduitColors.TextSecondary)
                    }
                }
                Column(Modifier.padding(end = 10.dp)) { PluginAction(controller, target, shown) }
            } else {
                Column(Modifier.clickable(onClick = onOpen).padding(top = 10.dp, end = 4.dp)) { PluginOutcome(controller, target, shown) }
            }
        }
    }
}
