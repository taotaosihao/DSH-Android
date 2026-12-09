package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.jackwener.dsh.core.capability.AgentScreen
import io.github.jackwener.dsh.core.data.Effort
import io.github.jackwener.dsh.core.data.SessionEntity
import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.engine.EngineState
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.session.ApprovalOutcome
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.LoggedEvent
import io.github.jackwener.dsh.core.session.PendingApproval
import io.github.jackwener.dsh.core.session.PendingQuestion
import io.github.jackwener.dsh.core.session.Projector
import io.github.jackwener.dsh.core.session.ResolvedModel
import io.github.jackwener.dsh.core.session.SessionModels
import io.github.jackwener.dsh.core.session.RowStatus
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.core.session.TakeoverAnswer
import io.github.jackwener.dsh.core.session.Trajectory
import io.github.jackwener.dsh.core.session.TurnError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Which representation of the session the top-bar toggle shows. */
enum class SessionView { Chat, Trajectory }

/**
 * One conversation: live state, its projections (conversation + trajectory, both derived from
 * the same event log), and every action the composer slot can take. Shared by the home screen
 * and the quick panel.
 */
@OptIn(ExperimentalCoroutinesApi::class)
open class ConversationController(
    protected val store: SessionStore,
    private val engine: EngineManager,
    private val settingsRepo: SettingsRepository,
    /** Only the home (not the quick panel) can show a remote computer's session. */
    private val remoteHub: io.github.jackwener.dsh.core.remote.RemoteHub? = null,
) : ViewModel() {
    private val sessionId = MutableStateFlow(store.newSessionId())
    val id: String get() = sessionId.value
    val currentId: StateFlow<String> = sessionId

    val engineState: StateFlow<EngineState> = engine.state
    val settings: StateFlow<Settings> = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, Settings())

    /**
     * What this screen shows.
     *
     * A remote conversation (id `remote:<hostId>:<sessionId>`) has no row in the phone's own store:
     * its live state is derived from the Host's `session/follow` stream, and this is the state that
     * flow keeps current — the same shape the local store builds, so every view below is unchanged.
     */
    private val remoteLive = MutableStateFlow<SessionLive?>(null)

    /** Whether this screen is showing a remote computer's conversation (see [live]). */
    val showingRemote = MutableStateFlow(false)

    val live: StateFlow<SessionLive> = sessionId.flatMapLatest { id ->
        val parsed = io.github.jackwener.dsh.core.remote.RemoteSessionId.parse(id)
        if (parsed == null) flow { emitAll(store.state(id)) }
        else flow { emitAll(remoteLive.filterNotNull()) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, SessionLive(sessionId.value))

    /**
     * The conversation's model (#53): its own, or the settings default (a new conversation, rows from
     * before #53); [ResolvedModel.fellBack] when its own is no longer available. The composer's chip
     * shows and changes this, never the default.
     */
    val model: StateFlow<ResolvedModel> = combine(live, settings) { l, st -> SessionModels.resolve(l.model, st) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, SessionModels.resolve(null, Settings()))

    /**
     * A model / effort change of a running conversation reaches its next model request (the engine
     * switches the route between steps); the composer says so while it runs.
     */
    val modelChangePending: StateFlow<Boolean> = live.map { it.running }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val conversation: StateFlow<Conversation> = live
        .distinctUntilChangedBy { Triple(it.sessionId, it.events.size, it.running) }
        .conflate()
        .map { Projector.conversation(it.events, it.running) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, Conversation())

    val view = MutableStateFlow(SessionView.Chat)
    /** Trajectory record to scroll to and inspect (set by a tool row's 查看 pill). */
    val focusRecord = MutableStateFlow<String?>(null)

    val trajectory: StateFlow<Trajectory?> = combine(view, live.distinctUntilChangedBy { Triple(it.sessionId, it.events.size, it.running) }) { v, l -> v to l }
        .conflate()
        .flatMapLatest { (v, l) ->
            if (v != SessionView.Trajectory) flowOf<Trajectory?>(null)
            else flow<Trajectory?> { emit(Projector.trajectory(l.events, store.childEvents(l.sessionId), l.running)) }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        store.setViewing(this, id)
        // The conversation shown here was deleted (here, in the app's drawer while the quick panel shows it, …):
        // a new one, never a message under the deleted id (#57; the engine still has that session).
        viewModelScope.launch { store.deleted.collect { if (it == sessionId.value) newSession() } }
    }

    open fun open(id: String) {
        sessionId.value = id
        view.value = SessionView.Chat
        store.setViewing(this, id)
        val parsed = io.github.jackwener.dsh.core.remote.RemoteSessionId.parse(id)
        showingRemote.value = parsed != null
        if (parsed == null) closeRemote() else connectRemote(parsed)
    }

    open fun newSession() {
        closeRemote()
        showingRemote.value = false
        sessionId.value = store.newSessionId()
        view.value = SessionView.Chat
        store.setViewing(this, sessionId.value)
    }

    // ---- a remote conversation ---------------------------------------------------------------------
    //
    // The Host's log arrives as `session/follow` frames. Each event is folded into the same
    // `SessionLive` the local store builds, so `Projector` and every view work unchanged on a
    // foreign log; the Host's own seqs are dense, so appending in arrival order keeps the log sorted.


    private var remoteJob: Job? = null

    private fun connectRemote(parsed: io.github.jackwener.dsh.core.remote.RemoteSessionId) {
        closeRemote()
        val hub = remoteHub ?: return
        if (hub.linkState(parsed.hostId) is io.github.jackwener.dsh.core.remote.RemoteLink.Connected) followRemote(parsed)
        else viewModelScope.launch {
            // Opened straight from the drawer: connect on the phone's behalf, then stream.
            runCatching { hub.connect(parsed.hostId) }
            followRemote(parsed)
        }
    }

    private fun followRemote(parsed: io.github.jackwener.dsh.core.remote.RemoteSessionId) {
        val client = remoteHub?.clientOrNull(parsed.hostId)
        if (client == null) {
            remoteLive.value = SessionLive(parsed.sessionId)
            return
        }
        remoteLive.value = SessionLive(parsed.sessionId, running = true)
        val seen = HashSet<Long>()
        remoteJob = viewModelScope.launch {
            // A dead tunnel ends the stream; drop the link so the next open re-dials it.
            client.follow(parsed.sessionId) { reason ->
                if (reason != null) remoteHub?.drop(parsed.hostId)
            }.collect { event ->
                // A late frame for a session the user has left (the stream is closing anyway).
                val live = remoteLive.value ?: return@collect
                if (!seen.add(event.seq)) return@collect
                remoteLive.value = live.copy(events = live.events + event)
            }
        }
    }

    /** Drops the remote stream and everything derived from it. */
    private fun closeRemote() {
        remoteJob?.cancel()
        remoteJob = null
        remoteLive.value = null
    }

    /** The session's preset is the store's own; [live] can still be the previous session's right after open/newSession. */
    fun send(text: String, images: List<Pair<String, String>> = emptyList(), now: Boolean = false) = viewModelScope.launch {
        val id = sessionId.value
        val parsed = io.github.jackwener.dsh.core.remote.RemoteSessionId.parse(id)
        val client = parsed?.let { remoteHub?.clientOrNull(it.hostId) }
        if (parsed != null && client != null) {
            if (!client.send(parsed.sessionId, text)) remoteFail("remote.send_failed")
            return@launch
        }
        store.send(id, text, images, now = now)
    }

    /** A remote turn is stopped on the Host (its own cancel), a local one in the store. */
    fun stopRemoteOrLocal() = viewModelScope.launch {
        val parsed = io.github.jackwener.dsh.core.remote.RemoteSessionId.parse(sessionId.value)
        val client = parsed?.let { remoteHub?.clientOrNull(it.hostId) }
        if (parsed != null && client != null) client.cancel(parsed.sessionId) else store.stop()
    }

    /** Marks [live] as failed with the Host's reason (a transport error, an unreachable computer). */
    private fun remoteFail(reason: String) {
        val live = remoteLive.value ?: return
        remoteLive.value = live.copy(running = false).append("app/notice", buildJsonObject {
            put("kind", "remote_stream_end")
            put("message", reason)
        })
    }

    /** Appends a local-only record (an app notice) to the shown log. */
    private fun SessionLive.append(type: String, data: JsonObject): SessionLive =
        copy(events = events + LoggedEvent(-System.currentTimeMillis(), type, System.currentTimeMillis(), data))

    /** The composer took [SessionLive.restoredDraft] (queued messages handed back after a stop or failure). */
    fun consumeRestoredDraft() = store.consumeRestoredDraft(sessionId.value)

    fun stop() = stopRemoteOrLocal()
    fun retry(e: TurnError) = viewModelScope.launch { store.retry(sessionId.value, e) }
    /** 继续 on a turn's end card (work remains). */
    fun continueTask() = viewModelScope.launch { store.continueTask(sessionId.value) }
    fun approve(a: PendingApproval, outcome: ApprovalOutcome) = store.answerApproval(a.requestKey, outcome)
    fun answer(q: PendingQuestion, answers: Map<String, Pair<List<String>, String?>>) = store.answerQuestion(q.requestKey, answers)
    fun skipQuestion(q: PendingQuestion) = store.answerQuestion(q.requestKey, q.questions.associate { it.id to (emptyList<String>() to null) })
    fun answerPermission(requestKey: String, granted: Boolean) = store.answerPermission(requestKey, granted)
    fun answerTakeover(requestKey: String, answer: TakeoverAnswer) = store.answerTakeover(requestKey, answer)
    fun removeQueued(id: String) = store.removeQueued(sessionId.value, id)
    fun sendQueuedNow(id: String) = viewModelScope.launch { store.sendQueuedNow(sessionId.value, id) }
    fun setPreset(p: PermissionPreset) = viewModelScope.launch { store.setPreset(sessionId.value, p) }
    /** Only before the conversation's first message; the store refuses it afterwards. */
    fun setMode(modeId: String) = viewModelScope.launch { store.setMode(sessionId.value, modeId) }
    /** This conversation's model ([provider] "" = DeepSeek); the default (设置 → 模型服务) stays as it is. */
    fun setModel(provider: String, m: String) = viewModelScope.launch {
        store.setModel(sessionId.value, SessionModels.pick(model.value.selection, provider, m, settings.value))
    }
    /** This conversation's DeepSeek 推理等级. */
    fun setEffort(e: Effort) = viewModelScope.launch {
        val cur = model.value.selection
        if (cur.isDeepSeek) store.setModel(sessionId.value, cur.copy(effort = e.id))
    }
    /** 推理强度 of this conversation's third-party model ([level] null = its default). */
    fun setReasoning(level: String?) = viewModelScope.launch {
        val cur = model.value.selection
        if (!cur.isDeepSeek) store.setModel(sessionId.value, cur.copy(effort = level))
    }

    /** The screen is in front again: its session counts as seen (unread dot, notification). */
    fun markSeen() = store.setViewing(this, id)

    fun inspect(callId: String) { view.value = SessionView.Trajectory; focusRecord.value = "k$callId" }

    override fun onCleared() { closeRemote(); store.setViewing(this, null) }
}

/**
 * The remote computers' own sessions, for the drawer: one row list per Host, refreshed when a link
 * changes and when the drawer is opened (a pull, not a stream — the conversation itself follows the
 * Host's `session/follow`).
 */
private class RemoteDrawer(private val hub: io.github.jackwener.dsh.core.remote.RemoteHub) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(RemoteDrawerState())
    val state: StateFlow<RemoteDrawerState> = _state.asStateFlow()

    private val refresh = MutableStateFlow(0)

    init {
        // The Host list plus what each link is doing; a link change refreshes its sessions too.
        scope.launch {
            combine(hub.links, refresh) { links, _ -> links }.collect { links ->
                _state.value = _state.value.copy(
                    hosts = hub.hosts(),
                    states = links,
                )
                load()
            }
        }
    }

    /** Re-reads every connected Host's sessions (called when the drawer opens). */
    fun reload() {
        refresh.value++
    }

    private fun load() {
        scope.launch {
            val hosts = hub.hosts()
            val lists = hosts.associate { host ->
                host.id to runCatching { hub.sessions(host.id) }.getOrDefault(emptyList())
            }
            _state.value = _state.value.copy(hosts = hosts, sessions = lists, states = hub.links.value)
        }
    }
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    store: SessionStore,
    engine: EngineManager,
    settings: SettingsRepository,
    private val agentScreen: AgentScreen,
    private val remoteHub: io.github.jackwener.dsh.core.remote.RemoteHub,
) : ConversationController(store, engine, settings, remoteHub) {
    /** The remote computers' sessions (the drawer's Host rows). */
    private val remoteDrawer = RemoteDrawer(remoteHub)
    val remoteDrawerState: StateFlow<RemoteDrawerState> = remoteDrawer.state

    /** The drawer opened: re-pull the Hosts' lists (a computer may have run a turn meanwhile). */
    fun reloadRemote() = remoteDrawer.reload()

    /** 重命名 on a remote row: the Host owns the title, the phone keeps no copy. */
    fun renameRemote(id: String, title: String) = viewModelScope.launch { remoteHub.renameSession(id, title) }

    /** A new conversation on [hostId], opened as a remote session (null when it is not connected). */
    fun newRemoteSession(hostId: String) = viewModelScope.launch {
        val id = remoteHub.newSession(hostId) ?: return@launch
        open(id)
    }

    /** The open conversation's agent display (live preview), or null; a remote Host's screen is not streamed. */
    val agentDisplay: StateFlow<Int?> = combine(currentId, agentScreen.displays) { id, m -> if (showingRemote.value) null else m[id] }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** One preview frame of the agent screen, [maxWidth] px wide; null when there is none. */
    suspend fun agentFrame(displayId: Int, maxWidth: Int): ImageBitmap? = agentScreen.frame(displayId, maxWidth)?.let { jpeg ->
        withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.asImageBitmap() }
    }

    /** 我来接管: the agent screen's app moves to the user's screen; the agent stops acting there until the user writes. */
    fun takeOverAgentScreen(onDone: (Boolean) -> Unit) = viewModelScope.launch { onDone(agentScreen.handToUser(id, byUser = true) != null) }

    val sessions: StateFlow<List<SessionEntity>> = store.conversations.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val rowStatus: StateFlow<Map<String, RowStatus>> = store.status

    /** Text to drop into the composer (e.g. "新建" on the automation screen). */
    val prefill = MutableStateFlow<String?>(null)

    fun newSession(prefillText: String?) { newSession(); prefill.value = prefillText }

    fun rename(id: String, title: String) = viewModelScope.launch { store.rename(id, title) }
    fun pin(id: String, pinned: Boolean) = viewModelScope.launch { store.setPinned(id, pinned) }
    fun mute(id: String, muted: Boolean) = viewModelScope.launch { store.setMuted(id, muted) }
    fun archive(id: String, archived: Boolean) = viewModelScope.launch {
        store.setArchived(id, archived)
        if (archived && id == this@HomeViewModel.id) newSession()
    }
    fun delete(id: String) = viewModelScope.launch {
        store.delete(id)
        if (id == this@HomeViewModel.id) newSession()
    }
}

@HiltViewModel
class QuickViewModel @Inject constructor(
    store: SessionStore,
    engine: EngineManager,
    settings: SettingsRepository,
    @ApplicationContext val context: Context,
) : ConversationController(store, engine, settings)
