package com.example.vault

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// ============================================================ helpers

fun fmt(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

fun ago(t: Long): String {
    val s = (System.currentTimeMillis() - t) / 1000
    fun p(n: Long, u: String) = "$n $u${if (n == 1L) "" else "s"} ago"
    return when {
        s < 60 -> "Just now"
        s < 3600 -> p(s / 60, "minute")
        s < 86400 -> p(s / 3600, "hour")
        s < 86400L * 30 -> p(s / 86400, "day")
        s < 86400L * 365 -> p(s / (86400L * 30), "month")
        else -> p(s / (86400L * 365), "year")
    }
}

object Thumbs {
    class Meta(val bmp: Bitmap?, val durationMs: Long)

    private val cache = LruCache<String, Meta>(80)

    suspend fun get(f: File): Meta = withContext(Dispatchers.IO) {
        cache.get(f.path) ?: run {
            val r = MediaMetadataRetriever()
            val m = try {
                r.setDataSource(f.path)
                val d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                Meta(r.getScaledFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 640, 360), d)
            } catch (e: Exception) {
                Meta(null, 0L)
            } finally {
                r.release()
            }
            cache.put(f.path, m)
            m
        }
    }
}

@Composable
fun rememberMeta(file: File): Thumbs.Meta? {
    val m by produceState<Thumbs.Meta?>(null, file) { value = Thumbs.get(file) }
    return m
}

@Composable
fun Thumb(meta: Thumbs.Meta?, savedPos: Long, modifier: Modifier, shape: Shape = RectangleShape) {
    Box(modifier.clip(shape).background(YT.thumb)) {
        meta?.bmp?.let {
            Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        if (meta != null && meta.durationMs > 0) {
            Text(
                fmt(meta.durationMs), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
                    .background(Color(0xCC000000), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            )
            if (savedPos > 0) {
                LinearProgressIndicator(
                    progress = { (savedPos.toFloat() / meta.durationMs).coerceIn(0f, 1f) },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp),
                    color = YtRed, trackColor = Color(0x66FFFFFF)
                )
            }
        }
    }
}

@Composable
fun Avatar(title: String) {
    val colors = listOf(0xFF8E24AA, 0xFF3949AB, 0xFF00897B, 0xFFF4511E, 0xFF6D4C41, 0xFF039BE5, 0xFFD81B60)
    val c = Color(colors[(title.hashCode() and 0x7fffffff) % colors.size])
    Box(Modifier.size(36.dp).clip(CircleShape).background(c), contentAlignment = Alignment.Center) {
        Text(title.firstOrNull()?.uppercase() ?: "?", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun Pill(
    text: String,
    selected: Boolean = false,
    icon: ImageVector? = null,
    iconTint: Color? = null,
    radius: Dp = 10.dp,
    onClick: () -> Unit
) {
    val bg = if (selected) YT.chipSel else YT.chip
    val fg = if (selected) YT.chipSelText else YT.text
    Row(
        Modifier.height(34.dp).clip(RoundedCornerShape(radius)).background(bg)
            .clickable(onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, null, tint = iconTint ?: fg, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, color = fg, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

fun subtitle(clip: Clip, meta: Thumbs.Meta?, fav: Boolean, pos: Long): String {
    val parts = mutableListOf<String>()
    if (meta != null && meta.durationMs > 0) parts += fmt(meta.durationMs)
    parts += ago(clip.file.lastModified())
    if (pos > 0 && meta != null && meta.durationMs > 0) {
        parts += "${(pos * 100 / meta.durationMs).coerceIn(0L, 100L)}% watched"
    }
    if (fav) parts += "Favorite"
    return parts.joinToString(" · ")
}

@Composable
fun VideoCard(clip: Clip, vault: Vault, onClick: () -> Unit, onDelete: () -> Unit) {
    val meta = rememberMeta(clip.file)
    val pos = vault.getPos(clip.name)
    val fav = clip.name in vault.favs
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Thumb(meta, pos, Modifier.fillMaxWidth().aspectRatio(16 / 9f))
        Row(
            Modifier.padding(start = 12.dp, end = 4.dp, top = 12.dp, bottom = 16.dp),
            verticalAlignment = Alignment.Top
        ) {
            Avatar(clip.title)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    clip.title, color = YT.text, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 20.sp
                )
                Text(
                    subtitle(clip, meta, fav, pos), color = YT.sub, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Filled.MoreVert, null, tint = YT.text)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (fav) "Remove from favorites" else "Add to favorites") },
                        onClick = { vault.toggleFav(clip.name); menu = false }
                    )
                    if (vault.sortMode == 4) {
                        DropdownMenuItem(
                            text = { Text("Move to top") },
                            onClick = { vault.moveTop(clip.name); menu = false }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Delete", color = Color(0xFFFF6B6B)) },
                        onClick = { menu = false; onDelete() }
                    )
                }
            }
        }
    }
}

@Composable
fun ConfirmDelete(clip: Clip, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete video?", color = YT.text) },
        text = { Text("\"${clip.title}\" will be deleted permanently from the vault.", color = YT.sub) },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Delete", color = Color(0xFFFF6B6B)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = YT.text) } }
    )
}

// ============================================================ root

@Composable
fun App(act: MainActivity, vault: Vault) {
    Box(Modifier.fillMaxSize().background(YT.bg)) {
        if (!Session.unlocked) {
            LockScreen(act, vault)
        } else {
            var current by remember { mutableStateOf<Clip?>(null) }
            var reordering by remember { mutableStateOf(false) }
            var tab by remember { mutableStateOf(0) }   // 0 home, 1 browse, 2 photos
            val browser = remember { BrowserState(act, vault) }
            DisposableEffect(Unit) { onDispose { browser.destroy() } }
            val c = current
            when {
                c != null -> PlayerScreen(act, vault, c) { current = null }
                reordering -> ReorderScreen(vault) { reordering = false }
                else -> LibraryScreen(act, vault, tab, { tab = it }, browser, { current = it }, { reordering = true })
            }
        }
    }
}

// ============================================================ lock screen

@Composable
fun LockScreen(act: MainActivity, vault: Vault) {
    var pin by remember { mutableStateOf("") }
    var first by remember { mutableStateOf<String?>(null) }
    var msg by remember { mutableStateOf("") }
    val creating = !vault.hasPin
    val canBio = !creating && vault.bioEnabled && Bio.available(act)

    LaunchedEffect(Unit) { if (canBio) Bio.prompt(act) { Session.unlocked = true } }

    fun submit() {
        if (creating) {
            if (first == null) { first = pin; pin = ""; msg = "" }
            else if (first == pin) { vault.setPin(pin); Session.unlocked = true }
            else { msg = "PINs didn't match. Try again."; first = null; pin = "" }
        } else {
            val wait = vault.lockSeconds()
            if (wait > 0) { msg = "Too many attempts. Wait ${wait}s"; pin = ""; return }
            if (vault.checkPin(pin)) {
                Session.unlocked = true
            } else {
                val w = vault.lockSeconds()
                msg = if (w > 0) "Too many attempts. Wait ${w}s" else "Wrong PIN"
                pin = ""
            }
        }
    }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Filled.Lock, null, tint = YT.text, modifier = Modifier.size(36.dp))
        Spacer(Modifier.height(16.dp))
        Text(
            when {
                !creating -> "Welcome back"
                first == null -> "Create a PIN"
                else -> "Confirm your PIN"
            },
            fontSize = 24.sp, color = YT.text, fontWeight = FontWeight.Medium
        )
        Text(if (creating) "4 to 8 digits" else "Enter your PIN", color = YT.sub, fontSize = 14.sp)
        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            repeat(maxOf(4, pin.length)) { i ->
                Box(Modifier.size(14.dp).clip(CircleShape).background(if (i < pin.length) YT.text else YT.chip))
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(msg, color = Color(0xFFFF6B6B), fontSize = 13.sp, modifier = Modifier.height(20.dp))
        Spacer(Modifier.height(12.dp))

        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "", "0", "<")
        keys.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(vertical = 7.dp)) {
                row.forEach { k ->
                    when (k) {
                        "" -> Spacer(Modifier.size(72.dp))
                        "<" -> Key("⌫") { if (pin.isNotEmpty()) pin = pin.dropLast(1) }
                        else -> Key(k) { if (pin.length < 8) pin += k }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = { submit() },
            enabled = pin.length >= 4,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth(0.7f).height(48.dp)
        ) { Text(if (creating && first == null) "Continue" else if (creating) "Save PIN" else "Unlock") }
        if (canBio) {
            TextButton(onClick = { Bio.prompt(act) { Session.unlocked = true } }) {
                Text("Use fingerprint", color = YT.blue)
            }
        }
    }
}

@Composable
private fun Key(label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(72.dp).clip(CircleShape).background(YT.chip).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Text(label, fontSize = 26.sp, color = YT.text) }
}

// ============================================================ library (home feed)

@Composable
fun LibraryScreen(
    act: MainActivity, vault: Vault, tab: Int, onTab: (Int) -> Unit, browser: BrowserState,
    onOpen: (Clip) -> Unit, onReorder: () -> Unit
) {
    val ctx = LocalContext.current
    BackHandler(enabled = tab != 0) { onTab(0) }
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf(0) }   // 0 all, 1 favorites, 2 continue watching
    var showSort by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<Clip?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(OpenVideos()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            var ok = 0
            var removed = 0
            uris.forEachIndexed { i, u ->
                busy = "Importing ${i + 1} of ${uris.size}…"
                when (withContext(Dispatchers.IO) { vault.importOne(ctx.contentResolver, u) }) {
                    1 -> ok++
                    2 -> { ok++; removed++ }
                }
            }
            busy = null
            vault.refresh()
            val extra = if (vault.deleteOriginal && removed < ok) " Delete the originals manually." else ""
            Toast.makeText(ctx, "Imported $ok of ${uris.size}.$extra", Toast.LENGTH_LONG).show()
        }
    }
    val startImport = { act.allowLeaving(); picker.launch(arrayOf("video/*", "image/*")) }

    val sortNames = listOf("Newest first", "Oldest first", "Name A–Z", "Name Z–A", "My order")
    val shown = vault.sorted(vault.clips, vault.sortMode).filter { c ->
        (query.isBlank() || c.title.contains(query, true)) && when (filter) {
            1 -> c.name in vault.favs
            2 -> vault.getPos(c.name) > 0
            else -> true
        }
    }

    Scaffold(
        containerColor = YT.bg,
        bottomBar = {
            NavigationBar(containerColor = YT.bg, tonalElevation = 0.dp) {
                val colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = YT.text, selectedTextColor = YT.text,
                    unselectedIconColor = YT.sub, unselectedTextColor = YT.sub,
                    indicatorColor = Color.Transparent
                )
                NavigationBarItem(
                    selected = tab == 0, onClick = { onTab(0) }, colors = colors,
                    icon = { Icon(Icons.Filled.Home, null) }, label = { Text("Home", fontSize = 10.sp) }
                )
                NavigationBarItem(
                    selected = tab == 1, onClick = { onTab(1) }, colors = colors,
                    icon = { Icon(Icons.Filled.Search, null) }, label = { Text("Browse", fontSize = 10.sp) }
                )
                NavigationBarItem(
                    selected = false, onClick = { startImport() }, colors = colors,
                    icon = { Icon(Icons.Filled.AddCircle, null, tint = YT.text, modifier = Modifier.size(38.dp)) }
                )
                NavigationBarItem(
                    selected = tab == 2, onClick = { onTab(2) }, colors = colors,
                    icon = { Icon(Icons.Filled.Star, null) }, label = { Text("Photos", fontSize = 10.sp) }
                )
                NavigationBarItem(
                    selected = false, onClick = { showSettings = true }, colors = colors,
                    icon = { Icon(Icons.Filled.Person, null) }, label = { Text("You", fontSize = 10.sp) }
                )
            }
        }
    ) { pad ->
        Column(Modifier.padding(pad)) {
          when (tab) {
            1 -> BrowserScreen(vault, browser)
            2 -> PhotosScreen(vault)
            else -> {
            // ---- top bar
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (searching) {
                    IconButton(onClick = { searching = false; query = "" }) {
                        Icon(Icons.Filled.ArrowBack, null, tint = YT.text)
                    }
                    TextField(
                        value = query, onValueChange = { query = it }, singleLine = true,
                        placeholder = { Text("Search videos", color = YT.sub) },
                        shape = RoundedCornerShape(24.dp),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = YT.chip, unfocusedContainerColor = YT.chip,
                            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                            focusedTextColor = YT.text, unfocusedTextColor = YT.text, cursorColor = YT.text
                        ),
                        modifier = Modifier.weight(1f).padding(end = 12.dp)
                    )
                } else {
                    Text(
                        "Library", color = YT.text, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f).padding(start = 12.dp)
                    )
                    IconButton(onClick = { searching = true }) { Icon(Icons.Filled.Search, null, tint = YT.text) }
                    IconButton(onClick = { Session.unlocked = false }) { Icon(Icons.Filled.Lock, null, tint = YT.text) }
                }
            }
            // ---- chips
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Pill("Sort: ${sortNames[vault.sortMode]}", icon = Icons.Filled.List) { showSort = true }
                if (vault.sortMode == 4) Pill("Reorder", icon = Icons.Filled.Edit) { onReorder() }
                Pill("All", selected = filter == 0) { filter = 0 }
                Pill("Favorites", selected = filter == 1) { filter = 1 }
                Pill("Continue watching", selected = filter == 2) { filter = 2 }
            }
            busy?.let {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = YT.text, strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(it, color = YT.sub)
                }
            }
            if (shown.isEmpty() && busy == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (vault.clips.isEmpty()) "Nothing here yet.\nTap + to import videos." else "No videos here.",
                        color = YT.sub, fontSize = 16.sp
                    )
                }
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(shown, key = { it.name }) { clip ->
                        VideoCard(clip, vault, onClick = { onOpen(clip) }, onDelete = { deleteTarget = clip })
                    }
                }
            }
            }
          }
        }
    }

    if (showSort) {
        AlertDialog(
            onDismissRequest = { showSort = false },
            title = { Text("Sort by", color = YT.text) },
            text = {
                Column {
                    sortNames.forEachIndexed { i, n ->
                        Row(
                            Modifier.fillMaxWidth().clickable { vault.setSort(i); showSort = false },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = vault.sortMode == i, onClick = { vault.setSort(i); showSort = false })
                            Text(n, color = YT.text)
                        }
                    }
                    Text(
                        "\"My order\" lets you arrange videos yourself with the Reorder button.",
                        color = YT.sub, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp)
                    )
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { showSort = false }) { Text("Close", color = YT.text) } }
        )
    }
    deleteTarget?.let { t -> ConfirmDelete(t, { vault.delete(t); deleteTarget = null }, { deleteTarget = null }) }
    if (showSettings) SettingsDialog(act, vault) { showSettings = false }
}

// ============================================================ reorder

@Composable
fun ReorderScreen(vault: Vault, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val list = vault.manual()
    Column(Modifier.fillMaxSize().background(YT.bg).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, null, tint = YT.text) }
            Text("Reorder videos", color = YT.text, fontSize = 20.sp, fontWeight = FontWeight.Medium)
        }
        Text(
            "Use the arrows to arrange your videos. Your order is saved automatically.",
            color = YT.sub, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            itemsIndexed(list, key = { _, c -> c.name }) { i, c ->
                val meta = rememberMeta(c.file)
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("${i + 1}", color = YT.sub, fontSize = 13.sp, modifier = Modifier.width(26.dp))
                    Thumb(meta, 0L, Modifier.width(104.dp).aspectRatio(16 / 9f), RoundedCornerShape(8.dp))
                    Text(
                        c.title, color = YT.text, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 10.dp)
                    )
                    IconButton(onClick = { vault.move(c.name, -1) }, enabled = i > 0, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Filled.KeyboardArrowUp, null, tint = if (i > 0) YT.text else YT.divider)
                    }
                    IconButton(onClick = { vault.move(c.name, 1) }, enabled = i < list.size - 1, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Filled.KeyboardArrowDown, null, tint = if (i < list.size - 1) YT.text else YT.divider)
                    }
                }
            }
        }
    }
}

// ============================================================ settings

@Composable
fun SettingsDialog(act: MainActivity, vault: Vault, onClose: () -> Unit) {
    var bio by remember { mutableStateOf(vault.bioEnabled) }
    var del by remember { mutableStateOf(vault.deleteOriginal) }
    var oldPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    val bioAvailable = Bio.available(act)

    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text("Done", color = YT.blue) } },
        title = { Text("Settings", color = YT.text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Appearance", color = YT.sub, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("System", "Light", "Dark").forEachIndexed { i, n ->
                        Pill(n, selected = vault.themeMode == i) { vault.setTheme(i) }
                    }
                }
                if (bioAvailable) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Unlock with fingerprint", color = YT.text, modifier = Modifier.weight(1f))
                        Switch(checked = bio, onCheckedChange = { bio = it; vault.bioEnabled = it })
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Delete original after import", color = YT.text, modifier = Modifier.weight(1f))
                    Switch(checked = del, onCheckedChange = { del = it; vault.deleteOriginal = it })
                }
                HorizontalDivider()
                Text("Change PIN", color = YT.sub, fontSize = 13.sp)
                OutlinedTextField(
                    oldPin, { oldPin = it.filter(Char::isDigit).take(8) }, label = { Text("Current PIN") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
                )
                OutlinedTextField(
                    newPin, { newPin = it.filter(Char::isDigit).take(8) }, label = { Text("New PIN (4–8 digits)") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
                )
                Button(onClick = {
                    msg = when {
                        newPin.length < 4 -> "New PIN must be at least 4 digits"
                        !vault.checkPin(oldPin) -> "Current PIN is wrong"
                        else -> { vault.setPin(newPin); oldPin = ""; newPin = ""; "PIN changed" }
                    }
                }) { Text("Update PIN") }
                if (msg.isNotEmpty()) Text(msg, color = YT.sub, fontSize = 13.sp)
            }
        }
    )
}

// ============================================================ watch page

@Composable
fun PlayerScreen(act: MainActivity, vault: Vault, start: Clip, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    var clip by remember { mutableStateOf(start) }
    var speedIdx by remember { mutableStateOf(1) }
    var loop by remember { mutableStateOf(false) }
    var flash by remember { mutableStateOf<Pair<Boolean, Long>?>(null) }
    var showControls by remember { mutableStateOf(true) }
    var touch by remember { mutableStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    var dragFrac by remember { mutableStateOf<Float?>(null) }
    var pos by remember { mutableStateOf(0L) }
    var dur by remember { mutableStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<Clip?>(null) }
    val speeds = remember { listOf(0.5f, 1f, 1.25f, 1.5f, 2f) }
    val player = remember { ExoPlayer.Builder(ctx).build() }
    val meta = rememberMeta(clip.file)
    val fav = clip.name in vault.favs

    // Suggestions: unwatched + favorites first, then newest. Never includes the current video.
    val recs = vault.clips.filter { it.name != clip.name }.sortedWith(
        compareByDescending<Clip> { (if (it.name in vault.favs) 2 else 0) + (if (vault.getPos(it.name) == 0L) 1 else 0) }
            .thenByDescending { it.file.lastModified() }
    )
    val recsNow by rememberUpdatedState(recs)

    fun save() {
        val d = player.duration
        if (d > 0) {
            val pos = player.currentPosition
            vault.setPos(clip.name, if (pos > d - 3000) 0L else pos)
        }
    }

    fun exitFullscreen() {
        act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        scope.launch {
            delay(1200)
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    BackHandler { if (landscape) exitFullscreen() else onClose() }

    LaunchedEffect(clip) {
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(clip.file)))
        player.prepare()
        val pos = vault.getPos(clip.name)
        if (pos > 0) player.seekTo(pos)
        player.playWhenReady = true
    }
    LaunchedEffect(speedIdx) { player.setPlaybackSpeed(speeds[speedIdx]) }
    LaunchedEffect(loop) { player.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF }
    LaunchedEffect(Unit) { while (true) { delay(3000); if (player.isPlaying) save() } }
    LaunchedEffect(flash) { if (flash != null) { delay(600); flash = null } }
    LaunchedEffect(Unit) {
        while (true) {
            try {
                if (dragFrac == null) pos = player.currentPosition
                dur = if (player.duration > 0) player.duration else 0L
                ended = player.playbackState == Player.STATE_ENDED
                playing = player.playWhenReady && !ended
            } catch (e: Exception) {
                // player already released
            }
            delay(200)
        }
    }
    // Controls fade away by themselves 2.5 s after the last touch, only while playing.
    LaunchedEffect(showControls, touch, playing, dragging) {
        if (showControls && playing && !dragging) {
            delay(2500)
            showControls = false
        }
    }
    LaunchedEffect(landscape) {
        val c = WindowCompat.getInsetsController(act.window, view)
        if (landscape) {
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) {
                    vault.setPos(clip.name, 0L)
                    if (vault.autoplay) recsNow.firstOrNull()?.let { clip = it }
                }
            }
        }
        val observer = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_STOP) { save(); player.pause() }
        }
        player.addListener(listener)
        lifecycle.addObserver(observer)
        onDispose {
            save()
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            player.release()
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            WindowCompat.getInsetsController(act.window, view).show(WindowInsetsCompat.Type.systemBars())
        }
    }

    @Composable
    fun Video(modifier: Modifier) {
        val alpha by animateFloatAsState(if (showControls) 1f else 0f, tween(150), label = "controls")
        val df = dragFrac
        val frac = (df ?: if (dur > 0) pos.toFloat() / dur else 0f).coerceIn(0f, 1f)
        val shownPos = if (df != null) (df * dur).toLong() else pos
        val sidePad = if (landscape) 24.dp else 0.dp

        Box(modifier.background(Color.Black)) {
            AndroidView(
                factory = { c ->
                    PlayerView(c).also { v ->
                        v.player = player
                        v.useController = false          // we draw our own YouTube-style controls
                        v.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            // Tap = show/hide controls. Double-tap left or right half = back or forward 10 seconds.
            Box(
                Modifier.fillMaxSize().pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { showControls = !showControls; touch++ },
                        onDoubleTap = { off ->
                            val right = off.x > size.width / 2f
                            val d = if (right) 10_000L else -10_000L
                            val total = if (player.duration > 0) player.duration else Long.MAX_VALUE
                            player.seekTo((player.currentPosition + d).coerceIn(0L, total))
                            flash = Pair(right, System.currentTimeMillis())
                        }
                    )
                }
            )
            flash?.let { f ->
                Box(Modifier.align(if (f.first) Alignment.CenterEnd else Alignment.CenterStart).padding(horizontal = 40.dp)) {
                    Text(
                        if (f.first) "+10 s" else "−10 s", color = Color.White, fontSize = 16.sp,
                        modifier = Modifier.background(Color(0x66000000), RoundedCornerShape(20.dp))
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            // Thin red line along the bottom while the controls are hidden.
            if (alpha < 1f) {
                Box(
                    Modifier.align(Alignment.BottomStart).fillMaxWidth(frac).height(2.dp)
                        .alpha(1f - alpha).background(YtRed)
                )
            }

            if (alpha > 0f) {
                Box(Modifier.fillMaxSize().alpha(alpha)) {
                    Box(Modifier.fillMaxSize().background(Color(0x55000000)))
                    // top row: collapse arrow + speed
                    Row(
                        Modifier.align(Alignment.TopStart).fillMaxWidth().padding(horizontal = sidePad),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { if (landscape) exitFullscreen() else onClose() }) {
                            Icon(Icons.Filled.KeyboardArrowDown, null, tint = Color.White, modifier = Modifier.size(30.dp))
                        }
                        Spacer(Modifier.weight(1f))
                        Text(
                            speeds[speedIdx].toString().removeSuffix(".0") + "x", color = Color.White, fontSize = 14.sp,
                            modifier = Modifier.clip(RoundedCornerShape(16.dp))
                                .clickable { speedIdx = (speedIdx + 1) % speeds.size; touch++ }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                    // centre play / pause
                    Box(
                        Modifier.align(Alignment.Center).size(60.dp).clip(CircleShape).background(Color(0x66000000))
                            .clickable {
                                if (ended) { player.seekTo(0L); player.play() }
                                else if (playing) player.pause()
                                else player.play()
                                touch++
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        when {
                            ended -> Icon(Icons.Filled.Refresh, null, tint = Color.White, modifier = Modifier.size(34.dp))
                            playing -> PauseIcon()
                            else -> Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(40.dp))
                        }
                    }
                    // bottom: time, fullscreen, thin seek bar on the very edge
                    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 12.dp + sidePad, end = 4.dp + sidePad),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${fmt(shownPos)} / ${fmt(dur)}", color = Color.White, fontSize = 12.sp)
                            Spacer(Modifier.weight(1f))
                            IconButton(
                                onClick = {
                                    if (landscape) exitFullscreen()
                                    else act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                    touch++
                                },
                                modifier = Modifier.size(40.dp)
                            ) { FullscreenIcon() }
                        }
                        SeekBar(frac = frac, active = df != null) { f, finished ->
                            if (!finished) {
                                dragging = true
                                dragFrac = f
                                touch++
                            } else {
                                val target = (f * dur).toLong()
                                player.seekTo(target)
                                pos = target
                                dragFrac = null
                                dragging = false
                                touch++
                            }
                        }
                    }
                }
            }
        }
    }

    if (landscape) {
        Video(Modifier.fillMaxSize())
    } else {
        Column(Modifier.fillMaxSize().background(YT.bg)) {
            Video(Modifier.fillMaxWidth().background(Color.Black).statusBarsPadding().aspectRatio(16 / 9f))
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    Column(Modifier.padding(12.dp)) {
                        Text(clip.title, color = YT.text, fontSize = 18.sp, fontWeight = FontWeight.Medium, lineHeight = 24.sp)
                        Text(
                            subtitle(clip, meta, fav, 0L), color = YT.sub, fontSize = 13.sp,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()).padding(top = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Pill(
                                if (fav) "Favorited" else "Favorite",
                                icon = if (fav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                                iconTint = if (fav) YtRed else null, radius = 50.dp
                            ) { vault.toggleFav(clip.name) }
                            Pill("Speed ${speeds[speedIdx].toString().removeSuffix(".0")}x", radius = 50.dp) {
                                speedIdx = (speedIdx + 1) % speeds.size
                            }
                            Pill("Autoplay ${if (vault.autoplay) "on" else "off"}", selected = vault.autoplay, radius = 50.dp) {
                                vault.changeAutoplay(!vault.autoplay)
                            }
                            Pill("Loop", selected = loop, icon = Icons.Filled.Refresh, radius = 50.dp) { loop = !loop }
                        }
                    }
                    HorizontalDivider(color = YT.divider)
                }
                items(recs, key = { it.name }) { r ->
                    VideoCard(r, vault, onClick = { save(); clip = r }, onDelete = { deleteTarget = r })
                }
            }
        }
    }
    deleteTarget?.let { t -> ConfirmDelete(t, { vault.delete(t); deleteTarget = null }, { deleteTarget = null }) }
}


// ============================================================ player widgets

/** Thin YouTube-style seek bar: red line, small round handle that grows while you drag. */
@Composable
fun SeekBar(frac: Float, active: Boolean, modifier: Modifier = Modifier, onSeek: (Float, Boolean) -> Unit) {
    var last by remember { mutableStateOf(0f) }
    Canvas(
        modifier.fillMaxWidth().height(28.dp)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { o ->
                    val f = (o.x / size.width).coerceIn(0f, 1f)
                    onSeek(f, false)
                    onSeek(f, true)
                })
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { o ->
                        last = (o.x / size.width).coerceIn(0f, 1f)
                        onSeek(last, false)
                    },
                    onDragEnd = { onSeek(last, true) },
                    onDragCancel = { onSeek(last, true) }
                ) { change, _ ->
                    change.consume()
                    last = (change.position.x / size.width).coerceIn(0f, 1f)
                    onSeek(last, false)
                }
            }
    ) {
        val cy = size.height / 2f
        val th = if (active) 5.dp.toPx() else 3.dp.toPx()
        drawRect(color = Color(0x66FFFFFF), topLeft = Offset(0f, cy - th / 2f), size = Size(size.width, th))
        drawRect(color = YtRed, topLeft = Offset(0f, cy - th / 2f), size = Size(size.width * frac, th))
        val rad = if (active) 9.dp.toPx() else 6.dp.toPx()
        drawCircle(color = YtRed, radius = rad, center = Offset((size.width * frac).coerceIn(rad, size.width - rad), cy))
    }
}

@Composable
fun PauseIcon() {
    Canvas(Modifier.size(30.dp)) {
        val w = size.width
        val h = size.height
        drawRect(color = Color.White, topLeft = Offset(w * 0.20f, h * 0.12f), size = Size(w * 0.22f, h * 0.76f))
        drawRect(color = Color.White, topLeft = Offset(w * 0.58f, h * 0.12f), size = Size(w * 0.22f, h * 0.76f))
    }
}

@Composable
fun FullscreenIcon() {
    Canvas(Modifier.size(20.dp)) {
        val sd = size.width
        val t = sd * 0.12f
        val l = sd * 0.36f
        val white = Color.White
        drawRect(white, Offset(0f, 0f), Size(l, t)); drawRect(white, Offset(0f, 0f), Size(t, l))
        drawRect(white, Offset(sd - l, 0f), Size(l, t)); drawRect(white, Offset(sd - t, 0f), Size(t, l))
        drawRect(white, Offset(0f, sd - t), Size(l, t)); drawRect(white, Offset(0f, sd - l), Size(t, l))
        drawRect(white, Offset(sd - l, sd - t), Size(l, t)); drawRect(white, Offset(sd - t, sd - l), Size(t, l))
    }
}
