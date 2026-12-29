package com.example.service

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import java.net.Inet4Address
import java.net.NetworkInterface

data class ScreenMetricsInfo(
  val width: Int,
  val height: Int,
  val densityDpi: Int,
)

object DisplayBoundsHelper {
  @Suppress("DEPRECATION")
  fun getScreenMetrics(context: Context): ScreenMetricsInfo {
    val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    val densityDpi = context.resources.displayMetrics.densityDpi.coerceAtLeast(160)
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      val bounds = wm.maximumWindowMetrics.bounds
      ScreenMetricsInfo(
        width = bounds.width().coerceAtLeast(360),
        height = bounds.height().coerceAtLeast(640),
        densityDpi = densityDpi,
      )
    } else {
      val metrics = DisplayMetrics()
      wm.defaultDisplay?.getRealMetrics(metrics)
      ScreenMetricsInfo(
        width = metrics.widthPixels.coerceAtLeast(360),
        height = metrics.heightPixels.coerceAtLeast(640),
        densityDpi = metrics.densityDpi.coerceAtLeast(densityDpi),
      )
    }
  }

  @Suppress("DEPRECATION")
  fun getLocalIpv4Address(context: Context): String {
    try {
      val interfaces = NetworkInterface.getNetworkInterfaces()
      while (interfaces.hasMoreElements()) {
        val iface = interfaces.nextElement()
        if (!iface.isUp || iface.isLoopback) continue
        val addrs = iface.inetAddresses
        while (addrs.hasMoreElements()) {
          val addr = addrs.nextElement()
          if (addr is Inet4Address && !addr.isLoopbackAddress) {
            val host = addr.hostAddress
            if (!host.isNullOrBlank()) return host
          }
        }
      }
    } catch (_: Exception) {
    }
    try {
      val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
      val ipInt = wifi?.connectionInfo?.ipAddress ?: 0
      if (ipInt != 0) {
        return "${ipInt and 0xff}.${ipInt shr 8 and 0xff}.${ipInt shr 16 and 0xff}.${ipInt shr 24 and 0xff}"
      }
    } catch (_: Exception) {
    }
    return "127.0.0.1"
  }
}
