package com.kaitaz.app.ui.chat

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kaitaz.app.AppContainer
import com.kaitaz.app.data.db.MessageEntity
import com.kaitaz.app.data.db.ModelEntity
import com.kaitaz.app.domain.Cost
import com.kaitaz.app.ui.MainActivity
import com.kaitaz.app.ui.Routes
import com.kaitaz.app.ui.components.KaiTazLogo
import com.kaitaz.app.ui.components.LocalImageCard
import com.kaitaz.app.ui.components.MediaArtifactCard
import com.kaitaz.app.ui.components.rememberVoiceRecorder
import com.kaitaz.app.ui.components.NativeSvgBlock
import com.kaitaz.app.ui.preview.PreviewActivity
import com.kaitaz.app.ui.theme.Danger
import com.kaitaz.app.ui.theme.Warn
import com.kaitaz.app.ui.theme.WarnBg
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private sealed interface ChatFeedItem {
    val key: String
    data class Single(val msg: MessageEntity) : ChatFeedItem { override val key get() = msg.id }
    data class CompareGroup(val groupId: String, val messages: List<MessageEntity>) : ChatFeedItem { override val key get() = "cmp_$groupId" }
}

private fun groupFeed(messages: List<MessageEntity>): List<ChatFeedItem> {
    val out = ArrayList<ChatFeedItem>()
    var i = 0
    while (i < messages.size) {
        val m = messages[i]
        val gid = m.compareGroupId
        if (m.role == "assistant" && !gid.isNullOrBlank()) {
            val grp = ArrayList<MessageEntity>().apply { add(m) }
            var j = i + 1
            while (j < messages.size && messages[j].compareGroupId == gid) { grp.add(messages[j]); j++ }
            if (grp.size > 1) out.add(ChatFeedItem.CompareGroup(gid, grp)) else out.add(ChatFeedItem.Single(m))
            i = j
        } else {
            out.add(ChatFeedItem.Single(m)); i++
        }
    }
    return out
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    container: AppContainer,
    vm: ChatViewModel,
    activity: MainActivity,
    onNavigate: (String) -> Unit
) {
    val s by vm.ui.collectAsStateWithLifecycle()
    val workflows by container.workflows.workflows.collectAsState()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var input by rememberSaveable { mutableStateOf("") }
    var activeTab by rememberSaveable { mutableIntStateOf(0) } // 0=Percakapan, 1=Catatan, 2=Hasil
    // Baris tab Percakapan/Catatan/Hasil TERSEMBUNYI secara bawaan agar layar chat bersih
    var showPanelTabs by rememberSaveable { mutableStateOf(false) }

    var showModelSheet by remember { mutableStateOf(false) }
    var pickingCompareModel by remember { mutableStateOf(false) }
    var showModeToolsSheet by remember { mutableStateOf(false) }
    var showContextSheet by remember { mutableStateOf(false) }
    var chatTopMenu by remember { mutableStateOf(false) }
    var cameraUri by remember { mutableStateOf<Uri?>(null) }

    // Dialogs
    var selectTextMsg by remember { mutableStateOf<MessageEntity?>(null) }
    var editingMsg by remember { mutableStateOf<MessageEntity?>(null) }
    var detailMsg by remember { mutableStateOf<MessageEntity?>(null) }
    var showChatSysPrompt by remember { mutableStateOf(false) }
    var showRenameCurrent by remember { mutableStateOf(false) }
    var showTagPicker by remember { mutableStateOf(false) }
    var showSummaryText by remember { mutableStateOf(false) }
    var editingModelPrice by remember { mutableStateOf<ModelEntity?>(null) }
    var showAddManualModel by remember { mutableStateOf(false) }
    var showMediaForm by remember { mutableStateOf(false) }
    var saveFlowMsg by remember { mutableStateOf<MessageEntity?>(null) }

    // Android TextToSpeech (Baca Keras)
    var speakingMsgId by remember { mutableStateOf<String?>(null) }
    val tts = remember {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) engine?.language = Locale.forLanguageTag("id-ID")
        }
        engine
    }
    DisposableEffect(Unit) { onDispose { tts.stop(); tts.shutdown() } }

    fun toggleSpeak(m: MessageEntity) {
        if (speakingMsgId == m.id) {
            tts.stop(); speakingMsgId = null
        } else {
            val clean = m.content.replace(Regex("```[\\s\\S]*?```"), " blok kode ").replace(Regex("[#*_`>]"), " ").trim()
            if (clean.isNotBlank()) {
                speakingMsgId = m.id
                tts.speak(clean.take(3800), TextToSpeech.QUEUE_FLUSH, null, m.id)
            }
        }
    }

    // Terima draft dari Edit & Fork
    LaunchedEffect(s.draft) {
        s.draft?.let { d -> input = d; vm.consumeDraft() }
    }

    LaunchedEffect(Unit) {
        container.shareToChat.collect { payload ->
            if (payload != null) {
                container.shareToChat.value = null
                vm.openChat(null)
                payload.text?.let { input = it }
                payload.uris.forEach { vm.attach(it) }
            }
        }
    }

    DisposableEffect(s.isPrivate) {
        if (s.isPrivate) activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.attach(it) } }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) cameraUri?.let { vm.attach(it) } }
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { said ->
            input = if (input.isBlank()) said else "$input $said"
        }
    }

    val (recorder, toggleRecord) = rememberVoiceRecorder(onResult = { vm.attachRecording(it) }, onError = { vm.showError(it) })
    val hasPanelItems = s.notes.isNotEmpty() || s.artifacts.isNotEmpty()

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            ChatDrawer(
                container = container,
                currentId = s.conversation?.id,
                onOpen = { vm.openChat(it); activeTab = 0; scope.launch { drawer.close() } },
                onRename = vm::renameConversation,
                onTogglePin = vm::togglePinConversation,
                onDelete = vm::deleteConversation,
                onNavigate = { scope.launch { drawer.close() }; onNavigate(it) }
            )
        }
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                Column {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                        navigationIcon = { IconButton(onClick = { scope.launch { drawer.open() } }) { Icon(Icons.Default.Menu, "Menu") } },
                        title = {
                            Surface(
                                onClick = { pickingCompareModel = false; showModelSheet = true },
                                shape = RoundedCornerShape(99.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Row(Modifier.padding(horizontal = 11.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (s.isPrivate) { Icon(Icons.Outlined.Lock, null, Modifier.size(13.dp), tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(4.dp)) }
                                    Text(
                                        s.currentModel?.name ?: s.modelId ?: "Pilih Model",
                                        fontSize = 12.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 155.dp)
                                    )
                                    if (s.reasoningEffort in setOf("low", "medium", "high")) {
                                        Spacer(Modifier.width(3.dp))
                                        Icon(Icons.Outlined.Lightbulb, "Penalaran aktif", Modifier.size(13.dp), tint = MaterialTheme.colorScheme.primary)
                                    }
                                    if (s.compareModelId != null) {
                                        Spacer(Modifier.width(3.dp))
                                        Icon(Icons.Outlined.CompareArrows, "Bandingkan", Modifier.size(13.dp), tint = MaterialTheme.colorScheme.primary)
                                    }
                                    Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(15.dp))
                                }
                            }
                        },
                        actions = {
                            // Ikon buka/tutup Segmented Tab (Percakapan | Catatan | Hasil)
                            IconButton(onClick = {
                                showPanelTabs = !showPanelTabs
                                if (!showPanelTabs) activeTab = 0
                            }) {
                                Box {
                                    Icon(
                                        Icons.Outlined.ViewCarousel,
                                        "Panel Catatan & Hasil",
                                        tint = if (showPanelTabs || activeTab != 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (hasPanelItems && !showPanelTabs) {
                                        Box(Modifier.size(7.dp).align(Alignment.TopEnd).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                                    }
                                }
                            }
                            IconButton(onClick = { vm.openChat(null); activeTab = 0; showPanelTabs = false; input = "" }) {
                                Icon(Icons.Outlined.EditNote, "Chat Baru")
                            }
                            if (s.conversation != null) {
                                Box {
                                    IconButton(onClick = { chatTopMenu = true }) { Icon(Icons.Outlined.MoreVert, "Opsi Chat") }
                                    DropdownMenu(expanded = chatTopMenu, onDismissRequest = { chatTopMenu = false }) {
                                        DropdownMenuItem(text = { Text("Konteks, Cache & Biaya") }, leadingIcon = { Icon(Icons.Outlined.DataUsage, null) }, onClick = { chatTopMenu = false; showContextSheet = true })
                                        DropdownMenuItem(
                                            text = { Text(if (s.compareModelId == null) "Bandingkan 2 model" else "Matikan bandingkan") },
                                            leadingIcon = { Icon(Icons.Outlined.CompareArrows, null) },
                                            onClick = {
                                                chatTopMenu = false
                                                if (s.compareModelId != null) vm.setCompareModel(null)
                                                else { pickingCompareModel = true; showModelSheet = true }
                                            }
                                        )
                                        DropdownMenuItem(text = { Text("System prompt chat ini") }, leadingIcon = { Icon(Icons.Outlined.Tune, null) }, onClick = { chatTopMenu = false; showChatSysPrompt = true })
                                        if (!s.isPrivate) DropdownMenuItem(text = { Text("Atur #Tag") }, leadingIcon = { Icon(Icons.Outlined.Tag, null) }, onClick = { chatTopMenu = false; showTagPicker = true })
                                        DropdownMenuItem(text = { Text("Ganti judul") }, leadingIcon = { Icon(Icons.Outlined.Edit, null) }, onClick = { chatTopMenu = false; showRenameCurrent = true })
                                        DropdownMenuItem(text = { Text(if (s.conversation?.pinned == true) "Lepas semat" else "Sematkan (Pin)") }, leadingIcon = { Icon(Icons.Outlined.PushPin, null) }, onClick = { chatTopMenu = false; s.conversation?.let { vm.togglePinConversation(it.id) } })
                                        DropdownMenuItem(
                                            text = { Text(if (s.isPrivate) "Jadikan chat biasa" else "Jadikan Chat Privat") },
                                            leadingIcon = { Icon(Icons.Outlined.Lock, null) },
                                            onClick = { chatTopMenu = false; vm.setPrivate(!s.isPrivate) }
                                        )
                                        HorizontalDivider()
                                        DropdownMenuItem(text = { Text("Hapus chat", color = Danger) }, leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = Danger) }, onClick = { chatTopMenu = false; s.conversation?.let { vm.deleteConversation(it.id) } })
                                    }
                                }
                            }
                        }
                    )

                    // Indikator Context Window & Cache Ringkas (bisa diketuk -> Context & Cache Inspector)
                    if (s.messages.isNotEmpty()) {
                        val ratio = s.contextRatio
                        val barColor = when {
                            ratio > 0.85f -> Danger
                            ratio > 0.65f -> Warn
                            else -> MaterialTheme.colorScheme.primary
                        }
                        val pct = (ratio * 100f).roundToInt()
                        val cachePct = s.contextStats.cacheHitPercent
                        Column(Modifier.fillMaxWidth().clickable { showContextSheet = true }) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Konteks ${Cost.formatTokens(s.contextStats.totalActiveTokens.toLong())} / ${Cost.formatTokens(s.effectiveContextLimit.toLong())} ($pct%)",
                                    fontSize = 11.sp, color = if (ratio > 0.85f) Danger else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = FontWeight.Medium
                                )
                                if (s.contextStats.totalCachedInput > 0L) {
                                    Text(" · ⚡ Cache $cachePct%", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                                }
                                if (s.contextStats.summarizedMessageCount > 0) {
                                    Text(" · ✦ Ringkas", fontSize = 11.sp, color = MaterialTheme.colorScheme.secondary)
                                }
                                Spacer(Modifier.weight(1f))
                                Text("Detail ›", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            LinearProgressIndicator(
                                progress = { ratio },
                                modifier = Modifier.fillMaxWidth().height(2.5.dp),
                                color = barColor,
                                trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                            )
                        }
                    }

                    // Segmented Tab Bar Kontras Tinggi (Tersebunyi secara bawaan; muncul bila tombol panel diketuk)
                    AnimatedVisibility(visible = showPanelTabs || activeTab != 0) {
                        SegmentedModeBar(
                            selected = activeTab,
                            notesCount = s.notes.size,
                            artifactsCount = s.artifacts.size,
                            onSelect = { activeTab = it },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }

                    // Banner tipis 1 baris bila penyedia chat berbeda dengan penyedia aktif
                    if (s.providerMismatch) {
                        Surface(color = WarnBg, modifier = Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(horizontal = 14.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Chat dari ${s.convProviderName ?: "penyedia lain"}", fontSize = 11.5.sp, color = Warn, modifier = Modifier.weight(1f))
                                TextButton(onClick = vm::activateConversationProvider, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) { Text("Ganti", fontSize = 11.5.sp) }
                                TextButton(onClick = vm::continueWithActiveProvider, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) { Text("Lanjut di sini", fontSize = 11.5.sp) }
                            }
                        }
                    }

                    if (activeTab == 0 && !s.locked) AgentPanel(s.agentLive, s.agentMessage.takeIf { s.agentLive != null || !s.isStreaming }, s.streams.values.firstOrNull()?.status, vm::resumeAgent)

                    // Strip status cabang (Fork) / status proses (Auto-Summary / Retry)
                    val shownStatus = s.statusLine.takeIf { s.agentLive == null }
                    if (s.forkedFromTitle != null || shownStatus != null) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            s.forkedFromTitle?.let { orig ->
                                Text(
                                    "⤴ Cabang dari: ${orig.take(28)}",
                                    fontSize = 11.sp, color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.clickable { vm.openOrigin() }
                                )
                            }
                            shownStatus?.let { st ->
                                Text(st, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            },
            bottomBar = {
                if (activeTab == 0 && !s.locked && s.hasKey) {
                    Column(Modifier.navigationBarsPadding().imePadding()) {
                        // Saran cepat 1 baris horizontal hanya saat chat masih kosong
                        if (s.messages.isEmpty() && input.isBlank()) {
                            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(
                                    "Hitung cicilan Rp250 jt 7% 5 thn",
                                    "Buat tabel perbandingan framework",
                                    "Diagram SVG alur kerja riset",
                                    "Catat rencana kerja minggu ini"
                                ).forEach { chip ->
                                    SuggestionChip(onClick = { input = chip }, label = { Text(chip, fontSize = 12.sp) })
                                }
                            }
                        }
                        if (s.compareModelId != null) {
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.CompareArrows, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(4.dp))
                                Text("Bandingkan dengan ${s.compareModel?.name ?: s.compareModelId}", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                                Text("Batal", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.clickable { vm.setCompareModel(null) })
                            }
                        }
                        s.confirms.firstOrNull { it.isQuestion }?.let { req -> AgentQuestionCard(req) { vm.answerConfirm(req.id, it) } }
                        s.confirms.firstOrNull { !it.isQuestion }?.let { req ->
                            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                                Column(Modifier.padding(12.dp)) {
                                    Text("Izinkan ${req.toolTitle}?", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                    Text(req.input.take(200), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        TextButton(onClick = { vm.answerConfirm(req.id, "deny") }) { Text("Tolak") }
                                        TextButton(onClick = { vm.answerConfirm(req.id, "chat") }) { Text("Izinkan di chat") }
                                        Button(onClick = { vm.answerConfirm(req.id, "once") }) { Text("Izinkan") }
                                    }
                                }
                            }
                        }
                        FloatingComposer(
                            text = input, onText = { input = it }, state = s, workflows = workflows,
                            onSend = {
                                if (s.agentLive != null) { vm.steer(input); input = "" }
                                else if (s.activeMode == "video" || s.activeMode == "music") showMediaForm = true
                                else { vm.send(input); input = "" }
                            }, onStop = vm::stop, onOpenForm = { showMediaForm = true }, onStopEditing = vm::stopEditingImage,
                            onPickFile = { filePicker.launch(arrayOf("*/*")) },
                            onCamera = {
                                runCatching {
                                    val f = File(File(context.cacheDir, "camera").apply { mkdirs() }, "foto_${System.currentTimeMillis()}.jpg")
                                    val u = FileProvider.getUriForFile(context, context.packageName + ".files", f)
                                    cameraUri = u; camera.launch(u)
                                }.onFailure { vm.showError("Kamera tidak tersedia") }
                            },
                            recording = recorder.recording,
                            onMic = {
                                if (s.activeMode == "stt") toggleRecord()
                                else try {
                                    voice.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM).putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID"))
                                } catch (_: ActivityNotFoundException) { vm.showError("Input suara tidak tersedia") }
                            },
                            onRemovePending = vm::removePending,
                            onOpenModeToolsSheet = { showModeToolsSheet = true },
                            onClearMode = { vm.setMode("text") },
                            onCycleAspect = {
                                val next = when (s.imageAspect) { "1:1" -> "16:9"; "16:9" -> "9:16"; else -> "1:1" }
                                vm.setImageAspect(next)
                            },
                            onRunWorkflow = { wfId -> onNavigate(Routes.workflowRun(wfId, "new")) }
                        )
                    }
                }
            }
        ) { pad ->
            Box(Modifier.padding(pad).fillMaxSize()) {
                when {
                    s.locked -> CenterMessage("Chat privat terkunci", "Buka dengan sidik jari atau PIN perangkat.", "Buka Kunci") {
                        activity.authenticate("Buka Chat privat", onOk = { vm.unlocked() }, onNoLock = { vm.unlocked() }, onFail = {})
                    }
                    !s.hasKey -> CenterMessage("Hubungkan Penyedia AI", "Tempel API key di Pengaturan › Penyedia AI (Kenari, NusaGate, OpenAI, atau Ollama lokal).", "Isi API Key") {
                        onNavigate(Routes.PROVIDERS)
                    }
                    activeTab == 1 -> ChatNotesTab(s, onPin = vm::togglePinNote, onOpenNote = { onNavigate(Routes.noteEdit(it)) }, onNewNote = { onNavigate(Routes.noteEdit("new")) })
                    activeTab == 2 -> ChatArtifactsTab(s, onPreviewHtml = { context.startActivity(PreviewActivity.intent(context, it)) })
                    s.messages.isEmpty() -> EmptyChatWelcome(s)
                    else -> {
                        val feed = remember(s.messages) { groupFeed(s.messages) }
                        val listState = rememberLazyListState()
                        LaunchedEffect(feed.size) { if (feed.isNotEmpty()) listState.animateScrollToItem(feed.lastIndex) }
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            val lastKey = feed.lastOrNull()?.key
                            items(feed, key = { it.key }) { item ->
                                when (item) {
                                    is ChatFeedItem.CompareGroup -> CompareGroupBubble(
                                        groupMessages = item.messages, streams = s.streams, isPrivate = s.isPrivate,
                                        isLastGroup = item.key == lastKey, speakingMsgId = speakingMsgId,
                                        onSelectAlternative = vm::selectAlternative, onSpeak = ::toggleSpeak,
                                        onRegenerate = vm::regenerate, onBookmark = vm::toggleBookmark,
                                        onSelectText = { selectTextMsg = it }, onEdit = { editingMsg = it },
                                        onFork = vm::forkFrom, onDetail = { detailMsg = it },
                                        onDelete = vm::deleteMessage,
                                        onPreviewHtml = { html -> context.startActivity(PreviewActivity.intent(context, html)) }
                                    )
                                    is ChatFeedItem.Single -> {
                                        val m = item.msg
                                        if (m.role == "user") {
                                            UserMessageBubble(
                                                m = m, files = s.attachments[m.id].orEmpty(),
                                                onSelectText = { selectTextMsg = m }, onEdit = { editingMsg = m },
                                                onEditAndFork = { vm.editAndFork(m) }, onFork = { vm.forkFrom(m) },
                                                onDetail = { detailMsg = m }, onDelete = { vm.deleteMessage(m) }
                                            )
                                        } else {
                                            val st = s.streams[m.id]
                                            AssistantMessageBubble(
                                                m = m, text = st?.text ?: m.content, reasoning = st?.reasoning ?: m.reasoning.orEmpty(),
                                                liveSteps = st?.steps, streaming = st != null, isLast = item.key == lastKey,
                                                isPrivate = s.isPrivate, isSpeaking = speakingMsgId == m.id,
                                                onSpeak = { toggleSpeak(m) }, onRegenerate = vm::regenerate, onBookmark = { vm.toggleBookmark(m) },
                                                onSelectText = { selectTextMsg = m }, onEdit = { editingMsg = m },
                                                onFork = { vm.forkFrom(m) }, onDetail = { detailMsg = m }, onDelete = { vm.deleteMessage(m) },
                                                onPreviewHtml = { html -> context.startActivity(PreviewActivity.intent(context, html)) },
                                                onUndoNote = vm::undoNoteEdit, onEditImage = vm::editThisImage, onSaveAsFlow = { saveFlowMsg = m }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showMediaForm) MediaFormDialog(container, vm, s, input, onSent = { showMediaForm = false; input = "" }, onClose = { showMediaForm = false })
    saveFlowMsg?.let { m -> SaveAsFlowDialog(container, vm, m, onClose = { saveFlowMsg = null }) { id -> saveFlowMsg = null; onNavigate(Routes.workflowEdit(id)) } }

    // ---- BOTTOM SHEET 1: CONTEXT WINDOW, CACHE & PER-MODEL USAGE INSPECTOR ----
    if (showContextSheet && s.conversation != null) {
        val cv = s.conversation!!
        val stats = s.contextStats
        val modelRows by remember(cv.id) { vm.usageInConversation() }.collectAsState(initial = emptyList())
        ModalBottomSheet(onDismissRequest = { showContextSheet = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Konteks, Cache & Biaya Chat", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text("${cv.title} · ${s.currentModel?.name ?: cv.modelId}", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

                // Kapasitas Context Window
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val pct = (s.contextRatio * 100f).roundToInt()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Pemakaian Context Window", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, modifier = Modifier.weight(1f))
                            Text("$pct%", fontWeight = FontWeight.Bold, fontSize = 13.5.sp, color = MaterialTheme.colorScheme.primary)
                        }
                        LinearProgressIndicator(
                            progress = { s.contextRatio },
                            modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)),
                            color = when { s.contextRatio > 0.85f -> Danger; s.contextRatio > 0.65f -> Warn; else -> MaterialTheme.colorScheme.primary }
                        )
                        DetailRow("Aktif dikirim sekarang", "${Cost.formatTokens(stats.totalActiveTokens.toLong())} tok")
                        DetailRow("Anggaran konteks app", "${Cost.formatTokens(s.budget.toLong())} tok")
                        DetailRow("Kapasitas model", "${Cost.formatTokens(s.modelContextWindow.toLong())} tok")
                        HorizontalDivider()
                        DetailRow("System prompt & memori", "${Cost.formatTokens(stats.systemTokens.toLong())} tok")
                        if (stats.notesTokens > 0) DetailRow("Catatan Lokal disematkan", "${Cost.formatTokens(stats.notesTokens.toLong())} tok")
                        if (stats.summaryTokens > 0) DetailRow("Ringkasan (${stats.summarizedMessageCount} pesan lama)", "${Cost.formatTokens(stats.summaryTokens.toLong())} tok")
                        DetailRow("Riwayat aktif (${stats.activeMessageCount} pesan)", "${Cost.formatTokens(stats.historyTokens.toLong())} tok")
                        if (stats.attachmentTokens > 0) DetailRow("Lampiran dokumen/gambar", "${Cost.formatTokens(stats.attachmentTokens.toLong())} tok")
                    }
                }

                // Statistik Prompt Caching
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("⚡ Prompt Caching", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, color = MaterialTheme.colorScheme.primary)
                        DetailRow("Total token masukan", Cost.formatTokens(stats.totalPromptInput))
                        DetailRow("Token kena Cache Hit", "${Cost.formatTokens(stats.totalCachedInput)} (${stats.cacheHitPercent}%)")
                        if (stats.estimatedCacheSavingsRp > 0L) DetailRow("Perkiraan hemat cache", Cost.format(stats.estimatedCacheSavingsRp))
                    }
                }

                // Ringkasan Otomatis (jika aktif)
                if (!cv.summary.isNullOrBlank()) {
                    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Ringkasan otomatis aktif", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                                Text("${stats.summarizedMessageCount} pesan lama diringkas agar hemat token.", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { showSummaryText = true }) { Text("Lihat") }
                            TextButton(onClick = vm::clearSummary) { Text("Reset") }
                        }
                    }
                }

                // Tabel Rincian Pemakaian Per Model di Chat Ini
                Text("RINCIAN PER MODEL DI CHAT INI", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                            Text("Model", Modifier.weight(1.6f), fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("Req", Modifier.weight(0.45f), fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("In/Out", Modifier.weight(1.05f), fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("Biaya", Modifier.weight(0.8f), fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End)
                        }
                        if (modelRows.isEmpty()) {
                            HorizontalDivider()
                            Text("Belum ada catatan pemakaian.", Modifier.padding(12.dp), fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        modelRows.forEach { r ->
                            HorizontalDivider()
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(r.modelId.substringAfterLast('/') + if (r.estimatedCount > 0) " ~" else "", Modifier.weight(1.6f), fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${r.requests}", Modifier.weight(0.45f), fontSize = 12.sp)
                                Text("${Cost.formatTokens(r.inputTokens)}/${Cost.formatTokens(r.outputTokens)}", Modifier.weight(1.05f), fontSize = 12.sp)
                                Text(Cost.format(r.costRupiah), Modifier.weight(0.8f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End)
                            }
                        }
                    }
                }
            }
        }
    }

    // ---- BOTTOM SHEET 2: MODEL PICKER (Refresh langsung, Filter Vision/Gratis/Semua, + Manual, Badge Mahal) ----
    if (showModelSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var modelQuery by remember { mutableStateOf("") }
        var filterKind by remember { mutableStateOf("mode") } // mode | all | vision | free
        var refreshing by remember { mutableStateOf(false) }
        var refreshMsg by remember { mutableStateOf<String?>(null) }

        val baseModels = remember(s.models, s.activeMode, filterKind) {
            when (filterKind) {
                "all" -> s.models
                "vision" -> s.models.filter { it.vision }
                "free" -> s.models.filter { it.id.endsWith(":free", true) || (it.inputPricePer1M == 0.0 && it.outputPricePer1M == 0.0) }
                else -> ChatViewModel.modelsForMode(s.activeMode, s.models)
            }
        }
        val filteredModels = remember(baseModels, modelQuery) {
            if (modelQuery.isBlank()) baseModels
            else baseModels.filter { it.name.contains(modelQuery, ignoreCase = true) || it.id.contains(modelQuery, ignoreCase = true) }
        }

        ModalBottomSheet(onDismissRequest = { showModelSheet = false }, sheetState = sheetState) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(0.86f).padding(horizontal = 20.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (pickingCompareModel) "Pilih Model Pembanding" else "Pilih Model & Penalaran", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Text("${s.provider?.name ?: "-"} · ${filteredModels.size}/${s.models.size} model", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(enabled = !refreshing, onClick = {
                        val p = s.provider ?: return@IconButton
                        val key = container.providers.keyFor(p) ?: run { refreshMsg = "Isi API key dulu."; return@IconButton }
                        refreshing = true; refreshMsg = null
                        scope.launch {
                            refreshMsg = runCatching { "${container.models.sync(p, key)} model disinkronkan." }.getOrElse { it.message }
                            refreshing = false
                        }
                    }) {
                        if (refreshing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Outlined.Refresh, "Sinkron model")
                    }
                    TextButton(onClick = { showModelSheet = false; onNavigate(Routes.PROVIDERS) }) { Text("API ›", fontSize = 12.sp) }
                }
                refreshMsg?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary) }

                if (!pickingCompareModel) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        s.providers.forEach { p ->
                            FilterChip(selected = p.id == s.provider?.id, onClick = { vm.switchProvider(p.id) }, label = { Text(p.name, fontSize = 12.sp) })
                        }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Nalar:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.CenterVertically))
                        listOf("auto" to "Auto", "none" to "Mati", "low" to "Rendah", "medium" to "Sedang", "high" to "Tinggi").forEach { (k, l) ->
                            FilterChip(selected = s.reasoningEffort == k, onClick = { vm.setReasoningEffort(k) }, label = { Text(l, fontSize = 11.5.sp) })
                        }
                    }
                }

                OutlinedTextField(
                    value = modelQuery, onValueChange = { modelQuery = it },
                    leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(17.dp)) },
                    placeholder = { Text("Cari nama atau ID model…", fontSize = 13.sp) },
                    singleLine = true, shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = filterKind == "mode", onClick = { filterKind = "mode" }, label = { Text("Mode ${modeLabel(s.activeMode)}", fontSize = 11.5.sp) })
                    FilterChip(selected = filterKind == "all", onClick = { filterKind = "all" }, label = { Text("Semua", fontSize = 11.5.sp) })
                    FilterChip(selected = filterKind == "vision", onClick = { filterKind = "vision" }, label = { Text("Vision", fontSize = 11.5.sp) })
                    FilterChip(selected = filterKind == "free", onClick = { filterKind = "free" }, label = { Text("Gratis", fontSize = 11.5.sp) })
                    AssistChip(onClick = { showAddManualModel = true }, label = { Text("+ Manual", fontSize = 11.5.sp) })
                }

                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                    if (filteredModels.isEmpty()) item {
                        Text("Tidak ada model cocok. Ketuk tombol Refresh di kanan atas atau pilih 'Semua'.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(12.dp))
                    }
                    items(filteredModels, key = { it.id }) { m ->
                        val isExpensive = (m.currency == "IDR" && m.outputPricePer1M >= 100_000.0) || (m.currency == "USD" && m.outputPricePer1M >= 10.0)
                        val isFree = m.id.endsWith(":free", true) || (m.inputPricePer1M == 0.0 && m.outputPricePer1M == 0.0)
                        val chosenId = if (pickingCompareModel) s.compareModelId else s.modelId
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    if (pickingCompareModel) vm.setCompareModel(m.id) else vm.selectModel(m.id)
                                    showModelSheet = false
                                }
                                .padding(vertical = 8.dp, horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text(m.name, fontSize = 14.sp, fontWeight = if (m.id == chosenId) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                    if (isFree) SmallBadge("Gratis", MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primaryContainer)
                                    else if (isExpensive) SmallBadge("Mahal", Warn, WarnBg)
                                }
                                val rate = Cost.formatRate(m) + if (m.isPriceManual) " · manual" else ""
                                val ctxStr = if (m.contextLength > 0) " · ${Cost.formatTokens(m.contextLength.toLong())}" else ""
                                Text("$rate$ctxStr", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(onClick = { editingModelPrice = m }, Modifier.size(30.dp)) {
                                Icon(Icons.Outlined.Edit, "Atur harga & kemampuan", Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (m.id == chosenId) Icon(Icons.Outlined.Check, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }

    // ---- BOTTOM SHEET 3: MODE MULTIMODAL & ALAT AKTIF ----
    if (showModeToolsSheet) {
        ModalBottomSheet(onDismissRequest = { showModeToolsSheet = false }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Mode Multimodal", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("text", "agent", "image", "tts", "stt", "video", "music").forEach { m ->
                        FilterChip(selected = s.activeMode == m, onClick = { vm.setMode(m) }, label = { Text(modeLabel(m)) })
                    }
                }
                if (s.activeMode == "image") {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("1:1" to "1:1", "16:9" to "16:9", "9:16" to "9:16").forEach { (r, label) ->
                            FilterChip(selected = s.imageAspect == r, onClick = { vm.setImageAspect(r) }, label = { Text("Rasio $label", fontSize = 12.sp) })
                        }
                    }
                }
                val cfg by container.settings.state.collectAsState()
                if (s.activeMode == "agent") Text("Agent menyusun rencana, boleh memakai alat berkali-kali (sampai 40 langkah), lalu memeriksa hasilnya. Cocok untuk tugas panjang; biayanya lebih besar.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (s.activeMode == "tts") {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("alloy", "echo", "fable", "onyx", "nova", "shimmer").forEach { v -> FilterChip(selected = cfg.ttsVoice == v, onClick = { container.settings.update { it.copy(ttsVoice = v) } }, label = { Text(v, fontSize = 12.sp) }) }
                    }
                    OutlinedTextField(cfg.ttsVoice, { v -> container.settings.update { it.copy(ttsVoice = v.trim()) } }, label = { Text("ID suara (bila penyedia memakai nama lain)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0.75f, 1f, 1.25f, 1.5f).forEach { v -> FilterChip(selected = cfg.ttsSpeed == v, onClick = { container.settings.update { it.copy(ttsSpeed = v) } }, label = { Text("${v}x", fontSize = 12.sp) }) }
                    }
                }
                if (s.activeMode == "stt") Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("" to "Otomatis", "id" to "Indonesia", "en" to "Inggris", "jv" to "Jawa", "ar" to "Arab", "ja" to "Jepang", "zh" to "Mandarin").forEach { (k, l) -> FilterChip(selected = cfg.sttLanguage == k, onClick = { container.settings.update { it.copy(sttLanguage = k) } }, label = { Text(l, fontSize = 12.sp) }) }
                }
                HorizontalDivider()
                if (s.currentModel?.tools == false) Text("Model ini tercatat tidak mendukung alat, jadi alat tidak dikirim. Ubah lewat ikon pensil di daftar model.", fontSize = 12.sp, color = Warn)
                Text("Alat Aktif di Chat Ini", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                s.appTools.forEach { t ->
                    val on = t.name !in s.toolsOff
                    Row(Modifier.fillMaxWidth().clickable { vm.toggleAppTool(t.name) }.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = on, onCheckedChange = { vm.toggleAppTool(t.name) })
                        Column { Text(t.title, fontSize = 14.sp); Text(t.name, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    // ---- DIALOGS ----
    selectTextMsg?.let { m ->
        AlertDialog(
            onDismissRequest = { selectTextMsg = null },
            title = { Text("Pilih & Salin Teks") },
            text = { SelectionContainer { Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) { Text(m.content, fontSize = 14.5.sp, lineHeight = 22.sp) } } },
            confirmButton = { TextButton(onClick = { selectTextMsg = null }) { Text("Tutup") } }
        )
    }

    editingMsg?.let { m ->
        var draft by remember(m.id) { mutableStateOf(m.content) }
        AlertDialog(
            onDismissRequest = { editingMsg = null },
            title = { Text(if (m.role == "user") "Edit Pesan" else "Edit Jawaban AI") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(draft, { draft = it }, minLines = 4, maxLines = 10, modifier = Modifier.fillMaxWidth())
                    if (m.role == "user") Text("'Kirim Ulang' menghapus balasan di bawah pesan ini lalu mengirim ulang.", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(enabled = draft.isNotBlank(), onClick = { vm.editMessageManual(m, draft); editingMsg = null }) { Text("Simpan") }
                    if (m.role == "user") Button(enabled = draft.isNotBlank() && !s.isStreaming, onClick = { vm.editAndResend(m, draft); editingMsg = null }) { Text("Kirim Ulang") }
                }
            },
            dismissButton = { TextButton(onClick = { editingMsg = null }) { Text("Batal") } }
        )
    }

    detailMsg?.let { m ->
        val df = remember { SimpleDateFormat("dd MMM yyyy, HH:mm:ss", Locale.forLanguageTag("id-ID")) }
        val pTok = m.promptTokens ?: 0; val cTok = m.completionTokens ?: 0; val rTok = m.reasoningTokens ?: 0; val cachedTok = m.cachedTokens ?: 0
        val durMs = m.durationMs ?: 0L
        val tokPerSec = if (durMs > 0 && cTok > 0) "%.1f tok/dtk".format(cTok / (durMs / 1000.0)) else "-"
        val costDisplay = m.costAmount?.let { Cost.formatCurrency(it, m.currency) } ?: Cost.format(m.costRupiah)
        AlertDialog(
            onDismissRequest = { detailMsg = null },
            title = { Text("Detail Pesan") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DetailRow("Peran", if (m.role == "user") "Pengguna" else "Asisten AI")
                    m.providerId?.let { DetailRow("Penyedia", it) }
                    m.modelId?.let { DetailRow("Model", it) }
                    DetailRow("Waktu", df.format(Date(m.createdAt)))
                    HorizontalDivider()
                    DetailRow("Token Masukan", "$pTok")
                    if (cachedTok > 0) DetailRow("Token Cache Hit", "$cachedTok")
                    DetailRow("Token Keluaran", "$cTok")
                    if (rTok > 0) DetailRow("Token Penalaran", "$rTok")
                    DetailRow("Total Token", "${pTok + cTok}")
                    HorizontalDivider()
                    DetailRow("Biaya Pesan", "$costDisplay" + if (m.costEstimated) " (estimasi)" else " (aktual)")
                    if (m.currency != "IDR" && (m.costRupiah ?: 0L) > 0L) DetailRow("Konversi Rupiah", Cost.format(m.costRupiah))
                    if (durMs > 0L) DetailRow("Durasi & Kecepatan", "${"%.2f".format(durMs / 1000.0)} dtk ($tokPerSec)")
                }
            },
            confirmButton = { TextButton(onClick = { detailMsg = null }) { Text("Tutup") } }
        )
    }

    if (showSummaryText && s.conversation?.summary != null) {
        AlertDialog(
            onDismissRequest = { showSummaryText = false },
            title = { Text("Ringkasan Percakapan") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(s.conversation!!.summary.orEmpty(), fontSize = 14.sp) } },
            confirmButton = { TextButton(onClick = { showSummaryText = false }) { Text("Tutup") } }
        )
    }

    if (showTagPicker && s.conversation != null) {
        var newTag by remember { mutableStateOf("") }
        val activeIds = s.convTags.map { it.id }.toSet()
        AlertDialog(
            onDismissRequest = { showTagPicker = false },
            title = { Text("Atur #Tag Percakapan") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (s.tags.isEmpty()) Text("Belum ada tag. Buat di bawah.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    s.tags.forEach { t ->
                        val checked = t.id in activeIds
                        Row(Modifier.fillMaxWidth().clickable { vm.setTags(if (checked) activeIds - t.id else activeIds + t.id) }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked, { vm.setTags(if (it) activeIds + t.id else activeIds - t.id) })
                            Text("#${t.name}", fontSize = 14.sp)
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(newTag, { newTag = it }, label = { Text("Tag baru") }, singleLine = true, modifier = Modifier.weight(1f))
                        TextButton(enabled = newTag.isNotBlank(), onClick = { vm.createTag(newTag); newTag = "" }) { Text("Buat") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showTagPicker = false }) { Text("Selesai") } }
        )
    }

    if (showChatSysPrompt && s.conversation != null) {
        var sp by remember(s.conversation?.id) { mutableStateOf(s.conversation?.systemPrompt.orEmpty()) }
        AlertDialog(
            onDismissRequest = { showChatSysPrompt = false },
            title = { Text("System Prompt Chat Ini") },
            text = { OutlinedTextField(sp, { sp = it }, minLines = 4, placeholder = { Text("Instruksi khusus untuk percakapan ini…") }, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(onClick = { vm.updateConversationSystemPrompt(sp); showChatSysPrompt = false }) { Text("Simpan") } },
            dismissButton = { TextButton(onClick = { showChatSysPrompt = false }) { Text("Batal") } }
        )
    }

    if (showRenameCurrent && s.conversation != null) {
        var titleDraft by remember(s.conversation?.id) { mutableStateOf(s.conversation!!.title) }
        AlertDialog(
            onDismissRequest = { showRenameCurrent = false },
            title = { Text("Ganti Judul Chat") },
            text = { OutlinedTextField(titleDraft, { titleDraft = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(enabled = titleDraft.isNotBlank(), onClick = { vm.renameConversation(s.conversation!!.id, titleDraft); showRenameCurrent = false }) { Text("Simpan") } },
            dismissButton = { TextButton(onClick = { showRenameCurrent = false }) { Text("Batal") } }
        )
    }

    editingModelPrice?.let { m ->
        var inStr by remember(m.id) { mutableStateOf(m.inputPricePer1M.toString()) }
        var outStr by remember(m.id) { mutableStateOf(m.outputPricePer1M.toString()) }
        var cacheStr by remember(m.id) { mutableStateOf(m.cacheReadPricePer1M.toString()) }
        var cur by remember(m.id) { mutableStateOf(m.currency) }
        var unitStr by remember(m.id) { mutableStateOf(m.pricePerUnit.toString()) }
        var capVision by remember(m.id) { mutableStateOf(m.vision) }
        var capTools by remember(m.id) { mutableStateOf(m.tools) }
        var capReason by remember(m.id) { mutableStateOf(m.reasoning) }
        val media = m.imageGen || m.tts || m.stt || m.videoGen || m.musicGen
        AlertDialog(
            onDismissRequest = { editingModelPrice = null },
            title = { Text("Atur Model") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(m.name, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                    Text("Kemampuan (ubah bila deteksi otomatis keliru)", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = capVision, onClick = { capVision = !capVision }, label = { Text("Lihat gambar") })
                        FilterChip(selected = capTools, onClick = { capTools = !capTools }, label = { Text("Pakai alat") })
                        FilterChip(selected = capReason, onClick = { capReason = !capReason }, label = { Text("Penalaran") })
                    }
                    if (media) OutlinedTextField(unitStr, { unitStr = it }, label = { Text("Tarif per gambar/audio/video ($cur)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = cur == "IDR", onClick = { cur = "IDR" }, label = { Text("IDR (Rp)") })
                        FilterChip(selected = cur == "USD", onClick = { cur = "USD" }, label = { Text("USD ($)") })
                    }
                    OutlinedTextField(inStr, { inStr = it }, label = { Text("Input / 1M ($cur)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true)
                    OutlinedTextField(outStr, { outStr = it }, label = { Text("Output / 1M ($cur)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true)
                    OutlinedTextField(cacheStr, { cacheStr = it }, label = { Text("Cache Hit / 1M (opsional)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true)
                }
            },
            confirmButton = { TextButton(onClick = { vm.saveModelSettings(m, inStr.replace(',', '.').toDoubleOrNull() ?: 0.0, outStr.replace(',', '.').toDoubleOrNull() ?: 0.0, cacheStr.replace(',', '.').toDoubleOrNull() ?: 0.0, cur, capVision, capTools, capReason, unitStr.replace(',', '.').toDoubleOrNull() ?: 0.0); editingModelPrice = null }) { Text("Simpan") } },
            dismissButton = { TextButton(onClick = { editingModelPrice = null }) { Text("Batal") } }
        )
    }

    if (showAddManualModel) {
        var mid by remember { mutableStateOf("") }
        var mname by remember { mutableStateOf("") }
        var inStr by remember { mutableStateOf("0") }
        var outStr by remember { mutableStateOf("0") }
        var vision by remember { mutableStateOf(true) }
        var reasoning by remember { mutableStateOf(false) }
        val defCur = s.provider?.currency ?: "IDR"
        AlertDialog(
            onDismissRequest = { showAddManualModel = false },
            title = { Text("Tambah Model Manual") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(mid, { mid = it }, label = { Text("ID Model (mis. gpt-6.3-astra)") }, singleLine = true)
                    OutlinedTextField(mname, { mname = it }, label = { Text("Nama Tampilan (opsional)") }, singleLine = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(inStr, { inStr = it }, label = { Text("In/1M ($defCur)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(outStr, { outStr = it }, label = { Text("Out/1M ($defCur)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true, modifier = Modifier.weight(1f))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(vision, { vision = it }); Text("Vision", fontSize = 13.sp); Spacer(Modifier.width(12.dp)); Checkbox(reasoning, { reasoning = it }); Text("Reasoning", fontSize = 13.sp) }
                }
            },
            confirmButton = { TextButton(enabled = mid.isNotBlank(), onClick = { vm.addManualModel(mid, mname, inStr.replace(',', '.').toDoubleOrNull() ?: 0.0, outStr.replace(',', '.').toDoubleOrNull() ?: 0.0, defCur, vision, reasoning); showAddManualModel = false }) { Text("Simpan") } },
            dismissButton = { TextButton(onClick = { showAddManualModel = false }) { Text("Batal") } }
        )
    }

    s.limitPrompt?.let { msg ->
        AlertDialog(
            onDismissRequest = vm::dismissLimit,
            title = { Text("Batas Anggaran Tercapai") },
            text = { Text(msg) },
            confirmButton = { Button(onClick = vm::confirmSendOverLimit) { Text("Tetap Kirim") } },
            dismissButton = { TextButton(onClick = vm::dismissLimit) { Text("Batal") } }
        )
    }

    s.error?.let { msg ->
        AlertDialog(
            onDismissRequest = vm::dismissError,
            title = { Text("Perhatian") },
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = vm::dismissError) { Text("OK") } }
        )
    }
}

/** Segmented Control solid ber-kontras tinggi agar tab aktif langsung jelas di semua 6 tema warna. */
@Composable
private fun SegmentedModeBar(selected: Int, notesCount: Int, artifactsCount: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val tabs = listOf(
        "Percakapan",
        if (notesCount > 0) "Catatan ($notesCount)" else "Catatan",
        if (artifactsCount > 0) "Hasil ($artifactsCount)" else "Hasil"
    )
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(3.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            tabs.forEachIndexed { idx, label ->
                val active = idx == selected
                Surface(
                    onClick = { onSelect(idx) },
                    shape = RoundedCornerShape(9.dp),
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        label,
                        fontSize = 12.5.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        modifier = Modifier.padding(vertical = 7.dp, horizontal = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SmallBadge(text: String, fg: androidx.compose.ui.graphics.Color, bg: androidx.compose.ui.graphics.Color) {
    Text(text, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = fg, modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(bg).padding(horizontal = 6.dp, vertical = 1.dp))
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End)
    }
}

@Composable
private fun EmptyChatWelcome(s: ChatUiState) {
    Column(Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        KaiTazLogo(50.dp)
        Spacer(Modifier.height(12.dp))
        Text(if (s.isPrivate) "Chat Privat Terenkripsi" else "Mau bahas apa hari ini?", fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        Text("${s.provider?.name ?: "Penyedia"} · ${s.currentModel?.name ?: s.modelId ?: ""}", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ChatNotesTab(s: ChatUiState, onPin: (com.kaitaz.app.data.db.NoteEntity) -> Unit, onOpenNote: (String) -> Unit, onNewNote: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Catatan Aktif (Live Canvas)", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, modifier = Modifier.weight(1f))
            FilledTonalButton(onClick = onNewNote) { Icon(Icons.Outlined.Add, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("Baru") }
        }
        if (s.notes.isEmpty()) Text("Belum ada catatan. AI dapat membuatnya otomatis dengan alat buat_catatan, atau buat sendiri di sini.", fontSize = 13.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(s.notes, key = { it.id }) { n ->
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth().clickable { onOpenNote(n.id) }) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(n.title, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
                            Text(n.content.take(120).replace('\n', ' '), fontSize = 12.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { onPin(n) }) { Icon(Icons.Outlined.PushPin, "Pin konteks", tint = if (n.pinnedToContext) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatArtifactsTab(s: ChatUiState, onPreviewHtml: (String) -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Galeri Hasil & Artifacts (${s.artifacts.size})", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        if (s.artifacts.isEmpty()) Text("Gambar, grafik, diagram, halaman HTML, audio, dan video dari percakapan ini terkumpul di sini.", fontSize = 13.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(s.artifacts, key = { it.id }) { art ->
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${art.kind.uppercase()} · ${art.title}", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, color = MaterialTheme.colorScheme.primary)
                        when (art.kind) {
                            "image" -> LocalImageCard(pathOrUrl = art.uriOrContent, title = art.title, autoLoadRemote = !s.isPrivate)
                            "svg" -> NativeSvgBlock(art.uriOrContent)
                            "html" -> OutlinedButton(onClick = { onPreviewHtml(art.uriOrContent) }) { Text("Buka Pratinjau HTML") }
                            "audio", "video", "music" -> MediaArtifactCard(art)
                            "chart", "mermaid" -> com.kaitaz.app.ui.components.DiagramWebBlock(art.kind, art.uriOrContent)
                            else -> Text(art.uriOrContent.take(300), fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CenterMessage(title: String, body: String, action: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        KaiTazLogo(48.dp)
        Spacer(Modifier.height(14.dp))
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(body, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Spacer(Modifier.height(18.dp))
        Button(onClick = onClick) { Text(action) }
    }
}
