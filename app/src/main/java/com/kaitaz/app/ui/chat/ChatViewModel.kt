package com.kaitaz.app.ui.chat

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kaitaz.app.AppContainer
import com.kaitaz.app.data.db.*
import com.kaitaz.app.data.remote.AppError
import com.kaitaz.app.domain.*
import com.kaitaz.app.engine.ChatEngine
import com.kaitaz.app.engine.StreamState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.Calendar
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class AppToolItem(val name: String, val title: String, val kind: String)

data class ContextStats(
    val systemTokens: Int = 0,
    val notesTokens: Int = 0,
    val summaryTokens: Int = 0,
    val historyTokens: Int = 0,
    val attachmentTokens: Int = 0,
    val summarizedMessageCount: Int = 0,
    val activeMessageCount: Int = 0,
    val totalPromptInput: Long = 0L,
    val totalCachedInput: Long = 0L,
    val estimatedCacheSavingsRp: Long = 0L
) {
    val totalActiveTokens: Int get() = systemTokens + notesTokens + summaryTokens + historyTokens + attachmentTokens
    val cacheHitPercent: Int get() = if (totalPromptInput > 0L) ((totalCachedInput * 100.0) / totalPromptInput).roundToInt().coerceIn(0, 100) else 0
}

data class ChatUiState(
    val conversation: ConversationEntity? = null,
    val messages: List<MessageEntity> = emptyList(),
    val attachments: Map<String, List<AttachmentEntity>> = emptyMap(),
    val notes: List<NoteEntity> = emptyList(),
    val workspaces: List<WorkspaceEntity> = emptyList(),
    val tags: List<TagEntity> = emptyList(),
    val convTags: List<TagEntity> = emptyList(),
    val activeWorkspaceId: String? = null,
    val provider: ProviderEntity? = null,
    val convProviderName: String? = null,
    val providers: List<ProviderEntity> = emptyList(),
    val hasKey: Boolean = true,
    val models: List<ModelEntity> = emptyList(),
    val modelId: String? = null,
    val compareModelId: String? = null,
    val activeMode: String = "text",
    val imageAspect: String = "1:1",
    val reasoningEffort: String = "auto",
    val pending: List<PendingAttachment> = emptyList(),
    val streams: Map<String, StreamState> = emptyMap(),
    val convStatus: String? = null,
    val flash: String? = null,
    val appTools: List<AppToolItem> = emptyList(),
    val toolsOff: Set<String> = emptySet(),
    val confirms: List<ChatEngine.ConfirmRequest> = emptyList(),
    val contextStats: ContextStats = ContextStats(),
    val budget: Int = 24_000,
    val newPrivate: Boolean = false,
    val locked: Boolean = false,
    val attaching: Boolean = false,
    val forkedFromTitle: String? = null,
    val draft: String? = null,
    val limitPrompt: String? = null,
    val pickedImage: String? = null,
    val dismissedImage: String? = null,
    val error: String? = null
) {
    val isStreaming: Boolean get() = streams.isNotEmpty()
    val currentModel: ModelEntity? get() = models.firstOrNull { it.id == modelId }
    val compareModel: ModelEntity? get() = models.firstOrNull { it.id == compareModelId }
    val isPrivate: Boolean get() = conversation?.isPrivate ?: newPrivate
    val appToolsOn: Int get() = appTools.count { it.name !in toolsOff }
    val artifacts: List<ArtifactItem> get() = messages.flatMap { ArtifactJson.decode(it.artifactsJson) }.filter { it.kind != MediaOptions.KIND && it.kind != AgentState.KIND }
    /** Gambar yang akan diedit di mode Gambar: pilihan pengguna, atau gambar terakhir di chat. */
    val editImage: String? get() = if (activeMode != "image" || pending.any { it.kind == "image" }) null else pickedImage ?: artifacts.lastOrNull { it.kind == "image" }?.uriOrContent?.takeIf { it.startsWith("/") && it != dismissedImage }
    val agentMessage: MessageEntity? get() = messages.lastOrNull { it.role == "assistant" }?.takeIf { it.artifactsJson?.contains("\"kind\":\"agent\"") == true }
    val agentLive: AgentState? get() = streams.values.firstNotNullOfOrNull { it.agent }
    val imageSizePixels: String get() = when (imageAspect) { "16:9" -> "1792x1024"; "9:16" -> "1024x1792"; else -> "1024x1024" }
    val providerMismatch: Boolean get() = conversation != null && provider != null && conversation.providerId != provider.id
    val modelContextWindow: Int get() = currentModel?.contextLength?.takeIf { it > 0 } ?: 128_000
    val effectiveContextLimit: Int get() = minOf(budget.coerceAtLeast(4000), modelContextWindow)
    val contextRatio: Float get() = (contextStats.totalActiveTokens.toFloat() / effectiveContextLimit.coerceAtLeast(1)).coerceIn(0f, 1f)
    val statusLine: String? get() = streams.values.firstNotNullOfOrNull { it.status } ?: convStatus ?: flash
}

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(private val c: AppContainer) : ViewModel() {
    private val _ui = MutableStateFlow(ChatUiState(budget = c.settings.state.value.contextBudget, reasoningEffort = c.settings.state.value.reasoningEffort))
    val ui: StateFlow<ChatUiState> = _ui.asStateFlow()
    private val convId = MutableStateFlow<String?>(null)
    private var draftOff: Set<String> = emptySet()
    private var pendingForceText: String? = null

    init {
        viewModelScope.launch { c.providers.all.collect { list -> _ui.update { it.copy(providers = list) } } }
        viewModelScope.launch {
            c.providers.active.collect { p ->
                _ui.update { it.copy(provider = p, hasKey = p?.let { pr -> c.providers.keyFor(pr) != null } ?: false) }
                pickModel()
            }
        }
        viewModelScope.launch {
            c.providers.active.map { it?.id }.distinctUntilChanged().flatMapLatest { id ->
                if (id == null) flowOf(emptyList()) else c.models.observe(id)
            }.collect { list -> _ui.update { it.copy(models = list) }; pickModel() }
        }
        val convFlow = convId.flatMapLatest { id -> if (id == null) flowOf(null) else c.chats.observeConversation(id) }
        viewModelScope.launch {
            convFlow.collect { cv ->
                val provName = cv?.let { c.providers.get(it.providerId)?.name }
                val origin = cv?.forkedFromId?.let { oid -> c.chats.getConversation(oid)?.title ?: "(chat dihapus)" }
                _ui.update {
                    it.copy(
                        conversation = cv,
                        convProviderName = provName,
                        forkedFromTitle = origin,
                        activeMode = cv?.activeMode ?: it.activeMode,
                        reasoningEffort = cv?.reasoningEffort ?: it.reasoningEffort,
                        activeWorkspaceId = cv?.workspaceId ?: it.activeWorkspaceId,
                        locked = cv?.isPrivate == true && !c.vault.isOpen
                    )
                }
                pickModel()
                recomputeContextStats()
            }
        }
        viewModelScope.launch {
            convId.flatMapLatest { id -> if (id == null) flowOf(emptyList()) else c.chats.observeMessages(id) }.collect { msgs ->
                _ui.update { it.copy(messages = msgs) }
                recomputeContextStats()
            }
        }
        viewModelScope.launch {
            convId.flatMapLatest { id -> if (id == null) flowOf(emptyList()) else c.chats.observeAttachments(id) }.collect { atts ->
                _ui.update { it.copy(attachments = atts.groupBy { a -> a.messageId }) }
                recomputeContextStats()
            }
        }
        viewModelScope.launch {
            combine(convId, _ui.map { it.activeWorkspaceId }.distinctUntilChanged()) { cid, wid -> cid to wid }
                .flatMapLatest { (cid, wid) -> c.notes.observeRelevant(cid, wid) }
                .collect { notes -> _ui.update { it.copy(notes = notes) }; recomputeContextStats() }
        }
        viewModelScope.launch { c.workspaces.all.collect { ws -> _ui.update { it.copy(workspaces = ws) } } }
        viewModelScope.launch { c.chats.observeTags().collect { ts -> _ui.update { it.copy(tags = ts) } } }
        viewModelScope.launch {
            convId.flatMapLatest { id -> if (id == null) flowOf(emptyList()) else c.chats.observeTagsFor(id) }
                .collect { ts -> _ui.update { it.copy(convTags = ts) } }
        }
        viewModelScope.launch {
            combine(c.engine.streams, c.engine.convStatus, convId) { s, cs, id ->
                s.filterValues { it.convId == id } to id?.let { cs[it] }
            }.collect { (st, cstat) -> _ui.update { it.copy(streams = st, convStatus = cstat) } }
        }
        viewModelScope.launch {
            combine(c.engine.confirms, convId) { m, id -> m.values.filter { it.convId == id } }.collect { cf -> _ui.update { it.copy(confirms = cf) } }
        }
        viewModelScope.launch {
            combine(combine(c.toolStore.tools, c.workflows.workflows, c.tools.imageModel) { _, _, _ -> }, c.settings.state, c.providers.active, convFlow) { _, s, p, cv -> Triple(s, p, cv) }
                .collect { (s, p, cv) ->
                    val priv = cv?.isPrivate ?: _ui.value.newPrivate
                    val list = runCatching { c.tools.availableFor(priv, p) }.getOrDefault(emptyList()).map { AppToolItem(it.name, it.title, it.kind) }
                    val off = if (cv != null) c.toolStore.disabledFor(cv.id) else draftOff
                    _ui.update { it.copy(appTools = list, toolsOff = off, budget = s.contextBudget) }
                }
        }
    }

    private fun recomputeContextStats() {
        val s = _ui.value
        val cv = s.conversation
        val usable = s.messages.filter { it.role == "user" || (it.role == "assistant" && it.isSelected && it.status != "ERROR") }
        val sumIdx = cv?.summaryUpToMessageId?.let { sid -> usable.indexOfFirst { it.id == sid } } ?: -1
        val hasSummary = !cv?.summary.isNullOrBlank() && sumIdx >= 0
        val activeMsgs = if (hasSummary) usable.drop(sumIdx + 1) else usable
        val activeIds = activeMsgs.map { it.id }.toSet()

        val sysTok = Tokens.estimate(cv?.systemPrompt) + 180
        val notesTok = s.notes.filter { it.pinnedToContext }.take(4).sumOf { Tokens.estimate(it.content.take(4000)) }
        val sumTok = if (hasSummary) Tokens.estimate(cv?.summary) else 0
        val histTok = activeMsgs.sumOf { Tokens.estimate(it.content) }
        val attTok = s.attachments.filterKeys { it in activeIds }.values.flatten().sumOf { it.estTokens.coerceAtLeast(Tokens.estimate(it.extractedText)) }

        val totalIn = s.messages.sumOf { (it.promptTokens ?: 0).toLong() }
        val totalCached = s.messages.sumOf { (it.cachedTokens ?: 0).toLong() }
        val m = s.currentModel
        val savingsRp = if (m != null && totalCached > 0L && m.inputPricePer1M > 0.0 && m.cacheReadPricePer1M > 0.0) {
            val diffPerM = (m.inputPricePer1M - m.cacheReadPricePer1M).coerceAtLeast(0.0)
            val saved = (totalCached / 1_000_000.0) * diffPerM
            if (m.currency.equals("USD", true)) (saved * c.settings.state.value.usdToIdr).roundToLong() else saved.roundToLong()
        } else 0L

        _ui.update {
            it.copy(
                contextStats = ContextStats(
                    systemTokens = sysTok, notesTokens = notesTok, summaryTokens = sumTok,
                    historyTokens = histTok, attachmentTokens = attTok,
                    summarizedMessageCount = if (hasSummary) sumIdx + 1 else 0,
                    activeMessageCount = activeMsgs.size,
                    totalPromptInput = totalIn, totalCachedInput = totalCached,
                    estimatedCacheSavingsRp = savingsRp
                )
            )
        }
    }

    private fun flash(msg: String) {
        _ui.update { it.copy(flash = msg) }
        viewModelScope.launch { delay(3500); _ui.update { if (it.flash == msg) it.copy(flash = null) else it } }
    }

    fun openChat(id: String?, newPrivate: Boolean = false, workspaceId: String? = null) {
        convId.value = id
        if (id == null) draftOff = emptySet()
        _ui.update {
            it.copy(
                conversation = if (id == null) null else it.conversation?.takeIf { cv -> cv.id == id },
                messages = if (id == null) emptyList() else it.messages,
                newPrivate = newPrivate, activeWorkspaceId = workspaceId ?: if (id == null) null else it.activeWorkspaceId,
                activeMode = if (id == null) "text" else it.activeMode, compareModelId = null,
                pending = emptyList(), error = null, pickedImage = null, dismissedImage = null
            )
        }
        pickModel()
        // Chat baru di ruang kerja memakai model bawaan proyek.
        if (id == null && workspaceId != null) viewModelScope.launch {
            val want = c.workspaces.get(workspaceId)?.defaultModelId?.takeIf { it.isNotBlank() } ?: return@launch
            if (_ui.value.models.any { it.id == want } && convId.value == null) _ui.update { it.copy(modelId = want) }
        }
    }

    fun usageInConversation(): Flow<List<UsageModelRow>> =
        _ui.value.conversation?.let { c.chats.observeUsageByModelInConversation(it.id) } ?: emptyFlow()

    fun switchProvider(providerId: String) {
        viewModelScope.launch {
            c.providers.activate(providerId)
            val models = c.models.getAll(providerId)
            val p = c.providers.get(providerId)
            val nextModel = p?.lastModelId?.takeIf { m -> models.any { it.id == m } } ?: models.firstOrNull()?.id
            if (nextModel != null) {
                _ui.update { it.copy(modelId = nextModel, compareModelId = null) }
                _ui.value.conversation?.let { cv -> c.chats.updateConversation(cv.copy(providerId = providerId, modelId = nextModel)) }
            }
        }
    }

    fun activateConversationProvider() {
        val cv = _ui.value.conversation ?: return
        viewModelScope.launch {
            if (c.providers.get(cv.providerId) != null) c.providers.activate(cv.providerId)
            else showError("Penyedia chat ini sudah dihapus.")
        }
    }

    fun continueWithActiveProvider() {
        val s = _ui.value; val cv = s.conversation ?: return; val p = s.provider ?: return; val mid = s.modelId ?: return
        viewModelScope.launch { c.chats.updateConversation(cv.copy(providerId = p.id, modelId = mid)) }
    }

    /** Simpan harga & kemampuan model. Hanya bagian yang benar-benar diubah yang dikunci dari sinkron berikutnya. */
    fun saveModelSettings(model: ModelEntity, inPrice: Double, outPrice: Double, cachePrice: Double, currency: String, vision: Boolean, tools: Boolean, reasoning: Boolean, unitPrice: Double) {
        viewModelScope.launch {
            val priced = inPrice != model.inputPricePer1M || outPrice != model.outputPricePer1M || cachePrice != model.cacheReadPricePer1M || !currency.equals(model.currency, true)
            val caps = vision != model.vision || tools != model.tools || reasoning != model.reasoning
            c.models.save(model.copy(
                inputPricePer1M = inPrice.coerceAtLeast(0.0), outputPricePer1M = outPrice.coerceAtLeast(0.0), cacheReadPricePer1M = cachePrice.coerceAtLeast(0.0),
                currency = currency.uppercase(), isPriceManual = model.isPriceManual || priced, vision = vision, tools = tools, reasoning = reasoning,
                capsManual = model.capsManual || caps, pricePerUnit = unitPrice.coerceAtLeast(0.0)
            ))
        }
    }

    fun addManualModel(id: String, name: String, inPrice: Double, outPrice: Double, currency: String, vision: Boolean, reasoning: Boolean) {
        val p = _ui.value.provider ?: return
        viewModelScope.launch {
            c.models.addManualModel(p.id, id, name, inPrice, outPrice, currency, vision, reasoning)
            selectModel(id.trim())
        }
    }

    // ---- Manajemen Percakapan (Pin, Rename, Delete, SysPrompt, Private, Summary, Fork, Tags) ----

    fun renameConversation(id: String, newTitle: String) {
        val clean = newTitle.trim(); if (clean.isBlank()) return
        viewModelScope.launch { c.chats.getConversation(id)?.let { cv -> c.chats.updateConversation(cv.copy(title = clean, autoTitled = true)) } }
    }
    fun togglePinConversation(id: String) {
        viewModelScope.launch { c.chats.getConversation(id)?.let { cv -> c.chats.updateConversation(cv.copy(pinned = !cv.pinned)) } }
    }
    fun deleteConversation(id: String) {
        viewModelScope.launch { c.engine.stop(id); c.chats.deleteConversation(id); if (convId.value == id) openChat(null) }
    }
    fun updateConversationSystemPrompt(prompt: String) {
        val cv = _ui.value.conversation ?: return
        viewModelScope.launch { c.chats.updateConversation(cv.copy(systemPrompt = prompt.trim().ifBlank { null })) }
    }
    fun clearSummary() {
        val cv = _ui.value.conversation ?: return
        viewModelScope.launch { c.chats.updateConversation(cv.copy(summary = null, summaryUpToMessageId = null)); flash("Ringkasan lama direset.") }
    }
    fun setPrivate(makePrivate: Boolean) {
        val cv = _ui.value.conversation ?: return
        if (makePrivate) c.vault.open()
        viewModelScope.launch { c.chats.setPrivate(cv.id, makePrivate); flash(if (makePrivate) "Dipindahkan ke Chat Privat (terenkripsi)." else "Dijadikan chat biasa.") }
    }
    fun setTags(tagIds: Set<String>) {
        val cv = _ui.value.conversation ?: return
        viewModelScope.launch { c.chats.setTags(cv.id, tagIds) }
    }
    fun createTag(name: String, attachToCurrent: Boolean = true) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val t = c.chats.createTag(name)
            if (attachToCurrent) _ui.value.conversation?.let { cv -> c.chats.setTags(cv.id, _ui.value.convTags.map { it.id }.toSet() + t.id) }
        }
    }
    fun forkFrom(m: MessageEntity) {
        val cv = _ui.value.conversation ?: return
        if (_ui.value.isStreaming) return
        viewModelScope.launch {
            val newId = c.chats.fork(cv.id, m.id, inclusive = true) ?: return@launch
            openChat(newId); flash("Cabang baru dibuat. Chat asli tetap utuh.")
        }
    }
    fun editAndFork(m: MessageEntity) {
        val cv = _ui.value.conversation ?: return
        if (_ui.value.isStreaming) return
        viewModelScope.launch {
            val newId = c.chats.fork(cv.id, m.id, inclusive = false) ?: return@launch
            openChat(newId)
            _ui.update { it.copy(draft = m.content) }
            flash("Cabang dibuat. Ubah pesan lalu kirim.")
        }
    }
    fun openOrigin() {
        val oid = _ui.value.conversation?.forkedFromId ?: return
        viewModelScope.launch { if (c.chats.getConversation(oid) != null) openChat(oid) }
    }
    fun consumeDraft() = _ui.update { it.copy(draft = null) }

    // ---- Manajemen Pesan Satuan & Bandingkan 2 Model ----

    fun setCompareModel(id: String?) = _ui.update { it.copy(compareModelId = id?.takeIf { cid -> cid != it.modelId }) }
    fun selectAlternative(m: MessageEntity) {
        val g = m.compareGroupId ?: return
        viewModelScope.launch { c.chats.selectInGroup(g, m.id); flash("Jawaban dari ${m.modelId ?: "model"} dipilih sebagai konteks.") }
    }
    fun editMessageManual(msg: MessageEntity, newContent: String) {
        val clean = newContent.trim(); if (clean.isBlank()) return
        viewModelScope.launch { c.chats.upsertMessage(msg.copy(content = clean)); c.chats.touch(msg.conversationId) }
    }
    fun editAndResend(msg: MessageEntity, newContent: String) {
        val s = _ui.value; if (s.isStreaming) return
        val clean = newContent.trim(); if (clean.isBlank()) return
        val cv = s.conversation ?: return; val p = s.provider ?: return
        val key = c.providers.keyFor(p) ?: run { showError(AppError.MissingKey.message ?: "API key kosong"); return }
        val mid = s.modelId ?: return
        viewModelScope.launch {
            c.chats.upsertMessage(msg.copy(content = clean), cv.isPrivate)
            c.chats.deleteMessagesAfter(cv.id, msg.createdAt)
            val ready = c.engine.ensureSummary(cv.copy(modelId = mid, activeMode = s.activeMode, reasoningEffort = s.reasoningEffort), p, key, mid)
            c.engine.generate(ready, p, key, mid, c.models.get(p.id, mid), imageSize = s.imageSizePixels)
        }
    }
    fun deleteMessage(msg: MessageEntity) { viewModelScope.launch { c.chats.deleteMessage(msg.id) } }

    fun unlocked() { c.vault.open(); _ui.update { it.copy(locked = false) } }
    fun dismissError() = _ui.update { it.copy(error = null) }
    fun dismissLimit() { pendingForceText = null; _ui.update { it.copy(limitPrompt = null) } }
    fun confirmSendOverLimit() { val t = pendingForceText ?: ""; val o = pendingOptions; pendingForceText = null; pendingOptions = null; _ui.update { it.copy(limitPrompt = null) }; send(t, force = true, options = o) }
    fun showError(msg: String) = _ui.update { it.copy(error = msg) }
    fun removePending(id: String) = _ui.update { it.copy(pending = it.pending.filterNot { p -> p.id == id }) }
    fun stop() { _ui.value.conversation?.let { c.engine.stop(it.id) } }
    fun answerConfirm(id: String, decision: String) = c.engine.answerConfirm(id, decision)
    fun editThisImage(path: String) { _ui.update { it.copy(pickedImage = path, dismissedImage = null) }; if (_ui.value.activeMode != "image") setMode("image") }
    fun stopEditingImage() = _ui.update { s -> s.copy(pickedImage = null, dismissedImage = s.artifacts.lastOrNull { it.kind == "image" }?.uriOrContent) }
    /** Arahan untuk Agent yang sedang bekerja. */
    fun steer(text: String) { val id = _ui.value.conversation?.id ?: return; if (text.isNotBlank() && !c.engine.steer(id, text)) flash("Agent sudah selesai. Kirim lagi sebagai pesan biasa.") }
    fun resumeAgent(m: MessageEntity, repeatOutward: Boolean) {
        val s = _ui.value; if (s.isStreaming) return
        val cv = s.conversation ?: return
        viewModelScope.launch {
            val p = c.providers.get(m.providerId ?: cv.providerId) ?: s.provider ?: return@launch
            val key = c.providers.keyFor(p) ?: run { showError(AppError.MissingKey.message ?: "API key kosong"); return@launch }
            val mid = s.modelId?.takeIf { x -> p.id == s.provider?.id && s.models.any { it.id == x } } ?: m.modelId ?: cv.modelId
            c.engine.generate(cv.copy(activeMode = "agent"), p, key, mid, c.models.get(p.id, mid), resume = m, repeatOutward = repeatOutward)
        }
    }
    suspend fun flowFromAgent(m: MessageEntity) = c.engine.workflowFromAgent(m, c.tools.enabledTools().map { it.name }.toSet())
    suspend fun writeLyrics(style: String, current: String): String = c.engine.quickText(_ui.value.provider ?: error("Penyedia belum aktif"), "Kamu penulis lirik lagu. Balas hanya liriknya, dengan penanda [Verse], [Chorus], [Bridge]. Maksimal 1.500 karakter. Bahasa mengikuti permintaan; bawaannya Indonesia.", "Gaya dan suasana: ${style.ifBlank { "bebas" }}" + if (current.isBlank()) "\nTulis lirik baru." else "\nLanjutkan atau rapikan lirik ini:\n$current").take(3400)

    fun setImageAspect(aspect: String) = _ui.update { it.copy(imageAspect = aspect) }

    fun selectModel(id: String) {
        val p = _ui.value.provider ?: return
        _ui.update { it.copy(modelId = id, compareModelId = it.compareModelId?.takeIf { c2 -> c2 != id }) }
        viewModelScope.launch {
            c.providers.setLastModel(p.id, id)
            _ui.value.conversation?.let { cv -> c.chats.updateConversation(cv.copy(modelId = id)) }
        }
    }

    fun setMode(mode: String) {
        _ui.update { it.copy(activeMode = mode, compareModelId = if (mode == "text" || mode == "agent") it.compareModelId else null) }
        val filtered = modelsForMode(mode, _ui.value.models)
        if (filtered.isNotEmpty() && filtered.none { it.id == _ui.value.modelId }) selectModel(filtered.first().id)
        viewModelScope.launch { _ui.value.conversation?.let { cv -> c.chats.updateConversation(cv.copy(activeMode = mode)) } }
    }

    fun setReasoningEffort(eff: String) {
        _ui.update { it.copy(reasoningEffort = eff) }
        c.settings.update { it.copy(reasoningEffort = eff) }
        viewModelScope.launch { _ui.value.conversation?.let { cv -> c.chats.updateConversation(cv.copy(reasoningEffort = eff)) } }
    }

    fun toggleAppTool(name: String) {
        val cur = _ui.value.toolsOff
        val next = if (name in cur) cur - name else cur + name
        val cv = _ui.value.conversation
        if (cv != null) c.toolStore.setDisabledFor(cv.id, next) else draftOff = next
        _ui.update { it.copy(toolsOff = next) }
    }

    /** Rekaman mode Transkrip: langsung dilampirkan. */
    fun attachRecording(file: java.io.File) = _ui.update { it.copy(pending = it.pending + c.files.audio(file, file.name)) }
    fun undoNoteEdit(noteId: String) { viewModelScope.launch { flash(if (c.notes.undoAiEdit(noteId)) "Catatan dikembalikan ke isi sebelumnya." else "Tidak ada perubahan AI yang bisa diurungkan.") } }
    fun toggleBookmark(m: MessageEntity) { viewModelScope.launch { c.chats.setBookmark(m.id, !m.bookmarked) } }
    fun togglePinNote(n: NoteEntity) { viewModelScope.launch { c.notes.save(n.copy(pinnedToContext = !n.pinnedToContext)) } }

    fun attach(uri: Uri) {
        _ui.update { it.copy(attaching = true) }
        viewModelScope.launch {
            try { val a = c.files.extractAll(uri); _ui.update { it.copy(pending = it.pending + a, attaching = false) }; a.firstNotNullOfOrNull { it.warning }?.let { flash(it) } }
            catch (e: Exception) { _ui.update { it.copy(attaching = false, error = e.message ?: "Gagal lampirkan file") } }
        }
    }

    private suspend fun checkBudgetLimit(): String? {
        val s = c.settings.state.value
        val dayStart = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
        val monthStart = Calendar.getInstance().apply { set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
        if (s.dailyLimitRp > 0 && c.chats.totalCostSince(dayStart) >= s.dailyLimitRp) return "Perkiraan biaya hari ini sudah mencapai batas harian (${Cost.format(s.dailyLimitRp)}). Tetap kirim?"
        if (s.monthlyLimitRp > 0 && c.chats.totalCostSince(monthStart) >= s.monthlyLimitRp) return "Perkiraan biaya bulan ini sudah mencapai batas bulanan (${Cost.format(s.monthlyLimitRp)}). Tetap kirim?"
        return null
    }

    fun sendMedia(o: MediaOptions) = send(listOf(o.prompt, o.lyrics.takeIf { it.isNotBlank() && !o.instrumental }?.let { "Lirik:\n$it" }).filterNotNull().filter { it.isNotBlank() }.joinToString("\n\n"), options = o)

    private var pendingOptions: MediaOptions? = null
    fun send(text: String, force: Boolean = false, options: MediaOptions? = null) {
        val s = _ui.value
        if (s.isStreaming || (text.isBlank() && s.pending.isEmpty())) return
        val p = s.provider ?: return
        val key = c.providers.keyFor(p) ?: run { showError(AppError.MissingKey.message ?: "API key kosong"); return }
        val modelId = s.modelId ?: run { showError("Pilih model dulu."); return }
        val compareId = s.compareModelId?.takeIf { it != modelId && s.activeMode in setOf("text", "agent") }

        viewModelScope.launch {
            if (!force) checkBudgetLimit()?.let { warn -> pendingForceText = text; pendingOptions = options; _ui.update { it.copy(limitPrompt = warn) }; return@launch }
            val now = System.currentTimeMillis()
            val cv = s.conversation ?: ConversationEntity(
                id = c.chats.newId(), title = text.lineSequence().firstOrNull()?.take(48)?.ifBlank { null } ?: "Percakapan baru",
                providerId = p.id, modelId = modelId, workspaceId = s.activeWorkspaceId, isPrivate = s.newPrivate,
                activeMode = s.activeMode, reasoningEffort = s.reasoningEffort, createdAt = now, updatedAt = now
            ).also {
                c.chats.createConversation(it)
                if (draftOff.isNotEmpty()) c.toolStore.setDisabledFor(it.id, draftOff)
                draftOff = emptySet()
                convId.value = it.id
            }
            val opts = options ?: s.editImage?.let { MediaOptions("image", text.trim(), image = it) }
            val userMsg = MessageEntity(c.chats.newId(), cv.id, "user", text.trim(), createdAt = now, artifactsJson = opts?.let { ArtifactJson.encode(listOf(it.toArtifact())) })
            c.chats.upsertMessage(userMsg, cv.isPrivate)
            if (s.pending.isNotEmpty()) {
                c.chats.insertAttachments(s.pending.map { a -> AttachmentEntity(a.id, userMsg.id, cv.id, a.fileName, a.mimeType, a.localPath, a.kind, a.text, a.pageCount, a.estTokens) }, cv.isPrivate)
            }
            _ui.update { it.copy(pending = emptyList(), error = null, pickedImage = null) }
            if (s.activeWorkspaceId != null) c.workspaces.touch(s.activeWorkspaceId)
            val readyConv = c.engine.ensureSummary(cv.copy(modelId = modelId, activeMode = s.activeMode, reasoningEffort = s.reasoningEffort), p, key, modelId)
            val m1 = c.models.get(p.id, modelId)
            if (compareId != null) {
                val grp = c.chats.newId()
                val m2 = c.models.get(p.id, compareId)
                c.engine.generate(readyConv, p, key, modelId, m1, imageSize = s.imageSizePixels, groupId = grp, selected = true)
                c.engine.generate(readyConv, p, key, compareId, m2, imageSize = s.imageSizePixels, groupId = grp, selected = false)
            } else {
                c.engine.generate(readyConv, p, key, modelId, m1, imageSize = s.imageSizePixels)
            }
        }
    }

    fun regenerate() {
        val s = _ui.value; if (s.isStreaming) return
        val cv = s.conversation ?: return; val p = s.provider ?: return
        val key = c.providers.keyFor(p) ?: return; val mid = s.modelId ?: return
        viewModelScope.launch {
            c.chats.deleteTrailingAssistant(cv.id)
            val ready = c.engine.ensureSummary(cv, p, key, mid)
            c.engine.generate(ready, p, key, mid, c.models.get(p.id, mid), imageSize = s.imageSizePixels)
        }
    }

    private fun pickModel() {
        val s = _ui.value; val p = s.provider ?: return
        val wanted = s.conversation?.modelId ?: s.modelId ?: p.lastModelId
        val chosen = wanted?.takeIf { w -> s.models.isEmpty() || s.models.any { it.id == w } } ?: s.models.firstOrNull()?.id ?: wanted
        if (chosen != s.modelId) _ui.update { it.copy(modelId = chosen) }
    }

    companion object {
        fun modelsForMode(mode: String, all: List<ModelEntity>): List<ModelEntity> {
            val f = when (mode) {
                "image" -> all.filter { it.imageGen }
                "tts" -> all.filter { it.tts }
                "stt" -> all.filter { it.stt }
                "video" -> all.filter { it.videoGen }
                "music" -> all.filter { it.musicGen }
                else -> all.filter { !it.imageGen && !it.tts && !it.stt && !it.videoGen && !it.musicGen }
            }
            return f.ifEmpty { all }
        }
    }
}
