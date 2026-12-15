package com.example.vault

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.util.LruCache
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONTokener
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private const val BROWSER_HOME = "https://duckduckgo.com"

/** Finds video and large image URLs in the current page. Returns a JSON string. */
private const val FIND_JS = """(function(){var o=[];
document.querySelectorAll('video').forEach(function(v){var s=v.currentSrc||v.src;if(s)o.push({t:'video',u:s});v.querySelectorAll('source').forEach(function(x){if(x.src)o.push({t:'video',u:x.src});});});
document.querySelectorAll('a[href]').forEach(function(a){if(/\.(mp4|webm|mkv|mov|m4v|3gp)(\?|#|$)/i.test(a.href))o.push({t:'video',u:a.href});});
document.querySelectorAll('img').forEach(function(i){var s=i.currentSrc||i.src;if(s&&i.naturalWidth>=250&&i.naturalHeight>=250)o.push({t:'image',u:s});});
return JSON.stringify(o);})()"""

// ============================================================ downloads (saved only in private app storage)

object Downloads {
    class Task(first: String) {
        var name by mutableStateOf(first)
        var status by mutableStateOf("Starting…")
        var progress by mutableStateOf(0f)     // -1 = unknown size
        var done by mutableStateOf(false)
    }

    val tasks = mutableStateListOf<Task>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val videoExt = setOf("mp4", "webm", "mkv", "mov", "m4v", "3gp", "avi")
    private val imageExt = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "avif")

    private fun kindFromExt(url: String): Int {
        val ext = url.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase()
        return when (ext) {
            in videoExt -> 1
            in imageExt -> 2
            else -> 0
        }
    }

    private fun open(start: String, ua: String?, referer: String?): HttpURLConnection {
        var url = start
        repeat(6) {
            val c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15000
            c.readTimeout = 30000
            if (!ua.isNullOrEmpty()) c.setRequestProperty("User-Agent", ua)
            if (!referer.isNullOrEmpty()) c.setRequestProperty("Referer", referer)
            val ck = CookieManager.getInstance().getCookie(url)
            if (!ck.isNullOrEmpty()) c.setRequestProperty("Cookie", ck)
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (loc == null) throw IOException("Bad redirect")
                url = URL(URL(url), loc).toString()
            } else {
                if (code !in 200..299) {
                    c.disconnect()
                    throw IOException("Server answered $code")
                }
                return c
            }
        }
        throw IOException("Too many redirects")
    }

    /** hint: 0 = unknown, 1 = video, 2 = photo. */
    fun start(vault: Vault, url: String, ua: String?, referer: String?, hint: Int) {
        val t = Task(url.substringBefore('?').substringAfterLast('/').ifEmpty { "download" })
        tasks.add(0, t)
        if (!(url.startsWith("http://") || url.startsWith("https://"))) {
            t.status = "This kind of link can't be saved"
            t.done = true
            return
        }
        scope.launch {
            var tmp: File? = null
            try {
                val c = open(url, ua, referer)
                val ct = (c.contentType ?: "").lowercase()
                if (ct.contains("mpegurl") || url.contains(".m3u8")) {
                    throw IOException("This is a streaming video (HLS) and can't be saved")
                }
                val kind = when {
                    ct.startsWith("video/") -> 1
                    ct.startsWith("image/") -> 2
                    ct.startsWith("text/") -> 0
                    hint != 0 -> hint
                    else -> kindFromExt(url)
                }
                if (kind == 0) throw IOException("Only videos and photos can be saved")

                var name = URLUtil.guessFileName(url, c.getHeaderField("Content-Disposition"), c.contentType)
                name = name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                val ext = name.substringAfterLast('.', "").lowercase()
                val okExt = if (kind == 1) ext in videoExt else ext in imageExt
                if (!okExt) name = name.substringBeforeLast('.', name) + (if (kind == 1) ".mp4" else ".jpg")
                t.name = name

                val target = vault.targetFile(kind == 1, name)
                val part = File(target.parentFile, target.name + ".part")
                tmp = part
                val total = c.contentLengthLong
                if (total <= 0) t.progress = -1f
                t.status = "Downloading…"
                c.inputStream.use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var got = 0L
                        var last = -1
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            got += n
                            if (total > 0) {
                                val pct = (got * 100 / total).toInt()
                                if (pct != last) {
                                    last = pct
                                    t.progress = pct / 100f
                                    t.status = "Downloading $pct%"
                                }
                            }
                        }
                    }
                }
                c.disconnect()
                part.renameTo(target)
                withContext(Dispatchers.Main) { vault.refresh() }
                t.progress = 1f
                t.status = if (kind == 1) "Saved to your videos" else "Saved to your photos"
                t.done = true
            } catch (e: Exception) {
                tmp?.delete()
                t.status = "Failed: ${e.message ?: "unknown error"}"
                t.done = true
            }
        }
    }
}

// ============================================================ browser state

class BrowserState(private val ctx: Context, private val vault: Vault) {
    private var _web: WebView? = null

    var url by mutableStateOf("")
    var progress by mutableStateOf(100)
    var canBack by mutableStateOf(false)
    var imageToSave by mutableStateOf<String?>(null)
    var found by mutableStateOf<List<Pair<Int, String>>?>(null)   // (1 = video, 2 = photo) to url

    val web: WebView
        get() = _web ?: create().also { _web = it }

    @SuppressLint("SetJavaScriptEnabled")
    private fun create(): WebView {
        val w = WebView(ctx)
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val s = request?.url?.scheme ?: ""
                return !(s == "http" || s == "https")
            }

            override fun onPageStarted(view: WebView?, u: String?, favicon: Bitmap?) {
                url = u ?: ""
                canBack = view?.canGoBack() == true
            }

            override fun onPageFinished(view: WebView?, u: String?) {
                url = u ?: ""
                canBack = view?.canGoBack() == true
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progress = newProgress
            }
        }
        // Links that are direct files (video or photo) end up here.
        w.setDownloadListener { u, ua, _, _, _ -> Downloads.start(vault, u, ua, w.url, 0) }
        // Long-press a picture to save it.
        w.setOnLongClickListener {
            val r = w.hitTestResult
            if (r.type == WebView.HitTestResult.IMAGE_TYPE || r.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
                imageToSave = r.extra
                true
            } else {
                false
            }
        }
        w.loadUrl(BROWSER_HOME)
        return w
    }

    fun go(input: String) {
        val t = input.trim()
        if (t.isEmpty()) return
        val target = when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            !t.contains(' ') && t.contains('.') -> "https://$t"
            else -> "https://duckduckgo.com/?q=" + URLEncoder.encode(t, "UTF-8")
        }
        web.loadUrl(target)
    }

    fun findMedia() {
        web.evaluateJavascript(FIND_JS) { raw ->
            val list = mutableListOf<Pair<Int, String>>()
            try {
                val inner = JSONTokener(raw).nextValue()
                if (inner is String) {
                    val arr = JSONArray(inner)
                    val seen = HashSet<String>()
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val u = o.getString("u")
                        if (!(u.startsWith("http://") || u.startsWith("https://"))) continue
                        if (!seen.add(u)) continue
                        list.add(Pair(if (o.getString("t") == "video") 1 else 2, u))
                    }
                }
            } catch (e: Exception) {
                // nothing found
            }
            found = list
        }
    }

    fun save(u: String, hint: Int) {
        Downloads.start(vault, u, web.settings.userAgentString, web.url, hint)
    }

    fun clearData() {
        web.clearHistory()
        web.clearCache(true)
        CookieManager.getInstance().removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()
    }

    fun destroy() {
        _web?.let { w ->
            (w.parent as? ViewGroup)?.removeView(w)
            w.stopLoading()
            w.destroy()
        }
        _web = null
    }
}

// ============================================================ browser screen

@Composable
fun BrowserScreen(vault: Vault, b: BrowserState) {
    val ctx = LocalContext.current
    BackHandler(enabled = b.canBack) { b.web.goBack() }
    var text by remember(b.url) { mutableStateOf(b.url) }
    val loading = b.progress < 100

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { b.web.goBack() }, enabled = b.canBack) {
                Icon(Icons.Filled.ArrowBack, null, tint = if (b.canBack) YT.text else YT.divider)
            }
            TextField(
                value = text, onValueChange = { text = it }, singleLine = true,
                placeholder = { Text("Search or type a web address", color = YT.sub) },
                shape = RoundedCornerShape(24.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = YT.chip, unfocusedContainerColor = YT.chip,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    focusedTextColor = YT.text, unfocusedTextColor = YT.text, cursorColor = YT.text
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, keyboardType = KeyboardType.Uri),
                keyboardActions = KeyboardActions(onGo = { b.go(text) }),
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { if (loading) b.web.stopLoading() else b.web.reload() }) {
                Icon(if (loading) Icons.Filled.Close else Icons.Filled.Refresh, null, tint = YT.text)
            }
        }
        if (loading) {
            LinearProgressIndicator(
                progress = { b.progress / 100f },
                modifier = Modifier.fillMaxWidth().height(2.dp), color = YT.blue, trackColor = Color.Transparent
            )
        }
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Pill("Save videos & photos", icon = Icons.Filled.Search, radius = 50.dp) { b.findMedia() }
            Pill("Home", icon = Icons.Filled.Home, radius = 50.dp) { b.web.loadUrl(BROWSER_HOME) }
            Pill("Clear browsing data", radius = 50.dp) {
                b.clearData()
                Toast.makeText(ctx, "Browsing data cleared", Toast.LENGTH_SHORT).show()
            }
        }
        AndroidView(
            factory = {
                val w = b.web
                (w.parent as? ViewGroup)?.removeView(w)
                w
            },
            modifier = Modifier.weight(1f).fillMaxWidth()
        )
        val recent = Downloads.tasks.take(3)
        if (recent.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().background(YT.chip).padding(horizontal = 12.dp, vertical = 6.dp)) {
                recent.forEach { DownloadRow(it) }
            }
        }
    }

    b.imageToSave?.let { u ->
        AlertDialog(
            onDismissRequest = { b.imageToSave = null },
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text("Save this photo?", color = YT.text) },
            text = { Text("It will be saved only inside this app.", color = YT.sub) },
            confirmButton = { TextButton(onClick = { b.save(u, 2); b.imageToSave = null }) { Text("Save", color = YT.blue) } },
            dismissButton = { TextButton(onClick = { b.imageToSave = null }) { Text("Cancel", color = YT.text) } }
        )
    }

    b.found?.let { list ->
        AlertDialog(
            onDismissRequest = { b.found = null },
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text("Found on this page", color = YT.text) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (list.isEmpty()) {
                        Text(
                            "No downloadable videos or photos found. Streaming videos (blob or HLS) can't be saved this way.",
                            color = YT.sub, fontSize = 14.sp
                        )
                    }
                    list.forEach { (kind, u) ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(if (kind == 1) "Video" else "Photo", color = YT.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    u.substringBefore('?').substringAfterLast('/').take(48),
                                    color = YT.sub, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                            TextButton(onClick = { b.save(u, kind) }) { Text("Save", color = YT.blue) }
                        }
                    }
                }
            },
            confirmButton = {
                if (list.isNotEmpty()) {
                    TextButton(onClick = { list.forEach { b.save(it.second, it.first) }; b.found = null }) {
                        Text("Save all", color = YT.blue)
                    }
                }
            },
            dismissButton = { TextButton(onClick = { b.found = null }) { Text("Close", color = YT.text) } }
        )
    }
}

@Composable
private fun DownloadRow(t: Downloads.Task) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(t.name, color = YT.text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(t.status, color = YT.sub, fontSize = 11.sp, maxLines = 2)
            if (!t.done) {
                if (t.progress >= 0f) {
                    LinearProgressIndicator(
                        progress = { t.progress },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp), color = YT.blue
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp), color = YT.blue
                    )
                }
            }
        }
        if (t.done) {
            TextButton(onClick = { Downloads.tasks.remove(t) }) { Text("Dismiss", color = YT.blue) }
        }
    }
}

// ============================================================ photos

object PhotoCache {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private fun rotated(b: Bitmap, path: String): Bitmap {
        val deg = when (ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (deg == 0f) return b
        val m = Matrix()
        m.postRotate(deg)
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }

    suspend fun load(f: File, maxPx: Int): Bitmap? = withContext(Dispatchers.IO) {
        val key = "${f.path}@$maxPx"
        val hit = cache.get(key)
        if (hit != null) {
            hit
        } else {
            try {
                val o = BitmapFactory.Options()
                o.inJustDecodeBounds = true
                BitmapFactory.decodeFile(f.path, o)
                var s = 1
                while (o.outWidth / (s * 2) >= maxPx || o.outHeight / (s * 2) >= maxPx) s *= 2
                val o2 = BitmapFactory.Options()
                o2.inSampleSize = s
                val raw = BitmapFactory.decodeFile(f.path, o2)
                if (raw == null) {
                    null
                } else {
                    val bmp = try { rotated(raw, f.path) } catch (e: Exception) { raw }
                    cache.put(key, bmp)
                    bmp
                }
            } catch (e: Exception) {
                null
            }
        }
    }
}

@Composable
fun PhotosScreen(vault: Vault) {
    var viewing by remember { mutableStateOf<Int?>(null) }
    var deleteTarget by remember { mutableStateOf<File?>(null) }
    val list = vault.photos

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Text(
                "Photos", color = YT.text, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 12.dp)
            )
            if (list.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "No photos yet.\nSave pictures from the Browse tab,\nor import them with +.",
                        color = YT.sub, fontSize = 16.sp
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    itemsIndexed(list, key = { _, f -> f.name }) { i, f ->
                        val bmp by produceState<Bitmap?>(null, f) { value = PhotoCache.load(f, 400) }
                        Box(Modifier.aspectRatio(1f).background(YT.thumb).clickable { viewing = i }) {
                            bmp?.let {
                                Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            }
                        }
                    }
                }
            }
        }

        val idx = viewing
        if (idx != null && list.isNotEmpty()) {
            PhotoViewer(
                list = list, index = idx,
                onIndex = { viewing = it },
                onClose = { viewing = null },
                onDelete = { deleteTarget = it }
            )
        }
    }

    deleteTarget?.let { f ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text("Delete photo?", color = YT.text) },
            text = { Text("This photo will be deleted permanently from the app.", color = YT.sub) },
            confirmButton = {
                TextButton(onClick = { vault.deletePhoto(f); deleteTarget = null; viewing = null }) {
                    Text("Delete", color = Color(0xFFFF6B6B))
                }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel", color = YT.text) } }
        )
    }
}

@Composable
private fun PhotoViewer(
    list: List<File>, index: Int, onIndex: (Int) -> Unit, onClose: () -> Unit, onDelete: (File) -> Unit
) {
    BackHandler(onBack = onClose)
    val i = index.coerceIn(0, list.size - 1)
    val f = list[i]
    val bmp by produceState<Bitmap?>(null, f) { value = PhotoCache.load(f, 2048) }
    var scale by remember(f) { mutableStateOf(1f) }
    var off by remember(f) { mutableStateOf(Offset.Zero) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        bmp?.let {
            Image(
                it.asImageBitmap(), null,
                Modifier.fillMaxSize()
                    .pointerInput(f) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 5f)
                            off = if (scale > 1f) off + pan else Offset.Zero
                        }
                    }
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = off.x
                        translationY = off.y
                    },
                contentScale = ContentScale.Fit
            )
        }
        Row(Modifier.fillMaxWidth().align(Alignment.TopStart), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, null, tint = Color.White) }
            Spacer(Modifier.weight(1f))
            Text("${i + 1} / ${list.size}", color = Color.White, fontSize = 14.sp)
            IconButton(onClick = { onDelete(f) }) { Icon(Icons.Filled.Delete, null, tint = Color.White) }
        }
        if (i > 0) {
            IconButton(onClick = { onIndex(i - 1) }, modifier = Modifier.align(Alignment.CenterStart)) {
                Icon(Icons.Filled.KeyboardArrowLeft, null, tint = Color.White, modifier = Modifier.size(36.dp))
            }
        }
        if (i < list.size - 1) {
            IconButton(onClick = { onIndex(i + 1) }, modifier = Modifier.align(Alignment.CenterEnd)) {
                Icon(Icons.Filled.KeyboardArrowRight, null, tint = Color.White, modifier = Modifier.size(36.dp))
            }
        }
    }
}
