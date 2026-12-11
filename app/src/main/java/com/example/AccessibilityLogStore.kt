package com.example

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

object AccessibilityLogStore {
  private const val MAX_ENTRIES = 100

  private val _serviceConnected = MutableStateFlow(false)
  val serviceConnected: StateFlow<Boolean> = _serviceConnected.asStateFlow()

  private val _logs = MutableStateFlow<List<CapturedClickLog>>(emptyList())
  val logs: StateFlow<List<CapturedClickLog>> = _logs.asStateFlow()

  private val _lastSystemEvent = MutableStateFlow<String?>(null)
  val lastSystemEvent: StateFlow<String?> = _lastSystemEvent.asStateFlow()

  fun setServiceConnected(connected: Boolean, detail: String? = null) {
    _serviceConnected.value = connected
    if (detail != null) {
      _lastSystemEvent.value = detail
    }
  }

  fun addLog(entry: CapturedClickLog) {
    _logs.update { current ->
      (listOf(entry) + current).take(MAX_ENTRIES)
    }
  }

  fun clear() {
    _logs.value = emptyList()
  }

  fun formatAllLogs(): String {
    val current = _logs.value
    if (current.isEmpty()) return "No WhatsApp click events recorded yet."
    return current.joinToString("\n\n") { AccessibilityNodeInspector.formatLogBlock(it) }
  }
}
