package com.kaitaz.app.ui.screens

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaitaz.app.AppContainer
import com.kaitaz.app.backup.BackupOptions
import com.kaitaz.app.data.db.ProviderEntity
import com.kaitaz.app.domain.Cost
import com.kaitaz.app.tools.ToolDef
import com.kaitaz.app.ui.MainActivity
import com.kaitaz.app.ui.Routes
import com.kaitaz.app.ui.components.*
import com.kaitaz.app.ui.theme.KaiTazPalettes
import com.kaitaz.app.ui.theme.ThemePaletteOption
import kotlinx.coroutines.launch
import java.util.UUID

// ---------------- PENGATURAN UTAMA (PROVIDER PALING ATAS + KATEGORI BUKA-TUTUP RAPI) ----------------

@Composable
fun SettingsScreen(container: AppContainer, activity: Activity, onBack: () -> Unit, onNavigate: (String) -> Unit) {
    val s by container.settings.state.collectAsState()
    val providers by container.providers.all.collectAsState(initial = emptyList())
    val activeProvider by container.providers.active.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    // Kategori yang sedang dibuka (bawaan null = semua terlipat rapi agar layar lega)
    var openCategory by remember { mutableStateOf<String?>(null) }
    var backupPassword by remember { mutableStateOf("") }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var cloudBusy by remember { mutableStateOf(false) }

    val localExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) scope.launch {
            statusMsg = runCatching {
                val bytes = container.backup.createBackupBytes(BackupOptions(includePrivateChats = s.googleBackupIncludePrivate, password = backupPassword))
                context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                "Backup lokal (${bytes.size / 1024} KB) tersimpan."
            }.getOrElse { "Gagal backup: ${it.message}" }
        }
    }
    val localImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            statusMsg = runCatching {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("File kosong")
                container.backup.restoreBackupBytes(bytes, backupPassword)
            }.getOrElse { "Gagal pulihkan: ${it.message}" }
        }
    }

    val activePaletteLabel = KaiTazPalettes.all.firstOrNull { it.id == s.themePalette }?.label ?: "Terakota Hangat"
    val themeModeLabel = when (s.theme) { "light" -> "Terang"; "dark" -> "Gelap"; else -> "Sistem" }
    val pyEngineInstalled = remember { container.python.engineClient.isInstalled() }

    BackScaffold("Pengaturan", onBack) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 1. PALING ATAS: KARTU PENYEDIA AI & GANTI PROVIDER CEPAT
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth().clickable { onNavigate(Routes.PROVIDERS) },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Outlined.Cloud, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Penyedia AI & API Key", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            val keyOk = activeProvider?.let { container.providers.keyFor(it) != null } == true
                            Text(
                                "${activeProvider?.name ?: "Belum dipilih"} · ${if (keyOk) "API key siap" else "API key belum diisi"}",
                                fontSize = 12.sp,
                                color = if (keyOk) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                            )
                        }
                        FilledTonalButton(
                            onClick = { onNavigate(Routes.PROVIDERS) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("Kelola", fontSize = 12.sp)
                        }
                    }
                    // Quick-switch chips ganti provider 1 ketuk langsung dari atas Pengaturan
                    if (providers.isNotEmpty()) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            providers.forEach { p ->
                                FilterChip(
                                    selected = p.isActive,
                                    onClick = { scope.launch { container.providers.activate(p.id) } },
                                    label = { Text(p.name, fontSize = 12.sp) }
                                )
                            }
                        }
                    }
                }
            }

            // 2. KATEGORI: TAMPILAN & TEMA WARNA (Klik baru terbuka)
            CollapsibleCategoryCard(
                icon = Icons.Outlined.Palette,
                title = "Tampilan & Tema Warna",
                subtitle = "$activePaletteLabel · Mode $themeModeLabel",
                expanded = openCategory == "theme",
                onToggle = { openCategory = if (openCategory == "theme") null else "theme" }
            ) {
                Text("Mode Kecerahan", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("system" to "Sistem", "light" to "Terang", "dark" to "Gelap").forEach { (k, l) ->
                        FilterChip(selected = s.theme == k, onClick = { container.settings.update { it.copy(theme = k) } }, label = { Text(l) })
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("Pilihan Palet Warna (6 Tema)", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                Spacer(Modifier.height(6.dp))
                KaiTazPalettes.all.chunked(2).forEach { rowItems ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        rowItems.forEach { pal ->
                            PaletteSwatchCard(
                                option = pal,
                                selected = s.themePalette == pal.id,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    container.settings.update {
                                        if (pal.id == "obsidian" && it.theme == "light") it.copy(themePalette = pal.id, theme = "dark")
                                        else it.copy(themePalette = pal.id)
                                    }
                                }
                            )
                        }
                    }
                }
            }

            // 3. KATEGORI: AGEN, ALAT & SANDBOX (Klik baru terbuka)
            val policyLabel = when (s.confirmPolicy) { "ask" -> "Tanya dulu"; "auto_approve" -> "Izinkan semua"; else -> "Otomatis baca" }
            CollapsibleCategoryCard(
                icon = Icons.Outlined.SmartToy,
                title = "Agen, Alat & Sandbox Kode",
                subtitle = "$policyLabel · Python Engine: ${if (pyEngineInstalled) "Terpasang" else "Fallback"}",
                expanded = openCategory == "agent",
                onToggle = { openCategory = if (openCategory == "agent") null else "agent" }
            ) {
                Text("Kebijakan Konfirmasi Alat", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("ask" to "Tanya dulu", "read_only" to "Otomatis baca", "auto_approve" to "Izinkan semua").forEach { (k, l) ->
                        FilterChip(selected = s.confirmPolicy == k, onClick = { container.settings.update { it.copy(confirmPolicy = k) } }, label = { Text(l, fontSize = 12.sp) })
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                ToggleRow("Kalkulator Instan (BigDecimal)", "Hitung angka <5 ms tanpa VM", s.toolCalculator) { v -> container.settings.update { it.copy(toolCalculator = v) } }
                ToggleRow("Sandbox JavaScript", "Olah JSON/CSV & logika", s.toolRunJs) { v -> container.settings.update { it.copy(toolRunJs = v) } }
                ToggleRow("Sandbox Python", if (pyEngineInstalled) "Terhubung ke KAI Python Engine (CPython penuh)" else "Mode ringan bawaan (pasang KAI Python Engine untuk NumPy/Pandas)", s.toolRunPython) { v -> container.settings.update { it.copy(toolRunPython = v) } }
                ToggleRow("Catatan Lokal & Memori AI", "Izinkan AI membuat & membaca catatan .md", s.toolNotesMemory) { v -> container.settings.update { it.copy(toolNotesMemory = v) } }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                ToggleRow("Judul Chat Otomatis (Auto-Title)", "Buat judul 3–6 kata setelah balasan pertama", s.autoTitle) { v -> container.settings.update { it.copy(autoTitle = v) } }
                ToggleRow("Ringkasan Otomatis (Auto-Summary)", "Ringkas pesan lama saat melebihi anggaran konteks", s.autoSummary) { v -> container.settings.update { it.copy(autoSummary = v) } }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Text("Batas Max Output Tokens (cegah 402 hold saldo)", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0 to "Default", 2048 to "2K", 4096 to "4K", 8192 to "8K").forEach { (v, l) ->
                        FilterChip(selected = s.maxOutputTokens == v, onClick = { container.settings.update { it.copy(maxOutputTokens = v) } }, label = { Text(l, fontSize = 12.sp) })
                    }
                }
            }

            // 4. KATEGORI: KEAMANAN & OPSI ALLOW (Klik baru terbuka)
            val allowCount = listOf(s.allowWorkflowTools, s.allowCodeInternet, s.allowLocalNetwork, s.allowReadPdfLink, s.toolsInPrivate).count { it }
            CollapsibleCategoryCard(
                icon = Icons.Outlined.Security,
                title = "Keamanan & Opsi Allow",
                subtitle = "$allowCount dari 5 pelonggaran aktif",
                expanded = openCategory == "allow",
                onToggle = { openCategory = if (openCategory == "allow") null else "allow" }
            ) {
                ToggleRow("Izinkan AI memanggil Alur Kerja", "Sakelar global untuk alur opt-in di chat", s.allowWorkflowTools) { v -> container.settings.update { it.copy(allowWorkflowTools = v) } }
                ToggleRow("Izinkan internet di Sandbox Kode", "Aktifkan httpGet() di run_javascript (via NetGuard)", s.allowCodeInternet) { v -> container.settings.update { it.copy(allowCodeInternet = v) } }
                ToggleRow("Izinkan akses LAN / Localhost", "Hubungkan ke Ollama, n8n, Home Assistant lokal", s.allowLocalNetwork) { v -> container.settings.update { it.copy(allowLocalNetwork = v) } }
                ToggleRow("Baca PDF dari Tautan Web", "Ekstrak otomatis tautan .pdf (maks 10 MB)", s.allowReadPdfLink) { v -> container.settings.update { it.copy(allowReadPdfLink = v) } }
                ToggleRow("Izinkan alat internet di Chat Privat", "Secara bawaan dimatikan demi privasi", s.toolsInPrivate) { v -> container.settings.update { it.copy(toolsInPrivate = v) } }
            }

            // 5. KATEGORI: BACKUP LOKAL & GOOGLE DRIVE (Klik baru terbuka)
            CollapsibleCategoryCard(
                icon = Icons.Outlined.CloudUpload,
                title = "Backup Lokal & Google Drive",
                subtitle = s.googleAccountEmail ?: "Lokal saja (Akun Google opsional)",
                expanded = openCategory == "backup",
                onToggle = { openCategory = if (openCategory == "backup") null else "backup" }
            ) {
                Text("Mencadangkan Chat, Catatan Lokal, Ruang Kerja, Alur Kerja & Alat dalam satu arsip terenkripsi AES-256-GCM.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    backupPassword, { backupPassword = it }, label = { Text("Sandi / PIN Enkripsi Backup (opsional)") },
                    visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { localExporter.launch(if (backupPassword.isNotBlank()) "kaitaz-backup.kzt" else "kaitaz-backup.zip") }, modifier = Modifier.weight(1f)) { Text("Ekspor Lokal") }
                    OutlinedButton(onClick = { localImporter.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f)) { Text("Impor Lokal") }
                }
                HorizontalDivider(Modifier.padding(vertical = 10.dp))
                Text("Backup Cloud Google Drive (Serverless)", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                if (s.googleAccountEmail == null) {
                    Text("Opsional — tanpa login aplikasi tetap berjalan 100% lokal.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Button(enabled = !cloudBusy, onClick = {
                        cloudBusy = true; statusMsg = null
                        scope.launch {
                            statusMsg = runCatching { "Terhubung ke ${container.driveBackup.signIn(activity)}" }.getOrElse { it.message }
                            cloudBusy = false
                        }
                    }) { Text("Hubungkan Akun Google") }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(s.googleAccountEmail!!, fontWeight = FontWeight.Medium, fontSize = 13.5.sp)
                            Text("Ruang: ${if (s.googleBackupScope == "appdata") "Folder App Tersembunyi" else "Folder KAI Taz di Drive"}", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { container.driveBackup.signOut(); statusMsg = "Akun Google diputus." }) { Text("Keluar") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                        FilterChip(selected = s.googleBackupScope == "appdata", onClick = { container.settings.update { it.copy(googleBackupScope = "appdata") } }, label = { Text("drive.appdata") })
                        FilterChip(selected = s.googleBackupScope == "file", onClick = { container.settings.update { it.copy(googleBackupScope = "file") } }, label = { Text("drive.file") })
                    }
                    ToggleRow("Backup Otomatis Harian (Wi-Fi)", "Jadwal latar belakang WorkManager", s.googleBackupEnabled) { on ->
                        container.settings.update { it.copy(googleBackupEnabled = on) }
                        container.driveBackup.scheduleAutoBackup(on, s.googleBackupWifiOnly)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                        Button(enabled = !cloudBusy, onClick = {
                            cloudBusy = true; statusMsg = null
                            scope.launch { statusMsg = runCatching { container.driveBackup.uploadNow(backupPassword) }.getOrElse { "Error: ${it.message}" }; cloudBusy = false }
                        }, modifier = Modifier.weight(1f)) { Text("Backup Sekarang") }
                        OutlinedButton(enabled = !cloudBusy, onClick = {
                            cloudBusy = true; statusMsg = null
                            scope.launch { statusMsg = runCatching { container.driveBackup.restoreLatest(backupPassword) }.getOrElse { "Error: ${it.message}" }; cloudBusy = false }
                        }, modifier = Modifier.weight(1f)) { Text("Pulihkan Drive") }
                    }
                }
                statusMsg?.let { Spacer(Modifier.height(6.dp)); Text(it, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.primary) }
            }

            // 6. KATEGORI HALAMAN TERPISAH (Koneksi & Utilitas)
            CardBox {
                NavRow(Icons.Outlined.Build, "Alat Kustom, MCP & Rahasia", "Kelola endpoint HTTP & secret") { onNavigate(Routes.TOOLS) }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                NavRow(Icons.Outlined.Devices, "Akses Remote Companion & PWA", "Pairing 2 langkah, Device Scope, BYOK") { onNavigate(Routes.WEB) }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                NavRow(Icons.Outlined.BarChart, "Pemakaian & Biaya", "Riwayat token dan batas bulanan") { onNavigate(Routes.USAGE) }
            }

            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun CollapsibleCategoryCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, if (expanded) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(icon, null, Modifier.size(21.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
                    Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(
                    if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "Tutup" else "Buka",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp)) {
                    HorizontalDivider(Modifier.padding(bottom = 10.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    content()
                }
            }
        }
    }
}

@Composable
private fun PaletteSwatchCard(option: ThemePaletteOption, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp).clip(CircleShape).background(option.previewBg), contentAlignment = Alignment.Center) {
                Box(Modifier.size(16.dp).clip(CircleShape).background(option.previewPrimary))
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(option.label, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(option.subtitle, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            if (selected) Icon(Icons.Outlined.Check, null, Modifier.size(15.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun NavRow(icon: ImageVector, title: String, sub: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(sub, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ToggleRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            Text(sub, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

// ---------------- PENYEDIA AI & API KEY (UI/UX LEGA & MUDAH GANTI PROVIDER) ----------------

@Composable
fun ProvidersScreen(container: AppContainer, onBack: () -> Unit) {
    val list by container.providers.all.collectAsState(initial = emptyList())
    val active = list.firstOrNull { it.isActive }
    val activeModels by remember(active?.id) {
        if (active != null) container.models.observe(active.id) else kotlinx.coroutines.flow.flowOf(emptyList())
    }.collectAsState(initial = emptyList())

    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<ProviderEntity?>(null) }
    var syncMsg by remember { mutableStateOf<String?>(null) }
    var syncingId by remember { mutableStateOf<String?>(null) }

    fun doSync(p: ProviderEntity) {
        if (syncingId != null) return
        syncingId = p.id; syncMsg = null
        scope.launch {
            val k = container.providers.keyFor(p).orEmpty()
            syncMsg = runCatching {
                val n = container.models.sync(p, k)
                if (!p.isActive) container.providers.activate(p.id)
                "Sinkron $n model dari ${p.name} (otomatis diaktifkan)."
            }.getOrElse { "Gagal sinkron ${p.name}: ${it.message}" }
            syncingId = null
        }
    }

    BackScaffold(
        "Penyedia AI & API Key", onBack,
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { editing = ProviderEntity("prov_" + UUID.randomUUID().toString().take(6), "", "https://") },
                icon = { Icon(Icons.Outlined.Add, null) },
                text = { Text("Tambah") }
            )
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Kartu Penyedia Aktif di paling atas agar langsung terlihat & siap sinkron
            active?.let { p ->
                val hasKey = container.providers.keyFor(p) != null
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.CheckCircle, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(8.dp))
                            Text("Penyedia Aktif", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                            Text("${activeModels.size} model", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                        Text(p.name, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text(p.baseUrl, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            if (hasKey) "✓ API key tersimpan terenkripsi" else "⚠ API key belum diisi — ketuk Edit API Key",
                            fontSize = 12.5.sp,
                            color = if (hasKey) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(
                                enabled = syncingId == null,
                                onClick = { doSync(p) },
                                modifier = Modifier.weight(1f)
                            ) {
                                if (syncingId == p.id) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                                else Text("Sinkron", fontSize = 12.5.sp)
                            }
                            OutlinedButton(
                                enabled = hasKey && syncingId == null,
                                onClick = {
                                    syncingId = "bal_${p.id}"; syncMsg = null
                                    scope.launch {
                                        val k = container.providers.keyFor(p).orEmpty()
                                        syncMsg = runCatching { "${p.name} · ${container.api.fetchBalance(p.baseUrl, k, p.currency).label}" }
                                            .getOrElse { "Cek saldo ${p.name}: ${it.message}" }
                                        syncingId = null
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("Cek Saldo", fontSize = 12.5.sp) }
                            OutlinedButton(onClick = { editing = p }, modifier = Modifier.weight(1f)) {
                                Text("Edit Key", fontSize = 12.5.sp)
                            }
                        }
                    }
                }
            }

            syncMsg?.let {
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
                    Text(it, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(10.dp))
                }
            }

            SectionLabel("Semua Penyedia (Ketuk kartu untuk mengaktifkan)")
            list.forEach { p ->
                val hasKey = container.providers.keyFor(p) != null
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(if (p.isActive) 1.5.dp else 1.dp, if (p.isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth().clickable { scope.launch { container.providers.activate(p.id) } }
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = p.isActive, onClick = { scope.launch { container.providers.activate(p.id) } })
                            Spacer(Modifier.width(4.dp))
                            Column(Modifier.weight(1f)) {
                                Text(p.name, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                Text(p.baseUrl, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Surface(
                                shape = RoundedCornerShape(99.dp),
                                color = if (hasKey) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer
                            ) {
                                Text(
                                    if (hasKey) "Key OK" else "Kosong",
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (hasKey) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(onClick = { editing = p }, modifier = Modifier.weight(1f)) { Text("Edit / Key", fontSize = 12.sp) }
                            OutlinedButton(enabled = syncingId == null, onClick = { doSync(p) }, modifier = Modifier.weight(1f)) {
                                Text(if (syncingId == p.id) "Menyinkron…" else "Sinkron", fontSize = 12.sp)
                            }
                            if (p.id.startsWith("prov_")) {
                                IconButton(onClick = { scope.launch { container.providers.delete(p.id) } }) {
                                    Icon(Icons.Outlined.Delete, "Hapus", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(72.dp))
        }
    }

    editing?.let { p ->
        var name by remember(p.id) { mutableStateOf(p.name) }
        var url by remember(p.id) { mutableStateOf(p.baseUrl) }
        var cur by remember(p.id) { mutableStateOf(p.currency) }
        var key by remember(p.id) { mutableStateOf(container.providers.keyFor(p).orEmpty()) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (p.name.isBlank()) "Penyedia Baru" else "Edit ${p.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Nama Penyedia") }, singleLine = true)
                    OutlinedTextField(url, { url = it }, label = { Text("Base URL (/v1)") }, singleLine = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = cur == "IDR", onClick = { cur = "IDR" }, label = { Text("Mata uang: IDR (Rp)") })
                        FilterChip(selected = cur == "USD", onClick = { cur = "USD" }, label = { Text("USD ($)") })
                    }
                    OutlinedTextField(key, { key = it }, label = { Text("API Key") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && url.isNotBlank(), onClick = {
                    scope.launch { container.providers.save(p.copy(name = name.trim(), baseUrl = url.trim(), currency = cur), key); editing = null }
                }) { Text("Simpan") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Batal") } }
        )
    }
}

// ---------------- ALAT KUSTOM & RAHASIA ----------------

@Composable
fun ToolsScreen(container: AppContainer, onBack: () -> Unit) {
    val tools by container.toolStore.tools.collectAsState()
    var showAdd by remember { mutableStateOf(false) }
    var secName by remember { mutableStateOf("") }
    var secVal by remember { mutableStateOf("") }
    var secrets by remember { mutableStateOf(container.keys.secretNames()) }

    BackScaffold(
        "Alat Kustom & Rahasia", onBack,
        floatingActionButton = { FloatingActionButton(onClick = { showAdd = true }) { Icon(Icons.Outlined.Add, "Tambah alat") } }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionLabel("Alat HTTP / Webhook Kustom (${tools.size})")
            if (tools.isEmpty()) Text("Tambahkan alat HTTP untuk menghubungkan KAI Taz ke API lokal (n8n/Home Assistant) atau publik.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            tools.forEach { d ->
                CardBox {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${d.name} (${d.method})", fontWeight = FontWeight.SemiBold)
                            Text(d.url, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(d.enabled, { container.toolStore.save(d.copy(enabled = it)) })
                        IconButton(onClick = { container.toolStore.delete(d.id) }) { Icon(Icons.Outlined.Delete, "Hapus") }
                    }
                }
            }
            SectionLabel("Penyimpanan Rahasia (app.secret)")
            CardBox {
                OutlinedTextField(secName, { secName = it.uppercase().replace(" ", "_") }, label = { Text("NAMA_RAHASIA (mis. TAVILY_API_KEY)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(secVal, { secVal = it }, label = { Text("Nilai Token / Key") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Button(enabled = secName.isNotBlank() && secVal.isNotBlank(), onClick = {
                    container.keys.setSecret(secName, secVal); secName = ""; secVal = ""; secrets = container.keys.secretNames()
                }) { Text("Simpan Rahasia") }
                if (secrets.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("Tersimpan: ${secrets.joinToString()}", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }

    if (showAdd) {
        var name by remember { mutableStateOf("api_lokal") }
        var desc by remember { mutableStateOf("Panggil endpoint HTTP") }
        var method by remember { mutableStateOf("GET") }
        var url by remember { mutableStateOf("http://192.168.1.10:5678/webhook/test") }
        var allowLan by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text("Alat HTTP Baru") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Nama (snake_case)") }, singleLine = true)
                    OutlinedTextField(desc, { desc = it }, label = { Text("Deskripsi untuk AI") })
                    OutlinedTextField(url, { url = it }, label = { Text("URL") }, singleLine = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("GET", "POST").forEach { m -> FilterChip(selected = method == m, onClick = { method = m }, label = { Text(m) }) }
                    }
                    Row(Modifier.clickable { allowLan = !allowLan }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(allowLan, { allowLan = it }); Text("Izinkan LAN / Localhost")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    container.toolStore.save(ToolDef(container.toolStore.newId(), name.trim(), desc.trim(), "http", true, true, allowLan, url.trim(), method))
                    showAdd = false
                }) { Text("Simpan") }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text("Batal") } }
        )
    }
}

// ---------------- AKSES REMOTE COMPANION & DUAL-MODE PWA ----------------

@Composable
fun WebAccessScreen(container: AppContainer, onBack: () -> Unit) {
    val running by container.web.running.collectAsState()
    val error by container.web.error.collectAsState()
    val pin by container.web.access.pairingPin.collectAsState()
    val devices by container.web.access.devices.collectAsState()
    val pending by container.web.access.pendingApprovals.collectAsState()
    val addrs = remember(running) { container.web.access.addresses() }

    BackScaffold("Companion & PWA", onBack) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CardBox {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Server Lokal KAI Taz", fontWeight = FontWeight.Bold, fontSize = 15.5.sp)
                        Text(if (running) "Aktif di port ${container.web.access.port} (Companion + PWA BYOK)" else "Mati", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(running, { on -> if (on) container.web.start() else container.web.stop() })
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.5.sp) }
                if (running) {
                    Spacer(Modifier.height(10.dp))
                    Text("PIN Pairing 2 Langkah (berlaku 2 menit):", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(pin, fontSize = 28.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(12.dp))
                        TextButton(onClick = { container.web.access.regeneratePin() }) { Text("Ganti PIN") }
                    }
                    Spacer(Modifier.height(6.dp))
                    addrs.forEach { a ->
                        Text("${a.label}: http://${a.host}:${container.web.access.port}", fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }

            pending.forEach { req ->
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Permintaan Pairing Masuk!", fontWeight = FontWeight.Bold)
                        Text("${req.deviceName} (${req.remoteIp}) memasukkan PIN dengan benar. Pilih hak aksesnya:", fontSize = 13.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(onClick = { container.web.access.respondApproval(req.id, "full") }) { Text("Penuh", fontSize = 12.sp) }
                            OutlinedButton(onClick = { container.web.access.respondApproval(req.id, "chat_only") }) { Text("Hanya Chat", fontSize = 12.sp) }
                            TextButton(onClick = { container.web.access.respondApproval(req.id, null) }) { Text("Tolak", fontSize = 12.sp) }
                        }
                    }
                }
            }

            SectionLabel("Perangkat Terpasangkan (${devices.size})")
            if (devices.isEmpty()) Text("Belum ada perangkat terhubung.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            devices.forEach { d ->
                CardBox {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(d.name, fontWeight = FontWeight.SemiBold)
                            Text("Izin: ${d.scope}", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                        }
                        TextButton(onClick = { container.web.access.revoke(d.id) }) { Text("Putuskan", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
    }
}

// ---------------- PEMAKAIAN & CHAT PRIVAT ----------------

@Composable
fun UsageScreen(container: AppContainer, onBack: () -> Unit) {
    val logs by container.chats.observeUsage().collectAsState(initial = emptyList())
    val settings by container.settings.state.collectAsState()

    var useDailyLimit by remember(settings.dailyLimitRp) { mutableStateOf(settings.dailyLimitRp > 0L) }
    var dailyStr by remember(settings.dailyLimitRp) { mutableStateOf(if (settings.dailyLimitRp > 0L) settings.dailyLimitRp.toString() else "10000") }

    var useMonthlyLimit by remember(settings.monthlyLimitRp) { mutableStateOf(settings.monthlyLimitRp > 0L) }
    var monthlyStr by remember(settings.monthlyLimitRp) { mutableStateOf(if (settings.monthlyLimitRp > 0L) settings.monthlyLimitRp.toString() else "50000") }

    var useScheduleLimit by remember(settings.scheduleMonthlyBudgetRp) { mutableStateOf(settings.scheduleMonthlyBudgetRp > 0L) }
    var scheduleStr by remember(settings.scheduleMonthlyBudgetRp) { mutableStateOf(if (settings.scheduleMonthlyBudgetRp > 0L) settings.scheduleMonthlyBudgetRp.toString() else "15000") }

    var savedMsg by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val byProvider = remember(logs) {
        logs.groupBy { it.providerId.ifBlank { "unknown" } }
            .map { (prov, list) ->
                Triple(prov, list.size, list.sumOf { (it.inputTokens + it.outputTokens).toLong() } to list.sumOf { it.costRupiah ?: 0L })
            }
            .sortedByDescending { it.third.second }
    }
    val byModel = remember(logs) {
        logs.groupBy { "${it.modelId} (${it.providerId.ifBlank { "-" }})" }
            .map { (key, list) ->
                Triple(key, list.size, list.sumOf { (it.inputTokens + it.outputTokens).toLong() } to list.sumOf { it.costRupiah ?: 0L })
            }
            .sortedByDescending { it.third.second }
    }

    BackScaffold("Pemakaian & Biaya", onBack) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CardBox {
                Text("Pengaturan Batas Biaya", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text("Aktifkan atau nonaktifkan batas biaya, lalu atur nominal maksimal (Rp).", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(10.dp))

                LimitSettingRow(
                    title = "Batas Biaya Harian",
                    enabled = useDailyLimit,
                    value = dailyStr,
                    onToggle = { useDailyLimit = it; savedMsg = null },
                    onValueChange = { dailyStr = it.filter { ch -> ch.isDigit() }; savedMsg = null }
                )
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                LimitSettingRow(
                    title = "Batas Biaya Bulanan",
                    enabled = useMonthlyLimit,
                    value = monthlyStr,
                    onToggle = { useMonthlyLimit = it; savedMsg = null },
                    onValueChange = { monthlyStr = it.filter { ch -> ch.isDigit() }; savedMsg = null }
                )
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                LimitSettingRow(
                    title = "Batas Jadwal Otomatis / Bulan",
                    enabled = useScheduleLimit,
                    value = scheduleStr,
                    onToggle = { useScheduleLimit = it; savedMsg = null },
                    onValueChange = { scheduleStr = it.filter { ch -> ch.isDigit() }; savedMsg = null }
                )

                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = {
                        val daily = if (useDailyLimit) dailyStr.toLongOrNull()?.coerceAtLeast(0L) ?: 0L else 0L
                        val monthly = if (useMonthlyLimit) monthlyStr.toLongOrNull()?.coerceAtLeast(0L) ?: 0L else 0L
                        val sched = if (useScheduleLimit) scheduleStr.toLongOrNull()?.coerceAtLeast(0L) ?: 0L else 0L
                        container.settings.update {
                            it.copy(
                                dailyLimitRp = daily,
                                monthlyLimitRp = monthly,
                                scheduleMonthlyBudgetRp = sched
                            )
                        }
                        savedMsg = "Tersimpan."
                    }) {
                        Text("Simpan")
                    }
                    if (!savedMsg.isNullOrBlank()) {
                        Text(savedMsg!!, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Ringkasan & Riwayat Pemakaian", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, modifier = Modifier.weight(1f))
                if (logs.isNotEmpty()) {
                    TextButton(onClick = { scope.launch { container.chats.clearUsage() } }) {
                        Text("Reset Riwayat", color = MaterialTheme.colorScheme.error, fontSize = 12.5.sp)
                    }
                }
            }
            if (logs.isEmpty()) {
                Text("Belum ada catatan pemakaian.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                CardBox {
                    Text("Ringkasan per Penyedia", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(6.dp))
                    byProvider.forEach { (prov, count, totals) ->
                        Text("$prov · $count sesi · ${Cost.formatTokens(totals.first)} tok · ${Cost.format(totals.second)}", fontSize = 12.5.sp)
                    }
                }
                CardBox {
                    Text("Ringkasan per Model", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(6.dp))
                    byModel.forEach { (modelKey, count, totals) ->
                        Text("$modelKey · ${count}x · ${Cost.formatTokens(totals.first)} tok · ${Cost.format(totals.second)}", fontSize = 12.5.sp)
                    }
                }
                Text("Detail per Percakapan", fontWeight = FontWeight.Medium, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            logs.forEach { u ->
                CardBox {
                    Text(u.conversationTitle.ifBlank { u.kind }, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text("${u.providerId} · ${u.modelId} · ${Cost.formatTokens((u.inputTokens + u.outputTokens).toLong())} tok · ${Cost.format(u.costRupiah)}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun LimitSettingRow(
    title: String,
    enabled: Boolean,
    value: String,
    onToggle: (Boolean) -> Unit,
    onValueChange: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Medium, fontSize = 13.5.sp)
                Text(if (enabled) "Aktif" else "Nonaktif (tanpa batas)", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = enabled, onCheckedChange = onToggle)
        }
        if (enabled) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                label = { Text("Maksimal (Rp)") },
                prefix = { Text("Rp ") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
fun PrivateScreen(container: AppContainer, activity: MainActivity, onBack: () -> Unit, onOpenChat: (String) -> Unit, onNewPrivate: () -> Unit) {
    var open by remember { mutableStateOf(container.vault.isOpen) }
    val convs by container.chats.observePrivate().collectAsState(initial = emptyList())
    BackScaffold("Chat Privat", onBack, floatingActionButton = {
        if (open) FloatingActionButton(onClick = onNewPrivate) { Icon(Icons.Outlined.Add, "Chat privat baru") }
    }) { pad ->
        if (!open) {
            Column(Modifier.padding(pad).fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Outlined.Lock, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(12.dp))
                Text("Chat Privat Terkunci", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(16.dp))
                Button(onClick = {
                    activity.authenticate("Buka Chat Privat", onOk = { container.vault.open(); open = true }, onNoLock = { container.vault.open(); open = true }, onFail = {})
                }) { Text("Buka dengan Biometrik / PIN") }
            }
        } else {
            Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (convs.isEmpty()) Text("Belum ada chat privat. Ketuk + untuk memulai.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                convs.forEach { cv ->
                    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth().clickable { onOpenChat(cv.id) }) {
                        Text(cv.title, Modifier.padding(14.dp), fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}


// ---------------- PESAN TERSIMPAN (BOOKMARKS) ----------------

@Composable
fun BookmarksScreen(container: AppContainer, onBack: () -> Unit, onOpenChat: (String) -> Unit) {
    val items by container.chats.observeBookmarked().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current

    BackScaffold("Pesan Tersimpan", onBack) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (items.isEmpty()) {
                Text("Belum ada pesan yang disimpan. Ketuk ⋮ › Simpan pesan pada balasan AI mana pun.", fontSize = 13.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items.forEach { m ->
                CardBox {
                    Text(m.content.take(260), fontSize = 13.5.sp, maxLines = 6, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(m.modelId ?: "AI", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                        TextButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(m.content)) }) { Text("Salin", fontSize = 12.sp) }
                        TextButton(onClick = { onOpenChat(m.conversationId) }) { Text("Buka Chat", fontSize = 12.sp) }
                        IconButton(onClick = { scope.launch { container.chats.setBookmark(m.id, false) } }, Modifier.size(30.dp)) {
                            Icon(Icons.Outlined.Delete, "Hapus simpanan", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
}
