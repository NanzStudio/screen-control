package com.example.service

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import com.example.R
import com.example.security.CryptoManager
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

class LocalHttpBridge(
  private val context: Context,
  private val cryptoManager: CryptoManager,
  private val getLatestFrameJson: () -> String,
  private val getStatusJson: () -> String,
  private val onEncryptedCommandReceived: (ivBase64: String, payloadBase64: String) -> Boolean,
) {
  private val running = AtomicBoolean(false)
  private var serverSocket: ServerSocket? = null
  private val executor = Executors.newCachedThreadPool()

  fun start(port: Int = DEFAULT_PORT) {
    if (running.getAndSet(true)) return
    executor.execute {
      try {
        val server = ServerSocket(port, 32, InetAddress.getByName("0.0.0.0"))
        server.reuseAddress = true
        serverSocket = server
        while (running.get()) {
          val client =
            try {
              server.accept()
            } catch (_: Exception) {
              break
            }
          executor.execute { handleClient(client) }
        }
      } catch (e: Exception) {
        Log.e(TAG, "Local HTTP bridge stopped: ${e.message}")
      } finally {
        running.set(false)
      }
    }
  }

  fun stop() {
    running.set(false)
    try {
      serverSocket?.close()
    } catch (_: Exception) {
    }
    serverSocket = null
  }

  private fun handleClient(socket: Socket) {
    socket.use { sock ->
      sock.soTimeout = 5000
      val input = BufferedInputStream(sock.getInputStream())
      val requestLine = readLine(input) ?: return
      val parts = requestLine.split(" ")
      if (parts.size < 2) return
      val method = parts[0].uppercase()
      val path = parts[1].substringBefore("?")

      var contentLength = 0
      while (true) {
        val header = readLine(input) ?: break
        if (header.isEmpty()) break
        if (header.startsWith("Content-Length:", ignoreCase = true)) {
          contentLength = header.substringAfter(":").trim().toIntOrNull()?.coerceIn(0, 65536) ?: 0
        }
      }

      val body =
        if (contentLength > 0) {
          val buf = ByteArray(contentLength)
          var read = 0
          while (read < contentLength) {
            val count = input.read(buf, read, contentLength - read)
            if (count <= 0) break
            read += count
          }
          String(buf, 0, read, Charsets.UTF_8)
        } else {
          ""
        }

      when {
        method == "OPTIONS" -> sendResponse(sock, 204, "text/plain", ByteArray(0))
        method == "GET" && (path == "/" || path == "/index.html") -> {
          val html = buildPreconfiguredHtml(context, cryptoManager)
          sendResponse(sock, 200, "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
        }
        method == "GET" && path == "/api/info" -> {
          sendResponse(
            sock,
            200,
            "application/json; charset=utf-8",
            getStatusJson().toByteArray(Charsets.UTF_8),
          )
        }
        method == "GET" && path == "/api/frame" -> {
          sendResponse(
            sock,
            200,
            "application/json; charset=utf-8",
            getLatestFrameJson().toByteArray(Charsets.UTF_8),
          )
        }
        method == "POST" && path == "/api/command" -> {
          val ok =
            try {
              val json = JSONObject(body)
              val iv = json.optString("iv", "")
              val payload = json.optString("payload", "")
              iv.isNotBlank() && payload.isNotBlank() && onEncryptedCommandReceived(iv, payload)
            } catch (_: Exception) {
              false
            }
          val resp = JSONObject().put("ok", ok).toString()
          sendResponse(
            sock,
            if (ok) 200 else 400,
            "application/json; charset=utf-8",
            resp.toByteArray(Charsets.UTF_8),
          )
        }
        else -> {
          sendResponse(sock, 404, "text/plain", "Not Found".toByteArray(Charsets.UTF_8))
        }
      }
    }
  }

  private fun readLine(input: InputStream): String? {
    val baos = ByteArrayOutputStream()
    while (true) {
      val b = input.read()
      if (b == -1) return if (baos.size() == 0) null else baos.toString("UTF-8")
      if (b == '\n'.code) break
      if (b != '\r'.code) baos.write(b)
    }
    return baos.toString("UTF-8")
  }

  private fun sendResponse(socket: Socket, status: Int, contentType: String, body: ByteArray) {
    val statusText =
      when (status) {
        200 -> "OK"
        204 -> "No Content"
        400 -> "Bad Request"
        else -> "Not Found"
      }
    val header = buildString {
      append("HTTP/1.1 $status $statusText\r\n")
      append("Content-Type: $contentType\r\n")
      append("Content-Length: ${body.size}\r\n")
      append("Cache-Control: no-store\r\n")
      append("Connection: close\r\n")
      append("\r\n")
    }
    val out = socket.getOutputStream()
    out.write(header.toByteArray(Charsets.UTF_8))
    if (body.isNotEmpty()) out.write(body)
    out.flush()
  }

  companion object {
    private const val TAG = "LocalHttpBridge"
    const val DEFAULT_PORT = 8765

    @SuppressLint("DiscouragedApi")
    private fun resolveGoogleServiceString(context: Context, name: String): String {
      val resId = context.resources.getIdentifier(name, "string", context.packageName)
      if (resId == 0) return ""
      return runCatching { context.getString(resId) }.getOrDefault("")
    }

    fun buildPreconfiguredHtml(context: Context, cryptoManager: CryptoManager): String {
      val template =
        context.assets.open("web_controller.html").bufferedReader().use { it.readText() }
      val config = cryptoManager.getStoredConfig()
      val projectId = resolveGoogleServiceString(context, "project_id")
      val bootstrap =
        JSONObject().apply {
          put("deviceId", config.deviceId)
          put("pairingCode", config.pairingCode)
          put("databaseId", context.getString(R.string.firestore_database_id))
          put("projectId", projectId)
          put("apiKey", resolveGoogleServiceString(context, "google_api_key"))
          put("appId", resolveGoogleServiceString(context, "google_app_id"))
          put("authDomain", if (projectId.isNotBlank()) "$projectId.firebaseapp.com" else "")
        }
      // Escape '<' to prevent breaking out of script context
      val safeJson = bootstrap.toString().replace("<", "\\u003c")
      return template.replace("__BOOTSTRAP_JSON__", safeJson)
    }
  }
}
