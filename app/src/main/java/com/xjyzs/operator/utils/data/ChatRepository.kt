package com.xjyzs.operator.utils.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.xjyzs.operator.utils.AgentController
import com.xjyzs.operator.utils.execute.ActionFeedback
import com.xjyzs.operator.utils.execute.UiJsExecutor
import com.xjyzs.operator.utils.execute.lastMarker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class BranchInfo(
    val index: Int,
    val count: Int
)

object ChatRepository {
    private const val PREF_NAME = "session_state"
    private const val KEY_LAST_SESSION_ID = "last_session_id"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ready = CompletableDeferred<Unit>()
    private val initMutex = Mutex()
    private val repoMutex = Mutex()
    private lateinit var dao: MessageDao
    private lateinit var tokensDao: SessionTokensDao
    private var pref: SharedPreferences? = null
    private var sessionId = 1L

    private var allSessionMessages: List<ChatMessage> = emptyList()
    private val preferredChild = mutableMapOf<Long, Long>()

    private val _currentSessionId = MutableStateFlow(1L)
    val currentSessionIdState: StateFlow<Long> = _currentSessionId.asStateFlow()

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _branchInfo = MutableStateFlow<Map<Long, BranchInfo>>(emptyMap())
    val branchInfo: StateFlow<Map<Long, BranchInfo>> = _branchInfo.asStateFlow()

    private val _sessionTokens = MutableStateFlow(SessionTokens())
    val sessionTokens: StateFlow<SessionTokens> = _sessionTokens.asStateFlow()

    /** {tool_call_id: 结果} */
    val toolResults: StateFlow<Map<String, String>> = messages
        .map { list -> list.filter { it.role == Role.TOOL && it.toolCallId != null }
            .associate { it.toolCallId!! to it.text } }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    suspend fun init(context: Context) {
        if (ready.isCompleted) return
        initMutex.withLock {
            if (ready.isCompleted) return
            val appContext = context.applicationContext
            pref = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            val db = AppDatabase.get(appContext)
            dao = db.messageDao()
            tokensDao = db.sessionTokensDao()
            dao.fixStreaming()
            val savedSid = pref?.getLong(KEY_LAST_SESSION_ID, -1L) ?: -1L
            val allIds = dao.allSessionIds()
            val maxDbSid = maxOf(dao.maxSessionId() ?: 0L, tokensDao.maxSessionId() ?: 0L)
            val sid = resolveInitialSessionId(savedSid, allIds, maxDbSid)
            repoMutex.withLock {
                loadSessionLocked(sid)
            }
            ready.complete(Unit)
        }
    }

    private suspend fun loadSessionLocked(sid: Long) {
        sessionId = sid
        _currentSessionId.value = sid
        saveSessionId(sid)
        preferredChild.clear()
        _sessionTokens.value = tokensDao.get(sid)?.toModel() ?: SessionTokens()
        allSessionMessages = dao.allInSession(sid).map { it.toModel() }
        val (path, branches) = computeActivePathLocked()
        val window = path.dropWhile { it.role != Role.USER }
        val repaired = repairDanglingLocked(window)
        if (repaired.size != window.size) {
            val (recomputedPath, recomputedBranches) = computeActivePathLocked()
            applyPathLocked(recomputedPath, recomputedBranches)
        } else {
            applyPathLocked(path, branches)
        }
    }

    private fun computeActivePathLocked(): Pair<List<ChatMessage>, Map<Long, BranchInfo>> =
        computeActivePath(allSessionMessages, preferredChild)

    internal fun computeActivePath(
        allMessages: List<ChatMessage>,
        preferredChild: Map<Long, Long>
    ): Pair<List<ChatMessage>, Map<Long, BranchInfo>> {
        if (allMessages.isEmpty()) return emptyList<ChatMessage>() to emptyMap()
        val childrenByParent = allMessages.groupBy { it.parentId }
            .mapValues { (_, list) -> list.sortedBy { it.id } }

        val maxSub = HashMap<Long, Long>(allMessages.size * 2)
        for (m in allMessages) maxSub[m.id] = m.id
        var pass = 0
        var changed = true
        while (changed && pass <= allMessages.size) {
            changed = false
            pass++
            for (m in allMessages.asReversed()) {
                val cur = maxSub[m.id] ?: m.id
                val pCur = maxSub[m.parentId]
                if (pCur == null || cur > pCur) {
                    maxSub[m.parentId] = cur
                    changed = true
                }
            }
        }

        val active = mutableListOf<ChatMessage>()
        val branches = mutableMapOf<Long, BranchInfo>()
        val visited = HashSet<Long>()
        var curParentId = 0L
        while (true) {
            val siblings = childrenByParent[curParentId].orEmpty()
            if (siblings.isEmpty()) break
            val prefId = preferredChild[curParentId]
            val chosen = siblings.find { it.id == prefId }
                ?: siblings.maxBy { maxSub[it.id] ?: it.id }
            if (!visited.add(chosen.id)) break
            active += chosen
            val idx = siblings.indexOfFirst { it.id == chosen.id } + 1
            branches[chosen.id] = BranchInfo(index = idx, count = siblings.size)
            curParentId = chosen.id
        }
        return active to branches
    }

    private fun applyPathLocked(path: List<ChatMessage>, branches: Map<Long, BranchInfo>) {
        // 窗口必须从 USER 开始，否则可能切断 assistant(tool_calls) 与 tool 的配对
        _messages.value = path.dropWhile { it.role != Role.USER }
        _branchInfo.value = branches
    }

    /** 给没有回应的 tool_call 补一条 cancelled，否则下次请求 400 */
    private suspend fun repairDanglingLocked(list: List<ChatMessage>): List<ChatMessage> {
        val i = list.indexOfLast { it.role == Role.ASSISTANT && it.toolCalls.isNotEmpty() }
        if (i < 0) return list
        val answered = list.drop(i + 1).mapNotNull { it.toolCallId }.toSet()
        val missing = list[i].toolCalls.filter { it.id !in answered }
        if (missing.isEmpty()) return list
        var lastId = list.lastOrNull()?.id ?: 0L
        val fixes = missing.map {
            val m = ChatMessage(
                parentId = lastId,
                role = Role.TOOL,
                text = "cancelled",
                toolCallId = it.id
            )
            val saved = m.copy(id = dao.insert(m.toEntity(sessionId)))
            allSessionMessages = allSessionMessages + saved
            preferredChild[lastId] = saved.id
            lastId = saved.id
            saved
        }
        return list + fixes
    }

    suspend fun prepareBranch(parentId: Long) {
        ready.await()
        repoMutex.withLock {
            if (parentId == 0L) {
                preferredChild.remove(0L)
                _messages.value = emptyList()
                _branchInfo.value = emptyMap()
                return
            }
            val byId = allSessionMessages.associateBy { it.id }
            val childrenByParent = allSessionMessages.groupBy { it.parentId }
                .mapValues { (_, list) -> list.sortedBy { it.id } }
            val prefix = mutableListOf<ChatMessage>()
            val visited = HashSet<Long>()
            var curId = parentId
            while (curId != 0L && visited.add(curId)) {
                val node = byId[curId] ?: break
                prefix += node
                curId = node.parentId
            }
            prefix.reverse()
            val branches = mutableMapOf<Long, BranchInfo>()
            for (node in prefix) {
                preferredChild[node.parentId] = node.id
                val siblings = childrenByParent[node.parentId].orEmpty()
                val idx = siblings.indexOfFirst { it.id == node.id } + 1
                if (idx > 0) {
                    branches[node.id] = BranchInfo(index = idx, count = siblings.size)
                }
            }
            preferredChild.remove(parentId)
            applyPathLocked(prefix, branches)
        }
    }

    suspend fun restoreActiveBranch() {
        ready.await()
        repoMutex.withLock {
            val (path, branches) = computeActivePathLocked()
            applyPathLocked(path, branches)
        }
    }

    suspend fun switchBranch(messageId: Long, delta: Int) {
        ready.await()
        repoMutex.withLock {
            val msg = allSessionMessages.find { it.id == messageId } ?: return
            val siblings = allSessionMessages.filter { it.parentId == msg.parentId }.sortedBy { it.id }
            val curIdx = siblings.indexOfFirst { it.id == messageId }
            if (curIdx < 0) return
            val newIdx = curIdx + delta
            if (newIdx !in siblings.indices) return
            preferredChild[msg.parentId] = siblings[newIdx].id
            val (path, branches) = computeActivePathLocked()
            val window = path.dropWhile { it.role != Role.USER }
            val repaired = repairDanglingLocked(window)
            if (repaired.size != window.size) {
                val (recomputedPath, recomputedBranches) = computeActivePathLocked()
                applyPathLocked(recomputedPath, recomputedBranches)
            } else {
                applyPathLocked(path, branches)
            }
        }
    }

    suspend fun append(m: ChatMessage): ChatMessage {
        ready.await()
        return repoMutex.withLock {
            val parentId = _messages.value.lastOrNull()?.id ?: 0L
            val withParent = m.copy(parentId = parentId)
            val saved = withParent.copy(id = dao.insert(withParent.toEntity(sessionId)))
            allSessionMessages = allSessionMessages + saved
            preferredChild[parentId] = saved.id
            val (path, branches) = computeActivePathLocked()
            applyPathLocked(path, branches)
            saved
        }
    }

    /**
     * 更新上下文
     *
     * [persist] 是否存入数据库
     */
    suspend fun update(id: Long, persist: Boolean = false, f: (ChatMessage) -> ChatMessage) {
        repoMutex.withLock {
            var updated: ChatMessage? = null
            val idxAll = allSessionMessages.indexOfLast { it.id == id }
            if (idxAll >= 0) {
                val next = f(allSessionMessages[idxAll])
                updated = next
                allSessionMessages = allSessionMessages.toMutableList().also { it[idxAll] = next }
            }
            val currentList = _messages.value
            val i = currentList.indexOfLast { it.id == id }
            if (i >= 0) {
                val next = updated ?: f(currentList[i]).also { updated = it }
                _messages.value = currentList.toMutableList().also { it[i] = next }
            }
            if (persist) updated?.let { dao.update(it.toEntity(sessionId)) }
        }
    }

    suspend fun removeTrailing(
        restoreSiblingIfEmpty: Boolean = false,
        pred: (ChatMessage) -> Boolean
    ) {
        repoMutex.withLock {
            removeTrailingLocked(restoreSiblingIfEmpty, pred)
        }
    }

    private suspend fun removeTrailingLocked(
        restoreSiblingIfEmpty: Boolean,
        pred: (ChatMessage) -> Boolean
    ) {
        var removedAny = false
        while (true) {
            val last = _messages.value.lastOrNull()?.takeIf(pred) ?: break
            _messages.value = _messages.value.dropLast(1)
            allSessionMessages = allSessionMessages.filterNot { it.id == last.id }
            if (preferredChild[last.parentId] == last.id) {
                preferredChild.remove(last.parentId)
            }
            dao.delete(last.id)
            removedAny = true
        }
        if (removedAny && restoreSiblingIfEmpty) {
            val tipId = _messages.value.lastOrNull()?.id ?: 0L
            if (allSessionMessages.any { it.parentId == tipId }) {
                val (path, branches) = computeActivePathLocked()
                applyPathLocked(path, branches)
            }
        }
    }

    /** 取消/出错后收尾 */
    suspend fun settle(status: Status) {
        repoMutex.withLock {
            val tail = _messages.value.lastOrNull()
            if (tail != null && tail.role == Role.ASSISTANT && tail.status == Status.STREAMING && tail.toolCalls.isNotEmpty()) {
                val cleaned = tail.copy(toolCalls = emptyList())
                val idxAll = allSessionMessages.indexOfLast { it.id == tail.id }
                if (idxAll >= 0) {
                    allSessionMessages = allSessionMessages.toMutableList().also { it[idxAll] = cleaned }
                }
                _messages.value = _messages.value.dropLast(1) + cleaned
                dao.update(cleaned.toEntity(sessionId))
            }
            removeTrailingLocked(restoreSiblingIfEmpty = false) {
                it.role == Role.ASSISTANT && it.text.isBlank() && it.toolCalls.isEmpty()
            }
            val last = _messages.value.lastOrNull()?.takeIf { it.status == Status.STREAMING } ?: return
            val next = last.copy(status = status)
            val idxAll = allSessionMessages.indexOfLast { it.id == last.id }
            if (idxAll >= 0) {
                allSessionMessages = allSessionMessages.toMutableList().also { it[idxAll] = next }
            }
            _messages.value = _messages.value.dropLast(1) + next
            dao.update(next.toEntity(sessionId))
        }
    }

    suspend fun newSession() {
        ready.await()
        repoMutex.withLock {
            sessionId = maxOf(dao.maxSessionId() ?: 0L, tokensDao.maxSessionId() ?: 0L) + 1
            _currentSessionId.value = sessionId
            saveSessionId(sessionId)
            allSessionMessages = emptyList()
            preferredChild.clear()
            _messages.value = emptyList()
            _branchInfo.value = emptyMap()
            _sessionTokens.value = SessionTokens()
            lastMarker = null
            ActionFeedback.reset()
            AgentController.uiTreeTracker.reset()
            UiJsExecutor.reset()
        }
    }

    suspend fun switchSession(sid: Long) {
        ready.await()
        repoMutex.withLock {
            loadSessionLocked(sid)
            lastMarker = null
            ActionFeedback.reset()
            AgentController.uiTreeTracker.reset()
            UiJsExecutor.reset()
        }
    }

    suspend fun deleteSession(sid: Long) {
        ready.await()
        val isCurrent = repoMutex.withLock {
            dao.deleteSession(sid)
            tokensDao.delete(sid)
            sessionId == sid
        }
        if (isCurrent) {
            newSession()
        }
    }

    suspend fun recordSessionTokens(
        targetSessionId: Long,
        completionTokens: Long,
        promptTokens: Long,
        cachedTokens: Long,
        generationDurationNs: Long,
        ttftNs: Long,
        hasTtft: Boolean
    ) {
        ready.await()
        repoMutex.withLock {
            val current = if (targetSessionId == sessionId) {
                _sessionTokens.value
            } else {
                tokensDao.get(targetSessionId)?.toModel() ?: SessionTokens()
            }
            val updated = SessionTokens(
                completionTokens = current.completionTokens + completionTokens,
                promptTokens = current.promptTokens + promptTokens,
                cachedTokens = current.cachedTokens + cachedTokens,
                generationDurationNs = current.generationDurationNs + generationDurationNs,
                ttftTotalNs = current.ttftTotalNs + (if (hasTtft) ttftNs else 0L),
                ttftCount = current.ttftCount + (if (hasTtft) 1L else 0L)
            )
            tokensDao.upsert(updated.toEntity(targetSessionId))
            if (targetSessionId == sessionId) {
                _sessionTokens.value = updated
            }
        }
    }

    suspend fun getAllSessionIds(): List<Long> {
        ready.await()
        val ids = dao.allSessionIds().toMutableList()
        if (sessionId !in ids) {
            ids.add(0, sessionId)
        }
        return ids
    }

    suspend fun getAllSessionFirstUserMessages(): Map<Long, String> {
        ready.await()
        return dao.allSessionFirstUserMessages().associate { it.sessionId to it.text }
    }

    private fun saveSessionId(sid: Long) {
        pref?.edit { putLong(KEY_LAST_SESSION_ID, sid) }
    }

    internal fun resolveInitialSessionId(
        savedSessionId: Long,
        existingSessionIds: Collection<Long>,
        maxDbSessionId: Long
    ): Long = when {
        savedSessionId in existingSessionIds -> savedSessionId
        savedSessionId > 0L && savedSessionId == maxDbSessionId + 1 -> savedSessionId
        else -> if (maxDbSessionId > 0L) maxDbSessionId else 1L
    }
}
