package com.example

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Build
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class WhatsAppClickLoggerService : AccessibilityService() {

  companion object {
    const val TAG = "WhatsAppClickLogger"
  }

  private var serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  override fun onServiceConnected() {
    super.onServiceConnected()
    serviceScope.cancel()
    serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Reinforce XML configuration defensively for OEM Android 10 devices (e.g., Xiaomi MIUI).
    val info =
      serviceInfo?.apply {
        eventTypes =
          AccessibilityEvent.TYPE_VIEW_CLICKED or AccessibilityEvent.TYPE_VIEW_LONG_CLICKED
        packageNames = AccessibilityNodeInspector.SUPPORTED_WHATSAPP_PACKAGES.toTypedArray()
        feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
        flags =
          flags or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
            AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        notificationTimeout = 100
      }
    if (info != null) {
      serviceInfo = info
    }

    val deviceInfo =
      "Connected on Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) - ${Build.MANUFACTURER} ${Build.MODEL}"
    Log.i(TAG, deviceInfo)
    Log.i(
      TAG,
      "Listening strictly for PDF click/long-click events from ${AccessibilityNodeInspector.SUPPORTED_WHATSAPP_PACKAGES.joinToString()}"
    )
    AccessibilityLogStore.setServiceConnected(true, deviceInfo, applicationContext)
  }

  override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    if (event == null) return

    // Defensive check: ignore anything not from WhatsApp / WhatsApp Business or not click/long-click.
    if (!AccessibilityNodeInspector.isSupportedEvent(event)) {
      return
    }

    try {
      // Returns null when the event does not contain a PDF filename (ignores unrelated messages/PII).
      val captured = AccessibilityNodeInspector.inspect(event) ?: return
      if (captured.sourceNode == null) {
        Log.w(
          TAG,
          "event.source was null for PDF click (${captured.detectedPdfName}) in ${captured.packageName}."
        )
      }
      AccessibilityLogStore.addLog(captured, applicationContext)

      serviceScope.launch {
        val verification = PdfStorageLocator.locateInMediaStore(applicationContext, captured)
        AccessibilityLogStore.updateStorageVerification(
          logId = captured.id,
          verification = verification,
          context = applicationContext,
        )
        val updatedEntry = captured.copy(storageVerification = verification)
        Log.d(TAG, "\n${AccessibilityNodeInspector.formatLogBlock(updatedEntry)}")
      }
    } catch (e: Exception) {
      Log.e(TAG, "Failed to inspect AccessibilityNodeInfo for WhatsApp PDF event", e)
    }
  }

  override fun onInterrupt() {
    Log.w(TAG, "AccessibilityService interrupted by system")
    AccessibilityLogStore.setServiceConnected(false, "Service interrupted by system", applicationContext)
  }

  override fun onDestroy() {
    Log.i(TAG, "AccessibilityService destroyed")
    serviceScope.cancel()
    AccessibilityLogStore.setServiceConnected(false, "Service stopped / destroyed", applicationContext)
    super.onDestroy()
  }
}
