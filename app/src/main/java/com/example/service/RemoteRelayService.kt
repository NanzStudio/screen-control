package com.example.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.util.Base64
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.DecryptedCommand
import com.example.data.DeviceRepository
import com.example.security.CryptoManager
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import java.io.ByteArrayOutputStream
import java.util.Collections
import java.util.LinkedHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import org.json.JSONObject

class RemoteRelayService : Service() {

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private lateinit var cryptoManager: CryptoManager
  private lateinit var repository: DeviceRepository
  private lateinit var httpBridge: LocalHttpBridge

  private var wakeLock: PowerManager.WakeLock? = null
  private var commandListenerJob: Job? = null

  private var mediaProjection: MediaProjection? = null
  private var virtualDisplay: VirtualDisplay? = null
  private var imageReader: ImageReader? = null
  private var captureThread: HandlerThread? = null
  private var captureHandler: Handler? = null

  private val frameSeq = AtomicLong(0L)
  @Volatile private var lastCloudPublishMs = 0L
  @Volatile private var lastFrameSignature = 0L
  @Volatile private var latestFrameJson: String = """{"seq":0,"iv":"","payload":"","width":0,"height":0}"""

  private val seenNonces =
    Collections.synchronizedMap(
      object : LinkedHashMap<String, Long>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean =
          size > 250
      }
    )

  private val screenReceiver =
    object : BroadcastReceiver() {
      override fun onReceive(context: Context?, intent: Intent?) {
        val action = intent?.action ?: return
        val isScreenOn = action == Intent.ACTION_SCREEN_ON
        if (action == Intent.ACTION_SCREEN_ON || action == Intent.ACTION_SCREEN_OFF) {
          syncStatusToCloud(screenOnOverride = isScreenOn)
        }
      }
    }

  override fun onCreate() {
    super.onCreate()
    cryptoManager = CryptoManager(this)
    repository = DeviceRepository(this)
    createNotificationChannel()
    acquirePartialWakeLock()

    val filter =
      IntentFilter().apply {
        addAction(Intent.ACTION_SCREEN_ON)
        addAction(Intent.ACTION_SCREEN_OFF)
      }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      registerReceiver(screenReceiver, filter, RECEIVER_NOT_EXPORTED)
    } else {
      registerReceiver(screenReceiver, filter)
    }

    httpBridge =
      LocalHttpBridge(
        context = this,
        cryptoManager = cryptoManager,
        getLatestFrameJson = { latestFrameJson },
        getStatusJson = { buildStatusJson() },
        onEncryptedCommandReceived = { iv, payload -> handleEncryptedPacket(iv, payload) },
      )
    httpBridge.start(LocalHttpBridge.DEFAULT_PORT)
    _isRelayRunning.value = true
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_STOP -> {
        stopProjectionInternal()
        syncStatusToCloud(onlineOverride = false)
        stopSelf()
        return START_NOT_STICKY
      }
      ACTION_START_PROJECTION -> {
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        @Suppress("DEPRECATION")
        val data: Intent? =
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
          } else {
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
          }
        promoteForeground(withMediaProjection = true)
        startCloudCommandListener()
        if (resultCode == Activity.RESULT_OK && data != null) {
          startMediaProjection(resultCode, data)
        }
      }
      else -> {
        promoteForeground(withMediaProjection = _isProjectionActive.value)
        startCloudCommandListener()
      }
    }
    syncStatusToCloud()
    return START_STICKY
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onDestroy() {
    super.onDestroy()
    _isRelayRunning.value = false
    _isProjectionActive.value = false
    stopProjectionInternal()
    commandListenerJob?.cancel()
    httpBridge.stop()
    try {
      unregisterReceiver(screenReceiver)
    } catch (_: Exception) {
    }
    try {
      if (wakeLock?.isHeld == true) wakeLock?.release()
    } catch (_: Exception) {
    }
    serviceScope.cancel()
  }

  private fun promoteForeground(withMediaProjection: Boolean) {
    val notification = buildNotification(withMediaProjection)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val types =
        if (withMediaProjection) {
          ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
          ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
      startForeground(NOTIFICATION_ID, notification, types)
    } else {
      startForeground(NOTIFICATION_ID, notification)
    }
  }

  private fun startCloudCommandListener() {
    if (Firebase.auth.currentUser == null) return
    val deviceId = cryptoManager.getOrCreateDeviceId()
    if (commandListenerJob?.isActive == true) return

    commandListenerJob =
      serviceScope.launch {
        repository
          .observePendingCommands(deviceId)
          .catch { e -> Log.w(TAG, "Cloud command listener error: ${e.message}") }
          .collect { commands ->
            for (cmdDoc in commands) {
              val ok = handleEncryptedPacket(cmdDoc.iv, cmdDoc.payload)
              repository.markCommandStatus(
                deviceId = deviceId,
                commandId = cmdDoc.id,
                status = if (ok) "executed" else "failed",
              )
            }
          }
      }
  }

  private fun handleEncryptedPacket(ivBase64: String, cipherBase64: String): Boolean {
    val aesKey: SecretKeySpec = cryptoManager.loadActiveAesKey() ?: return false
    return try {
      val plainBytes = cryptoManager.decryptBytes(ivBase64, cipherBase64, aesKey)
      val json = JSONObject(String(plainBytes, Charsets.UTF_8))
      val ts = json.optLong("ts", 0L)
      val nonce = json.optString("nonce", "")
      val now = System.currentTimeMillis()

      if (nonce.isBlank() || ts <= 0L || kotlin.math.abs(now - ts) > 300_000L) {
        return false
      }
      synchronized(seenNonces) {
        if (seenNonces.containsKey(nonce)) return false
        seenNonces[nonce] = now
      }

      val cmd =
        DecryptedCommand(
          type = json.optString("type", ""),
          x = json.optDouble("x", 0.0).toFloat(),
          y = json.optDouble("y", 0.0).toFloat(),
          x2 = json.optDouble("x2", 0.0).toFloat(),
          y2 = json.optDouble("y2", 0.0).toFloat(),
          durationMs = json.optLong("durationMs", 60L),
          text = json.optString("text", ""),
          ts = ts,
          nonce = nonce,
        )

      if (cmd.type == "WAKE_SCREEN") {
        wakeDeviceScreen()
        syncStatusToCloud(screenOnOverride = true)
        return true
      }

      val service = RemoteAccessibilityService.instance ?: return false
      val executed = service.executeCommand(cmd)
      if (cmd.type == "LOCK_SCREEN" && executed) {
        syncStatusToCloud(screenOnOverride = false)
      }
      executed
    } catch (e: Exception) {
      Log.w(TAG, "Failed to decrypt/execute command: ${e.message}")
      false
    }
  }

  private fun wakeDeviceScreen() {
    try {
      val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
      @Suppress("DEPRECATION")
      val screenWake =
        pm.newWakeLock(
          PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
            PowerManager.ACQUIRE_CAUSES_WAKEUP or
            PowerManager.ON_AFTER_RELEASE,
          "KendaliLayar:ScreenWake",
        )
      screenWake.acquire(4_000L)
    } catch (e: Exception) {
      Log.w(TAG, "WakeLock failed: ${e.message}")
    }
    try {
      val wakeIntent =
        Intent(this, WakeScreenActivity::class.java).apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
      startActivity(wakeIntent)
    } catch (e: Exception) {
      Log.w(TAG, "WakeScreenActivity launch failed: ${e.message}")
    }
  }

  private fun startMediaProjection(resultCode: Int, data: Intent) {
    stopProjectionInternal()
    val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    val projection = mgr.getMediaProjection(resultCode, data) ?: return

    val thread = HandlerThread("KendaliLayarCapture").apply { start() }
    val handler = Handler(thread.looper)
    captureThread = thread
    captureHandler = handler

    projection.registerCallback(
      object : MediaProjection.Callback() {
        override fun onStop() {
          stopProjectionInternal()
          promoteForeground(withMediaProjection = false)
          syncStatusToCloud()
        }
      },
      handler,
    )

    val metrics = DisplayBoundsHelper.getScreenMetrics(this)
    val scale = if (metrics.width > 540) 540f / metrics.width.toFloat() else 1f
    val capW = (metrics.width * scale).toInt().coerceIn(240, 720)
    val capH = (metrics.height * scale).toInt().coerceIn(400, 1440)

    val reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
    reader.setOnImageAvailableListener({ r -> processAvailableFrame(r, capW, capH) }, handler)

    val vd =
      projection.createVirtualDisplay(
        "KendaliLayarVirtualDisplay",
        capW,
        capH,
        metrics.densityDpi,
        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
        reader.surface,
        null,
        handler,
      )

    mediaProjection = projection
    imageReader = reader
    virtualDisplay = vd
    _isProjectionActive.value = true
    syncStatusToCloud()
  }

  private fun processAvailableFrame(reader: ImageReader, targetW: Int, targetH: Int) {
    val image =
      try {
        reader.acquireLatestImage()
      } catch (_: Exception) {
        null
      } ?: return

    try {
      val aesKey = cryptoManager.loadActiveAesKey() ?: return
      val plane = image.planes.firstOrNull() ?: return
      val buffer = plane.buffer
      val pixelStride = plane.pixelStride
      val rowStride = plane.rowStride
      val rowPadding = rowStride - pixelStride * targetW

      val rawBitmap =
        Bitmap.createBitmap(
          targetW + rowPadding / pixelStride,
          targetH,
          Bitmap.Config.ARGB_8888,
        )
      rawBitmap.copyPixelsFromBuffer(buffer)
      val cropped =
        if (rowPadding > 0) {
          Bitmap.createBitmap(rawBitmap, 0, 0, targetW, targetH).also { rawBitmap.recycle() }
        } else {
          rawBitmap
        }

      val baos = ByteArrayOutputStream()
      cropped.compress(Bitmap.CompressFormat.JPEG, 48, baos)
      cropped.recycle()
      val jpegBytes = baos.toByteArray()

      val signature = computeFastSignature(jpegBytes)
      val now = System.currentTimeMillis()
      val seq = frameSeq.incrementAndGet()

      val packet = cryptoManager.encryptBytes(jpegBytes, aesKey)
      latestFrameJson =
        JSONObject()
          .apply {
            put("seq", seq)
            put("iv", packet.ivBase64)
            put("payload", packet.cipherBase64)
            put("width", targetW)
            put("height", targetH)
          }
          .toString()

      val changed = signature != lastFrameSignature
      if ((changed && now - lastCloudPublishMs >= 320L) || (now - lastCloudPublishMs >= 2500L)) {
        lastFrameSignature = signature
        lastCloudPublishMs = now
        if (Firebase.auth.currentUser != null) {
          val deviceId = cryptoManager.getOrCreateDeviceId()
          serviceScope.launch {
            repository.publishEncryptedFrame(
              deviceId = deviceId,
              seq = seq,
              ivBase64 = packet.ivBase64,
              cipherBase64 = packet.cipherBase64,
              width = targetW,
              height = targetH,
            )
          }
        }
      }
    } catch (e: Exception) {
      Log.w(TAG, "Frame capture error: ${e.message}")
    } finally {
      image.close()
    }
  }

  private fun computeFastSignature(bytes: ByteArray): Long {
    var acc = bytes.size.toLong()
    val step = (bytes.size / 64).coerceAtLeast(1)
    var i = 0
    while (i < bytes.size) {
      acc = acc * 31L + (bytes[i].toInt() and 0xff)
      i += step
    }
    return acc
  }

  private fun stopProjectionInternal() {
    _isProjectionActive.value = false
    try {
      virtualDisplay?.release()
    } catch (_: Exception) {
    }
    virtualDisplay = null
    try {
      imageReader?.setOnImageAvailableListener(null, null)
      imageReader?.close()
    } catch (_: Exception) {
    }
    imageReader = null
    try {
      mediaProjection?.stop()
    } catch (_: Exception) {
    }
    mediaProjection = null
    try {
      captureThread?.quitSafely()
    } catch (_: Exception) {
    }
    captureThread = null
    captureHandler = null
  }

  private fun syncStatusToCloud(
    onlineOverride: Boolean? = null,
    screenOnOverride: Boolean? = null,
  ) {
    if (Firebase.auth.currentUser == null) return
    val cfg = cryptoManager.getStoredConfig()
    if (!cfg.hasMasterKey || cfg.kdfSaltBase64.isBlank()) return
    val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
    val screenOn = screenOnOverride ?: pm.isInteractive
    val metrics = DisplayBoundsHelper.getScreenMetrics(this)
    serviceScope.launch {
      repository.updateDeviceStatus(
        deviceId = cfg.deviceId,
        online = onlineOverride ?: true,
        screenOn = screenOn,
        projectionActive = _isProjectionActive.value,
        accessibilityActive = RemoteAccessibilityService.isServiceEnabled(this@RemoteRelayService),
        screenWidth = metrics.width,
        screenHeight = metrics.height,
      )
    }
  }

  private fun buildStatusJson(): String {
    val cfg = cryptoManager.getStoredConfig()
    val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
    val metrics = DisplayBoundsHelper.getScreenMetrics(this)
    return JSONObject()
      .apply {
        put("deviceId", cfg.deviceId)
        put("deviceName", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
        put("pairingCode", cfg.pairingCode)
        put("kdfSalt", cfg.kdfSaltBase64)
        put("authVerifier", cfg.authVerifier)
        put("online", true)
        put("screenOn", pm.isInteractive)
        put("projectionActive", _isProjectionActive.value)
        put("accessibilityActive", RemoteAccessibilityService.isServiceEnabled(this@RemoteRelayService))
        put("screenWidth", metrics.width)
        put("screenHeight", metrics.height)
      }
      .toString()
  }

  private fun acquirePartialWakeLock() {
    val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
    wakeLock =
      pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KendaliLayar:RelayKeepAlive").apply {
        setReferenceCounted(false)
        acquire(6 * 60 * 60 * 1000L)
      }
  }

  private fun createNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val mgr = getSystemService(NotificationManager::class.java)
      val channel =
        NotificationChannel(
          CHANNEL_ID,
          getString(R.string.notif_channel_name),
          NotificationManager.IMPORTANCE_LOW,
        ).apply {
          description = getString(R.string.notif_channel_desc)
        }
      mgr.createNotificationChannel(channel)
    }
  }

  private fun buildNotification(projecting: Boolean): Notification {
    val openIntent =
      PendingIntent.getActivity(
        this,
        1,
        Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val stopIntent =
      PendingIntent.getService(
        this,
        2,
        Intent(this, RemoteRelayService::class.java).apply { action = ACTION_STOP },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.mipmap.ic_launcher)
      .setContentTitle(getString(R.string.notif_title_active))
      .setContentText(
        getString(if (projecting) R.string.notif_text_projecting else R.string.notif_text_relay)
      )
      .setContentIntent(openIntent)
      .addAction(0, getString(R.string.notif_action_stop), stopIntent)
      .setOngoing(true)
      .build()
  }

  companion object {
    private const val TAG = "RemoteRelayService"
    private const val CHANNEL_ID = "kendali_layar_relay_channel"
    private const val NOTIFICATION_ID = 4401

    const val ACTION_START_RELAY = "com.example.action.START_RELAY"
    const val ACTION_START_PROJECTION = "com.example.action.START_PROJECTION"
    const val ACTION_STOP = "com.example.action.STOP"
    const val EXTRA_RESULT_CODE = "extra_result_code"
    const val EXTRA_RESULT_DATA = "extra_result_data"

    private val _isRelayRunning = MutableStateFlow(false)
    val isRelayRunning: StateFlow<Boolean> = _isRelayRunning.asStateFlow()

    private val _isProjectionActive = MutableStateFlow(false)
    val isProjectionActive: StateFlow<Boolean> = _isProjectionActive.asStateFlow()

    fun startRelayStandby(context: Context) {
      val intent = Intent(context, RemoteRelayService::class.java).apply { action = ACTION_START_RELAY }
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        context.startForegroundService(intent)
      } else {
        context.startService(intent)
      }
    }

    fun startWithProjection(context: Context, resultCode: Int, data: Intent) {
      val intent =
        Intent(context, RemoteRelayService::class.java).apply {
          action = ACTION_START_PROJECTION
          putExtra(EXTRA_RESULT_CODE, resultCode)
          putExtra(EXTRA_RESULT_DATA, data)
        }
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        context.startForegroundService(intent)
      } else {
        context.startService(intent)
      }
    }

    fun stopRelay(context: Context) {
      val intent = Intent(context, RemoteRelayService::class.java).apply { action = ACTION_STOP }
      context.startService(intent)
    }
  }
}
