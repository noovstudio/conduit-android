package app.conduit.android.ui

import app.conduit.android.data.AppStrings
import app.conduit.android.data.GatewayWork
import app.conduit.android.data.NotifierPluginCapabilities
import app.conduit.android.data.NotifierPluginCapabilities.State
import app.conduit.android.data.PluginStatus
import app.conduit.android.data.PluginUpdateState
import app.conduit.android.data.PluginUpdateStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** What the Conduit plugin's page and its line in Settings say. */
class ConduitPluginScreenTest {
    @Before fun setUp() { AppStrings.resolver = null }

    private fun status(disk: String, runs: String = disk) = PluginStatus(
        NotifierPluginCapabilities(State.Reported(disk, emptySet()), loadedVersion = runs, restartNeeded = disk != runs), latest = "0.350.0",
    )

    @Test fun `a restart on the way reads as one, never as a failure`() {
        val old = status("0.349.0")
        fun title(step: PluginUpdateStep) = pluginOutcomeText(PluginUpdateState.Updating(step), old)!!.title
        assertEquals("Restarting the gateway…", title(PluginUpdateStep.RestartingGateway()))
        assertEquals("Letting running tasks finish…", title(PluginUpdateStep.RestartingGateway(draining = true)))
        assertEquals("Waiting for 1 running chat to finish…", title(PluginUpdateStep.WaitingForChats(1)))
        assertEquals("Restarting the dashboard…", title(PluginUpdateStep.RestartingDashboard))
        assertEquals("Reconnecting…", title(PluginUpdateStep.Reconnecting))
        assertEquals("Updating…", pluginSummary(old, PluginUpdateState.Updating(PluginUpdateStep.Reconnecting)))
        assertNull(pluginOutcomeText(PluginUpdateState.Idle, old))
    }

    @Test fun `says what the plugin needs`() {
        fun says(status: PluginStatus, update: PluginUpdateState = PluginUpdateState.Idle) = pluginStatusText(status, update, checking = false, connected = true)
        assertEquals("Version 0.350.0 is available.", says(status("0.349.0")))
        assertEquals("The new plugin is on the host. Hermes needs a restart to use it.", says(status("0.350.0", "0.349.0")))
        assertEquals(
            "The new plugin is on the host, and only the dashboard still runs the old one. Restart the dashboard on the host once.",
            says(status("0.350.0", "0.349.0"), PluginUpdateState.NeedsRestart(null)),
        )
        assertEquals("0.349.0 · Restart to finish updating", pluginSummary(status("0.350.0", "0.349.0"), PluginUpdateState.Idle))
        assertEquals("Connect to this dashboard to check its notifier.", pluginStatusText(PluginStatus(), PluginUpdateState.Idle, checking = true, connected = false))
    }

    @Test fun `names what the restart waits for`() {
        assertEquals("chef: Menu, running 1 hour 5 minutes", gatewayWorkLine(GatewayWork.Unit("chat", "chef", "Menu", "s", 0), 65 * 60_000L))
        assertEquals("A background task, running 1 minute", gatewayWorkLine(GatewayWork.Unit("work", null, null, null, 0), 1_000))
    }
}
