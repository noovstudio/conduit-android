package app.conduit.android.data

import app.conduit.android.proto.ProjectProfileLanes
import app.conduit.android.proto.ProjectSessionDetail
import app.conduit.android.proto.ProjectSessionLane
import app.conduit.android.proto.ProjectSummary
import app.conduit.android.proto.SessionSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Plan 2 task 2.7 slice B: a project's page gathers every profile's chats in
 * the same folder, as iOS `ProjectAcrossProfiles` (`Models/ProjectAcrossProfiles.swift:21-132`).
 */
class ProjectAcrossProfilesTest {

    private fun row(id: String, at: Double?, profile: String? = null, unread: Boolean? = null) =
        SessionSummary(
            id = id,
            title = id,
            preview = null,
            updatedAt = at,
            profile = profile,
            archived = false,
            unread = unread,
        )

    private fun project(
        id: String,
        path: String? = null,
        home: Boolean = false,
        profile: String? = null,
        unread: Boolean? = null,
    ) = ProjectSummary(
        id = id,
        title = id,
        primaryPath = path,
        isHome = home,
        listedProfile = profile,
        previewSessions = listOf(row("chat-$id", 1.0, profile, unread)),
    )

    @Test
    fun `folder keys ignore whitespace and trailing separators`() {
        assertEquals("/src/app", ProjectAcrossProfiles.folderKey(" /src/app/// "))
        assertEquals("/src/app", ProjectAcrossProfiles.folderKey("/src/app\\"))
        assertNull(ProjectAcrossProfiles.folderKey("   "))
        assertNull(ProjectAcrossProfiles.folderKey(null))
    }

    @Test
    fun `the same folder is the same project in another profile`() {
        val mine = project("p_1", "/src/app")
        val other = project("p_9", "/src/app/")
        assertEquals("p_9", ProjectAcrossProfiles.match(mine, listOf(project("p_2", "/other"), other))!!.id)
        assertEquals(
            "h2",
            ProjectAcrossProfiles.match(project("h1", home = true), listOf(project("x", "/a"), project("h2", home = true)))!!.id,
        )
        assertNull(ProjectAcrossProfiles.match(project("p_1", null), listOf(other)))
    }

    @Test
    fun `lanes on one folder merge and list their chats newest first`() {
        val work = ProjectProfileLanes(
            profile = "work",
            lanes = listOf(
                ProjectSessionLane("a", "master", listOf(row("s1", 10.0), row("s2", 5.0))),
                ProjectSessionLane("b", "voice", listOf(row("s3", 1.0))),
            ),
        )
        val home = ProjectProfileLanes(
            profile = "home",
            lanes = listOf(ProjectSessionLane("a2", "master", listOf(row("s4", 20.0)))),
        )
        val merged = ProjectAcrossProfiles.lanes(listOf(work, home))
        assertEquals(2, merged.size)
        assertEquals(listOf("s4", "s1", "s2"), merged[0].sessions.map { it.id })
        assertEquals(listOf("s3"), merged[1].sessions.map { it.id })
        // One profile's lanes come back untouched.
        assertEquals(work.lanes, ProjectAcrossProfiles.lanes(listOf(work)))
    }

    @Test
    fun `a profile filter shows only that profile's chats`() {
        val work = ProjectProfileLanes("work", listOf(ProjectSessionLane("a", "master", listOf(row("s1", 10.0)))))
        val home = ProjectProfileLanes("home", listOf(ProjectSessionLane("a2", "master", listOf(row("s2", 20.0)))))
        val filtered = ProjectAcrossProfiles.lanes(listOf(work, home), filter = "home")
        assertEquals(listOf("s2"), filtered.flatMap { it.sessions }.map { it.id })
    }

    @Test
    fun `profiles with chats are those whose lanes hold one`() {
        val parts = listOf(
            ProjectProfileLanes("work", listOf(ProjectSessionLane("a", "master", listOf(row("s1", 10.0))))),
            ProjectProfileLanes("home", emptyList()),
        )
        assertEquals(listOf("work"), ProjectAcrossProfiles.profilesWithChats(parts))
    }

    @Test
    fun `a project with an unread chat is reported by its list id`() {
        val projects = listOf(
            project("p_1", "/src/app", profile = "work", unread = true),
            project("p_2", "/src/lib", profile = "work", unread = false),
            project("p_3", "/src/db", profile = "work"),
        )
        val unread = ProjectAcrossProfiles.projectsWithUnread(projects)
        assertEquals(setOf("work\u001Fp_1"), unread)
        assertTrue(unread.contains(projects[0].listId))
    }

    @Test
    fun `a project page with no lanes is empty`() {
        val detail = ProjectSessionDetail(id = "p_1", title = "One", lanes = emptyList())
        assertTrue(detail.lanes.isEmpty())
    }

    @Test
    fun `under All the same folder is one row, and a project without one stays its bot's own`() {
        fun chats(project: ProjectSummary, count: Int, at: Double?) = project.copy(sessionCount = count, lastActive = at)
        val rows = ProjectAcrossProfiles.listing(
            listOf(
                "atlas" to listOf(chats(project("home", home = true), 1, 5.0), chats(project("p_1", "/src/app/"), 2, 9.0), project("p_2")),
                "default" to listOf(chats(project("home", home = true), 3, null), chats(project("p_9", "/src/app"), 4, 7.0), project("p_2")),
            ),
            inUse = "Default",
        )
        assertEquals(listOf("home", "p_9", "p_2", "p_2"), rows.map { it.id })
        assertEquals(listOf("default", "default", "default", "atlas"), rows.map { it.listedProfile })
        assertEquals(listOf(listOf("atlas", "default"), listOf("atlas", "default"), listOf("default"), listOf("atlas")), rows.map { it.listedProfiles })
        assertEquals(listOf(4, 6, 0, 0), rows.map { it.sessionCount })
        assertEquals(listOf(5.0, 9.0, null, null), rows.map { it.lastActive })
        assertEquals(4, rows.map { it.listId }.toSet().size)
    }
}
