package com.example.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.DeviceRepository
import com.example.data.RemoteDevice
import com.example.data.UiState
import com.example.security.CryptoManager
import com.example.security.StoredCredentialConfig
import com.example.service.DisplayBoundsHelper
import com.example.service.LocalHttpBridge
import com.example.service.RemoteAccessibilityService
import com.example.service.RemoteRelayService
import com.google.firebase.firestore.FirebaseFirestoreException
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class HostPermissionsState(
  val accessibilityGranted: Boolean = false,
  val notificationsGranted: Boolean = true,
  val batteryOptimizationIgnored: Boolean = false,
  val localWebUrl: String = "http://127.0.0.1:${LocalHttpBridge.DEFAULT_PORT}",
)

class RemoteControlViewModel(
  private val repository: DeviceRepository,
  private val cryptoManager: CryptoManager,
  private val currentUserId: String,
) : ViewModel() {

  private val _credentialConfig = MutableStateFlow(cryptoManager.getStoredConfig())
  val credentialConfig: StateFlow<StoredCredentialConfig> = _credentialConfig.asStateFlow()

  private val _permissionsState = MutableStateFlow(HostPermissionsState())
  val permissionsState: StateFlow<HostPermissionsState> = _permissionsState.asStateFlow()

  private val _actionMessage = MutableStateFlow<String?>(null)
  val actionMessage: StateFlow<String?> = _actionMessage.asStateFlow()

  private val _isSaving = MutableStateFlow(false)
  val isSaving: StateFlow<Boolean> = _isSaving.asStateFlow()

  val cloudDeviceState: StateFlow<UiState<RemoteDevice?>> =
    repository
      .observeDevice(cryptoManager.getOrCreateDeviceId())
      .map<RemoteDevice?, UiState<RemoteDevice?>> { UiState.Success(it) }
      .catch { error ->
        val firestoreError =
          generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val rootError = firestoreError ?: error
        Log.w(TAG, "Error observing device state", rootError)
        emit(UiState.Error(rootError.message ?: "Gagal membaca status cloud perangkat"))
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = UiState.Loading,
      )

  fun refreshSystemStatus(context: Context) {
    val acc = RemoteAccessibilityService.isServiceEnabled(context)
    val notif =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
          PackageManager.PERMISSION_GRANTED
      } else {
        true
      }
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    val batteryIgnored = pm.isIgnoringBatteryOptimizations(context.packageName)
    val ip = DisplayBoundsHelper.getLocalIpv4Address(context)

    _permissionsState.value =
      HostPermissionsState(
        accessibilityGranted = acc,
        notificationsGranted = notif,
        batteryOptimizationIgnored = batteryIgnored,
        localWebUrl = "http://$ip:${LocalHttpBridge.DEFAULT_PORT}",
      )
    _credentialConfig.value = cryptoManager.getStoredConfig()
  }

  fun savePermanentPassword(context: Context, password: String, rotateCode: Boolean = false) {
    val trimmed = password.trim()
    if (trimmed.length < 6) {
      _actionMessage.value = "Password minimal 6 karakter."
      return
    }
    viewModelScope.launch {
      _isSaving.value = true
      try {
        val code =
          if (rotateCode) cryptoManager.rotatePairingCode()
          else cryptoManager.getOrCreatePairingCode()
        val updated = cryptoManager.setupPermanentPassword(trimmed, code)
        _credentialConfig.value = updated

        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val metrics = DisplayBoundsHelper.getScreenMetrics(context)
        val result =
          repository.registerOrUpdateCredentials(
            config = updated,
            online = RemoteRelayService.isRelayRunning.value,
            screenOn = pm.isInteractive,
            projectionActive = RemoteRelayService.isProjectionActive.value,
            accessibilityActive = RemoteAccessibilityService.isServiceEnabled(context),
            screenWidth = metrics.width,
            screenHeight = metrics.height,
          )
        if (result.isSuccess) {
          RemoteRelayService.startRelayStandby(context)
          _actionMessage.value = "Password permanen tersimpan & layanan relai siaga."
        } else {
          _actionMessage.value =
            result.exceptionOrNull()?.localizedMessage ?: "Gagal menyinkronkan ke Cloud Relay."
        }
      } finally {
        _isSaving.value = false
      }
    }
  }

  fun setAutoStartOnBoot(enabled: Boolean) {
    cryptoManager.setAutoStartOnBoot(enabled)
    _credentialConfig.value = cryptoManager.getStoredConfig()
  }

  fun clearMessage() {
    _actionMessage.value = null
  }

  fun shareWebController(context: Context) {
    try {
      val html = LocalHttpBridge.buildPreconfiguredHtml(context, cryptoManager)
      val outDir = File(context.cacheDir, "web").apply { mkdirs() }
      val outFile = File(outDir, "kendali-layar-web.html")
      outFile.writeText(html, Charsets.UTF_8)

      val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
      val shareIntent =
        Intent(Intent.ACTION_SEND).apply {
          type = "text/html"
          putExtra(Intent.EXTRA_STREAM, uri)
          putExtra(Intent.EXTRA_SUBJECT, "Kendali Layar Web Controller")
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
      context.startActivity(Intent.createChooser(shareIntent, "Bagikan Web Controller (.html)"))
    } catch (e: Exception) {
      _actionMessage.value = "Gagal mengekspor file web: ${e.localizedMessage}"
    }
  }

  companion object {
    private const val TAG = "RemoteControlVM"
  }
}
