package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.data.DecryptedCommand
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class RemoteAccessibilityService : AccessibilityService() {

  override fun onServiceConnected() {
    super.onServiceConnected()
    instance = this
    _isConnected.value = true
  }

  override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    // Event metadata is retained via active window queries when executing remote commands.
  }

  override fun onInterrupt() {
    // No ongoing TTS/feedback to interrupt.
  }

  override fun onDestroy() {
    super.onDestroy()
    if (instance === this) {
      instance = null
    }
    _isConnected.value = false
  }

  fun executeCommand(cmd: DecryptedCommand): Boolean {
    val metrics = DisplayBoundsHelper.getScreenMetrics(this)
    val maxW = metrics.width.toFloat()
    val maxH = metrics.height.toFloat()

    return when (cmd.type) {
      "TAP" -> {
        val px = (cmd.x.coerceIn(0f, 1f) * maxW).coerceIn(1f, maxW - 1f)
        val py = (cmd.y.coerceIn(0f, 1f) * maxH).coerceIn(1f, maxH - 1f)
        dispatchPointGesture(px, py, 60L)
      }
      "LONG_PRESS" -> {
        val px = (cmd.x.coerceIn(0f, 1f) * maxW).coerceIn(1f, maxW - 1f)
        val py = (cmd.y.coerceIn(0f, 1f) * maxH).coerceIn(1f, maxH - 1f)
        val duration = cmd.durationMs.coerceIn(450L, 2000L)
        dispatchPointGesture(px, py, duration)
      }
      "SWIPE" -> {
        val x1 = (cmd.x.coerceIn(0f, 1f) * maxW).coerceIn(1f, maxW - 1f)
        val y1 = (cmd.y.coerceIn(0f, 1f) * maxH).coerceIn(1f, maxH - 1f)
        val x2 = (cmd.x2.coerceIn(0f, 1f) * maxW).coerceIn(1f, maxW - 1f)
        val y2 = (cmd.y2.coerceIn(0f, 1f) * maxH).coerceIn(1f, maxH - 1f)
        val duration = cmd.durationMs.coerceIn(80L, 2500L)
        dispatchSwipeGesture(x1, y1, x2, y2, duration)
      }
      "BACK" -> performGlobalAction(GLOBAL_ACTION_BACK)
      "HOME" -> performGlobalAction(GLOBAL_ACTION_HOME)
      "RECENTS" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
      "NOTIFICATIONS" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
      "POWER_DIALOG" -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
      "LOCK_SCREEN" -> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
          performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        } else {
          false
        }
      }
      "TYPE_TEXT" -> injectTextIntoFocusedField(cmd.text.take(1000))
      else -> false
    }
  }

  private fun dispatchPointGesture(x: Float, y: Float, durationMs: Long): Boolean {
    val path = Path().apply { moveTo(x, y) }
    val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
    val gesture = GestureDescription.Builder().addStroke(stroke).build()
    return dispatchGesture(gesture, null, null)
  }

  private fun dispatchSwipeGesture(
    x1: Float,
    y1: Float,
    x2: Float,
    y2: Float,
    durationMs: Long,
  ): Boolean {
    val path = Path().apply {
      moveTo(x1, y1)
      lineTo(x2, y2)
    }
    val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
    val gesture = GestureDescription.Builder().addStroke(stroke).build()
    return dispatchGesture(gesture, null, null)
  }

  private fun injectTextIntoFocusedField(text: String): Boolean {
    val root = rootInActiveWindow ?: return false
    val focused =
      root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditableNode(root) ?: return false
    val args =
      Bundle().apply {
        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
      }
    return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
  }

  private fun findFirstEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
    if (node == null) return null
    if (node.isEditable && node.isEnabled) return node
    for (i in 0 until node.childCount) {
      val match = findFirstEditableNode(node.getChild(i))
      if (match != null) return match
    }
    return null
  }

  companion object {
    @Volatile var instance: RemoteAccessibilityService? = null
      private set

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    fun isServiceEnabled(context: Context): Boolean {
      if (instance != null) return true
      val expectedComponent =
        ComponentName(context, RemoteAccessibilityService::class.java).flattenToString()
      val enabledServices =
        Settings.Secure.getString(
          context.contentResolver,
          Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
      return enabledServices.split(":").any {
        it.equals(expectedComponent, ignoreCase = true)
      }
    }
  }
}
