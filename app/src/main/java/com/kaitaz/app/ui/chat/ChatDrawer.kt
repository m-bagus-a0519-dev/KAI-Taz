package com.kaitaz.app.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaitaz.app.AppContainer
import com.kaitaz.app.data.db.ConversationEntity
import com.kaitaz.app.domain.Cost
import com.kaitaz.app.ui.Routes
import com.kaitaz.app.ui.components.KaiTazLogo
import com.kaitaz.app.ui.theme.Danger
import java.util.Calendar

@Composable
fun ChatDrawer(
    container: AppContainer,
    currentId: String?,
    onOpen: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onTogglePin: (String) -> Unit,
    onDelete: (String) -> Unit,
    onNavigate: (String) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var selectedTagId by remember { mutableStateOf<String?>(null) }
    var showWorkTools by remember { mutableStateOf(false) }
    var filteredList by remember { mutableStateOf<List<ConversationEntity>?>(null) }
    var renamingChat by remember { mutableStateOf<ConversationEntity?>(null) }
    var deletingChat by remember { mutableStateOf<ConversationEntity?>(null) }

    val convs by container.chats.observeNormal().collectAsState(initial = emptyList())
    val tags by container.chats.observeTags().collectAsState(initial = emptyList())
    val workflows by container.workflows.workflows.collectAsState()
    val activeWfs by container.wfRunner.active.collectAsState()
    val workspaces by container.workspaces.all.collectAsState(initial = emptyList())
    val webRunning by container.web.running.collectAsState()
    val settings by container.settings.state.collectAsState()
    val monthCost by remember {
        val ms = Calendar.getInstance().apply { set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0) }.timeInMillis
        container.chats.observeCostSince(ms)
    }.collectAsState(initial = 0L)

    LaunchedEffect(query, selectedTagId, convs) {
        filteredList = if (query.isBlank() && selectedTagId == null) null
        else container.chats.searchFiltered(query.trim(), selectedTagId)
    }

    val displayed = filteredList ?: convs
    val grouped = remember(displayed) { groupByTime(displayed) }
    val scheduledCount = workflows.count { it.schedule.enabled }

    ModalDrawerSheet(Modifier.widthIn(max = 308.dp), drawerContainerColor = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 12.dp)) {
            // Header ringkas: Logo + Nama + Versi
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                KaiTazLogo(24.dp)
                Spacer(Modifier.width(8.dp))
                Text("KAI Taz", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                Text("v1.2.0", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(10.dp))

            // Baris ikon ringkas (tanpa kotak besar, tanpa tombol Chat Baru, tanpa Alat & MCP)
            Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                CompactIconAction(Icons.Outlined.Cloud, "API", active = false) { onNavigate(Routes.PROVIDERS) }
                CompactIconAction(Icons.Outlined.Devices, "Comp", active = webRunning) { onNavigate(Routes.WEB) }
                CompactIconAction(Icons.Outlined.StarBorder, "Simpan", active = false) { onNavigate(Routes.BOOKMARKS) }
                CompactIconAction(Icons.Outlined.Lock, "Privat", active = false) { onNavigate(Routes.PRIVATE) }
                CompactIconAction(Icons.Outlined.Settings, "Atur", active = false) { onNavigate(Routes.SETTINGS) }
            }

            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)

            // 1 baris ringkas "Alat Kerja" yang bisa dibuka-tutup
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { showWorkTools = !showWorkTools }.padding(horizontal = 8.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.Workspaces, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Alat Kerja", fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                if (activeWfs.isNotEmpty() || scheduledCount > 0) {
                    Text(
                        if (activeWfs.isNotEmpty()) "${activeWfs.size} jalan" else "$scheduledCount jadwal",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 4.dp)
                    )
                }
                Icon(if (showWorkTools) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AnimatedVisibility(visible = showWorkTools) {
                Column(Modifier.padding(start = 6.dp, bottom = 4.dp)) {
                    DrawerMiniItem(Icons.Outlined.AccountTree, "Alur Kerja", if (workflows.isNotEmpty()) "${workflows.size}" else null) { onNavigate(Routes.WORKFLOWS) }
                    DrawerMiniItem(Icons.Outlined.Schedule, "Dijadwalkan", if (scheduledCount > 0) "$scheduledCount" else null) { onNavigate(Routes.SCHEDULED) }
                    DrawerMiniItem(Icons.Outlined.Description, "Catatan Lokal", null) { onNavigate(Routes.NOTES) }
                    DrawerMiniItem(Icons.Outlined.FolderSpecial, "Ruang Kerja", if (workspaces.isNotEmpty()) "${workspaces.size}" else null) { onNavigate(Routes.WORKSPACES) }
                }
            }

            Spacer(Modifier.height(6.dp))

            // Pencarian ramping (judul + isi pesan)
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(16.dp)) },
                trailingIcon = if (query.isNotEmpty()) { { IconButton(onClick = { query = "" }, Modifier.size(28.dp)) { Icon(Icons.Outlined.Close, null, Modifier.size(15.dp)) } } } else null,
                placeholder = { Text("Cari chat & pesan…", fontSize = 13.sp) },
                singleLine = true, shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )

            // Filter #Tag (hanya muncul bila pengguna sudah punya tag)
            if (tags.isNotEmpty()) {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = selectedTagId == null, onClick = { selectedTagId = null }, label = { Text("Semua", fontSize = 11.5.sp) })
                    tags.forEach { t ->
                        FilterChip(selected = selectedTagId == t.id, onClick = { selectedTagId = if (selectedTagId == t.id) null else t.id }, label = { Text("#${t.name}", fontSize = 11.5.sp) })
                    }
                }
            }

            Spacer(Modifier.height(4.dp))

            // Daftar riwayat chat (~75% tinggi layar)
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                if (displayed.isEmpty()) item {
                    Text(if (query.isBlank() && selectedTagId == null) "Belum ada percakapan." else "Tidak ada chat cocok.", Modifier.padding(12.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                grouped.forEach { (section, itemsInGroup) ->
                    item(key = "hdr_$section") {
                        Text(section.uppercase(), fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 3.dp))
                    }
                    items(itemsInGroup, key = { it.id }) { cv ->
                        val selected = cv.id == currentId
                        var rowMenu by remember { mutableStateOf(false) }
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                .clickable { onOpen(cv.id) }.padding(start = 10.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (cv.pinned) { Icon(Icons.Outlined.PushPin, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(5.dp)) }
                            Text(
                                cv.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.5.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            Box {
                                IconButton(onClick = { rowMenu = true }, Modifier.size(26.dp)) {
                                    Icon(Icons.Outlined.MoreVert, "Aksi chat", Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                DropdownMenu(expanded = rowMenu, onDismissRequest = { rowMenu = false }) {
                                    DropdownMenuItem(text = { Text(if (cv.pinned) "Lepas semat" else "Sematkan (Pin)") }, leadingIcon = { Icon(Icons.Outlined.PushPin, null) }, onClick = { rowMenu = false; onTogglePin(cv.id) })
                                    DropdownMenuItem(text = { Text("Ganti judul") }, leadingIcon = { Icon(Icons.Outlined.Edit, null) }, onClick = { rowMenu = false; renamingChat = cv })
                                    HorizontalDivider()
                                    DropdownMenuItem(text = { Text("Hapus chat", color = Danger) }, leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = Danger) }, onClick = { rowMenu = false; deletingChat = cv })
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(Modifier.padding(top = 6.dp, bottom = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)

            // Footer tipis 1 baris: Biaya bulan ini
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onNavigate(Routes.USAGE) }.padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Biaya bulan ini", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text(
                    Cost.format(monthCost) + if (settings.monthlyLimitRp > 0) " / ${Cost.format(settings.monthlyLimitRp)}" else "",
                    fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }

    renamingChat?.let { cv ->
        var txt by remember(cv.id) { mutableStateOf(cv.title) }
        AlertDialog(
            onDismissRequest = { renamingChat = null },
            title = { Text("Ganti Judul Percakapan") },
            text = { OutlinedTextField(txt, { txt = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(enabled = txt.isNotBlank(), onClick = { onRename(cv.id, txt); renamingChat = null }) { Text("Simpan") } },
            dismissButton = { TextButton(onClick = { renamingChat = null }) { Text("Batal") } }
        )
    }

    deletingChat?.let { cv ->
        AlertDialog(
            onDismissRequest = { deletingChat = null },
            title = { Text("Hapus Percakapan?") },
            text = { Text("\"${cv.title}\" beserta semua pesan di dalamnya akan dihapus permanen.") },
            confirmButton = { TextButton(onClick = { onDelete(cv.id); deletingChat = null }) { Text("Hapus", color = Danger) } },
            dismissButton = { TextButton(onClick = { deletingChat = null }) { Text("Batal") } }
        )
    }
}

@Composable
private fun CompactIconAction(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box {
            Icon(icon, label, Modifier.size(20.dp), tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            if (active) {
                Box(Modifier.size(7.dp).align(Alignment.TopEnd).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(label, fontSize = 10.sp, color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
private fun DrawerMiniItem(icon: ImageVector, label: String, badge: String?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(10.dp))
        Text(label, fontSize = 13.sp, modifier = Modifier.weight(1f))
        badge?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

private fun groupByTime(list: List<ConversationEntity>): List<Pair<String, List<ConversationEntity>>> {
    val cal = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
    val todayStart = cal.timeInMillis
    val yesterdayStart = todayStart - 86_400_000L
    val weekStart = todayStart - 7 * 86_400_000L
    val pinned = list.filter { it.pinned }
    val rest = list.filterNot { it.pinned }
    return buildList {
        if (pinned.isNotEmpty()) add("Disematkan" to pinned)
        rest.filter { it.updatedAt >= todayStart }.takeIf { it.isNotEmpty() }?.let { add("Hari ini" to it) }
        rest.filter { it.updatedAt in yesterdayStart until todayStart }.takeIf { it.isNotEmpty() }?.let { add("Kemarin" to it) }
        rest.filter { it.updatedAt in weekStart until yesterdayStart }.takeIf { it.isNotEmpty() }?.let { add("7 Hari Terakhir" to it) }
        rest.filter { it.updatedAt < weekStart }.takeIf { it.isNotEmpty() }?.let { add("Lebih Lama" to it) }
    }
}
