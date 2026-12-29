package com.example.security

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class EncryptedPacket(
  val ivBase64: String,
  val cipherBase64: String,
)

data class StoredCredentialConfig(
  val deviceId: String,
  val pairingCode: String,
  val kdfSaltBase64: String,
  val authVerifier: String,
  val autoStartOnBoot: Boolean,
  val hasMasterKey: Boolean,
)

interface KeyStoreWrapper {
  fun wrap(rawBytes: ByteArray): String
  fun unwrap(wrapped: String): ByteArray
}

object AndroidKeyStoreWrapper : KeyStoreWrapper {
  private const val ANDROID_KEYSTORE = "AndroidKeyStore"
  private const val KEYSTORE_ALIAS = "kendali_layar_master_wrap"

  private fun getOrCreateKeystoreKey(): SecretKey {
    val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
    if (existing != null) return existing
    val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
    val spec =
      KeyGenParameterSpec.Builder(
          KEYSTORE_ALIAS,
          KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build()
    keyGen.init(spec)
    return keyGen.generateKey()
  }

  override fun wrap(rawBytes: ByteArray): String {
    val ksKey = getOrCreateKeystoreKey()
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, ksKey)
    val iv = cipher.iv
    val encrypted = cipher.doFinal(rawBytes)
    val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
    val dataB64 = Base64.encodeToString(encrypted, Base64.NO_WRAP)
    return "$ivB64:$dataB64"
  }

  override fun unwrap(wrapped: String): ByteArray {
    val parts = wrapped.split(":")
    require(parts.size == 2) { "Format kunci terenkripsi tidak valid" }
    val iv = Base64.decode(parts[0], Base64.NO_WRAP)
    val data = Base64.decode(parts[1], Base64.NO_WRAP)
    val ksKey = getOrCreateKeystoreKey()
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, ksKey, GCMParameterSpec(128, iv))
    return cipher.doFinal(data)
  }
}

class CryptoManager(
  context: Context,
  private val keyStoreWrapper: KeyStoreWrapper = AndroidKeyStoreWrapper,
) {
  private val prefs =
    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
  private val secureRandom = SecureRandom()

  fun getOrCreateDeviceId(): String {
    val existing = prefs.getString(KEY_DEVICE_ID, null)
    if (!existing.isNullOrBlank()) return existing
    val created = "dev_${randomHex(8)}"
    prefs.edit().putString(KEY_DEVICE_ID, created).apply()
    return created
  }

  fun getOrCreatePairingCode(): String {
    val existing = prefs.getString(KEY_PAIRING_CODE, null)
    if (!existing.isNullOrBlank()) return existing
    val created = generatePairingCode()
    prefs.edit().putString(KEY_PAIRING_CODE, created).apply()
    return created
  }

  fun rotatePairingCode(): String {
    val created = generatePairingCode()
    prefs.edit().putString(KEY_PAIRING_CODE, created).apply()
    return created
  }

  fun getStoredConfig(): StoredCredentialConfig {
    val deviceId = getOrCreateDeviceId()
    val pairingCode = getOrCreatePairingCode()
    val kdfSalt = prefs.getString(KEY_KDF_SALT, "") ?: ""
    val authVerifier = prefs.getString(KEY_AUTH_VERIFIER, "") ?: ""
    val autoStart = prefs.getBoolean(KEY_AUTO_START, true)
    val hasKey = loadActiveAesKey() != null
    return StoredCredentialConfig(
      deviceId = deviceId,
      pairingCode = pairingCode,
      kdfSaltBase64 = kdfSalt,
      authVerifier = authVerifier,
      autoStartOnBoot = autoStart,
      hasMasterKey = hasKey,
    )
  }

  fun setAutoStartOnBoot(enabled: Boolean) {
    prefs.edit().putBoolean(KEY_AUTO_START, enabled).apply()
  }

  fun setupPermanentPassword(password: String, pairingCode: String = getOrCreatePairingCode()): StoredCredentialConfig {
    require(password.length >= 6) { "Password minimal 6 karakter" }
    val saltBytes = ByteArray(16).also { secureRandom.nextBytes(it) }
    val saltBase64 = Base64.encodeToString(saltBytes, Base64.NO_WRAP)
    val derivedKey = deriveAesKey(password, saltBytes, pairingCode)
    val verifierPacket = encryptBytes("KENDALI_LAYAR_VERIFIED_V1:$pairingCode".toByteArray(Charsets.UTF_8), derivedKey)
    val authVerifier = "${verifierPacket.ivBase64}:${verifierPacket.cipherBase64}"

    // Wrap derived 256-bit AES key using hardware/OS AndroidKeyStore key so background service
    // survives screen lock & reboot without storing plaintext password.
    val wrapped = keyStoreWrapper.wrap(derivedKey.encoded)

    prefs.edit()
      .putString(KEY_PAIRING_CODE, pairingCode)
      .putString(KEY_KDF_SALT, saltBase64)
      .putString(KEY_AUTH_VERIFIER, authVerifier)
      .putString(KEY_WRAPPED_AES, wrapped)
      .apply()

    return getStoredConfig()
  }

  fun verifyPassword(password: String): Boolean {
    val config = getStoredConfig()
    if (config.kdfSaltBase64.isBlank() || config.authVerifier.isBlank()) return false
    return try {
      val saltBytes = Base64.decode(config.kdfSaltBase64, Base64.NO_WRAP)
      val candidateKey = deriveAesKey(password, saltBytes, config.pairingCode)
      val parts = config.authVerifier.split(":")
      if (parts.size != 2) return false
      val plain = decryptBytes(parts[0], parts[1], candidateKey).toString(Charsets.UTF_8)
      plain == "KENDALI_LAYAR_VERIFIED_V1:${config.pairingCode}"
    } catch (_: Exception) {
      false
    }
  }

  fun loadActiveAesKey(): SecretKeySpec? {
    val wrapped = prefs.getString(KEY_WRAPPED_AES, null) ?: return null
    return try {
      val rawKey = keyStoreWrapper.unwrap(wrapped)
      SecretKeySpec(rawKey, "AES")
    } catch (_: Exception) {
      null
    }
  }

  fun encryptBytes(plain: ByteArray, key: SecretKeySpec): EncryptedPacket {
    val iv = ByteArray(12).also { secureRandom.nextBytes(it) }
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
    val encrypted = cipher.doFinal(plain)
    return EncryptedPacket(
      ivBase64 = Base64.encodeToString(iv, Base64.NO_WRAP),
      cipherBase64 = Base64.encodeToString(encrypted, Base64.NO_WRAP),
    )
  }

  fun decryptBytes(ivBase64: String, cipherBase64: String, key: SecretKeySpec): ByteArray {
    val iv = Base64.decode(ivBase64, Base64.NO_WRAP)
    val cipherBytes = Base64.decode(cipherBase64, Base64.NO_WRAP)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
    return cipher.doFinal(cipherBytes)
  }

  private fun deriveAesKey(password: String, saltBytes: ByteArray, pairingCode: String): SecretKeySpec {
    val combinedSalt = saltBytes + ":$pairingCode".toByteArray(Charsets.UTF_8)
    val algorithm =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) "PBKDF2WithHmacSHA256"
      else "PBKDF2WithHmacSHA1"
    val factory = SecretKeyFactory.getInstance(algorithm)
    val spec = PBEKeySpec(password.toCharArray(), combinedSalt, PBKDF2_ITERATIONS, 256)
    val keyBytes = factory.generateSecret(spec).encoded
    return SecretKeySpec(keyBytes, "AES")
  }

  private fun generatePairingCode(): String {
    val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    val p1 = buildString { repeat(3) { append(chars[secureRandom.nextInt(chars.length)]) } }
    val p2 = buildString { repeat(4) { append(chars[secureRandom.nextInt(chars.length)]) } }
    return "$p1-$p2"
  }

  private fun randomHex(byteCount: Int): String {
    val bytes = ByteArray(byteCount).also { secureRandom.nextBytes(it) }
    return bytes.joinToString("") { "%02x".format(it) }
  }

  companion object {
    private const val PREFS_NAME = "kendali_layar_secure_prefs"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_PAIRING_CODE = "pairing_code"
    private const val KEY_KDF_SALT = "kdf_salt"
    private const val KEY_AUTH_VERIFIER = "auth_verifier"
    private const val KEY_WRAPPED_AES = "wrapped_aes_key"
    private const val KEY_AUTO_START = "auto_start_on_boot"
    private const val PBKDF2_ITERATIONS = 100_000
  }
}
