package app.conduit.android.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.conduit.android.data.BotLiveStatus
import app.conduit.android.data.BotWorkStore
import app.conduit.android.data.CombinedDashboard
import app.conduit.android.data.DashboardMark
import app.conduit.android.data.MessageHit
import app.conduit.android.data.PulseFeedPage
import app.conduit.android.data.SessionManagement
import app.conduit.android.data.SessionSource
import app.conduit.android.data.SessionsFilter
import app.conduit.android.data.chatSource
import app.conduit.android.data.tr
import app.conduit.android.data.trf
import app.conduit.android.net.SocketState
import app.conduit.android.net.dashboardErrorMessage
import app.conduit.android.proto.SessionSummary
import app.conduit.android.proto.StreamEvent
import app.conduit.android.ui.theme.ConduitEmptyState
import app.conduit.android.ui.theme.ConduitSectionHeader
import app.conduit.android.ui.theme.conduitSoftEdgeFade
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** One chat in Chats > All: the dashboard it lives on, its profile there, and its marks. */
data class CombinedChat(
    val mark: DashboardMark,
    val profile: String,
    val session: SessionSummary,
    val done: Boolean = false,
) {
    val key: String get() = "${mark.dashboardId}|$profile|${session.id}"
}

internal fun liveKey(dashboardId: String, profile: String) = "$dashboardId|$profile"

/** A chat in All found by what was said in it. */
data class CombinedHit(val chat: CombinedChat, val hit: MessageHit)

data class CombinedChatsState(
    val chats: List<CombinedChat> = emptyList(),
    /** Chats already in [chats] for another dashboard: one Hermes saved twice, or a copy of one. */
    val copies: List<CombinedChat> = emptyList(),
    val refreshing: Boolean = false,
    /** False until one dashboard has answered. */
    val loaded: Boolean = false,
    val error: String? = null,
    /** What each dashboard's profiles run and wait on now, by [liveKey]. */
    val live: Map<String, List<BotLiveStatus.Row>> = emptyMap(),
    /** How many dashboards are being read. */
    val reading: Int = 0,
) {
    /** "working", "waiting" or null for a chat at rest. */
    internal fun liveStatusOf(chat: CombinedChat): String? =
        live[liveKey(chat.mark.dashboardId, chat.profile)]
            ?.filter { row -> row.ids.any(chat.session.pinIds::contains) }
            ?.map { it.status }
            ?.let { found -> listOf("waiting", "working").firstOrNull(found::contains) }

    /** The sources the filter menu offers in All. */
    val listedSources: Set<SessionSource> get() = chats.mapTo(HashSet()) { it.session.chatSource }

    /**
     * The chats a filter and search leave: each once, or all of [dashboardId]'s when one is picked. Chosen [sources]
     * list their chats alone; else each chat follows what Show in Chats leaves out on its own dashboard and profile
     * ([hiddenOf]), except a pinned one or one searched for (iOS `chatListHides`).
     */
    internal fun shown(
        filter: SessionsFilter,
        local: LocalChatFilter,
        query: String,
        dashboardId: String? = null,
        sources: Set<SessionSource> = emptySet(),
        hiddenOf: (CombinedChat) -> Set<SessionSource> = { emptySet() },
    ): List<CombinedChat> = when (dashboardId) {
        null -> chats
        else -> (chats + copies).filter { it.mark.dashboardId == dashboardId }.sortedByDescending { it.session.updatedAt ?: 0.0 }
    }.filter { chat ->
        val session = chat.session
        val progressOk = when (filter) {
            SessionsFilter.All -> true
            SessionsFilter.InProgress -> !chat.done
            SessionsFilter.Done -> chat.done
            // Scheduled runs are listed per profile; picking the filter leaves All.
            SessionsFilter.Scheduled -> false
        }
        val localOk = when (local) {
            LocalChatFilter.None -> true
            LocalChatFilter.Pinned -> session.pinned
            LocalChatFilter.Unread -> session.unread == true
        }
        val sourceOk = if (sources.isNotEmpty()) session.chatSource in sources
        else session.pinned || query.isNotBlank() || session.chatSource !in hiddenOf(chat)
        progressOk && localOk && sourceOk && (
            query.isBlank() || listOf(session.title, session.preview.orEmpty(), chat.profile, chat.mark.name)
                .any { it.contains(query, ignoreCase = true) }
            )
    }
}

/**
 * Chats > All (iOS stage 4b): every profile's newest chats on the dashboard on screen, or on every
 * combined one, in one list. Each profile shows as it answers, so one that is slow or down keeps what it
 * showed and holds nothing up, and a change goes to the chat's own dashboard and profile.
 */
@OptIn(FlowPreview::class)
class CombinedChatsViewModel(
    private val group: StateFlow<List<CombinedDashboard>>,
    /** A dashboard's bots' work: its unlisted workstream chats belong to the Work panel. */
    private val workOf: (CombinedDashboard) -> BotWorkStore? = { it.kept?.botWork },
    /** A chat was marked Done, or archived or deleted ([gone]). */
    private val onCleared: (member: CombinedDashboard, chat: CombinedChat, gone: Boolean) -> Unit = { _, _, _ -> },
    /** A chat was deleted for good; an archived one keeps its category. */
    private val onDeleted: (CombinedChat) -> Unit = {},
    /** The lists this phone saved of a dashboard's profiles, shown until it answers. */
    private val savedOf: suspend (CombinedDashboard) -> Map<String, List<SessionSummary>> = { emptyMap() },
) : ViewModel() {
    private val _state = MutableStateFlow(CombinedChatsState())
    val state: StateFlow<CombinedChatsState> = _state.asStateFlow()

    /** What a dashboard last answered, by profile; a read that fails leaves it. */
    private class Answers {
        val chats = LinkedHashMap<String, List<SessionSummary>>()
        val done = HashMap<String, Set<String>>()
        var pulse: PulseFeedPage? = null

        var reads = 0
        /** The last read whose chats are all in: an earlier one still on its way is out of date. */
        var finished = 0
        /** Raised when a change is through: a read begun before may not show it. */
        var changes = 0
    }

    private val answers = LinkedHashMap<String, Answers>()

    /** A change on its way to Hermes, shown over whatever is read meanwhile; null drops the row. */
    private class Edit(val key: String, val show: (CombinedChat) -> CombinedChat?)

    private val edits = mutableListOf<Edit>()

    init {
        viewModelScope.launch {
            group.collectLatest { members ->
                answers.keys.retainAll(members.mapTo(HashSet()) { it.id })
                publish()
                coroutineScope {
                    for (member in members) {
                        launch { showSaved(member) }
                        launch { read(member) }
                        launch { member.link.reconnected.collect { read(member) } }
                        launch {
                            member.link.events.filterIsInstance<StreamEvent.SessionsChanged>()
                                .debounce(CHANGE_DEBOUNCE_MS)
                                .collect { read(member) }
                        }
                        // A workstream found later takes its chat out of the list, as in the ordinary one.
                        workOf(member)?.let { work ->
                            launch { work.state.map { it.workstreamsGeneration }.distinctUntilChanged().collect { publish() } }
                        }
                    }
                }
            }
        }
    }

    /** The profiles of the dashboard on screen with a listed chat not read yet (iOS `profilesWithUnread`). */
    internal fun unreadProfilesHere(chats: List<CombinedChat>): Set<String> {
        val here = group.value.firstOrNull { it.kept == null }?.id
        return chats.filter { it.mark.dashboardId == here && it.session.unread == true }.mapTo(HashSet()) { it.profile }
    }

    fun refresh() {
        viewModelScope.launch {
            _state.update { it.copy(refreshing = true) }
            try {
                coroutineScope { group.value.forEach { launch { read(it) } } }
            } finally {
                _state.update { it.copy(refreshing = false) }
            }
        }
    }

    /** Keeps what runs and waits up to date for as long as the list shows (iOS `runChatListPolling`). */
    suspend fun watchLive() {
        while (true) {
            val last = _state.value.live
            val live = coroutineScope {
                group.value.filter { it.link.state.value == SocketState.Open }.flatMap { member ->
                    answers[member.id]?.chats?.keys.orEmpty().toList().map { profile ->
                        async {
                            val key = liveKey(member.id, profile)
                            // One that fails keeps what it last said.
                            key to (attempt { member.link.activeSessions(profile) }?.let(BotLiveStatus::rows) ?: last[key].orEmpty())
                        }
                    }
                }.map { it.await() }.toMap()
            }
            _state.update { it.copy(live = live) }
            delay(LIVE_EVERY_MS)
        }
    }

    private suspend fun showSaved(member: CombinedDashboard) {
        if (answers[member.id] != null) return
        val saved = savedOf(member).filterValues { it.isNotEmpty() }
        val known = answers.getOrPut(member.id, ::Answers)
        // Answered meanwhile: what it lists is newer, and a profile it left out is gone.
        if (saved.isEmpty() || known.finished > 0) return
        for ((profile, rows) in saved) {
            known.chats.getOrPut(profile) {
                rows.filterNot(SessionManagement::isCron).sortedByDescending { it.updatedAt ?: 0.0 }.take(CHATS_PER_PROFILE)
            }
        }
        publish()
    }

    fun clearError() = _state.update { it.copy(error = null) }

    /** Returns once every profile's chats are in, or given up on. Their marks come when they come. */
    private suspend fun read(member: CombinedDashboard) {
        if (member.link.state.value != SocketState.Open) return
        _state.update { it.copy(reading = it.reading + 1) }
        try {
            readOpen(member)
        } finally {
            _state.update { it.copy(reading = it.reading - 1) }
        }
    }

    private suspend fun readOpen(member: CombinedDashboard) {
        val known = answers.getOrPut(member.id, ::Answers)
        val read = ++known.reads
        val changes = known.changes
        var again = false
        fun keep(store: Answers.() -> Unit) {
            if (answers[member.id] !== known || known.finished > read) return
            if (known.changes != changes) {
                if (!again) viewModelScope.launch { read(member) }
                again = true
                return
            }
            known.store()
            publish()
        }
        val profiles = attempt { member.link.profiles() } ?: return
        viewModelScope.launch {
            launch { attempt { member.link.pulseApi()?.feed(proposals = false, looks = false) }?.let { keep { pulse = it } } }
            for (profile in profiles) launch { attempt { member.link.doneIds(profile) }?.let { keep { done[profile] = it } } }
        }
        coroutineScope {
            for (profile in profiles) launch {
                attempt { member.link.profileChats(profile, CHATS_PER_PROFILE) }?.let { keep { chats[profile] = it } }
            }
        }
        keep {
            chats.keys.retainAll(profiles.toSet())
            finished = read
        }
    }

    /** Newest first; one Hermes saved at two addresses lists a chat once, as the dashboard on screen's. */
    private fun publish() {
        val listed = HashSet<Pair<String, String>>()
        val (chats, copies) = group.value.sortedBy { it.kept != null }.flatMap(::chatsOf)
            .partition { listed.add(it.profile to it.session.id) }
        fun shown(rows: List<CombinedChat>) = rows
            .mapNotNull { row -> edits.filter { it.key == row.key }.fold(row as CombinedChat?) { chat, edit -> chat?.let(edit.show) } }
            .sortedByDescending { it.session.updatedAt ?: 0.0 }
        _state.update { state ->
            state.copy(chats = shown(chats), copies = shown(copies), loaded = chats.isNotEmpty() || answers.values.any { it.finished > 0 })
        }
    }

    private fun chatsOf(member: CombinedDashboard): List<CombinedChat> {
        val known = answers[member.id] ?: return emptyList()
        return known.chats.flatMap { (profile, rows) -> listable(member, profile, rows) }
    }

    private fun listable(member: CombinedDashboard, profile: String, rows: List<SessionSummary>): List<CombinedChat> {
        val known = answers[member.id]
        return SessionManagement.visible(rows, workstreamSessionIds = workOf(member)?.allWorkstreamSessionIds().orEmpty())
            .filterNot { SessionManagement.isPulseHome(it, known?.pulse?.homeChatId, known?.pulse?.profile) }
            .map { CombinedChat(member.mark, profile, it, done = it.id in known?.done?.get(profile).orEmpty()) }
    }

    /** Every profile's chats whose messages hold [words], in profile order so rows never reshuffle (iOS `collect`). */
    fun searchMessages(words: String): Flow<List<CombinedHit>> = channelFlow {
        val flow = this
        val searches = group.value.map { member ->
            async {
                val gate = Semaphore(SEARCHES_AT_ONCE)
                attempt { member.link.profiles() }.orEmpty().map { profile ->
                    // Not this member's own child: its list of searches is needed before they answer.
                    flow.async {
                        val hits = gate.withPermit { attempt { member.link.searchMessages(words, profile) } }.orEmpty()
                        val chats = listable(member, profile, hits.map { it.session }).associateBy { it.session.id }
                        hits.mapNotNull { hit -> chats[hit.session.id]?.let { CombinedHit(it, hit) } }
                    }
                }
            }
        }
        var found = emptyList<CombinedHit>()
        for (search in searches.flatMap { it.await() }) {
            found = found + search.await()
            send(found)
        }
    }

    fun setPinned(chat: CombinedChat, pinned: Boolean) =
        change(chat, { it.copy(session = it.session.copy(pinned = pinned)) }) {
            setPinnedFromChat(chat.session.id, pinned, chat.profile)
        }

    fun setUnread(chat: CombinedChat, unread: Boolean) =
        change(chat, { it.copy(session = it.session.copy(unread = unread)) }) { setUnread(chat.session.id, unread, chat.profile) }

    fun setDone(chat: CombinedChat, done: Boolean) =
        change(chat, { it.copy(done = done) }, clears = done) { setDone(listOf(chat.session.id), done, chat.profile) }

    fun rename(chat: CombinedChat, title: String) {
        val name = SessionManagement.normalizedTitle(title, chat.session.title) ?: return
        change(chat, { it.copy(session = it.session.copy(title = name)) }) {
            renameProfileChat(chat.session.id, name, chat.profile)
        }
    }

    fun archive(chat: CombinedChat) = change(chat, { null }, clears = true) {
        setArchived(chat.session.id, archived = true, profile = chat.profile)
        // Its pin goes too; a refusal here doesn't undo the archive.
        if (chat.session.pinned) attempt { setPinned(chat.session.id, pinned = false, profile = chat.profile) }
    }

    fun delete(chat: CombinedChat) = change(chat, { null }, clears = true) {
        deleteSession(chat.session.id, chat.profile)
        onDeleted(chat)
    }

    /** Shows [show] at once, then writes it there; a refused write puts the row back, says why and reads again. */
    private fun change(
        chat: CombinedChat,
        show: (CombinedChat) -> CombinedChat?,
        clears: Boolean = false,
        write: suspend ConduitConnection.() -> Unit,
    ) {
        val member = group.value.firstOrNull { it.id == chat.mark.dashboardId } ?: return
        val edit = Edit(chat.key, show)
        edits += edit
        publish()
        viewModelScope.launch {
            try {
                withTimeout(ANSWER_LIMIT_MS) { member.link.write() }
                answers[member.id]?.land(chat, show)
                edits -= edit
                if (clears) onCleared(member, chat, show(chat) == null)
            } catch (e: Exception) {
                if (isCancellation(e)) throw e
                edits -= edit
                publish()
                val name = member.mark.name
                _state.update { it.copy(error = (if (name.isEmpty()) "" else "$name: ") + dashboardErrorMessage(e)) }
                read(member)
            }
        }
    }

    private fun Answers.land(chat: CombinedChat, show: (CombinedChat) -> CombinedChat?) {
        val id = chat.session.id
        val marks = done[chat.profile].orEmpty()
        changes++
        chats[chat.profile] = chats[chat.profile].orEmpty().mapNotNull { row ->
            if (row.id != id) return@mapNotNull row
            val changed = show(chat.copy(session = row, done = id in marks))
            done[chat.profile] = if (changed?.done == true) marks + id else marks - id
            changed?.session
        }
    }

    private suspend fun <T> attempt(read: suspend () -> T): T? = try {
        withTimeoutOrNull(ANSWER_LIMIT_MS) { read() }
    } catch (e: Exception) {
        if (isCancellation(e)) throw e
        null
    }

    private fun isCancellation(e: Exception) = e is CancellationException && e !is TimeoutCancellationException

    private companion object {
        /** iOS reads the 50 newest of every profile (#2637). */
        const val CHATS_PER_PROFILE = 50
        const val CHANGE_DEBOUNCE_MS = 2_000L
        const val LIVE_EVERY_MS = 10_000L
        /** A full-text search costs the host more than a listing. */
        const val SEARCHES_AT_ONCE = 4
        /** The shared client waits without end for an answer; this list doesn't. */
        const val ANSWER_LIMIT_MS = 30_000L
    }
}

/** The list of Chats > All: Pinned, then the rest by day, each row on its own dashboard. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CombinedChatList(
    chats: List<CombinedChat>,
    state: CombinedChatsState,
    bottomPadding: Dp,
    onRefresh: () -> Unit,
    /** The closed sections, or null while a search or status filter keeps every one open (iOS `sectionsCollapsible`). */
    collapsed: Set<String>?,
    onToggleSection: (String) -> Unit,
    found: MessagesFound<CombinedHit> = MessagesFound(),
    foundRow: @Composable (CombinedHit) -> Unit = {},
    row: @Composable (CombinedChat) -> Unit,
) {
    val list = rememberLazyListState()
    // At the top, a section that comes in above the first one, such as Pinned, shows instead of staying out of sight.
    DisposableEffect(chats) {
        if (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0) list.requestScrollToItem(0)
        onDispose {}
    }
    PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize().conduitSoftEdgeFade(top = 10.dp, bottom = 20.dp),
            contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding),
        ) {
            if (chats.isEmpty() && found.hits.isEmpty() && !found.searching) {
                item(key = "empty") {
                    ConduitEmptyState(
                        icon = Icons.Rounded.Forum,
                        title = if (state.loaded) tr("No matching chats") else tr("Updating…"),
                        description = "",
                    )
                }
            }
            fun section(key: String, title: String, rows: List<CombinedChat>) {
                val closed = collapsed?.contains(key)
                item(key = "section-$key") {
                    ConduitSectionHeader(
                        title = title,
                        count = rows.size,
                        collapsed = closed,
                        onToggleCollapse = if (closed == null) null else ({ onToggleSection(key) }),
                    )
                }
                if (closed != true) items(rows, key = { it.key }) { row(it) }
            }
            val (pinned, rest) = chats.partition { it.session.pinned }
            if (pinned.isNotEmpty()) section("pinned", tr("Pinned"), pinned)
            rest.groupBy { chat -> daySectionKey(chat.session.updatedAt ?: 0.0, System.currentTimeMillis()) }
                .forEach { (day, dayChats) -> section(day, daySectionTitle(day), dayChats) }
            messagesFound(found.hits, found.searching, key = { it.chat.key }, row = foundRow)
        }
    }
}
