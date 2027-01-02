package app.annex.wear.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class PeerStore(context: Context) {
    private val preferences = context.getSharedPreferences("annex-private", Context.MODE_PRIVATE)
    val deviceId: String = preferences.getString("deviceId", null) ?: java.util.UUID.randomUUID().toString().also { preferences.edit().putString("deviceId", it).commit() }
    private val pending = PairingWindow { android.os.SystemClock.elapsedRealtime() }
    private val key: SecretKey get() {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (store.getKey("annex.peer", null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("annex.peer", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    @Synchronized fun begin(): PairingMaterial = pending.begin()
    @Synchronized fun remainingMs(id: String): Long = pending.remainingMs(id)
    @Synchronized fun candidate(): PairingMaterial? {
        pending.candidate()?.let { return it }
        val id = preferences.getString("pairingId", null) ?: return null
        val encrypted = preferences.getString("secret", null) ?: return null
        val b = Base64.decode(encrypted, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, b.copyOfRange(0, 12))) }
        return PairingMaterial(id, cipher.doFinal(b.copyOfRange(12,b.size)))
    }
    @Synchronized fun isPending(id: String): Boolean = pending.current()?.id == id
    @Synchronized fun confirm(expectedId: String) {
        val material = pending.current() ?: error("Pairing was canceled or expired")
        check(material.id == expectedId) { "Pairing QR changed during authentication" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        val encrypted = cipher.iv + cipher.doFinal(material.secret)
        check(preferences.edit().putString("pairingId", material.id).putString("secret", Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit())
        pending.clear(expectedId)
    }
    @Synchronized fun clearPending(id: String) = pending.clear(id)
    @Synchronized fun revoke() { pending.clear(); check(preferences.edit().remove("pairingId").remove("secret").commit()) { "Could not revoke persisted pairing" } }
}
