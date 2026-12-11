package com.example

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

object AccessibilityLogStore {
  private const val MAX_ENTRIES = 100
  private const val PREFS_NAME = "wa_click_inspector_logs"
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
    if (current.isEmpty()) return "No WhatsApp click events recorded yet."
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
            put("sourceAvailable", item.sourceAvailable)
            put("nodeText", item.nodeText ?: JSONObject.NULL)
            put("contentDescription", item.contentDescription ?: JSONObject.NULL)
            put("className", item.className ?: JSONObject.NULL)
            put("viewIdResourceName", item.viewIdResourceName ?: JSONObject.NULL)
            put("isClickable", item.isClickable ?: JSONObject.NULL)
            put("isLongClickable", item.isLongClickable ?: JSONObject.NULL)
            put("eventTextFallback", item.eventTextFallback ?: JSONObject.NULL)
            put(
              "eventContentDescriptionFallback",
              item.eventContentDescriptionFallback ?: JSONObject.NULL,
            )
            put("eventClassNameFallback", item.eventClassNameFallback ?: JSONObject.NULL)
            put("childTexts", JSONArray(item.childTexts))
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

  private fun decodeLogs(raw: String): List<CapturedClickLog> {
    return try {
      val array = JSONArray(raw)
      buildList(array.length()) {
        for (i in 0 until array.length()) {
          val obj = array.optJSONObject(i) ?: continue
          val childrenArr = obj.optJSONArray("childTexts")
          val children =
            if (childrenArr != null) {
              buildList(childrenArr.length()) {
                for (j in 0 until childrenArr.length()) {
                  childrenArr.optString(j)?.takeIf { it.isNotEmpty() }?.let(::add)
                }
              }
            } else {
              emptyList()
            }
          add(
            CapturedClickLog(
              id = obj.optLong("id", System.nanoTime()),
              timestampMs = obj.optLong("timestampMs", 0L),
              formattedTime = obj.optString("formattedTime", ""),
              eventType = obj.optInt("eventType", 0),
              eventTypeLabel = obj.optString("eventTypeLabel", ""),
              packageName = obj.optString("packageName", ""),
              sourceAvailable = obj.optBoolean("sourceAvailable", false),
              nodeText = obj.optNullableString("nodeText"),
              contentDescription = obj.optNullableString("contentDescription"),
              className = obj.optNullableString("className"),
              viewIdResourceName = obj.optNullableString("viewIdResourceName"),
              isClickable = if (obj.isNull("isClickable")) null else obj.optBoolean("isClickable"),
              isLongClickable =
                if (obj.isNull("isLongClickable")) null else obj.optBoolean("isLongClickable"),
              eventTextFallback = obj.optNullableString("eventTextFallback"),
              eventContentDescriptionFallback =
                obj.optNullableString("eventContentDescriptionFallback"),
              eventClassNameFallback = obj.optNullableString("eventClassNameFallback"),
              childTexts = children,
            )
          )
        }
      }
    } catch (_: Exception) {
      emptyList()
    }
  }

  private fun JSONObject.optNullableString(key: String): String? =
    if (isNull(key)) null else optString(key)
}
