package com.example.util

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * App icons live in Drive, so they normally need the network. Every icon is also
 * written to internal storage and rendered from there, which keeps the store's
 * artwork visible while offline.
 *
 * Files are keyed by package name (not version), so an app that gets a new
 * version keeps showing its last downloaded icon until the next sync refreshes it.
 */
object IconCache {
    private const val TAG = "IconCache"
    private const val DIR = "app_icons"
    private const val AVATAR_PREFIX = "avatar_"

    /** Avatar cache keys already refreshed during this process (app open). */
    private val refreshedAvatars = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private const val PREFS = "icon_cache_prefs"
    private const val KEY_LAST_FULL_REFRESH = "last_full_refresh"

    /**
     * Downloading every icon on each app open gets the device rate limited by Drive
     * (HTTP 403 on all requests), so a full forced refresh runs at most this often.
     * Between rounds only missing or changed icons are fetched.
     */
    private const val FULL_REFRESH_INTERVAL_MS = 6L * 60L * 60L * 1000L

    private val _generation = kotlinx.coroutines.flow.MutableStateFlow(0)

    /** Bumped after a refresh round so visible images re-read their cached files. */
    val generation: kotlinx.coroutines.flow.StateFlow<Int> = _generation.asStateFlow()

    fun notifyCacheUpdated() {
        _generation.value = _generation.value + 1
    }

    /** True when a full forced refresh is allowed (cooldown passed). */
    fun beginRefreshRound(context: Context): Boolean {
        val last = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_FULL_REFRESH, 0L)
        return System.currentTimeMillis() - last > FULL_REFRESH_INTERVAL_MS
    }

    fun endRefreshRound(context: Context, forced: Boolean) {
        if (!forced) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_LAST_FULL_REFRESH, System.currentTimeMillis())
            .apply()
    }

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private fun dir(context: Context): File =
        File(context.filesDir, DIR).apply { if (!exists()) mkdirs() }

    private fun fileFor(context: Context, packageName: String): File =
        File(dir(context), packageName.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".img")

    /** The cached icon file, or null when nothing has been downloaded yet. */
    fun cachedFile(context: Context, packageName: String): File? =
        fileFor(context, packageName).takeIf { it.isFile && it.length() > 0 }

    /** Coil model for an icon: the cached file when present, else the remote URL. */
    fun model(context: Context, packageName: String, iconUrl: String?): Any? =
        cachedFile(context, packageName) ?: iconUrl?.takeIf { it.isNotBlank() }

    /**
     * Downloads [iconUrl] once and keeps it on disk for offline use. A cached icon
     * is re-downloaded only when the app's icon URL changed (new artwork), and an
     * offline failure leaves the previous icon in place.
     */
    suspend fun prefetch(
        context: Context,
        packageName: String,
        iconUrl: String?,
        force: Boolean = false
    ): File? =
        withContext(Dispatchers.IO) {
            val target = fileFor(context, packageName)
            val marker = File(target.parentFile, target.name + ".src")
            val hasIcon = target.isFile && target.length() > 0
            if (!force && hasIcon && (iconUrl.isNullOrBlank() || marker.readSource() == iconUrl)) {
                return@withContext target
            }
            // Avatars are re-downloaded once per app open; the header re-enters
            // composition while its greeting rotates, which must not re-fetch each time.
            val isAvatar = packageName.startsWith(AVATAR_PREFIX)
            if (force && hasIcon && isAvatar && packageName in refreshedAvatars) {
                return@withContext target
            }
            if (iconUrl.isNullOrBlank()) return@withContext if (hasIcon) target else null
            // Two attempts: a refresh fired on reconnect can hit a network that is
            // still settling, and retrying shortly after recovers those icons.
            for (attempt in 0..1) {
                try {
                    client.newCall(Request.Builder().url(iconUrl).build()).execute().use { response ->
                        if (!response.isSuccessful) {
                            Log.w(TAG, "icon HTTP ${response.code} for $packageName")
                            return@withContext null
                        }
                        val bytes = response.body?.bytes() ?: return@withContext null
                        if (bytes.isEmpty()) return@withContext null
                        val temp = File(target.parentFile, target.name + ".tmp")
                        temp.writeBytes(bytes)
                        if (!temp.renameTo(target)) {
                            temp.delete()
                            return@withContext null
                        }
                        try {
                            marker.writeText(iconUrl)
                        } catch (_: Exception) {
                        }
                        // Marked only on success, so a failed refresh (e.g. offline at
                        // open) is retried instead of being skipped for the session.
                        if (isAvatar) refreshedAvatars.add(packageName)
                        return@withContext target
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "icon download failed for $packageName (attempt ${attempt + 1})", e)
                    if (attempt == 0) delay(1200L)
                }
            }
            if (hasIcon) target else null
        }

    private fun File.readSource(): String? = try {
        takeIf { it.isFile }?.readText()
    } catch (_: Exception) {
        null
    }
}
