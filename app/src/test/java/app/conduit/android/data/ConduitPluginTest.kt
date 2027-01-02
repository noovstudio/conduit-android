package app.conduit.android.data

import app.conduit.android.data.NotifierPluginCapabilities.State
import app.conduit.android.net.DashboardHttpException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Conduit plugin's page: what it offers, and an update followed through the host's restarts. */
@OptIn(ExperimentalCoroutinesApi::class)
class ConduitPluginTest {
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject
    private fun report(disk: String, runs: String = disk, boot: String = "a", more: String = "") = json(
        """{"ok":true,"version":"$disk","loaded_version":"$runs","boot_id":"$boot","restart_needed":${disk != runs},
           "capabilities":[${(PluginStatus.USED_CAPABILITIES + setOf("self-update", "self-restart", "gateway-work")).joinToString { "\"$it\"" }}]$more}""",
    )
    private fun status(disk: String, runs: String = disk, more: String = "", channel: PluginNoticeChannel = PluginNoticeChannel.StableOnly) =
        PluginStatus(NotifierPluginCapabilities.parse(report(disk, runs, more = more)), latest = "0.350.0", stable = "0.349.2", channel = channel)
    private fun refused(status: Int, detail: String = ""): Nothing = throw DashboardHttpException(status, detail)

    private val steps = mutableListOf<PluginUpdateStep>()
    private val asked = mutableListOf<String>()

    private fun TestScope.updater(onHost: Boolean = true, install: Boolean = false, restartOnly: Boolean = false, held: String? = null, acceptScan: Boolean = false,
                                  answer: (String) -> JsonObject) = PluginUpdater(
        request = { method, path, query, _ ->
            val call = "$method ${path.removePrefix(NotifierPluginCapabilities.CONDUIT_PUSH_PREFIX).removePrefix("/api/")}" + query.joinToString("") { " ${it.first}=${it.second}" }
            asked += call
            answer(call)
        },
        install = install, onHost = onHost, restartOnly = restartOnly, acceptScan = acceptScan, heldVersion = held, now = { currentTime }, progress = { steps += it },
    )

    private fun job(step: String, more: String = "") = json("""{"job":{"id":"1","step":"$step"$more}}""")

    @Test fun `a dashboard that restarts during the update isn't a failure`() = runTest {
        val jobs = ArrayDeque(listOf(
            { job("restarting_gateway", ""","gateway_stage":"waiting"""") }, { job("waiting_for_chats", ""","running_chats":2""") },
            { job("restarting_dashboard") }, { refused(0) }, { refused(502) }, { job("done", ""","loaded_version":"0.350.0"""") },
        ))
        val outcome = updater { if (it.startsWith("POST")) job("downloading") else jobs.removeFirst()() }.run()
        assertEquals(PluginUpdateState.Updated("0.350.0"), outcome)
        assertEquals(
            listOf(PluginUpdateStep.Downloading, PluginUpdateStep.RestartingGateway(draining = true), PluginUpdateStep.WaitingForChats(2), PluginUpdateStep.RestartingDashboard),
            steps.distinct(),
        )
    }

    @Test fun `an update another process already runs says so`() = runTest {
        val said = "The plugin is already being updated by another Hermes process"
        assertEquals(PluginUpdateState.Failed(said), updater { refused(409, said) }.run())
    }

    @Test fun `a lost answer to the start still follows the host`() = runTest {
        var reads = 0
        val outcome = updater { if (it.startsWith("POST")) refused(0) else if (reads++ == 0) job("downloading") else job("done", ""","version":"0.350.0"""") }.run()
        assertEquals(PluginUpdateState.Updated("0.350.0"), outcome)
    }

    @Test fun `the host's refusals become a hold, a restart or a reason`() = runTest {
        suspend fun ends(more: String) = updater { job("failed", more) }.run()
        assertEquals(
            PluginUpdateState.ScanHeld(listOf("high · network · a.py:3: Opens a socket"), 2),
            ends(""","code":"scan_blocked","scan_verdict":"caution","scan_finding_count":2,"scan_findings":[{"severity":"high","category":"network","file":"a.py","line":3,"description":"Opens a socket"}]"""),
        )
        assertEquals(PluginUpdateState.NeedsRestart("Busy"), ends(""","code":"restart_needed","detail":"Busy""""))
        assertEquals(PluginUpdateState.NeedsRestart(null, gatewayRestarted = false), ends(""","code":"restart_needed","restarts_skipped":true"""))
        assertEquals(PluginUpdateState.Failed("No network"), ends(""","detail":"No network""""))
    }

    @Test fun `the choice of version and the accepted scan reach the host`() = runTest {
        updater(held = "0.349.2", acceptScan = true) { job("done") }.run()
        assertEquals(listOf("POST self/update force=true version=0.349.2"), asked)
    }

    @Test fun `a host that never ends is left to its own notification`() = runTest {
        assertEquals(PluginUpdateState.RunningOnHost, updater { job("downloading") }.run())
        assertEquals(900_000L, currentTime)
    }

    @Test fun `an older plugin is updated and restarted from here`() = runTest {
        var restarted = false
        var turns = 2
        val outcome = updater(onHost = false) {
            when {
                it == "GET status" -> json("""{"gateway_running":true,"gateway_state":"running","gateway_pid":${if ("POST gateway/restart" in asked) 2 else 1}}""")
                it.startsWith("GET actions") -> json("""{"running":false,"exit_code":0}""")
                it == "POST self/restart" -> if (turns-- > 0) refused(409, "1 chat turn still running on this dashboard") else { restarted = true; json("{}") }
                it == "GET capabilities" -> if (restarted) report("0.350.0", boot = "b") else report("0.350.0", "0.340.0")
                else -> json("""{"ok":true}""")
            }
        }.run()
        assertEquals(PluginUpdateState.Updated("0.350.0"), outcome)
        assertEquals("POST dashboard/agent-plugins/conduit_push/update", asked.first())
        assertTrue(PluginUpdateStep.WaitingForChats(1) in steps)
    }

    @Test fun `a managed host only restarts`() = runTest {
        updater(restartOnly = true) { if (it == "GET capabilities") report("0.350.0", "0.340.0") else job("done") }.run()
        assertEquals(listOf("GET capabilities", "POST self/update"), asked)
        asked.clear()
        assertEquals(PluginUpdateState.Updated("0.350.0"), updater(restartOnly = true) { report("0.350.0") }.run())
        assertEquals(listOf("GET capabilities"), asked)
    }

    @Test fun `offers the newest version and asks only for a stable one`() {
        val stable = status("0.349.2")
        assertTrue(stable.updateAvailable)
        assertFalse(stable.updateRecommended)
        assertTrue(status("0.349.2", channel = PluginNoticeChannel.EveryVersion).updateRecommended)
        assertTrue(status("0.349.1").updateRecommended)
        assertFalse(status("0.349.1", channel = PluginNoticeChannel.Never).updateRecommended)
        val held = status("0.349.1", more = ""","update_channel":{"channel":"stable","version":"0.349.2"}""")
        assertEquals("0.349.2", held.offeredVersion)
        val managed = status("0.340.0", more = ""","managed":true,"managed_by":"Nix"""")
        assertEquals("Nix", managed.managedBy)
        assertFalse(managed.updateAvailable)
    }

    @Test fun `an update waiting for its restart isn't an update to install`() {
        val waiting = status("0.350.0", runs = "0.349.0")
        assertFalse(waiting.updateAvailable)
        assertTrue(waiting.restartPending)
        assertEquals("0.349.0", waiting.runningVersion)
        assertFalse(waiting.settles(PluginUpdateState.Failed(null)))
        assertTrue(status("0.350.0").settles(PluginUpdateState.Failed(null)))
        assertTrue(status("0.350.0").settles(PluginUpdateState.NeedsRestart(null)))
    }

    @Test fun `tells a missing plugin from one the dashboard doesn't run`() {
        fun copy(row: String) = PluginStatus(NotifierPluginCapabilities(State.PredatesCapabilities), hostCopy = PluginStatus.hostCopy(json("""{"plugins":[$row]}""")))
        assertTrue(copy("").offersInstall)
        val off = copy("""{"name":"conduit_push","version":"0.349.2","runtime_status":"disabled"}""")
        assertTrue(off.isNotServed)
        assertFalse(off.updateAvailable)
        assertNull(PluginStatus.hostCopy(json("{}")))
        assertFalse(PluginStatus().updateAvailable)
    }

    @Test fun `compares versions by their numbers`() {
        assertTrue(PluginStatus.isOlder("0.9.0", "0.10.0"))
        assertFalse(PluginStatus.isOlder("0.10", "0.10.0"))
        assertTrue(PluginStatus.isOlder("dev", "0.1.0"))
    }

    @Test fun `reads what each version brought`() {
        val log = PluginChangelog.parse(
            """
            # Changelog

            ## 0.350.0 (2027-01-02)

            ### New and improved

            - Widgets
              in two lines

            ### Security

            - A hole closed

            ## 0.349.2

            ### Fixes

            - Old news
            """.trimIndent(),
        )!!
        assertEquals(listOf("A hole closed", "Widgets in two lines"), log.changes("0.349.2", "0.350.0").map { it.text })
        assertEquals(3, log.changes(null, "0.350.0").size)
        assertTrue(log.released("0.350.0")!!.contains("2027"))
        assertNull(log.released("0.349.2"))
        assertEquals("0.349.2", PluginChangelog.yamlVersion("stable", "# stable: 1\nstable: 0.349.2\n"))
        assertEquals("1.2", PluginChangelog.yamlVersion("version", "name: x\nversion: \"1.2\" # now\n"))
    }

    @Test fun `reads what the gateway still works on`() {
        val work = GatewayWork.parse(json("""{"units":[{"kind":"chat","bot":"chef","title":"Menu","session_id":"s","elapsed_s":90}],"count":2}"""), now = 100_000)!!
        assertEquals(GatewayWork.Unit("chat", "chef", "Menu", "s", 10_000), work.units.single())
        assertEquals(2, work.count)
        assertNull(GatewayWork.parse(json("{}"), 0))
    }
}
