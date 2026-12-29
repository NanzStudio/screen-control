package com.example

import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CryptoAndWebControllerTest {

  @Test
  fun `PBKDF2 and AES-256-GCM encryption roundtrip work`() {
    val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
    val spec = PBEKeySpec("sandiPermanen99".toCharArray(), salt, 100_000, 256)
    val keyBytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    val aesKey = SecretKeySpec(keyBytes, "AES")

    val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
    val plain = "KENDALI_LAYAR_VERIFIED_V1:KDL-7788".toByteArray(Charsets.UTF_8)

    val encCipher = Cipher.getInstance("AES/GCM/NoPadding")
    encCipher.init(Cipher.ENCRYPT_MODE, aesKey, GCMParameterSpec(128, iv))
    val encrypted = encCipher.doFinal(plain)

    val decCipher = Cipher.getInstance("AES/GCM/NoPadding")
    decCipher.init(Cipher.DECRYPT_MODE, aesKey, GCMParameterSpec(128, iv))
    val decrypted = decCipher.doFinal(encrypted)

    assertArrayEquals(plain, decrypted)
  }

  @Test
  fun `embedded web controller asset exists without tailwind`() {
    val candidates =
      listOf(
        File("src/main/assets/web_controller.html"),
        File("app/src/main/assets/web_controller.html"),
      )
    val assetFile = candidates.firstOrNull { it.exists() }
    assertTrue("web_controller.html asset must exist", assetFile != null)
    val html = assetFile!!.readText(Charsets.UTF_8)

    assertTrue(html.contains("Kendali Layar Web"))
    assertTrue(html.contains("__BOOTSTRAP_JSON__"))
    assertFalse(html.lowercase().contains("tailwindcss"))
  }
}
