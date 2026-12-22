package com.kaitaz.app

import android.app.Application
import android.net.Uri
import android.os.Build
import android.util.Log
import com.kaitaz.app.backup.BackupManager
import com.kaitaz.app.backup.GoogleDriveBackup
import com.kaitaz.app.data.db.AppDatabase
import com.kaitaz.app.data.remote.ApiClient
import com.kaitaz.app.data.repo.*
import com.kaitaz.app.data.secure.ApiKeyStore
import com.kaitaz.app.data.secure.PrivateCrypto
import com.kaitaz.app.data.secure.PrivateVault
import com.kaitaz.app.domain.FileExtractor
import com.kaitaz.app.engine.*
import com.kaitaz.app.server.WebServer
import com.kaitaz.app.tools.ToolRegistry
import com.kaitaz.app.tools.ToolStore
import com.kaitaz.app.workflow.*
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json

data class SharePayload(val text: String?, val uris: List<Uri>)

class AppContainer(val app: Application) {
    val json = Json { ignoreUnknownKeys = true; isLenient = true }
    val db = AppDatabase.build(app)
    val api = ApiClient(json)
    val keys = ApiKeyStore(app)
    val privateCrypto = PrivateCrypto(keys)
    val vault = PrivateVault()
    val settings = SettingsStore(app)
    val providers = ProviderRepository(db, keys)
    val models = ModelRepository(db, api)
    val workspaces = WorkspaceRepository(db)
    val notes = NoteRepository(db)
    val chats = ChatRepository(db, privateCrypto)
    val files = FileExtractor(app)
    val notifier = Notifier(app)

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.e("KaiTaz", "Error", e) })
    val sandbox: JsSandbox by lazy { JsSandbox(app) }
    val python: PythonSandbox by lazy { PythonSandbox(app, sandbox) }
    val toolStore: ToolStore by lazy { ToolStore(app) }
    val workflows: WorkflowStore by lazy { WorkflowStore(app) }
    val wfRunner: WorkflowRunner by lazy { WorkflowRunner(this) }
    val wfScheduler: WfScheduler by lazy { WfScheduler(app, this) }
    val tools: ToolRegistry by lazy { ToolRegistry(app.cacheDir, settings, toolStore, keys, files, notes, { sandbox }, { python }, { workflows }, { wfRunner }) }
    val engine: ChatEngine by lazy { ChatEngine(app, this) }
    val backup: BackupManager by lazy { BackupManager(app, this) }
    val driveBackup: GoogleDriveBackup by lazy { GoogleDriveBackup(app, this) }
    val web: WebServer by lazy { WebServer(app, this) }
    val share = MutableStateFlow<SharePayload?>(null)
}

class KaiTazApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        if (currentProcess().endsWith(":preview")) {
            if (Build.VERSION.SDK_INT >= 28) runCatching { android.webkit.WebView.setDataDirectorySuffix("preview") }
            return
        }
        PDFBoxResourceLoader.init(applicationContext)
        container = AppContainer(this)
        container.notifier.ensureChannels()
        container.appScope.launch {
            container.providers.ensureDefaults()
            container.models.seedFallback()
            runCatching { container.wfScheduler.rescheduleAll() }
        }
    }

    private fun currentProcess(): String =
        if (Build.VERSION.SDK_INT >= 28) Application.getProcessName()
        else runCatching { java.io.File("/proc/self/cmdline").readText().trim('\u0000', ' ', '\n') }.getOrDefault(packageName)
}
