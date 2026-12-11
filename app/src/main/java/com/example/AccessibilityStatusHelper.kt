package com.example

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityManager

object AccessibilityStatusHelper {

  fun isServiceEnabled(context: Context): Boolean {
    val expectedComponent = ComponentName(context, WhatsAppClickLoggerService::class.java)

    val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
    if (am != null) {
      val enabledServices =
        am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
      val matchedInManager =
        enabledServices.any { service ->
          val info = service.resolveInfo?.serviceInfo ?: return@any false
          info.packageName == expectedComponent.packageName &&
            info.name == expectedComponent.className
        }
      if (matchedInManager) return true
    }

    val enabledSetting =
      Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
      ) ?: return false

    val flattenedShort = expectedComponent.flattenToShortString()
    val flattenedFull = expectedComponent.flattenToString()
    return enabledSetting
      .split(':')
      .any { entry ->
        entry.equals(flattenedShort, ignoreCase = true) ||
          entry.equals(flattenedFull, ignoreCase = true)
      }
  }

  fun openAccessibilitySettings(context: Context) {
    val intent =
      Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
    context.startActivity(intent)
  }
}
