package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.security.CryptoManager

class BootCompletedReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent?) {
    val action = intent?.action ?: return
    if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_LOCKED_BOOT_COMPLETED) {
      return
    }
    val crypto = CryptoManager(context)
    val cfg = crypto.getStoredConfig()
    if (cfg.autoStartOnBoot && cfg.hasMasterKey) {
      try {
        RemoteRelayService.startRelayStandby(context)
      } catch (e: Exception) {
        Log.w("BootCompletedReceiver", "Auto-start deferred by OS policy: ${e.message}")
      }
    }
  }
}
