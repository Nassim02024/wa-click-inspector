package com.example

import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class CapturedClickLog(
  val id: Long,
  val timestampMs: Long,
  val formattedTime: String,
  val eventType: Int,
  val eventTypeLabel: String,
  val packageName: String,
  val sourceAvailable: Boolean,
  val nodeText: String?,
  val contentDescription: String?,
  val className: String?,
  val viewIdResourceName: String?,
  val isClickable: Boolean?,
  val isLongClickable: Boolean?,
  val eventTextFallback: String?,
  val eventContentDescriptionFallback: String?,
  val eventClassNameFallback: String?,
  val childTexts: List<String>,
)

object AccessibilityNodeInspector {

  const val WHATSAPP_PACKAGE = "com.whatsapp"
  const val WHATSAPP_BUSINESS_PACKAGE = "com.whatsapp.w4b"
  val SUPPORTED_WHATSAPP_PACKAGES = setOf(WHATSAPP_PACKAGE, WHATSAPP_BUSINESS_PACKAGE)
  private const val MAX_DESCENDANT_DEPTH = 3
  private const val MAX_DESCENDANT_NODES = 24
  private val idGenerator = AtomicLong(System.currentTimeMillis() * 1000L)

  fun isSupportedEvent(event: AccessibilityEvent?): Boolean {
    if (event == null) return false
    val pkg = event.packageName?.toString() ?: return false
    if (pkg !in SUPPORTED_WHATSAPP_PACKAGES) return false
    return event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
      event.eventType == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED
  }

  fun eventTypeToLabel(eventType: Int): String =
    when (eventType) {
      AccessibilityEvent.TYPE_VIEW_CLICKED -> "TYPE_VIEW_CLICKED"
      AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> "TYPE_VIEW_LONG_CLICKED"
      else -> "EVENT_TYPE_$eventType"
    }

  fun inspect(event: AccessibilityEvent, nowMs: Long = System.currentTimeMillis()): CapturedClickLog? {
    if (!isSupportedEvent(event)) return null

    val eventPackage = event.packageName?.toString().orEmpty()
    val rawEventText: List<CharSequence>? = event.text
    val eventText =
      rawEventText
        ?.mapNotNull { it.toString().takeIf(String::isNotBlank) }
        ?.takeIf { it.isNotEmpty() }
        ?.joinToString(" | ")
    val eventContentDesc = event.contentDescription?.toString()?.takeIf(String::isNotBlank)
    val eventClass = event.className?.toString()?.takeIf(String::isNotBlank)

    val source: AccessibilityNodeInfo? =
      try {
        event.source
      } catch (_: SecurityException) {
        null
      }

    return try {
      if (source != null) {
        val childTexts = collectDescendantTexts(source)
        CapturedClickLog(
          id = idGenerator.incrementAndGet(),
          timestampMs = nowMs,
          formattedTime = formatTimestamp(nowMs),
          eventType = event.eventType,
          eventTypeLabel = eventTypeToLabel(event.eventType),
          packageName = source.packageName?.toString() ?: eventPackage,
          sourceAvailable = true,
          nodeText = source.text?.toString(),
          contentDescription = source.contentDescription?.toString(),
          className = source.className?.toString(),
          viewIdResourceName = source.viewIdResourceName,
          isClickable = source.isClickable,
          isLongClickable = source.isLongClickable,
          eventTextFallback = eventText,
          eventContentDescriptionFallback = eventContentDesc,
          eventClassNameFallback = eventClass,
          childTexts = childTexts,
        )
      } else {
        CapturedClickLog(
          id = idGenerator.incrementAndGet(),
          timestampMs = nowMs,
          formattedTime = formatTimestamp(nowMs),
          eventType = event.eventType,
          eventTypeLabel = eventTypeToLabel(event.eventType),
          packageName = eventPackage,
          sourceAvailable = false,
          nodeText = null,
          contentDescription = null,
          className = null,
          viewIdResourceName = null,
          isClickable = null,
          isLongClickable = null,
          eventTextFallback = eventText,
          eventContentDescriptionFallback = eventContentDesc,
          eventClassNameFallback = eventClass,
          childTexts = emptyList(),
        )
      }
    } finally {
      safeRecycle(source)
    }
  }

  private fun collectDescendantTexts(root: AccessibilityNodeInfo): List<String> {
    val results = mutableListOf<String>()
    var visitedCount = 0

    fun traverse(node: AccessibilityNodeInfo, depth: Int) {
      if (depth > MAX_DESCENDANT_DEPTH || visitedCount >= MAX_DESCENDANT_NODES) return
      val childCount = node.childCount
      for (i in 0 until childCount) {
        if (visitedCount >= MAX_DESCENDANT_NODES) break
        val child = node.getChild(i) ?: continue
        visitedCount++
        try {
          val text = child.text?.toString()?.trim()
          if (!text.isNullOrEmpty() && !results.contains(text)) {
            results.add(text)
          }
          val desc = child.contentDescription?.toString()?.trim()
          if (!desc.isNullOrEmpty() && !results.contains(desc)) {
            results.add("[desc] $desc")
          }
          if (depth < MAX_DESCENDANT_DEPTH) {
            traverse(child, depth + 1)
          }
        } finally {
          safeRecycle(child)
        }
      }
    }

    traverse(root, 1)
    return results
  }

  @Suppress("DEPRECATION")
  private fun safeRecycle(node: AccessibilityNodeInfo?) {
    if (node == null) return
    if (Build.VERSION.SDK_INT < 33) {
      try {
        node.recycle()
      } catch (_: IllegalStateException) {
        // Ignore already-recycled nodes on OEM Android 10 builds.
      }
    }
  }

  fun formatLogBlock(entry: CapturedClickLog): String {
    val sb = StringBuilder()
    sb.appendLine("==================== WHATSAPP CLICK EVENT ====================")
    sb.appendLine("Time                : ${entry.formattedTime}")
    sb.appendLine("Event type          : ${entry.eventTypeLabel} (${entry.eventType})")
    sb.appendLine("Package name        : ${entry.packageName}")
    sb.appendLine("Source node         : ${if (entry.sourceAvailable) "present" else "NULL (event.source was null)"}")
    sb.appendLine("Node text           : ${entry.nodeText ?: "<null>"}")
    sb.appendLine("Content description : ${entry.contentDescription ?: "<null>"}")
    sb.appendLine("Class name          : ${entry.className ?: "<null>"}")
    sb.appendLine("View ID             : ${entry.viewIdResourceName ?: "<null>"}")
    sb.appendLine("Clickable status    : ${entry.isClickable?.toString() ?: "<unknown>"}")
    sb.appendLine("Long-clickable      : ${entry.isLongClickable?.toString() ?: "<unknown>"}")
    if (entry.childTexts.isNotEmpty()) {
      sb.appendLine("Child node texts    : ${entry.childTexts.joinToString(" | ")}")
    }
    if (!entry.sourceAvailable || (entry.nodeText == null && entry.eventTextFallback != null)) {
      sb.appendLine("Event fallback text : ${entry.eventTextFallback ?: "<null>"}")
      sb.appendLine("Event fallback desc : ${entry.eventContentDescriptionFallback ?: "<null>"}")
      sb.appendLine("Event fallback class: ${entry.eventClassNameFallback ?: "<null>"}")
    }
    sb.append("==============================================================")
    return sb.toString()
  }

  private fun formatTimestamp(timestampMs: Long): String {
    val formatter = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    return formatter.format(Date(timestampMs))
  }
}
