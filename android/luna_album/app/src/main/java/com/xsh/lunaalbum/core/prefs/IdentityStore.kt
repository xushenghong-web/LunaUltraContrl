// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.prefs
import android.content.Context

/**
 * Persists the client identity UUID (created once, authorized by the camera
 * owner on the camera screen) and the last-read Wi-Fi credentials, in app
 * private storage. The Wi-Fi password never leaves the process except to the
 * system Wi-Fi stack.
 */
class IdentityStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Persistent uppercase client UUID (luna_ble_test identity.json equivalent). */
    val identity: String get() = prefs.getString(KEY_IDENTITY, null) ?: createIdentity()

    /** Seeds a pre-authorized identity (debug onboarding from the desktop tool). */
    fun seedIdentity(uuid: String) {
        prefs.edit().putString(KEY_IDENTITY, uuid.uppercase()).apply()
    }

    fun saveCredentials(ssid: String, password: String, firmware: String) {
        prefs.edit()
            .putString(KEY_SSID, ssid)
            .putString(KEY_PASSWORD, password)
            .putString(KEY_FIRMWARE, firmware)
            .apply()
    }

    fun credentials(): SavedCredentials? {
        val ssid = prefs.getString(KEY_SSID, null)
        val password = prefs.getString(KEY_PASSWORD, null)
        if (ssid.isNullOrEmpty() || password.isNullOrEmpty()) return null
        return SavedCredentials(ssid, password, prefs.getString(KEY_FIRMWARE, null).orEmpty())
    }

    fun saveBleAddress(address: String) {
        if (address.isBlank()) return
        prefs.edit().putString(KEY_BLE_ADDRESS, address.uppercase()).apply()
    }

    fun lastBleAddress(): String? = prefs.getString(KEY_BLE_ADDRESS, null)?.takeIf { it.isNotBlank() }

    private fun createIdentity(): String {
        // randomUUID already yields canonical uppercase-insensitive hex; format
        // it through UUID to normalize, then uppercase like the reference tool.
        val identity = java.util.UUID.randomUUID().toString().uppercase()
        prefs.edit().putString(KEY_IDENTITY, identity).apply()
        return identity
    }

    data class SavedCredentials(val ssid: String, val password: String, val firmware: String)

    private companion object {
        const val PREFS_NAME = "luna_identity"
        const val KEY_IDENTITY = "authorization_id"
        const val KEY_SSID = "wifi_ssid"
        const val KEY_PASSWORD = "wifi_password"
        const val KEY_FIRMWARE = "firmware"
        const val KEY_BLE_ADDRESS = "ble_address"
    }
}
