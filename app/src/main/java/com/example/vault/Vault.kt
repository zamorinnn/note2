package com.example.vault

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Base64
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

data class Clip(val file: File) {
    val name: String get() = file.name
    val title: String get() = file.nameWithoutExtension.replace('_', ' ')
}

/** Holds the "is the app unlocked" flag. Flipped to false whenever the app leaves the screen. */
object Session {
    var unlocked by mutableStateOf(false)
}

class Vault(ctx: Context) {
    // App-private storage: invisible to Gallery, Google Photos, Files and every other app.
    private val dir = File(ctx.filesDir, "vault").apply { mkdirs() }
    private val photoDir = File(ctx.filesDir, "photos").apply { mkdirs() }
    private val p = ctx.getSharedPreferences("vault_prefs", Context.MODE_PRIVATE)

    var clips by mutableStateOf(emptyList<Clip>())
        private set
    var favs by mutableStateOf(emptySet<String>())
        private set
    var order by mutableStateOf(emptyList<String>())
        private set
    var themeMode by mutableStateOf(0)      // 0 system, 1 light, 2 dark
        private set
    var sortMode by mutableStateOf(0)       // 0 newest, 1 oldest, 2 A-Z, 3 Z-A, 4 my order
        private set
    var autoplay by mutableStateOf(true)
        private set
    var photos by mutableStateOf(emptyList<File>())
        private set

    init {
        favs = p.getStringSet("favs", emptySet())!!.toSet()
        order = (p.getString("order", "") ?: "").split("\u0001").filter { it.isNotEmpty() }
        themeMode = p.getInt("theme", 0)
        sortMode = p.getInt("sort", 0)
        autoplay = p.getBoolean("autoplay", true)
        refresh()
    }

    fun refresh() {
        clips = (dir.listFiles() ?: emptyArray())
            .filter { it.isFile && !it.name.endsWith(".part") }
            .sortedByDescending { it.lastModified() }
            .map { Clip(it) }
        photos = (photoDir.listFiles() ?: emptyArray())
            .filter { it.isFile && !it.name.endsWith(".part") }
            .sortedByDescending { it.lastModified() }
    }

    /** Unique destination file inside the private vault (video) or private photo folder (image). */
    fun targetFile(video: Boolean, name: String): File {
        val d = if (video) dir else photoDir
        var t = File(d, name)
        if (t.exists()) t = File(d, "${System.currentTimeMillis()}_$name")
        return t
    }

    fun deletePhoto(f: File) {
        f.delete()
        refresh()
    }

    // ---------- Sorting ----------

    fun sorted(list: List<Clip>, mode: Int): List<Clip> = when (mode) {
        1 -> list.sortedBy { it.file.lastModified() }
        2 -> list.sortedBy { it.title.lowercase() }
        3 -> list.sortedByDescending { it.title.lowercase() }
        4 -> {
            val idx = order.withIndex().associate { it.value to it.index }
            list.sortedBy { c -> idx[c.name] ?: -1 }   // new videos appear first
        }
        else -> list.sortedByDescending { it.file.lastModified() }
    }

    fun manual(): List<Clip> = sorted(clips, 4)

    private fun saveOrder(names: List<String>) {
        order = names
        p.edit().putString("order", names.joinToString("\u0001")).apply()
    }

    fun move(name: String, delta: Int) {
        val l = manual().map { it.name }.toMutableList()
        val i = l.indexOf(name)
        val j = i + delta
        if (i < 0 || j < 0 || j >= l.size) return
        l.removeAt(i)
        l.add(j, name)
        saveOrder(l)
    }

    fun moveTop(name: String) {
        val l = manual().map { it.name }.toMutableList()
        l.remove(name)
        l.add(0, name)
        saveOrder(l)
    }

    fun setSort(m: Int) { sortMode = m; p.edit().putInt("sort", m).apply() }
    fun setTheme(m: Int) { themeMode = m; p.edit().putInt("theme", m).apply() }
    fun changeAutoplay(v: Boolean) { autoplay = v; p.edit().putBoolean("autoplay", v).apply() }

    // ---------- Import / delete ----------

    /** Returns 0 = failed, 1 = imported, 2 = imported and original deleted. */
    fun importOne(resolver: ContentResolver, uri: Uri): Int {
        return try {
            val raw = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                ?: "video_${System.currentTimeMillis()}.mp4"
            val safe = raw.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            val isImage = resolver.getType(uri)?.startsWith("image/") == true
            val target = targetFile(!isImage, safe)
            val tmp = File(target.parentFile, target.name + ".part")
            resolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            tmp.renameTo(target)
            if (deleteOriginal) {
                val gone = try { DocumentsContract.deleteDocument(resolver, uri) } catch (e: Exception) { false }
                if (gone) 2 else 1
            } else 1
        } catch (e: Exception) {
            0
        }
    }

    fun delete(clip: Clip) {
        clip.file.delete()
        p.edit().remove("pos_${clip.name}").apply()
        if (clip.name in favs) toggleFav(clip.name)
        if (clip.name in order) saveOrder(order - clip.name)
        refresh()
    }

    // ---------- Favourites & resume positions ----------

    fun toggleFav(name: String) {
        favs = if (name in favs) favs - name else favs + name
        p.edit().putStringSet("favs", favs).apply()
    }

    fun getPos(name: String): Long = p.getLong("pos_$name", 0L)
    fun setPos(name: String, ms: Long) { p.edit().putLong("pos_$name", ms).apply() }

    // ---------- Settings ----------

    var bioEnabled: Boolean
        get() = p.getBoolean("bio", true)
        set(v) { p.edit().putBoolean("bio", v).apply() }

    var deleteOriginal: Boolean
        get() = p.getBoolean("delOrig", true)
        set(v) { p.edit().putBoolean("delOrig", v).apply() }

    // ---------- PIN (salted PBKDF2, never stored in plain text) ----------

    val hasPin: Boolean get() = p.contains("hash")

    fun setPin(pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        p.edit()
            .putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("hash", Base64.encodeToString(hash(pin, salt), Base64.NO_WRAP))
            .putInt("fails", 0).putLong("lockedUntil", 0L)
            .apply()
    }

    fun checkPin(pin: String): Boolean {
        val salt = Base64.decode(p.getString("salt", "") ?: "", Base64.NO_WRAP)
        val want = Base64.decode(p.getString("hash", "") ?: "", Base64.NO_WRAP)
        val ok = MessageDigest.isEqual(hash(pin, salt), want)
        if (ok) {
            p.edit().putInt("fails", 0).apply()
        } else {
            val f = p.getInt("fails", 0) + 1
            val lock = if (f >= 5) System.currentTimeMillis() + 30_000L * (f - 4) else 0L
            p.edit().putInt("fails", f).putLong("lockedUntil", lock).apply()
        }
        return ok
    }

    /** Seconds the user must still wait after too many wrong PINs (0 = not locked out). */
    fun lockSeconds(): Long =
        ((p.getLong("lockedUntil", 0L) - System.currentTimeMillis()) / 1000 + 1).coerceAtLeast(0)

    private fun hash(pin: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pin.toCharArray(), salt, 120_000, 256)).encoded
}

object Bio {
    private const val AUTH = BiometricManager.Authenticators.BIOMETRIC_STRONG

    fun available(c: Context) =
        BiometricManager.from(c).canAuthenticate(AUTH) == BiometricManager.BIOMETRIC_SUCCESS

    fun prompt(a: FragmentActivity, ok: () -> Unit) {
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock")
            .setNegativeButtonText("Use PIN")
            .setAllowedAuthenticators(AUTH)
            .build()
        BiometricPrompt(
            a, ContextCompat.getMainExecutor(a),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = ok()
            }
        ).authenticate(info)
    }
}
