package com.example

import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class InspectedNodeInfo(
  val role: String,
  val depth: Int,
  val className: String?,
  val text: String?,
  val contentDescription: String?,
  val viewIdResourceName: String?,
  val isClickable: Boolean,
  val actions: List<String>,
  val boundsInScreen: String,
)

data class CapturedClickLog(
  val id: Long,
  val timestampMs: Long,
  val formattedTime: String,
  val eventType: Int,
  val eventTypeLabel: String,
  val packageName: String,
  val detectedPdfName: String,
  val detectedSizeText: String?,
  val eventTextList: List<String>,
  val parcelableDataClassName: String?,
  val accessibleUriFound: String?,
  val sourceNode: InspectedNodeInfo?,
  val parentChain: List<InspectedNodeInfo>,
  val childNodes: List<InspectedNodeInfo>,
  val storageVerification: StorageVerificationResult? = null,
)

object AccessibilityNodeInspector {

  const val WHATSAPP_PACKAGE = "com.whatsapp"
  const val WHATSAPP_BUSINESS_PACKAGE = "com.whatsapp.w4b"
  val SUPPORTED_WHATSAPP_PACKAGES = setOf(WHATSAPP_PACKAGE, WHATSAPP_BUSINESS_PACKAGE)

  const val MAX_TRAVERSAL_DEPTH = 5
  private const val MAX_CHILD_NODES = 40
  private val PDF_FILENAME_REGEX = Regex("""[^,;\n\r]+\.pdf""", RegexOption.IGNORE_CASE)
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

  fun extractPdfFilename(candidate: CharSequence?): String? {
    val raw = candidate?.toString()?.trim() ?: return null
    if (raw.isEmpty()) return null
    val match = PDF_FILENAME_REGEX.find(raw) ?: return null
    return match.value.trim().takeIf { it.isNotEmpty() }
  }

  fun inspect(event: AccessibilityEvent, nowMs: Long = System.currentTimeMillis()): CapturedClickLog? {
    if (!isSupportedEvent(event)) return null

    val eventPackage = event.packageName?.toString().orEmpty()
    val rawEventText: List<CharSequence>? = event.text
    val eventTextList =
      rawEventText
        ?.mapNotNull { it.toString().trim().takeIf(String::isNotEmpty) }
        .orEmpty()
    val eventContentDesc = event.contentDescription?.toString()?.trim()?.takeIf(String::isNotEmpty)

    @Suppress("DEPRECATION")
    val parcelable = event.parcelableData
    val parcelableDataClassName = parcelable?.javaClass?.name
    val accessibleUriFound =
      if (parcelable is Uri && (parcelable.scheme == "content" || parcelable.scheme == "file")) {
        parcelable.toString()
      } else {
        null
      }

    val source: AccessibilityNodeInfo? =
      try {
        event.source
      } catch (_: SecurityException) {
        null
      }

    return try {
      val childNodes = if (source != null) collectNearbyChildren(source) else emptyList()

      val detectedPdfName =
        eventTextList.firstNotNullOfOrNull(::extractPdfFilename)
          ?: extractPdfFilename(eventContentDesc)
          ?: extractPdfFilename(source?.text)
          ?: extractPdfFilename(source?.contentDescription)
          ?: childNodes.firstNotNullOfOrNull { child ->
            extractPdfFilename(child.text) ?: extractPdfFilename(child.contentDescription)
          }

      // Only inspect and log events containing a PDF filename;
      // ignore unrelated chat messages, phone numbers, or personal UI clicks.
      if (detectedPdfName == null) {
        return null
      }

      val sourceNode = source?.let { extractNodeInfo(it, role = "SOURCE", depth = 0) }
      val parentChain = if (source != null) collectParentChain(source) else emptyList()

      val sizeCandidates =
        eventTextList +
          listOfNotNull(
            eventContentDesc,
            sourceNode?.text,
            sourceNode?.contentDescription,
          ) +
          childNodes.flatMap { listOfNotNull(it.text, it.contentDescription) }
      val detectedSizeText = PdfStorageLocator.extractSizeText(sizeCandidates)

      CapturedClickLog(
        id = idGenerator.incrementAndGet(),
        timestampMs = nowMs,
        formattedTime = formatTimestamp(nowMs),
        eventType = event.eventType,
        eventTypeLabel = eventTypeToLabel(event.eventType),
        packageName = source?.packageName?.toString() ?: eventPackage,
        detectedPdfName = detectedPdfName,
        detectedSizeText = detectedSizeText,
        eventTextList = eventTextList,
        parcelableDataClassName = parcelableDataClassName,
        accessibleUriFound = accessibleUriFound,
        sourceNode = sourceNode,
        parentChain = parentChain,
        childNodes = childNodes,
        storageVerification =
          StorageVerificationResult(
            status = StorageMatchStatus.SEARCHING_MEDIASTORE,
            source = StorageSource.NONE,
            matchedUri = null,
            uriAvailable = false,
            uriDisplayName = null,
            uriSizeBytes = null,
            filenameMatches = null,
            sizeMatches = null,
            uriReadable = false,
            hasPdfSignature = false,
            firstFiveBytesHex = null,
            diagnosticMessage = "Searching accessible MediaStore entries...",
          ),
      )
    } finally {
      safeRecycle(source)
    }
  }

  private fun collectParentChain(source: AccessibilityNodeInfo): List<InspectedNodeInfo> {
    val parents = mutableListOf<InspectedNodeInfo>()
    var current: AccessibilityNodeInfo? = source.parent
    var depth = 1

    while (current != null && depth <= MAX_TRAVERSAL_DEPTH) {
      val info = extractNodeInfo(current, role = "PARENT_$depth", depth = depth)
      parents.add(info)

      val cls = current.className?.toString().orEmpty()
      val isScrollContainer =
        cls.contains("RecyclerView", ignoreCase = true) ||
          cls.contains("ListView", ignoreCase = true)

      val next = if (!isScrollContainer && depth < MAX_TRAVERSAL_DEPTH) current.parent else null
      safeRecycle(current)
      current = next
      depth++
    }

    return parents
  }

  private fun collectNearbyChildren(source: AccessibilityNodeInfo): List<InspectedNodeInfo> {
    val children = mutableListOf<InspectedNodeInfo>()

    fun traverse(node: AccessibilityNodeInfo, depth: Int) {
      if (depth > MAX_TRAVERSAL_DEPTH || children.size >= MAX_CHILD_NODES) return
      val count = node.childCount
      for (i in 0 until count) {
        if (children.size >= MAX_CHILD_NODES) break
        val child = node.getChild(i) ?: continue
        try {
          children.add(
            extractNodeInfo(
              node = child,
              role = "CHILD_D${depth}_$i",
              depth = depth,
            )
          )
          if (depth < MAX_TRAVERSAL_DEPTH) {
            traverse(child, depth + 1)
          }
        } finally {
          safeRecycle(child)
        }
      }
    }

    traverse(source, 1)
    return children
  }

  private fun extractNodeInfo(
    node: AccessibilityNodeInfo,
    role: String,
    depth: Int,
  ): InspectedNodeInfo {
    val rect = Rect()
    node.getBoundsInScreen(rect)
    val boundsText =
      "[${rect.left}, ${rect.top} - ${rect.right}, ${rect.bottom}] (${rect.width()}x${rect.height()})"

    val actionsList =
      node.actionList
        ?.map(::formatAction)
        .orEmpty()

    return InspectedNodeInfo(
      role = role,
      depth = depth,
      className = node.className?.toString(),
      text = node.text?.toString(),
      contentDescription = node.contentDescription?.toString(),
      viewIdResourceName = node.viewIdResourceName,
      isClickable = node.isClickable,
      actions = actionsList,
      boundsInScreen = boundsText,
    )
  }

  private fun formatAction(action: AccessibilityNodeInfo.AccessibilityAction): String {
    val name =
      when (action.id) {
        AccessibilityNodeInfo.ACTION_FOCUS -> "ACTION_FOCUS"
        AccessibilityNodeInfo.ACTION_CLEAR_FOCUS -> "ACTION_CLEAR_FOCUS"
        AccessibilityNodeInfo.ACTION_SELECT -> "ACTION_SELECT"
        AccessibilityNodeInfo.ACTION_CLEAR_SELECTION -> "ACTION_CLEAR_SELECTION"
        AccessibilityNodeInfo.ACTION_CLICK -> "ACTION_CLICK"
        AccessibilityNodeInfo.ACTION_LONG_CLICK -> "ACTION_LONG_CLICK"
        AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> "ACTION_ACCESSIBILITY_FOCUS"
        AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> "ACTION_CLEAR_ACCESSIBILITY_FOCUS"
        AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY -> "ACTION_NEXT_AT_MOVEMENT_GRANULARITY"
        AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY -> "ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY"
        AccessibilityNodeInfo.ACTION_NEXT_HTML_ELEMENT -> "ACTION_NEXT_HTML_ELEMENT"
        AccessibilityNodeInfo.ACTION_PREVIOUS_HTML_ELEMENT -> "ACTION_PREVIOUS_HTML_ELEMENT"
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> "ACTION_SCROLL_FORWARD"
        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> "ACTION_SCROLL_BACKWARD"
        AccessibilityNodeInfo.ACTION_COPY -> "ACTION_COPY"
        AccessibilityNodeInfo.ACTION_PASTE -> "ACTION_PASTE"
        AccessibilityNodeInfo.ACTION_CUT -> "ACTION_CUT"
        AccessibilityNodeInfo.ACTION_SET_SELECTION -> "ACTION_SET_SELECTION"
        AccessibilityNodeInfo.ACTION_EXPAND -> "ACTION_EXPAND"
        AccessibilityNodeInfo.ACTION_COLLAPSE -> "ACTION_COLLAPSE"
        AccessibilityNodeInfo.ACTION_DISMISS -> "ACTION_DISMISS"
        AccessibilityNodeInfo.ACTION_SET_TEXT -> "ACTION_SET_TEXT"
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id -> "ACTION_SHOW_ON_SCREEN"
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_TO_POSITION.id -> "ACTION_SCROLL_TO_POSITION"
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id -> "ACTION_SCROLL_UP"
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id -> "ACTION_SCROLL_LEFT"
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id -> "ACTION_SCROLL_DOWN"
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id -> "ACTION_SCROLL_RIGHT"
        AccessibilityNodeInfo.AccessibilityAction.ACTION_CONTEXT_CLICK.id -> "ACTION_CONTEXT_CLICK"
        else -> "ACTION_${action.id}"
      }
    val label = action.label?.toString()?.takeIf { it.isNotBlank() }
    return if (label != null) "$name (label=\"$label\")" else name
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
    sb.appendLine("==================== WHATSAPP PDF CLICK EVENT ====================")
    sb.appendLine("Time                  : ${entry.formattedTime}")
    sb.appendLine("Event type            : ${entry.eventTypeLabel} (${entry.eventType})")
    sb.appendLine("Package name          : ${entry.packageName}")
    sb.appendLine("Detected PDF filename : ${entry.detectedPdfName}")
    sb.appendLine("Detected PDF size     : ${entry.detectedSizeText ?: "<not exposed>"}")
    sb.appendLine(
      "Event text list       : ${if (entry.eventTextList.isEmpty()) "<empty>" else entry.eventTextList.joinToString(" | ")}",
    )
    sb.appendLine("parcelableData class  : ${entry.parcelableDataClassName ?: "<null>"}")
    sb.appendLine(
      "Event URI             : ${entry.accessibleUriFound ?: "None exposed in event"}",
    )

    val verification = entry.storageVerification
    if (verification != null) {
      sb.appendLine("--- STORAGE LOCATOR & PDF VERIFICATION ---")
      sb.appendLine("Status                : ${verification.status} (via ${verification.source})")
      sb.appendLine("URI available         : ${verification.uriAvailable}")
      sb.appendLine("Content URI           : ${verification.matchedUri ?: "<none>"}")
      sb.appendLine("URI display name      : ${verification.uriDisplayName ?: "<null>"}")
      sb.appendLine("URI byte size         : ${PdfStorageLocator.formatBytesHuman(verification.uriSizeBytes)}")
      sb.appendLine("Filename matches      : ${verification.filenameMatches?.toString() ?: "<unknown>"}")
      sb.appendLine("Size matches          : ${verification.sizeMatches?.toString() ?: "<unknown>"}")
      sb.appendLine("First 5 bytes (%PDF-) : ${verification.firstFiveBytesHex ?: "<not read>"} (valid=${verification.hasPdfSignature})")
      sb.appendLine("Notes                 : ${verification.diagnosticMessage}")
    }

    if (entry.sourceNode != null) {
      sb.appendLine("--- SOURCE NODE ---")
      appendNodeBlock(sb, entry.sourceNode)
    } else {
      sb.appendLine("--- SOURCE NODE: <null> ---")
    }

    if (entry.parentChain.isNotEmpty()) {
      sb.appendLine("--- PARENT CHAIN (max depth $MAX_TRAVERSAL_DEPTH) ---")
      entry.parentChain.forEach { parent -> appendNodeBlock(sb, parent) }
    }

    if (entry.childNodes.isNotEmpty()) {
      sb.appendLine("--- NEARBY CHILD NODES (max depth $MAX_TRAVERSAL_DEPTH) ---")
      entry.childNodes.forEach { child -> appendNodeBlock(sb, child) }
    }

    sb.append("==================================================================")
    return sb.toString()
  }

  private fun appendNodeBlock(sb: StringBuilder, node: InspectedNodeInfo) {
    sb.appendLine("[${node.role}] (depth=${node.depth})")
    sb.appendLine("  Class name          : ${node.className ?: "<null>"}")
    sb.appendLine("  Text                : ${node.text ?: "<null>"}")
    sb.appendLine("  Content description : ${node.contentDescription ?: "<null>"}")
    sb.appendLine("  View ID             : ${node.viewIdResourceName ?: "<null>"}")
    sb.appendLine("  Clickable status    : ${node.isClickable}")
    sb.appendLine(
      "  Actions             : ${if (node.actions.isEmpty()) "<none>" else node.actions.joinToString(", ")}",
    )
    sb.appendLine("  Bounds on screen    : ${node.boundsInScreen}")
  }

  private fun formatTimestamp(timestampMs: Long): String {
    val formatter = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    return formatter.format(Date(timestampMs))
  }
}
