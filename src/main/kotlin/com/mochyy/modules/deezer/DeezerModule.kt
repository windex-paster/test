package com.mochyy.modules.deezer

import android.content.Context
import android.util.Log
import kotlinx.coroutines.*

/**
 * Mochy Module entry point for the Deezer integration.
 *
 * Implements the MochyModule contract and manages:
 *   - ARL token storage & authentication lifecycle
 *   - [DeezerStreamProvider] registration
 *   - Audio cache initialization
 *
 * ### Setup Flow:
 * 1. User enters ARL token in Mochy settings → stored via [setArl]
 * 2. Module calls [DeezerApi.login] to authenticate
 * 3. [DeezerStreamProvider] is attached to the authenticated API
 * 4. Provider becomes available for search & streaming
 */
class DeezerModule {

    // Module metadata — matches MochyModule contract
    val id: String = "com.mochyy.modules.deezer"
    val name: String = "Deezer"
    val version: String = "1.0.0"
    val versionCode: Int = 1
    val description: String = "Full-quality Deezer streaming with DRM decryption (requires ARL token)"

    private val TAG = "DeezerModule"
    private val PREF_FILE = "deezer_module_prefs"
    private val KEY_ARL = "arl_token"

    private var api: DeezerApi? = null
    val streamProvider = DeezerStreamProvider()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // ── Lifecycle ────────────────────────────────────────────────

    /**
     * Called when the module is loaded. Initializes cache and attempts
     * automatic login if an ARL token was previously saved.
     */
    fun onCreate(context: Context) {
        DeezerCache.init(context.cacheDir)
        Log.i(TAG, "Deezer module initialized")

        // Try to restore saved session
        val savedArl = getStoredArl(context)
        if (!savedArl.isNullOrBlank()) {
            scope.launch {
                try {
                    authenticate(savedArl)
                    Log.i(TAG, "Auto-login successful (user: ${api?.userName})")
                } catch (e: Exception) {
                    Log.w(TAG, "Auto-login failed (ARL may be expired): ${e.message}")
                }
            }
        }
    }

    /**
     * Called when the module is unloaded.
     */
    fun onDestroy() {
        scope.cancel()
        api?.close()
        api = null
        Log.i(TAG, "Deezer module destroyed")
    }

    // ── Authentication ───────────────────────────────────────────

    /**
     * Authenticate with a new ARL token. Saves it on success.
     *
     * @param arl  The ARL cookie value from a Deezer browser session.
     * @throws DeezerAuthException if the token is invalid.
     */
    suspend fun setArl(context: Context, arl: String) {
        authenticate(arl)
        storeArl(context, arl)
        Log.i(TAG, "ARL stored and authenticated as ${api?.userName}")
    }

    /**
     * Log out and clear stored credentials.
     */
    fun logout(context: Context) {
        api?.close()
        api = null
        streamProvider.attachApi(DeezerApi.login("").let {
            throw DeezerAuthException("Logged out")
        })
        clearArl(context)
        DeezerCache.clear()
        Log.i(TAG, "Logged out and cache cleared")
    }

    val isAuthenticated: Boolean get() = api != null

    val currentUser: String? get() = api?.userName

    // ── Internal auth flow ───────────────────────────────────────

    private suspend fun authenticate(arl: String) {
        api?.close()
        val newApi = DeezerApi.login(arl)
        api = newApi
        streamProvider.attachApi(newApi)
    }

    // ── Token persistence (SharedPreferences) ────────────────────

    private fun getStoredArl(context: Context): String? {
        return context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .getString(KEY_ARL, null)
    }

    private fun storeArl(context: Context, arl: String) {
        context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ARL, arl)
            .apply()
    }

    private fun clearArl(context: Context) {
        context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_ARL)
            .apply()
    }
}
