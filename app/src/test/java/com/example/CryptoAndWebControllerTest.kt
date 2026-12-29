package com.example

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.example.security.CryptoManager
import com.example.security.KeyStoreWrapper
import com.example.service.LocalHttpBridge
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CryptoAndWebControllerTest {

  private val jvmTestWrapper =
    object : KeyStoreWrapper {
      override fun wrap(rawBytes: ByteArray): String =
        Base64.encodeToString(rawBytes, Base64.NO_WRAP)

      override fun unwrap(wrapped: String): ByteArray = Base64.decode(wrapped, Base64.NO_WRAP)
    }

  @Test
  fun `permanent password verifier and AES-GCM roundtrip work`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val crypto = CryptoManager(context, jvmTestWrapper)
    val config = crypto.setupPermanentPassword("sandiPermanen99", "KDL-7788")

    assertTrue(config.kdfSaltBase64.isNotBlank())
    assertTrue(config.authVerifier.contains(":"))
    assertTrue(crypto.verifyPassword("sandiPermanen99"))
    assertFalse(crypto.verifyPassword("sandiSalah"))
    assertNotNull(crypto.loadActiveAesKey())

    val rawKey = ByteArray(32) { it.toByte() }
    val keySpec = SecretKeySpec(rawKey, "AES")
    val packet = crypto.encryptBytes("TAP_OK".toByteArray(), keySpec)
    val plain = crypto.decryptBytes(packet.ivBase64, packet.cipherBase64, keySpec)
    assertTrue(plain.decodeToString() == "TAP_OK")
  }

  @Test
  fun `embedded web controller builds without placeholder or tailwind`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val crypto = CryptoManager(context, jvmTestWrapper)
    val html = LocalHttpBridge.buildPreconfiguredHtml(context, crypto)

    assertTrue(html.contains("Kendali Layar Web"))
    assertFalse(html.contains("__BOOTSTRAP_JSON__"))
    assertFalse(html.lowercase().contains("tailwindcss"))
  }
}
