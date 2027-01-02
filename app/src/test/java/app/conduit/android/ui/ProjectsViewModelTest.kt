package app.conduit.android.ui

import app.conduit.android.data.InMemoryCredentialStore
import app.conduit.android.proto.ProjectSummary
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Projects under All, where `default` is the bot in use and `atlas` another with the same project ids. */
@OptIn(ExperimentalCoroutinesApi::class)
class ProjectsViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val answers = mutableMapOf<String?, suspend () -> List<ProjectSummary>>()
    private val fake = FakeConnection().apply { profilesResult = listOf("default", "atlas") }
    private val connection = object : ConduitConnection by fake {
        override suspend fun projects(profile: String?) = answers.getValue(profile)()
    }

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        answers["default"] = { listOf(project("p_1", "Garden", "/a")) }
        answers["atlas"] = { listOf(project("p_1", "Garden", "/b"), project("p_2", "Boat", "/c")) }
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private fun project(id: String, title: String, path: String) = ProjectSummary(id = id, title = title, primaryPath = path)
    private fun viewModel() = ProjectsViewModel(connection, InMemoryCredentialStore(), allBots = { true })
    private val ProjectsViewModel.rows get() = state.value.projects.map { "${it.listedProfile} ${it.title} ${it.primaryPath}" }
    private val everyRow = listOf("default Garden /a", "atlas Garden /b", "atlas Boat /c")

    @Test fun `a bot that fails later keeps what it listed, until it answers again`() = runTest(dispatcher) {
        val vm = viewModel(); advanceUntilIdle()
        assertEquals(everyRow, vm.rows)
        val answer = answers.getValue("atlas")
        answers["atlas"] = { throw IOException("atlas is away") }
        vm.refresh(); advanceUntilIdle()
        assertEquals(everyRow, vm.rows)
        assertEquals("Atlas: atlas is away", vm.state.value.error)
        answers["atlas"] = answer
        vm.refresh(); advanceUntilIdle()
        assertNull(vm.state.value.error)
        assertFalse(vm.state.value.loadFailed)
    }

    @Test fun `a slow bot doesn't hold up the others`() = runTest(dispatcher) {
        val slow = CompletableDeferred<List<ProjectSummary>>()
        answers["atlas"] = { slow.await() }
        val vm = viewModel(); advanceUntilIdle()
        assertEquals(everyRow.take(1), vm.rows)
        assertTrue(vm.state.value.loading)
        slow.complete(emptyList()); advanceUntilIdle()
        assertFalse(vm.state.value.loading)
    }

    @Test fun `renaming, deleting and making reach the bot in use only`() = runTest(dispatcher) {
        val vm = viewModel(); advanceUntilIdle()
        val (own, others) = vm.state.value.projects
        assertFalse(vm.renameProject(others, "Mine")); assertFalse(vm.deleteProject(others))
        assertTrue(fake.renameProjectCalls.isEmpty() && fake.deleteProjectCalls.isEmpty())

        // Hermes says nothing new, so this is what the phone itself changed.
        answers.keys.toList().forEach { answers[it] = { throw IOException("away") } }
        assertTrue(vm.renameProject(own, "Yard")); advanceUntilIdle()
        assertEquals(listOf("default Yard /a") + everyRow.drop(1), vm.rows)
        assertNotNull(vm.creationProblem("Yard", emptyList()))
        assertNull(vm.creationProblem("Boat", listOf("/c")))
        assertTrue(vm.deleteProject(vm.state.value.projects.first())); advanceUntilIdle()
        assertEquals(everyRow.drop(1), vm.rows)
    }
}
