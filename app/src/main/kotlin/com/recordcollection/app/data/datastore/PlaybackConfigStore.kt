package com.recordcollection.app.data.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import timber.log.Timber

private val Context.playbackConfigDataStore: DataStore<Preferences>
    by preferencesDataStore(name = "playback_config")

class PlaybackConfigStore(private val context: Context) {

    private object Keys {
        val SCROBBLING_ENABLED = booleanPreferencesKey("scrobbling_enabled")
        val EXCLUSIVE_USB_ENABLED = booleanPreferencesKey("exclusive_usb_enabled")
        val FIXED_VOLUME = booleanPreferencesKey("exclusive_fixed_volume")
        val ANDROID_BIT_PERFECT = booleanPreferencesKey("android_bit_perfect")
    }

    val scrobblingEnabled: Flow<Boolean> = context.playbackConfigDataStore.data.map { prefs ->
        prefs[Keys.SCROBBLING_ENABLED] ?: false
    }

    val exclusiveUsbEnabled: Flow<Boolean> = context.playbackConfigDataStore.data.map { prefs ->
        prefs[Keys.EXCLUSIVE_USB_ENABLED] ?: false
    }

    /** Exclusive mode ignores the phone's media volume and sends samples at 100%. */
    val fixedVolume: Flow<Boolean> = context.playbackConfigDataStore.data.map { prefs ->
        prefs[Keys.FIXED_VOLUME] ?: false
    }

    /** Experimental: ask Android (14+) for its own bit-perfect route to the DAC when exclusive mode can't be used. */
    val androidBitPerfect: Flow<Boolean> = context.playbackConfigDataStore.data.map { prefs ->
        prefs[Keys.ANDROID_BIT_PERFECT] ?: false
    }

    suspend fun setAndroidBitPerfect(enabled: Boolean) {
        Timber.tag("[DB]").d("Setting androidBitPerfect=%b", enabled)
        context.playbackConfigDataStore.edit { prefs -> prefs[Keys.ANDROID_BIT_PERFECT] = enabled }
    }

    suspend fun setFixedVolume(fixed: Boolean) {
        Timber.tag("[DB]").d("Setting fixedVolume=%b", fixed)
        context.playbackConfigDataStore.edit { prefs ->
            prefs[Keys.FIXED_VOLUME] = fixed
        }
    }

    suspend fun setExclusiveUsbEnabled(enabled: Boolean) {
        Timber.tag("[DB]").d("Setting exclusiveUsbEnabled=%b", enabled)
        context.playbackConfigDataStore.edit { prefs ->
            prefs[Keys.EXCLUSIVE_USB_ENABLED] = enabled
        }
    }

    suspend fun setScrobblingEnabled(enabled: Boolean) {
        Timber.tag("[DB]").d("Setting scrobblingEnabled=%b", enabled)
        context.playbackConfigDataStore.edit { prefs ->
            prefs[Keys.SCROBBLING_ENABLED] = enabled
        }
    }
}
