package com.kaitaz.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kaitaz.app.AppContainer
import com.kaitaz.app.tools.ToolDef
import com.kaitaz.app.tools.ToolNames
import com.kaitaz.app.tools.ToolParam
import com.kaitaz.app.ui.components.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

private fun kindLabel(k: String) = when (k) { "js" -> "JavaScript"; "mcp" -> "Server MCP"; else -> "HTTP" }

@Composable
fun ToolsScreen(container: AppContainer, onBack: () -> Unit, onEdit: (String, String) -> Unit) {
    val tools by container.toolStore.tools.collectAsState()
    val context = LocalContext.current; val scope = rememberCoroutineScope()
    var addMenu by remember { mutableStateOf(false) }
    var secName by remember { mutableStateOf("") }
    var secVal by remember { mutableStateOf("") }
    var secrets by remember { mutableStateOf(container.keys.secretNames()) }
    var msg by remember { mutableStateOf<String?>(null) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> if (uri != null) msg = runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(container.toolStore.exportJson().toByteArray()) }; "Alat diekspor (tanpa nilai rahasia)." }.getOrElse { it.message } }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) scope.launch { msg = runCatching { val t = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty(); "${container.toolStore.importJson(t)} alat diimpor." }.getOrElse { it.message } } }

    BackScaffold("Alat Buatan Sendiri", onBack, floatingActionButton = {
        Box {
            FloatingActionButton(onClick = { addMenu = true }) { Icon(Icons.Outlined.Add, "Tambah alat") }
            DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                DropdownMenuItem(text = { Text("Alat JavaScript") }, leadingIcon = { Icon(Icons.Outlined.Code, null) }, onClick = { addMenu = false; onEdit("js", "new") })
                DropdownMenuItem(text = { Text("Alat HTTP / Webhook") }, leadingIcon = { Icon(Icons.Outlined.Language, null) }, onClick = { addMenu = false; onEdit("http", "new") })
                DropdownMenuItem(text = { Text("Server MCP") }, leadingIcon = { Icon(Icons.Outlined.Hub, null) }, onClick = { addMenu = false; onEdit("mcp", "new") })
            }
        }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (tools.isEmpty()) Text("Ketuk + untuk membuat alat yang bisa dipanggil AI: skrip JavaScript, panggilan API/webhook, atau semua alat dari sebuah server MCP.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            tools.forEach { d ->
                CardBox(Modifier.clickable { onEdit(d.kind, d.id) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(d.name, fontWeight = FontWeight.SemiBold)
                            Text(kindLabel(d.kind) + when (d.kind) { "mcp" -> " · ${d.mcpTools.count { it.enabled }}/${d.mcpTools.size} alat"; "http" -> " · ${d.method}"; else -> if (d.domains.isEmpty()) " · tanpa internet" else " · ${d.domains.joinToString()}" }, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(d.description.ifBlank { d.url }, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Switch(d.enabled, { container.toolStore.save(d.copy(enabled = it)) })
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { importer.launch(arrayOf("*/*")) }) { Text("Impor") }
                if (tools.isNotEmpty()) OutlinedButton(onClick = { exporter.launch("kaitaz-alat.json") }) { Text("Ekspor") }
            }
            msg?.let { Text(it, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.primary) }
            SectionLabel("Rahasia (token & API key)")
            CardBox {
                Text("Dipakai alat lewat {{secret.NAMA}} di header HTTP, atau app.secret(\"NAMA\") di JavaScript. TAVILY_API_KEY dipakai untuk Cari web.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(secName, { secName = it.uppercase().replace(Regex("[^A-Z0-9_]"), "_") }, label = { Text("NAMA_RAHASIA") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(secVal, { secVal = it }, label = { Text("Nilai") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Button(enabled = secName.isNotBlank() && secVal.isNotBlank(), onClick = { container.keys.setSecret(secName, secVal); secName = ""; secVal = ""; secrets = container.keys.secretNames() }) { Text("Simpan Rahasia") }
                secrets.forEach { n ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(n, fontSize = 12.5.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                        IconButton(onClick = { container.keys.setSecret(n, null); secrets = container.keys.secretNames() }) { Icon(Icons.Outlined.Delete, "Hapus rahasia", Modifier.size(18.dp)) }
                    }
                }
            }
            Spacer(Modifier.height(72.dp))
        }
    }
}

private const val JS_TEMPLATE = """// Dipanggil AI dengan isian "args". Kembalikan teks atau objek.
async function run(args, app) {
  const r = await app.http.get("https://open.er-api.com/v6/latest/" + args.dari);
  if (!r.ok) throw new Error("HTTP " + r.status);
  const kurs = r.json().rates[args.ke];
  return { kurs, hasil: new Decimal(args.jumlah).times(kurs).toFixed(2) };
}"""

@Composable
fun ToolEditScreen(container: AppContainer, kindArg: String, id: String, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val initial = remember(id) {
        container.toolStore.tools.value.firstOrNull { it.id == id } ?: when (kindArg) {
            "js" -> ToolDef(container.toolStore.newId(), "konversi_kurs", "Konversi mata uang dengan kurs terbaru.", "js", confirm = false, code = JS_TEMPLATE, domains = listOf("open.er-api.com"),
                params = listOf(ToolParam("jumlah", "number", true, "Jumlah uang"), ToolParam("dari", "string", true, "Kode asal, mis. USD"), ToolParam("ke", "string", true, "Kode tujuan, mis. IDR")))
            "mcp" -> ToolDef(container.toolStore.newId(), "server_mcp", "", "mcp", confirm = true)
            else -> ToolDef(container.toolStore.newId(), "api_lokal", "", "http", confirm = true, allowLocalNetwork = true, url = "http://192.168.1.10:5678/webhook/test")
        }
    }
    val kind = initial.kind
    var name by remember { mutableStateOf(initial.name) }
    var desc by remember { mutableStateOf(initial.description) }
    var confirm by remember { mutableStateOf(initial.confirm) }
    var lan by remember { mutableStateOf(initial.allowLocalNetwork) }
    var url by remember { mutableStateOf(initial.url) }
    var method by remember { mutableStateOf(initial.method) }
    var headers by remember { mutableStateOf(headerText(initial.headersJson)) }
    var body by remember { mutableStateOf(initial.bodyTemplate) }
    var path by remember { mutableStateOf(initial.resultPath) }
    var code by remember { mutableStateOf(initial.code) }
    var domains by remember { mutableStateOf(initial.domains.joinToString("\n")) }
    var token by remember { mutableStateOf(initial.tokenSecret) }
    var mcp by remember { mutableStateOf(initial.mcpTools) }
    val params = remember { mutableStateListOf<ToolParam>().apply { addAll(initial.params) } }
    var testArgs by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val exists = id != "new"

    fun build() = initial.copy(
        name = if (kind == "mcp") name.trim() else ToolNames.sanitize(name), description = desc.trim(), confirm = confirm, allowLocalNetwork = lan, url = url.trim(), method = method,
        headersJson = headerJson(headers), bodyTemplate = body, resultPath = path.trim(), code = code, domains = domains.lines().map { it.trim() }.filter { it.isNotEmpty() },
        tokenSecret = token.trim(), mcpTools = mcp, params = params.filter { it.name.isNotBlank() }.map { it.copy(name = ToolNames.sanitize(it.name)) }
    )
    fun problem(): String? = when {
        name.isBlank() -> "Isi nama alat."
        kind != "mcp" && desc.isBlank() -> "Isi deskripsi: AI memakainya untuk memutuskan kapan alat dipanggil."
        kind == "js" && !Regex("function\\s+run\\s*\\(|run\\s*=").containsMatchIn(code) -> "Kode harus berisi function run(args, app)."
        kind != "js" && !Regex("^(https?://|\\{\\{)").containsMatchIn(url.trim()) -> "URL harus diawali http:// atau https://"
        container.toolStore.tools.value.any { it.id != initial.id && it.name == build().name } -> "Nama ini sudah dipakai alat lain."
        else -> null
    }

    BackScaffold("${if (exists) "Edit" else "Buat"} Alat ${kindLabel(kind)}", onBack, actions = {
        if (exists) IconButton(onClick = { container.toolStore.delete(initial.id); onBack() }) { Icon(Icons.Outlined.Delete, "Hapus alat") }
        TextButton(onClick = { val e = problem(); if (e != null) result = e else { container.toolStore.save(build()); onBack() } }) { Text("Simpan", fontWeight = FontWeight.SemiBold) }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text(if (kind == "mcp") "Nama server" else "Nama (snake_case)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (kind != "mcp") OutlinedTextField(desc, { desc = it }, label = { Text("Kapan AI memakai alat ini?") }, minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth())
            if (kind != "js") OutlinedTextField(url, { url = it }, label = { Text(if (kind == "mcp") "URL endpoint MCP (biasanya …/mcp)" else "URL, boleh memakai {{parameter}}") }, modifier = Modifier.fillMaxWidth())

            if (kind == "mcp") {
                OutlinedTextField(token, { token = it.uppercase() }, label = { Text("Nama rahasia berisi token (opsional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Button(enabled = !busy, onClick = {
                    problem()?.let { result = it; return@Button }
                    busy = true; result = null
                    scope.launch { result = runCatching { val d = container.tools.syncMcp(build()); mcp = d.mcpTools; container.toolStore.save(d); "Terhubung: ${d.mcpTools.size} alat ditemukan dan disimpan." }.getOrElse { "Gagal: ${it.message}" }; busy = false }
                }) { Text(if (busy) "Menghubungkan…" else "Hubungkan & ambil daftar alat") }
                if (mcp.count { it.enabled } > 20) Text("Lebih dari 20 alat aktif bisa membingungkan model kecil. Nyalakan yang perlu saja.", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                mcp.forEachIndexed { i, t ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(t.enabled, { on -> mcp = mcp.toMutableList().also { it[i] = t.copy(enabled = on) } })
                        Column(Modifier.weight(1f)) { Text(t.name, fontSize = 13.5.sp, fontFamily = FontFamily.Monospace); Text(t.description, fontSize = 11.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
            if (kind == "http") {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf("GET", "POST", "PUT", "PATCH", "DELETE").forEach { m -> FilterChip(selected = method == m, onClick = { method = m }, label = { Text(m) }) } }
                OutlinedTextField(headers, { headers = it }, label = { Text("Header, satu per baris") }, placeholder = { Text("Authorization: Bearer {{secret.NAMA}}") }, minLines = 2, maxLines = 6, modifier = Modifier.fillMaxWidth())
                if (method in setOf("POST", "PUT", "PATCH")) OutlinedTextField(body, { body = it }, label = { Text("Isi (body) JSON") }, placeholder = { Text("{\"pesan\": \"{{pesan}}\", \"jumlah\": {{jumlah}}}") }, minLines = 3, maxLines = 12, textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(path, { path = it }, label = { Text("Ambil bagian respons (opsional, mis. data.items)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            if (kind == "js") {
                OutlinedTextField(code, { code = it }, label = { Text("Kode") }, minLines = 10, maxLines = 40, textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, fontSize = 12.5.sp), modifier = Modifier.fillMaxWidth())
                Text("Tersedia: app.http.get/post/put/patch/delete, app.secret(\"NAMA\"), app.log(), Decimal.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(domains, { domains = it }, label = { Text("Domain yang boleh dihubungi, satu per baris (*.contoh.com untuk subdomain, * = semua)") }, minLines = 2, maxLines = 6, modifier = Modifier.fillMaxWidth())
            }
            if (kind != "mcp") {
                Row(verticalAlignment = Alignment.CenterVertically) { SectionLabel("Parameter dari AI", Modifier.weight(1f)); TextButton(onClick = { params.add(ToolParam("", "string", true, "")) }) { Text("+ Tambah") } }
                params.forEachIndexed { i, p ->
                    CardBox {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(p.name, { params[i] = p.copy(name = it) }, label = { Text("Nama") }, singleLine = true, modifier = Modifier.weight(1f))
                            IconButton(onClick = { params.removeAt(i) }) { Icon(Icons.Outlined.Close, "Hapus parameter") }
                        }
                        OutlinedTextField(p.description, { params[i] = p.copy(description = it) }, label = { Text("Penjelasan untuk AI") }, modifier = Modifier.fillMaxWidth())
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            listOf("string" to "teks", "number" to "angka", "integer" to "bulat", "boolean" to "ya/tidak").forEach { (k, l) -> FilterChip(selected = p.type == k, onClick = { params[i] = p.copy(type = k) }, label = { Text(l, fontSize = 11.5.sp) }) }
                            FilterChip(selected = p.required, onClick = { params[i] = p.copy(required = !p.required) }, label = { Text("wajib", fontSize = 11.5.sp) })
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().clickable { confirm = !confirm }, verticalAlignment = Alignment.CenterVertically) { Checkbox(confirm, { confirm = it }); Text("Minta izin sebelum dijalankan", fontSize = 13.5.sp) }
            Row(Modifier.fillMaxWidth().clickable { lan = !lan }, verticalAlignment = Alignment.CenterVertically) { Checkbox(lan, { lan = it }); Text("Boleh mengakses LAN / localhost", fontSize = 13.5.sp) }

            if (kind != "mcp") {
                OutlinedButton(onClick = { testArgs = if (testArgs == null) buildJsonObject { params.filter { it.name.isNotBlank() }.forEach { p -> when (p.type) { "number", "integer" -> put(p.name, 1); "boolean" -> put(p.name, true); else -> put(p.name, "") } } }.toString() else null }) { Text("▷ Coba alat") }
                testArgs?.let { t ->
                    OutlinedTextField(t, { testArgs = it }, label = { Text("Isian contoh (JSON)") }, minLines = 2, maxLines = 6, modifier = Modifier.fillMaxWidth())
                    Button(enabled = !busy, onClick = {
                        problem()?.let { result = it; return@Button }
                        val args = runCatching { Json.parseToJsonElement(t) as JsonObject }.getOrNull() ?: run { result = "Isian contoh bukan objek JSON yang valid."; return@Button }
                        busy = true; result = null
                        scope.launch { result = runCatching { if (kind == "js") container.tools.testJs(build(), args).text else container.tools.testHttp(build(), args).text }.getOrElse { "Error: ${it.message}" }; busy = false }
                    }) { Text(if (busy) "Menjalankan…" else "Jalankan") }
                }
            }
            result?.let { Text(it.take(3000), fontSize = 12.5.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary) }
            Spacer(Modifier.height(40.dp))
        }
    }
}

private fun headerText(json: String): String = runCatching { (Json.parseToJsonElement(json) as JsonObject).entries.joinToString("\n") { (k, v) -> "$k: ${(v as? JsonPrimitive)?.contentOrNull.orEmpty()}" } }.getOrDefault("")
private fun headerJson(text: String): String = buildJsonObject { text.lines().forEach { l -> val i = l.indexOf(':'); if (i > 0) put(l.substring(0, i).trim(), l.substring(i + 1).trim()) } }.toString()
