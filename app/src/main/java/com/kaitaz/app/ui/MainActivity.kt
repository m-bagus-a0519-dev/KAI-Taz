package com.kaitaz.app.ui

import com.kaitaz.app.ui.workflow.ShareTargetSheet
import com.kaitaz.app.ui.workflow.FlowShortcut
import androidx.compose.runtime.LaunchedEffect
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.kaitaz.app.AppContainer
import com.kaitaz.app.KaiTazApp
import com.kaitaz.app.SharePayload
import com.kaitaz.app.ui.chat.ChatScreen
import com.kaitaz.app.ui.chat.ChatViewModel
import com.kaitaz.app.ui.notes.NoteEditScreen
import com.kaitaz.app.ui.notes.NotesListScreen
import com.kaitaz.app.ui.screens.*
import com.kaitaz.app.ui.theme.KaiTazTheme
import com.kaitaz.app.ui.workflow.WorkflowEditScreen
import com.kaitaz.app.ui.workflow.WorkflowHubScreen
import com.kaitaz.app.ui.workflow.WorkflowRunScreen
import com.kaitaz.app.ui.workspaces.WorkspaceDetailScreen
import com.kaitaz.app.ui.workspaces.WorkspacesScreen

class MainActivity : FragmentActivity() {
    private val container: AppContainer get() = (application as KaiTazApp).container
    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val s by container.settings.state.collectAsState()
            KaiTazTheme(mode = s.theme, palette = s.themePalette) {
                AppNav(container, this)
            }
        }
        if (savedInstanceState == null) handleIntent(intent)
        askNotificationOnce()
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleIntent(intent) }
    override fun onStart() { super.onStart(); container.engine.appVisible = true; container.vault.onForeground(container.settings.state.value.privateTimeoutMin) }
    override fun onStop() { super.onStop(); container.engine.appVisible = false; container.vault.backgroundSince = System.currentTimeMillis() }

    private fun askNotificationOnce() {
        if (container.settings.state.value.askedNotificationPermission) return
        container.settings.update { it.copy(askedNotificationPermission = true) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !container.notifier.canPost()) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            FlowShortcut.ACTION -> intent.getStringExtra(FlowShortcut.EXTRA)?.let { container.openFlow.value = it }
            Intent.ACTION_PROCESS_TEXT -> {
                val selected = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.takeIf { it.isNotBlank() } ?: return
                container.share.value = SharePayload("Jelaskan atau ringkas teks berikut:\n\n$selected", emptyList(), selected)
            }
            Intent.ACTION_SEND -> {
                val txt = intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
                val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                if (txt != null || uri != null) container.share.value = SharePayload(txt, listOfNotNull(uri))
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val txt = intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
                val uris = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.toList().orEmpty()
                if (txt != null || uris.isNotEmpty()) container.share.value = SharePayload(txt, uris)
            }
        }
    }

    fun authenticate(title: String, onOk: () -> Unit, onNoLock: () -> Unit, onFail: (String) -> Unit) {
        val auth = BIOMETRIC_WEAK or DEVICE_CREDENTIAL
        if (BiometricManager.from(this).canAuthenticate(auth) != BiometricManager.BIOMETRIC_SUCCESS) { onNoLock(); return }
        BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onOk()
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onFail(errString.toString())
        }).authenticate(BiometricPrompt.PromptInfo.Builder().setTitle(title).setSubtitle("Verifikasi identitas perangkat").setAllowedAuthenticators(auth).build())
    }
}

object Routes {
    const val CHAT = "chat"
    const val SETTINGS = "settings"
    const val PROVIDERS = "providers"
    const val TOOLS = "tools"
    const val WEB = "web"
    const val USAGE = "usage"
    const val PRIVATE = "private"
    const val BOOKMARKS = "bookmarks"
    const val WORKSPACES = "workspaces"
    const val WORKSPACE = "workspace/{id}"
    fun workspace(id: String) = "workspace/$id"
    const val NOTES = "notes"
    const val TOOL_EDIT = "tool/{kind}/{id}"
    fun toolEdit(kind: String, id: String) = "tool/$kind/$id"
    const val NOTE_EDIT = "note/{id}"
    const val WORKFLOWS = "workflows"
    const val SCHEDULED = "scheduled"
    const val WORKFLOW_EDIT = "workflow/{id}"
    const val WORKFLOW_RUN = "wfrun/{wf}/{run}"
    fun noteEdit(id: String) = "note/$id"
    fun workflowEdit(id: String) = "workflow/$id"
    fun workflowRun(wf: String, run: String) = "wfrun/$wf/$run"
}

@Composable
private fun AppNav(container: AppContainer, activity: MainActivity) {
    val nav = rememberNavController()
    val chatVm: ChatViewModel = viewModel { ChatViewModel(container) }
    fun openChat(id: String?, isPriv: Boolean = false, wsId: String? = null) {
        chatVm.openChat(id, isPriv, wsId)
        nav.popBackStack(Routes.CHAT, inclusive = false)
    }
    fun goBack() {
        if (!nav.popBackStack()) {
            nav.navigate(Routes.CHAT) { launchSingleTop = true }
        }
    }

    val openFlow by container.openFlow.collectAsState()
    LaunchedEffect(openFlow) { openFlow?.let { id -> container.openFlow.value = null; nav.navigate(Routes.workflowRun(id, "new")) } }
    val shared by container.share.collectAsState()
    shared?.let { p ->
        ShareTargetSheet(container, p, onClose = { container.share.value = null },
            onChat = { container.share.value = null; container.shareToChat.value = p; nav.popBackStack(Routes.CHAT, inclusive = false) },
            onFlow = { id -> container.share.value = null; container.shareToFlow.value = id to p; nav.navigate(Routes.workflowRun(id, "new")) })
    }

    NavHost(navController = nav, startDestination = Routes.CHAT) {
        composable(Routes.CHAT) { ChatScreen(container, chatVm, activity) { nav.navigate(it) } }
        composable(Routes.SETTINGS) { SettingsScreen(container, activity, onBack = { goBack() }) { nav.navigate(it) } }
        composable(Routes.PROVIDERS) { ProvidersScreen(container, onBack = { nav.popBackStack() }) }
        composable(Routes.TOOLS) { ToolsScreen(container, onBack = { nav.popBackStack() }) { k, id -> nav.navigate(Routes.toolEdit(k, id)) } }
        composable(Routes.WEB) { WebAccessScreen(container, onBack = { nav.popBackStack() }) }
        composable(Routes.USAGE) { UsageScreen(container, onBack = { nav.popBackStack() }) }
        composable(Routes.BOOKMARKS) { BookmarksScreen(container, onBack = { nav.popBackStack() }, onOpenChat = { openChat(it) }) }
        composable(Routes.PRIVATE) { PrivateScreen(container, activity, onBack = { nav.popBackStack() }, onOpenChat = { openChat(it) }, onNewPrivate = { openChat(null, isPriv = true) }) }
        composable(Routes.WORKSPACES) { WorkspacesScreen(container, onBack = { nav.popBackStack() }) { wsId -> nav.navigate(Routes.workspace(wsId)) } }
        composable(Routes.WORKSPACE) { e -> WorkspaceDetailScreen(container, e.arguments?.getString("id").orEmpty(), onBack = { nav.popBackStack() }, onOpenChat = { openChat(it) }, onNewChat = { openChat(null, wsId = it) }, onOpenNote = { nav.navigate(Routes.noteEdit(it)) }) }
        composable(Routes.TOOL_EDIT) { e -> ToolEditScreen(container, e.arguments?.getString("kind") ?: "http", e.arguments?.getString("id") ?: "new", onBack = { nav.popBackStack() }) }
        composable(Routes.NOTES) { NotesListScreen(container, onBack = { nav.popBackStack() }) { nav.navigate(Routes.noteEdit(it)) } }
        composable(Routes.NOTE_EDIT) { e -> NoteEditScreen(container, e.arguments?.getString("id") ?: "new") { nav.popBackStack() } }
        composable(Routes.WORKFLOWS) { WorkflowHubScreen(container, initialTab = 0, onBack = { nav.popBackStack() }, onEdit = { nav.navigate(Routes.workflowEdit(it)) }, onRun = { w, r -> nav.navigate(Routes.workflowRun(w, r)) }) }
        composable(Routes.SCHEDULED) { WorkflowHubScreen(container, initialTab = 1, onBack = { nav.popBackStack() }, onEdit = { nav.navigate(Routes.workflowEdit(it)) }, onRun = { w, r -> nav.navigate(Routes.workflowRun(w, r)) }) }
        composable(Routes.WORKFLOW_EDIT) { e -> WorkflowEditScreen(container, e.arguments?.getString("id") ?: "new", onBack = { nav.popBackStack() }) { wfId -> nav.popBackStack(); nav.navigate(Routes.workflowRun(wfId, "new")) } }
        composable(Routes.WORKFLOW_RUN) { e -> WorkflowRunScreen(container, e.arguments?.getString("wf").orEmpty(), e.arguments?.getString("run") ?: "new", onBack = { nav.popBackStack() }) { cid -> openChat(cid) } }
    }
}
