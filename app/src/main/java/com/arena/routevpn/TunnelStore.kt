package com.arena.routevpn

import android.content.Context
import android.util.Base64
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import java.io.ByteArrayInputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypted local WireGuard profile storage and userspace tunnel control. */
class TunnelStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("arena_route_secure", Context.MODE_PRIVATE)
    private val backend = GoBackend(app)
    private val tunnel = object : Tunnel {
        override fun getName(): String = TUNNEL_NAME
        override fun onStateChange(newState: Tunnel.State) {
            prefs.edit().putString("tunnel_state", newState.name).apply()
        }
    }

    fun saveConfig(raw: String) {
        require(raw.contains("[Interface]") && raw.contains("[Peer]")) { "Это не WireGuard-конфигурация" }
        val parsed = Config.parse(ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8)))
        require(parsed.peers.isNotEmpty()) { "В конфигурации нет серверного Peer" }
        val encrypted = encrypt(raw.toByteArray(Charsets.UTF_8))
        prefs.edit()
            .putString("profile_blob", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString("profile_name", "Импортированный WireGuard")
            .putString("tunnel_state", Tunnel.State.DOWN.name)
            .apply()
    }

    fun hasConfig(): Boolean = prefs.contains("profile_blob")
    fun profileName(): String = prefs.getString("profile_name", "Нет профиля") ?: "Нет профиля"
    fun state(): String = prefs.getString("tunnel_state", Tunnel.State.DOWN.name) ?: Tunnel.State.DOWN.name

    fun connect() {
        val encoded = prefs.getString("profile_blob", null) ?: error("Сначала импортируй .conf файл WireGuard")
        val raw = String(decrypt(Base64.decode(encoded, Base64.NO_WRAP)), Charsets.UTF_8)
        val config = Config.parse(ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8)))
        backend.setState(tunnel, Tunnel.State.UP, config)
    }

    fun disconnect() {
        backend.setState(tunnel, Tunnel.State.DOWN, null)
    }

    fun backendVersion(): String = backend.version

    private fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        return byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(plain)
    }

    private fun decrypt(blob: ByteArray): ByteArray {
        require(blob.isNotEmpty()) { "Пустая конфигурация" }
        val ivSize = blob[0].toInt() and 0xff
        require(ivSize in 12..16 && blob.size > 1 + ivSize) { "Повреждённая конфигурация" }
        val iv = blob.copyOfRange(1, 1 + ivSize)
        val encrypted = blob.copyOfRange(1 + ivSize, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(encrypted)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
        val spec = android.security.keystore.KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val KEY_ALIAS = "arena_route_profile_key"
        private const val TUNNEL_NAME = "ArenaRoute"
    }
}
