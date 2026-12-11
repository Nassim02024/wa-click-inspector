package com.example

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

object AccessibilityLogStore {
  private const val MAX_ENTRIES = 50
  private const val PREFS_NAME = "wa_click_inspector_logs_v3"
  private const val KEY_LOGS_JSON = "logs_json"
  private const val KEY_LAST_SYSTEM_EVENT = "last_system_event"

  private val lock = Any()
  @Volatile private var initialized = false

  private val _serviceConnected = MutableStateFlow(false)
  val serviceConnected: StateFlow<Boolean> = _serviceConnected.asStateFlow()

  private val _logs = MutableStateFlow<List<CapturedClickLog>>(emptyList())
  val logs: StateFlow<List<CapturedClickLog>> = _logs.asStateFlow()

  private val _lastSystemEvent = MutableStateFlow<String?>(null)
  val lastSystemEvent: StateFlow<String?> = _lastSystemEvent.asStateFlow()

  fun init(context: Context) {
    if (initialized) return
    synchronized(lock) {
      if (initialized) return
      val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      val savedEvent = prefs.getString(KEY_LAST_SYSTEM_EVENT, null)
      if (savedEvent != null && _lastSystemEvent.value == null) {
        _lastSystemEvent.value = savedEvent
      }
      val raw = prefs.getString(KEY_LOGS_JSON, null)
      if (!raw.isNullOrBlank()) {
        val loaded = decodeLogs(raw)
        if (loaded.isNotEmpty()) {
          _logs.update { current ->
            if (current.isEmpty()) loaded.take(MAX_ENTRIES)
            else (current + loaded).distinctBy { it.id to it.timestampMs }.take(MAX_ENTRIES)
          }
        }
      }
      initialized = true
    }
  }

  fun setServiceConnected(connected: Boolean, detail: String? = null, context: Context? = null) {
    if (context != null) init(context)
    _serviceConnected.value = connected
    if (detail != null) {
      _lastSystemEvent.value = detail
      context?.applicationContext
        ?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        ?.edit()
        ?.putString(KEY_LAST_SYSTEM_EVENT, detail)
        ?.apply()
    }
  }

  fun addLog(entry: CapturedClickLog, context: Context? = null) {
    if (context != null) init(context)
    var updatedList: List<CapturedClickLog> = emptyList()
    _logs.update { current ->
      updatedList = (listOf(entry) + current).take(MAX_ENTRIES)
      updatedList
    }
    if (context != null) {
      persistLogs(context.applicationContext, updatedList)
    }
  }

  fun updateStorageVerification(
    logId: Long,
    verification: StorageVerificationResult,
    context: Context? = null,
  ) {
    if (context != null) init(context)
    var updatedList: List<CapturedClickLog> = emptyList()
    _logs.update { current ->
      updatedList =
        current.map { item ->
          if (item.id == logId) item.copy(storageVerification = verification) else item
        }
      updatedList
    }
    if (context != null) {
      persistLogs(context.applicationContext, updatedList)
    }
  }

  fun reloadFromDisk(context: Context) {
    synchronized(lock) {
      val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      val raw = prefs.getString(KEY_LOGS_JSON, null)
      if (!raw.isNullOrBlank()) {
        _logs.value = decodeLogs(raw).take(MAX_ENTRIES)
      }
      val savedEvent = prefs.getString(KEY_LAST_SYSTEM_EVENT, null)
      if (savedEvent != null) {
        _lastSystemEvent.value = savedEvent
      }
      initialized = true
    }
  }

  fun clear(context: Context? = null) {
    _logs.value = emptyList()
    context?.applicationContext
      ?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      ?.edit()
      ?.remove(KEY_LOGS_JSON)
      ?.apply()
  }

  fun formatAllLogs(): String {
    val current = _logs.value
    if (current.isEmpty()) return "No WhatsApp PDF click events recorded yet."
    return current.joinToString("\n\n") { AccessibilityNodeInspector.formatLogBlock(it) }
  }

  private fun persistLogs(context: Context, list: List<CapturedClickLog>) {
    synchronized(lock) {
      val array = JSONArray()
      list.forEach { item ->
        val obj =
          JSONObject().apply {
            put("id", item.id)
            put("timestampMs", item.timestampMs)
            put("formattedTime", item.formattedTime)
            put("eventType", item.eventType)
            put("eventTypeLabel", item.eventTypeLabel)
            put("packageName", item.packageName)
            put("detectedPdfName", item.detectedPdfName)
            put("detectedSizeText", item.detectedSizeText ?: JSONObject.NULL)
            put("eventTextList", JSONArray(item.eventTextList))
            put("parcelableDataClassName", item.parcelableDataClassName ?: JSONObject.NULL)
            put("accessibleUriFound", item.accessibleUriFound ?: JSONObject.NULL)
            put("sourceNode", item.sourceNode?.let(::encodeNode) ?: JSONObject.NULL)
            put("parentChain", JSONArray().apply { item.parentChain.forEach { put(encodeNode(it)) } })
            put("childNodes", JSONArray().apply { item.childNodes.forEach { put(encodeNode(it)) } })
            put(
              "storageVerification",
              item.storageVerification?.let(::encodeVerification) ?: JSONObject.NULL,
            )
          }
        array.put(obj)
      }
      context
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_LOGS_JSON, array.toString())
        .apply()
    }
  }

  private fun encodeVerification(v: StorageVerificationResult): JSONObject =
    JSONObject().apply {
      put("status", v.status.name)
      put("source", v.source.name)
      put("matchedUri", v.matchedUri ?: JSONObject.NULL)
      put("uriAvailable", v.uriAvailable)
      put("uriDisplayName", v.uriDisplayName ?: JSONObject.NULL)
      put("uriSizeBytes", v.uriSizeBytes ?: JSONObject.NULL)
      put("filenameMatches", v.filenameMatches ?: JSONObject.NULL)
      put("sizeMatches", v.sizeMatches ?: JSONObject.NULL)
      put("uriReadable", v.uriReadable)
      put("hasPdfSignature", v.hasPdfSignature)
      put("firstFiveBytesHex", v.firstFiveBytesHex ?: JSONObject.NULL)
      put("diagnosticMessage", v.diagnosticMessage)
    }

  private fun decodeVerification(obj: JSONObject?): StorageVerificationResult? {
    if (obj == null) return null
    val statusName = obj.optString("status", StorageMatchStatus.NOT_FOUND_IN_MEDIASTORE.name)
    val sourceName = obj.optString("source", StorageSource.NONE.name)
    val status =
      runCatching { StorageMatchStatus.valueOf(statusName) }
        .getOrDefault(StorageMatchStatus.NOT_FOUND_IN_MEDIASTORE)
    val source =
      runCatching { StorageSource.valueOf(sourceName) }.getOrDefault(StorageSource.NONE)

    return StorageVerificationResult(
      status = status,
      source = source,
      matchedUri = obj.optNullableString("matchedUri"),
      uriAvailable = obj.optBoolean("uriAvailable", false),
      uriDisplayName = obj.optNullableString("uriDisplayName"),
      uriSizeBytes = if (obj.isNull("uriSizeBytes")) null else obj.optLong("uriSizeBytes"),
      filenameMatches =
        if (obj.isNull("filenameMatches")) null else obj.optBoolean("filenameMatches"),
      sizeMatches = if (obj.isNull("sizeMatches")) null else obj.optBoolean("sizeMatches"),
      uriReadable = obj.optBoolean("uriReadable", false),
      hasPdfSignature = obj.optBoolean("hasPdfSignature", false),
      firstFiveBytesHex = obj.optNullableString("firstFiveBytesHex"),
      diagnosticMessage = obj.optString("diagnosticMessage", ""),
    )
  }

  private fun encodeNode(node: InspectedNodeInfo): JSONObject =
    JSONObject().apply {
      put("role", node.role)
      put("depth", node.depth)
      put("className", node.className ?: JSONObject.NULL)
      put("text", node.text ?: JSONObject.NULL)
      put("contentDescription", node.contentDescription ?: JSONObject.NULL)
      put("viewIdResourceName", node.viewIdResourceName ?: JSONObject.NULL)
      put("isClickable", node.isClickable)
      put("actions", JSONArray(node.actions))
      put("boundsInScreen", node.boundsInScreen)
    }

  private fun decodeLogs(raw: String): List<CapturedClickLog> {
    return try {
      val array = JSONArray(raw)
      buildList(array.length()) {
        for (i in 0 until array.length()) {
          val obj = array.optJSONObject(i) ?: continue
          add(
            CapturedClickLog(
              id = obj.optLong("id", System.nanoTime()),
              timestampMs = obj.optLong("timestampMs", 0L),
              formattedTime = obj.optString("formattedTime", ""),
              eventType = obj.optInt("eventType", 0),
              eventTypeLabel = obj.optString("eventTypeLabel", ""),
              packageName = obj.optString("packageName", ""),
              detectedPdfName = obj.optString("detectedPdfName", ""),
              detectedSizeText = obj.optNullableString("detectedSizeText"),
              eventTextList = obj.optStringList("eventTextList"),
              parcelableDataClassName = obj.optNullableString("parcelableDataClassName"),
              accessibleUriFound = obj.optNullableString("accessibleUriFound"),
              sourceNode = obj.optJSONObject("sourceNode")?.let(::decodeNode),
              parentChain = decodeNodeList(obj.optJSONArray("parentChain")),
              childNodes = decodeNodeList(obj.optJSONArray("childNodes")),
              storageVerification = decodeVerification(obj.optJSONObject("storageVerification")),
            )
          )
        }
      }
    } catch (_: Exception) {
      emptyList()
    }
  }

  private fun decodeNodeList(array: JSONArray?): List<InspectedNodeInfo> {
    if (array == null) return emptyList()
    return buildList(array.length()) {
      for (i in 0 until array.length()) {
        array.optJSONObject(i)?.let { add(decodeNode(it)) }
      }
    }
  }

  private fun decodeNode(obj: JSONObject): InspectedNodeInfo =
    InspectedNodeInfo(
      role = obj.optString("role", ""),
      depth = obj.optInt("depth", 0),
      className = obj.optNullableString("className"),
      text = obj.optNullableString("text"),
      contentDescription = obj.optNullableString("contentDescription"),
      viewIdResourceName = obj.optNullableString("viewIdResourceName"),
      isClickable = obj.optBoolean("isClickable", false),
      actions = obj.optStringList("actions"),
      boundsInScreen = obj.optString("boundsInScreen", ""),
    )

  private fun JSONObject.optStringList(key: String): List<String> {
    val arr = optJSONArray(key) ?: return emptyList()
    return buildList(arr.length()) {
      for (i in 0 until arr.length()) {
        arr.optString(i)?.takeIf { it.isNotEmpty() }?.let(::add)
      }
    }
  }

  private fun JSONObject.optNullableString(key: String): String? =
    if (isNull(key)) null else optString(key)
}
