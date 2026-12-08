package com.example.sitebox

import android.content.Context
import android.content.ContentValues
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.io.InputStream
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

private val Violet = Color(0xFF8B5CF6)
private val Pink = Color(0xFFEC4899)
private val Bg = Brush.verticalGradient(listOf(Color(0xFF140C2B), Color(0xFF0A0A12)))

data class Site(val id: String, val name: String, val url: String, val rev: Int)
data class Note(val id: String, val text: String, val ts: Long)

fun Note.title(): String =
    text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(18) ?: "Без названия"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Violet)) {
                CompositionLocalProvider(LocalContentColor provides Color.White) { App() }
            }
        }
    }
}

// ---------- хранение ----------

private fun loadSites(p: SharedPreferences): List<Site> = runCatching {
    val a = JSONArray(p.getString("sites", "[]"))
    (0 until a.length()).map {
        val o = a.getJSONObject(it)
        Site(o.getString("id"), o.getString("name"), o.getString("url"), o.optInt("rev", 0))
    }
}.getOrDefault(emptyList())

private fun saveSites(p: SharedPreferences, list: List<Site>) {
    val a = JSONArray()
    list.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url).put("rev", it.rev)) }
    p.edit().putString("sites", a.toString()).apply()
}

private fun loadNotes(p: SharedPreferences): List<Note> = runCatching {
    val a = JSONArray(p.getString("notes", "[]"))
    (0 until a.length()).map {
        val o = a.getJSONObject(it)
        Note(o.getString("id"), o.getString("text"), o.optLong("ts", 0))
    }
}.getOrDefault(emptyList())

class NotesState(private val prefs: SharedPreferences) {
    val notes = mutableStateListOf<Note>()
    var selectedId by mutableStateOf<String?>(null)
    val selected: Note? get() = notes.firstOrNull { it.id == selectedId }

    init {
        notes.addAll(loadNotes(prefs))
        val saved = prefs.getString("sel", null)
        selectedId = if (notes.any { it.id == saved }) saved else notes.firstOrNull()?.id
    }

    private fun persist() {
        val a = JSONArray()
        notes.forEach { a.put(JSONObject().put("id", it.id).put("text", it.text).put("ts", it.ts)) }
        prefs.edit().putString("notes", a.toString()).putString("sel", selectedId).apply()
    }
    fun add() {
        val n = Note(UUID.randomUUID().toString(), "", System.currentTimeMillis())
        notes.add(0, n); selectedId = n.id; persist()
    }
    fun select(id: String) { selectedId = id; persist() }
    fun update(id: String, text: String) {
        val i = notes.indexOfFirst { it.id == id }
        if (i >= 0) { notes[i] = notes[i].copy(text = text, ts = System.currentTimeMillis()); persist() }
    }
    fun delete(id: String) {
        notes.removeAll { it.id == id }
        if (selectedId == id) selectedId = notes.firstOrNull()?.id
        persist()
    }
}

// ---------- иконки ----------

private fun iconFile(ctx: Context, id: String) = File(ctx.filesDir, "icon_$id.png")

private fun writeIcon(ctx: Context, id: String, src: Bitmap) {
    val side = minOf(src.width, src.height)
    val square = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
    val out = Bitmap.createScaledBitmap(square, 192, 192, true)
    FileOutputStream(iconFile(ctx, id)).use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
}

private fun decodeUri(ctx: Context, uri: Uri): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    var s = 1
    while (bounds.outWidth / s > 1024 || bounds.outHeight / s > 1024) s *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = s }
    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
}.getOrNull()

private fun fetchFavicon(url: String): Bitmap? = runCatching {
    val host = Uri.parse(url).host ?: error("no host")
    val conn = URL("https://www.google.com/s2/favicons?domain=$host&sz=128").openConnection() as HttpURLConnection
    conn.connectTimeout = 8000
    conn.readTimeout = 8000
    conn.inputStream.use { BitmapFactory.decodeStream(it) }
}.getOrNull()

private fun normalizeUrl(s: String): String {
    val t = s.trim()
    return if (t.startsWith("http://") || t.startsWith("https://")) t else "https://$t"
}

@Composable
fun rememberSiteIcon(site: Site): ImageBitmap? {
    val ctx = LocalContext.current
    return remember(site.id, site.rev) {
        val f = iconFile(ctx, site.id)
        if (f.exists()) BitmapFactory.decodeFile(f.path)?.asImageBitmap() else null
    }
}

// ---------- главный экран ----------

@Composable
fun App() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { ctx.getSharedPreferences("sitebox", Context.MODE_PRIVATE) }
    val sites = remember { mutableStateListOf<Site>().apply { addAll(loadSites(prefs)) } }
    val notes = remember { NotesState(prefs) }
    var tab by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<Site?>(null) }
    var showDialog by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Site?>(null) }

    fun saveSite(existing: Site?, name: String, url: String, icon: Bitmap?, auto: Boolean) {
        val id = existing?.id ?: UUID.randomUUID().toString()
        val clean = normalizeUrl(url)
        var rev = existing?.rev ?: 0
        if (icon != null) { writeIcon(ctx, id, icon); rev++ }
        val host = Uri.parse(clean).host?.removePrefix("www.") ?: clean
        val s = Site(id, name.trim().ifBlank { host }, clean, rev)
        val i = sites.indexOfFirst { it.id == id }
        if (i >= 0) sites[i] = s else sites.add(s)
        saveSites(prefs, sites.toList())
        if (icon == null && auto) scope.launch {
            val bmp = withContext(Dispatchers.IO) { fetchFavicon(clean) }
            if (bmp != null) {
                withContext(Dispatchers.IO) { writeIcon(ctx, id, bmp) }
                val j = sites.indexOfFirst { it.id == id }
                if (j >= 0) { sites[j] = sites[j].copy(rev = sites[j].rev + 1); saveSites(prefs, sites.toList()) }
            }
        }
    }
    fun deleteSite(s: Site) {
        sites.removeAll { it.id == s.id }
        iconFile(ctx, s.id).delete()
        saveSites(prefs, sites.toList())
    }

    val current = open
    if (current != null) {
        BrowserScreen(current, notes) { open = null }
    } else {
        Box(Modifier.fillMaxSize().background(Bg)) {
            Scaffold(
                containerColor = Color.Transparent,
                floatingActionButton = {
                    if (tab == 0) FloatingActionButton(
                        onClick = { editing = null; showDialog = true }, containerColor = Violet
                    ) { Text("＋", fontSize = 26.sp) }
                },
                bottomBar = {
                    NavigationBar(containerColor = Color(0xCC140C2B)) {
                        NavigationBarItem(selected = tab == 0, onClick = { tab = 0 },
                            icon = { Text("🌐", fontSize = 20.sp) }, label = { Text("Сайты") })
                        NavigationBarItem(selected = tab == 1, onClick = { tab = 1 },
                            icon = { Text("📝", fontSize = 20.sp) }, label = { Text("Заметки") })
                    }
                }
            ) { pad ->
                Box(Modifier.padding(pad)) {
                    if (tab == 0) SitesTab(sites, onOpen = { open = it }, onEdit = { editing = it; showDialog = true })
                    else Column(Modifier.fillMaxSize().imePadding().padding(16.dp)) {
                        Text("Заметки", fontSize = 30.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(12.dp))
                        NotesPane(notes, Modifier.fillMaxWidth().weight(1f))
                    }
                }
            }
        }
        if (showDialog) {
            val e = editing
            SiteDialog(
                site = e,
                onDismiss = { showDialog = false },
                onSave = { n, u, ic, auto -> saveSite(e, n, u, ic, auto); showDialog = false },
                onDelete = if (e != null) ({ deleteSite(e); showDialog = false }) else null
            )
        }
    }
}

@Composable
fun SitesTab(sites: List<Site>, onOpen: (Site) -> Unit, onEdit: (Site) -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Text("Мои сайты", fontSize = 30.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
        Text(
            if (sites.isEmpty()) "Нажмите ＋, чтобы добавить первый сайт"
            else "Нажатие — открыть, долгое нажатие — изменить",
            fontSize = 14.sp, color = Color.White.copy(alpha = 0.65f)
        )
        Spacer(Modifier.height(16.dp))
        LazyVerticalGrid(
            columns = GridCells.Adaptive(92.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 90.dp)
        ) {
            items(sites, key = { it.id }) { s -> SiteTile(s, { onOpen(s) }, { onEdit(s) }) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SiteTile(site: Site, onOpen: () -> Unit, onEdit: () -> Unit) {
    val icon = rememberSiteIcon(site)
    Column(
        Modifier.clip(RoundedCornerShape(18.dp)).combinedClickable(onClick = onOpen, onLongClick = onEdit).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        IconTile(site.name, icon, 64.dp)
        Spacer(Modifier.height(6.dp))
        Text(site.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@Composable
fun IconTile(name: String, icon: ImageBitmap?, size: Dp) {
    val colors = listOf(0xFF8B5CF6, 0xFFEC4899, 0xFF06B6D4, 0xFF10B981, 0xFFF59E0B, 0xFFEF4444)
    val shape = RoundedCornerShape(size * 0.28f)
    Box(
        Modifier.size(size).clip(shape)
            .background(if (icon == null) Color(colors[(name.hashCode() and 0x7fffffff) % colors.size]) else Color.White.copy(alpha = 0.1f)),
        contentAlignment = Alignment.Center
    ) {
        if (icon != null) Image(icon, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(name.take(1).uppercase(), fontSize = (size.value * 0.42f).sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun SiteDialog(
    site: Site?, onDismiss: () -> Unit,
    onSave: (String, String, Bitmap?, Boolean) -> Unit, onDelete: (() -> Unit)?
) {
    val ctx = LocalContext.current
    var name by remember { mutableStateOf(site?.name ?: "") }
    var url by remember { mutableStateOf(site?.url ?: "") }
    var picked by remember { mutableStateOf<Bitmap?>(null) }
    var auto by remember { mutableStateOf(site == null) }
    val existing = if (site != null) rememberSiteIcon(site) else null
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) decodeUri(ctx, uri)?.let { picked = it; auto = false }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (site == null) "Новый сайт" else "Изменить сайт") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    IconTile(name.ifBlank { "?" }, picked?.asImageBitmap() ?: existing, 64.dp)
                    OutlinedButton(onClick = {
                        pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }) { Text("🖼 Иконка из галереи") }
                }
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, singleLine = true,
                    label = { Text("Название") }, modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = url, onValueChange = { url = it }, singleLine = true,
                    label = { Text("Адрес (например, youtube.com)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = auto, onCheckedChange = { auto = it })
                    Text("Взять иконку с сайта автоматически", fontSize = 13.sp)
                }
                if (onDelete != null) TextButton(onClick = onDelete) {
                    Text("Удалить сайт", color = Color(0xFFFF8A80))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name, url, picked, auto) }, enabled = url.isNotBlank()) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } }
    )
}

// ---------- заметки ----------

@Composable
fun NotesPane(st: NotesState, modifier: Modifier = Modifier) {
    var confirm by remember { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistChip(onClick = { st.add() }, label = { Text("＋ Новая") })
            st.notes.forEach { n ->
                FilterChip(selected = n.id == st.selectedId, onClick = { st.select(n.id) },
                    label = { Text(n.title(), maxLines = 1) })
            }
        }
        val cur = st.selected
        if (cur == null) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text("Заметок пока нет. Нажмите «＋ Новая»", color = Color.White.copy(alpha = 0.6f))
            }
        } else {
            OutlinedTextField(
                value = cur.text, onValueChange = { st.update(cur.id, it) },
                placeholder = { Text("Пишите здесь…") },
                modifier = Modifier.fillMaxWidth().weight(1f)
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${cur.text.length} символов", fontSize = 12.sp, color = Color.White.copy(alpha = 0.5f))
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { confirm = true }) { Text("Удалить заметку", color = Color(0xFFFF8A80)) }
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Удалить заметку?") },
        confirmButton = {
            TextButton(onClick = { st.selectedId?.let { st.delete(it) }; confirm = false }) { Text("Удалить") }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Отмена") } }
    )
}

// ---------- сохранение фото, GIF и видео с сайтов ----------

data class Found(val url: String, val kind: String, val w: Int, val h: Int, val label: String)

private val VIDEO_EXT = setOf("mp4", "webm", "mov", "m4v", "mkv")
private val IMG_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif")

// Скрипт собирает со страницы адреса картинок, видео и ссылок на файлы.
private val SCAN_JS = """
(function(){
  var out = [];
  function add(u, t, w, h) { if (u) { out.push([String(u), t, w || 0, h || 0]); } }
  var imgs = document.images;
  for (var i = 0; i < imgs.length; i++) {
    var m = imgs[i];
    add(m.currentSrc || m.src, 'img', m.naturalWidth, m.naturalHeight);
  }
  var vids = document.getElementsByTagName('video');
  for (var j = 0; j < vids.length; j++) {
    var v = vids[j];
    add(v.currentSrc || v.src, 'video', v.videoWidth, v.videoHeight);
    var ss = v.getElementsByTagName('source');
    for (var k = 0; k < ss.length; k++) { add(ss[k].src, 'video', 0, 0); }
  }
  var links = document.getElementsByTagName('a');
  for (var n = 0; n < links.length; n++) { add(links[n].href, 'link', 0, 0); }
  var metas = document.getElementsByTagName('meta');
  for (var q = 0; q < metas.length; q++) {
    var p = metas[q].getAttribute('property');
    if (p === 'og:image' || p === 'og:video' || p === 'og:video:url') { add(metas[q].content, 'meta', 0, 0); }
  }
  return JSON.stringify(out);
})()
"""

private fun parseFound(raw: String?): List<Found> {
    if (raw == null || raw == "null") return emptyList()
    val text = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull() ?: return emptyList()
    val arr = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
    val seen = HashSet<String>()
    val out = ArrayList<Found>()
    for (i in 0 until arr.length()) {
        val a = arr.optJSONArray(i) ?: continue
        val url = a.optString(0)
        val tag = a.optString(1)
        val w = a.optInt(2)
        val h = a.optInt(3)
        val okScheme = url.startsWith("http") || url.startsWith("data:") || url.startsWith("blob:")
        if (url.isBlank() || !okScheme || !seen.add(url)) continue
        val low = url.lowercase().substringBefore('#').substringBefore('?')
        val ext = if (url.startsWith("data:")) {
            url.substringAfter("data:").substringBefore(';').substringBefore(',').substringAfter('/')
        } else {
            low.substringAfterLast('.', "")
        }
        if (ext.startsWith("svg")) continue
        val isStream = url.startsWith("blob:") || low.endsWith(".m3u8") || low.endsWith(".mpd")
        val include = when (tag) {
            "img" -> (w >= 100 && h >= 100) || (url.startsWith("data:") && url.length > 2000)
            "video" -> true
            else -> ext in VIDEO_EXT || ext in IMG_EXT
        }
        if (!include) continue
        val kind = when {
            isStream -> "stream"
            tag == "video" || ext in VIDEO_EXT -> "video"
            ext == "gif" -> "gif"
            else -> "image"
        }
        val label = when {
            url.startsWith("data:") -> "встроенное изображение"
            url.startsWith("blob:") -> "видео со страницы"
            else -> (Uri.parse(url).lastPathSegment ?: Uri.parse(url).host ?: url).take(40)
        }
        out.add(Found(url, kind, w, h, label))
    }
    return out.sortedWith(compareBy<Found>({ it.kind == "stream" }).thenByDescending { it.w.toLong() * it.h })
}

/** Скачивает файл с сайта (с куками и Referer страницы) и кладёт его в галерею. Возвращает сообщение. */
private fun downloadAndSave(ctx: Context, url: String, referer: String?, ua: String?, hint: String): String {
    var conn: HttpURLConnection? = null
    return try {
        val input: InputStream
        val ctype: String
        if (url.startsWith("data:")) {
            val head = url.substringBefore(',').removePrefix("data:")
            val payload = url.substringAfter(',')
            ctype = head.substringBefore(';').lowercase()
            val bytes = if (head.contains("base64")) {
                Base64.decode(payload, Base64.DEFAULT)
            } else {
                Uri.decode(payload).toByteArray()
            }
            input = ByteArrayInputStream(bytes)
        } else {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 15000
            c.readTimeout = 30000
            c.instanceFollowRedirects = true
            if (ua != null) c.setRequestProperty("User-Agent", ua)
            if (referer != null) c.setRequestProperty("Referer", referer)
            val cookie = CookieManager.getInstance().getCookie(url)
            if (cookie != null) c.setRequestProperty("Cookie", cookie)
            if (c.responseCode !in 200..299) error("ответ сайта ${c.responseCode}")
            conn = c
            input = c.inputStream
            ctype = c.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        }
        input.use { saveStream(ctx, it, ctype, url, hint) }
    } catch (e: Exception) {
        "Не удалось сохранить: ${e.message ?: "ошибка сети"}"
    } finally {
        conn?.disconnect()
    }
}

private fun saveStream(ctx: Context, input: InputStream, ctype: String, url: String, hint: String): String {
    val path = if (url.startsWith("data:")) "" else url.substringBefore('#').substringBefore('?')
    val urlExt = path.substringAfterLast('.', "").lowercase().take(5)
    val isMedia = ctype.startsWith("image/") || ctype.startsWith("video/")
    var mime = if (isMedia) ctype else (MimeTypeMap.getSingleton().getMimeTypeFromExtension(urlExt) ?: "")
    if (!(mime.startsWith("image/") || mime.startsWith("video/"))) {
        if (ctype.startsWith("text/") || ctype.contains("json")) error("сайт отдал страницу, а не файл")
        mime = when (hint) {
            "video" -> "video/mp4"
            "gif" -> "image/gif"
            else -> "image/jpeg"
        }
    }
    val isVideo = mime.startsWith("video/")
    val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: if (isVideo) "mp4" else "jpg"
    val rawBase = if (url.startsWith("data:")) null else Uri.parse(url).lastPathSegment?.substringBeforeLast('.')
    val cleaned = rawBase?.replace(Regex("[^A-Za-z0-9._-]"), "_")?.take(60)
    val base = if (cleaned.isNullOrBlank()) "media_${System.currentTimeMillis()}" else cleaned
    val name = "$base.$ext"
    val folder = if (isVideo) "Movies/SiteBox" else "Pictures/SiteBox"

    return if (Build.VERSION.SDK_INT >= 29) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = if (isVideo) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val uri = ctx.contentResolver.insert(collection, values) ?: error("не удалось создать файл")
        val out = ctx.contentResolver.openOutputStream(uri) ?: error("не удалось записать файл")
        out.use { input.copyTo(it) }
        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        ctx.contentResolver.update(uri, done, null, null)
        "Сохранено в $folder"
    } else {
        val type = if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
        val dir = ctx.getExternalFilesDir(type) ?: error("нет доступа к памяти")
        val f = File(dir, name)
        FileOutputStream(f).use { input.copyTo(it) }
        "Сохранено: ${f.absolutePath}"
    }
}

@Composable
fun MediaPanel(
    list: List<Found>, busyUrl: String?,
    onSave: (Found) -> Unit, onSaveAll: () -> Unit, modifier: Modifier = Modifier
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Найдено на странице: ${list.size}", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (list.any { it.kind != "stream" }) {
                TextButton(onClick = onSaveAll, enabled = busyUrl == null) { Text("Сохранить всё") }
            }
        }
        if (list.isEmpty()) {
            Text(
                "Пока ничего не нашлось. Прокрутите страницу, чтобы всё подгрузилось, и нажмите ⬇ ещё раз.",
                fontSize = 13.sp, color = Color.White.copy(alpha = 0.6f)
            )
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            items(list, key = { it.url }) { f ->
                val kindName = when (f.kind) {
                    "video" -> "видео"
                    "gif" -> "GIF"
                    "stream" -> "потоковое видео, сохранить нельзя"
                    else -> "картинка"
                }
                val size = if (f.w > 0 && f.h > 0) "${f.w}×${f.h} · " else ""
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when (f.kind) {
                            "video" -> "🎬"
                            "gif" -> "🌀"
                            "stream" -> "📡"
                            else -> "🖼"
                        },
                        fontSize = 22.sp
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(f.label, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                        Text(size + kindName, fontSize = 12.sp, color = Color.White.copy(alpha = 0.55f))
                    }
                    if (f.kind == "stream") {
                        Text("нельзя", fontSize = 12.sp, color = Color(0xFFFF8A80))
                    } else if (busyUrl == f.url) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp, color = Color.White)
                    } else {
                        TextButton(onClick = { onSave(f) }, enabled = busyUrl == null) { Text("Сохранить") }
                    }
                }
            }
        }
    }
}

// ---------- встроенный браузер ----------

@Composable
fun BrowserScreen(site: Site, notes: NotesState, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val icon = rememberSiteIcon(site)
    var webView by remember { mutableStateOf<WebView?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var title by remember { mutableStateOf(site.name) }
    var showNotes by remember { mutableStateOf(false) }
    var showMedia by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf<List<Found>>(emptyList()) }
    var busyUrl by remember { mutableStateOf<String?>(null) }
    var pendingImage by remember { mutableStateOf<String?>(null) }

    fun saveMedia(url: String, hint: String) {
        val referer = webView?.url
        val ua = webView?.settings?.userAgentString
        scope.launch {
            busyUrl = url
            val msg = withContext(Dispatchers.IO) { downloadAndSave(ctx, url, referer, ua, hint) }
            busyUrl = null
            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
        }
    }
    fun saveAll() {
        val referer = webView?.url
        val ua = webView?.settings?.userAgentString
        val todo = found.filter { it.kind != "stream" }.take(60)
        scope.launch {
            var ok = 0
            for (f in todo) {
                busyUrl = f.url
                val msg = withContext(Dispatchers.IO) { downloadAndSave(ctx, f.url, referer, ua, f.kind) }
                if (msg.startsWith("Сохранено")) ok++
            }
            busyUrl = null
            Toast.makeText(ctx, "Сохранено файлов: $ok из ${todo.size}", Toast.LENGTH_LONG).show()
        }
    }
    fun scan() {
        webView?.evaluateJavascript(SCAN_JS) { raw ->
            found = parseFound(raw)
            showNotes = false
            showMedia = true
        }
    }

    BackHandler {
        val w = webView
        when {
            showMedia -> showMedia = false
            showNotes -> showNotes = false
            w != null && w.canGoBack() -> w.goBack()
            else -> onClose()
        }
    }
    DisposableEffect(Unit) { onDispose { webView?.destroy() } }

    Column(
        Modifier.fillMaxSize().background(Color(0xFF0B0B14))
            .statusBarsPadding().navigationBarsPadding().imePadding()
    ) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Text("✕", fontSize = 18.sp) }
            IconTile(site.name, icon, 28.dp)
            Spacer(Modifier.width(10.dp))
            Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            IconButton(onClick = { webView?.reload() }) { Text("⟳", fontSize = 20.sp) }
            IconButton(onClick = { if (showMedia) showMedia = false else scan() }) { Text("⬇", fontSize = 20.sp) }
            IconButton(onClick = { showNotes = !showNotes; if (showNotes) showMedia = false }) {
                Text("📝", fontSize = 20.sp)
            }
        }
        if (progress in 1..99) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                factory = { c ->
                    WebView(c).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        settings.mediaPlaybackRequiresUserGesture = false
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webViewClient = WebViewClient()
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView, newProgress: Int) {
                                progress = newProgress
                            }

                            override fun onReceivedTitle(view: WebView, t: String?) {
                                if (!t.isNullOrBlank()) {
                                    title = t
                                }
                            }
                        }
                        setOnLongClickListener {
                            val r = hitTestResult
                            val extra = r.extra
                            val isImg = r.type == WebView.HitTestResult.IMAGE_TYPE ||
                                r.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
                            if (isImg && !extra.isNullOrBlank()) {
                                pendingImage = extra
                                true
                            } else {
                                false
                            }
                        }
                        loadUrl(site.url)
                        webView = this
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
            if (showNotes) {
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.6f)
                        .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                        .background(Color(0xFF16102E)).padding(14.dp)
                ) {
                    NotesPane(notes, Modifier.fillMaxSize())
                }
            }
            if (showMedia) {
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.6f)
                        .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                        .background(Color(0xFF16102E)).padding(14.dp)
                ) {
                    MediaPanel(
                        list = found, busyUrl = busyUrl,
                        onSave = { saveMedia(it.url, it.kind) },
                        onSaveAll = { saveAll() },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }

    val img = pendingImage
    if (img != null) {
        AlertDialog(
            onDismissRequest = { pendingImage = null },
            title = { Text("Сохранить картинку?") },
            text = { Text(img.take(90), maxLines = 3, overflow = TextOverflow.Ellipsis) },
            confirmButton = {
                TextButton(onClick = {
                    pendingImage = null
                    val isGif = img.substringBefore('?').lowercase().endsWith(".gif")
                    saveMedia(img, if (isGif) "gif" else "image")
                }) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { pendingImage = null }) { Text("Отмена") } }
        )
    }
}
