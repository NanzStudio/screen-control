package com.example.ui

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ScreenShare
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.RemoteDevice
import com.example.data.UiState
import com.example.service.RemoteAccessibilityService
import com.example.service.RemoteRelayService
import com.example.ui.auth.signOut

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(viewModel: RemoteControlViewModel) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val scope = rememberCoroutineScope()
  val credentialManager = remember(context) { CredentialManager.create(context) }

  val config by viewModel.credentialConfig.collectAsStateWithLifecycle()
  val permissions by viewModel.permissionsState.collectAsStateWithLifecycle()
  val actionMessage by viewModel.actionMessage.collectAsStateWithLifecycle()
  val isSaving by viewModel.isSaving.collectAsStateWithLifecycle()
  val cloudState by viewModel.cloudDeviceState.collectAsStateWithLifecycle()

  val isRelayRunning by RemoteRelayService.isRelayRunning.collectAsStateWithLifecycle()
  val isProjectionActive by RemoteRelayService.isProjectionActive.collectAsStateWithLifecycle()
  val isAccConnected by RemoteAccessibilityService.isConnected.collectAsStateWithLifecycle()

  val snackbarHostState = remember { SnackbarHostState() }
  var showPasswordDialog by remember { mutableStateOf(false) }
  var rotateCodeChecked by remember { mutableStateOf(false) }
  var passwordInput by remember { mutableStateOf("") }
  var showPasswordChars by remember { mutableStateOf(false) }

  val notifPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
      viewModel.refreshSystemStatus(context)
    }

  val projectionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      if (result.resultCode == Activity.RESULT_OK && result.data != null) {
        RemoteRelayService.startWithProjection(context, result.resultCode, result.data!!)
      }
      viewModel.refreshSystemStatus(context)
    }

  fun launchProjectionPrompt() {
    if (!config.hasMasterKey) {
      showPasswordDialog = true
      return
    }
    val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    val captureIntent =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        mgr.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
      } else {
        mgr.createScreenCaptureIntent()
      }
    projectionLauncher.launch(captureIntent)
  }

  LaunchedEffect(actionMessage) {
    val msg = actionMessage
    if (!msg.isNullOrBlank()) {
      snackbarHostState.showSnackbar(msg)
      viewModel.clearMessage()
    }
  }

  DisposableEffect(lifecycleOwner, isAccConnected) {
    viewModel.refreshSystemStatus(context)
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        viewModel.refreshSystemStatus(context)
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  Scaffold(
    containerColor = MaterialTheme.colorScheme.background,
    contentWindowInsets = WindowInsets.safeDrawing,
    snackbarHost = { SnackbarHost(snackbarHostState) },
    topBar = {
      TopAppBar(
        colors =
          TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            titleContentColor = MaterialTheme.colorScheme.onBackground,
          ),
        title = {
          Column {
            Text(text = "Kendali Layar", style = MaterialTheme.typography.titleLarge)
            val statusText =
              when {
                isProjectionActive -> "Proyeksi & Relai Aktif"
                isRelayRunning -> "Relai Siaga (Layar Terkendali)"
                else -> "Layanan Nonaktif"
              }
            Text(
              text = statusText,
              style = MaterialTheme.typography.labelSmall,
              color =
                if (isRelayRunning) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        },
        actions = {
          IconButton(
            onClick = {
              RemoteRelayService.stopRelay(context)
              signOut(credentialManager, scope)
            },
            modifier = Modifier.testTag("sign_out_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.Logout,
              contentDescription = "Keluar akun Google",
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        },
      )
    },
  ) { innerPadding ->
    Box(
      modifier = Modifier.fillMaxSize().padding(innerPadding).navigationBarsPadding(),
      contentAlignment = Alignment.TopCenter,
    ) {
      Column(
        modifier =
          Modifier.fillMaxWidth()
            .widthIn(max = 600.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        // 1. Connection Code & Permanent Password Card
        Surface(
          modifier = Modifier.fillMaxWidth(),
          shape = MaterialTheme.shapes.large,
          color = MaterialTheme.colorScheme.surface,
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
          Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Column {
                Text(
                  text = "KODE SAMBUNGAN PERANGKAT",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                  text = config.pairingCode,
                  style = MaterialTheme.typography.headlineLarge,
                  color = MaterialTheme.colorScheme.primary,
                )
              }
              IconButton(
                onClick = {
                  copyToClipboard(context, "Kode Perangkat", config.pairingCode)
                },
                modifier = Modifier.testTag("copy_code_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.ContentCopy,
                  contentDescription = "Salin kode perangkat",
                  tint = MaterialTheme.colorScheme.onSurface,
                )
              }
            }

            if (!config.hasMasterKey) {
              Text(
                text =
                  "Atur password permanen (AES-256-GCM) agar web dapat terhubung kapan saja selama layanan aktif.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.secondary,
              )
              OutlinedTextField(
                value = passwordInput,
                onValueChange = { passwordInput = it },
                label = { Text("Password Permanen (min. 6 karakter)") },
                singleLine = true,
                visualTransformation =
                  if (showPasswordChars) VisualTransformation.None
                  else PasswordVisualTransformation(),
                trailingIcon = {
                  IconButton(onClick = { showPasswordChars = !showPasswordChars }) {
                    Icon(
                      imageVector =
                        if (showPasswordChars) Icons.Rounded.VisibilityOff
                        else Icons.Rounded.Visibility,
                      contentDescription = "Tampilkan atau sembunyikan password",
                    )
                  }
                },
                modifier = Modifier.fillMaxWidth().testTag("password_input"),
              )
              Button(
                onClick = {
                  viewModel.savePermanentPassword(context, passwordInput, rotateCode = false)
                  passwordInput = ""
                },
                enabled = !isSaving && passwordInput.length >= 6,
                modifier =
                  Modifier.fillMaxWidth().height(48.dp).testTag("save_password_button"),
              ) {
                Text(if (isSaving) "Menyimpan..." else "Simpan Password & Aktifkan Relai")
              }
            } else {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Key,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                  )
                  Text(
                    text = "Password permanen terenkripsi siap",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                  )
                }
                TextButton(
                  onClick = {
                    rotateCodeChecked = false
                    showPasswordDialog = true
                  },
                  modifier = Modifier.testTag("change_password_button"),
                ) {
                  Text("Ubah")
                }
              }
            }
          }
        }

        // 2. Guided Permissions Card
        Surface(
          modifier = Modifier.fillMaxWidth(),
          shape = MaterialTheme.shapes.large,
          color = MaterialTheme.colorScheme.surface,
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
          Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Text(
              text = "Izin Akses Kontrol & Proyeksi",
              style = MaterialTheme.typography.titleMedium,
            )

            PermissionRow(
              icon = Icons.Rounded.TouchApp,
              title = "Aksesibilitas (Sentuh, Geser & Kunci)",
              granted = permissions.accessibilityGranted || isAccConnected,
              actionLabel = if (permissions.accessibilityGranted || isAccConnected) "Aktif" else "Izinkan",
              testTag = "grant_accessibility_button",
              onClick = {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
              },
            )

            PermissionRow(
              icon = Icons.Rounded.ScreenShare,
              title = "Proyeksi Layar ke Web",
              granted = isProjectionActive,
              actionLabel = if (isProjectionActive) "Aktif" else "Izinkan",
              testTag = "grant_projection_button",
              onClick = { launchProjectionPrompt() },
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
              PermissionRow(
                icon = Icons.Rounded.NotificationsActive,
                title = "Notifikasi Layanan Latar Belakang",
                granted = permissions.notificationsGranted,
                actionLabel = if (permissions.notificationsGranted) "Aktif" else "Izinkan",
                testTag = "grant_notification_button",
                onClick = {
                  notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                },
              )
            }

            PermissionRow(
              icon = Icons.Rounded.BatteryChargingFull,
              title = "Bebas Optimasi Baterai (Layar Mati)",
              granted = permissions.batteryOptimizationIgnored,
              actionLabel = if (permissions.batteryOptimizationIgnored) "Aktif" else "Izinkan",
              testTag = "grant_battery_button",
              onClick = {
                val intent =
                  Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:${context.packageName}"),
                  )
                runCatching { context.startActivity(intent) }
              },
            )

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = "Siaga Otomatis Setelah Restart",
                  style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                  text = "Menghidupkan relai perintah saat HP menyala ulang",
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              Switch(
                checked = config.autoStartOnBoot,
                onCheckedChange = { viewModel.setAutoStartOnBoot(it) },
                modifier = Modifier.testTag("auto_boot_switch"),
              )
            }
          }
        }

        // 3. Primary Relay Control & Web Controller Access
        Surface(
          modifier = Modifier.fillMaxWidth(),
          shape = MaterialTheme.shapes.large,
          color = MaterialTheme.colorScheme.surface,
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
          Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Text(
              text = "Sambungan Web Controller",
              style = MaterialTheme.typography.titleMedium,
            )

            when (val st = cloudState) {
              is UiState.Error -> {
                Text(
                  text = "Info Cloud: ${st.message}",
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.secondary,
                )
              }
              is UiState.Success<RemoteDevice?> -> {
                val dev = st.data
                Text(
                  text =
                    if (dev != null) "Terdaftar di Cloud Relay • ${dev.deviceName}"
                    else "Simpan password permanen untuk mendaftarkan perangkat ke Cloud Relay.",
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              UiState.Loading -> {
                Text(
                  text = "Menghubungkan status Cloud Relay...",
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              if (!isRelayRunning || !isProjectionActive) {
                Button(
                  onClick = {
                    if (!config.hasMasterKey) {
                      showPasswordDialog = true
                    } else {
                      RemoteRelayService.startRelayStandby(context)
                      launchProjectionPrompt()
                    }
                  },
                  modifier =
                    Modifier.weight(1f).height(48.dp).testTag("toggle_relay_button"),
                ) {
                  Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(Modifier.width(6.dp))
                  Text("Mulai Proyeksi")
                }
              } else {
                Button(
                  onClick = { RemoteRelayService.stopRelay(context) },
                  colors =
                    ButtonDefaults.buttonColors(
                      containerColor = MaterialTheme.colorScheme.errorContainer,
                      contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                  modifier =
                    Modifier.weight(1f).height(48.dp).testTag("toggle_relay_button"),
                ) {
                  Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                  Spacer(Modifier.width(6.dp))
                  Text("Hentikan")
                }
              }

              OutlinedButton(
                onClick = { viewModel.shareWebController(context) },
                modifier = Modifier.weight(1f).height(48.dp).testTag("share_web_button"),
              ) {
                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Bagikan Web")
              }
            }

            Surface(
              modifier = Modifier.fillMaxWidth(),
              shape = MaterialTheme.shapes.small,
              color = MaterialTheme.colorScheme.background,
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = "Alamat Wi-Fi Lokal",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                  Text(
                    text = permissions.localWebUrl,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                  )
                }
                IconButton(
                  onClick = {
                    copyToClipboard(context, "Alamat Web", permissions.localWebUrl)
                  },
                  modifier = Modifier.testTag("copy_url_button"),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = "Salin alamat web lokal",
                  )
                }
              }
            }
          }
        }
      }
    }
  }

  if (showPasswordDialog) {
    var modalPass by remember { mutableStateOf("") }
    AlertDialog(
      onDismissRequest = { showPasswordDialog = false },
      title = { Text("Password Permanen") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text(
            text = "Masukkan password permanen baru (minimal 6 karakter).",
            style = MaterialTheme.typography.bodyMedium,
          )
          OutlinedTextField(
            value = modalPass,
            onValueChange = { modalPass = it },
            label = { Text("Password baru") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth().testTag("modal_password_input"),
          )
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text("Buat kode perangkat baru", style = MaterialTheme.typography.bodyMedium)
            Switch(checked = rotateCodeChecked, onCheckedChange = { rotateCodeChecked = it })
          }
        }
      },
      confirmButton = {
        Button(
          onClick = {
            viewModel.savePermanentPassword(context, modalPass, rotateCode = rotateCodeChecked)
            showPasswordDialog = false
          },
          enabled = modalPass.trim().length >= 6 && !isSaving,
          modifier = Modifier.testTag("confirm_password_button"),
        ) {
          Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(6.dp))
          Text("Simpan")
        }
      },
      dismissButton = {
        TextButton(onClick = { showPasswordDialog = false }) { Text("Batal") }
      },
    )
  }
}

@Composable
private fun PermissionRow(
  icon: ImageVector,
  title: String,
  granted: Boolean,
  actionLabel: String,
  testTag: String,
  onClick: () -> Unit,
) {
  Surface(
    modifier = Modifier.fillMaxWidth(),
    shape = MaterialTheme.shapes.medium,
    color = MaterialTheme.colorScheme.background,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint =
          if (granted) MaterialTheme.colorScheme.primary
          else MaterialTheme.colorScheme.secondary,
        modifier = Modifier.size(22.dp),
      )
      Column(modifier = Modifier.weight(1f)) {
        Text(text = title, style = MaterialTheme.typography.bodyMedium)
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Icon(
            imageVector =
              if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
            contentDescription = null,
            tint =
              if (granted) MaterialTheme.colorScheme.primary
              else MaterialTheme.colorScheme.secondary,
            modifier = Modifier.size(14.dp),
          )
          Text(
            text = if (granted) "Diizinkan" else "Perlu izin",
            style = MaterialTheme.typography.labelSmall,
            color =
              if (granted) MaterialTheme.colorScheme.primary
              else MaterialTheme.colorScheme.secondary,
          )
        }
      }
      OutlinedButton(
        onClick = onClick,
        modifier = Modifier.height(48.dp).testTag(testTag),
      ) {
        Text(actionLabel)
      }
    }
  }
}

private fun copyToClipboard(context: Context, label: String, value: String) {
  val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
  cm.setPrimaryClip(ClipData.newPlainText(label, value))
}
