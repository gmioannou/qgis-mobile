package org.qgisplatform.mobile.connection

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

interface ConnectionStore {
    fun load(): PlatformOrigin?
    suspend fun save(origin: PlatformOrigin)
    suspend fun clear()
}

/** Stores only the verified origin. Authentication secrets belong in secure storage later. */
class PreferencesConnectionStore(context: Context) : ConnectionStore {
    private val preferences = context.applicationContext
        .getSharedPreferences("platform_connection", Context.MODE_PRIVATE)

    override fun load(): PlatformOrigin? = preferences.getString("origin", null)?.let {
        runCatching { PlatformOrigin.parse(it) }.getOrNull()
    }

    override suspend fun save(origin: PlatformOrigin) = withContext(Dispatchers.IO) {
        if (!preferences.edit().putString("origin", origin.value).commit()) {
            throw ConnectionFailure(ConnectionError.SAVE_FAILED)
        }
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        if (!preferences.edit().remove("origin").commit()) {
            throw ConnectionFailure(ConnectionError.SAVE_FAILED)
        }
    }
}
