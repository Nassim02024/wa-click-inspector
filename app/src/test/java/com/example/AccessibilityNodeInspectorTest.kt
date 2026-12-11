package com.example

import android.content.Context
import android.view.accessibility.AccessibilityEvent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
@Suppress("DEPRECATION")
class AccessibilityNodeInspectorTest {

  @Test
  fun `accepts TYPE_VIEW_CLICKED and TYPE_VIEW_LONG_CLICKED from WhatsApp and WhatsApp Business only`() {
    val clickEvent = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_CLICKED).apply {
      packageName = "com.whatsapp"
    }
    val longClickEvent = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_LONG_CLICKED).apply {
      packageName = "com.whatsapp"
    }
    val businessClickEvent = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_CLICKED).apply {
      packageName = "com.whatsapp.w4b"
    }
    val businessLongClickEvent =
      AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_LONG_CLICKED).apply {
        packageName = "com.whatsapp.w4b"
      }
    val otherAppEvent = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_CLICKED).apply {
      packageName = "com.android.chrome"
    }
    val windowEvent = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).apply {
      packageName = "com.whatsapp.w4b"
    }

    assertTrue(AccessibilityNodeInspector.isSupportedEvent(clickEvent))
    assertTrue(AccessibilityNodeInspector.isSupportedEvent(longClickEvent))
    assertTrue(AccessibilityNodeInspector.isSupportedEvent(businessClickEvent))
    assertTrue(AccessibilityNodeInspector.isSupportedEvent(businessLongClickEvent))
    assertFalse(AccessibilityNodeInspector.isSupportedEvent(otherAppEvent))
    assertFalse(AccessibilityNodeInspector.isSupportedEvent(windowEvent))
  }

  @Test
  fun `inspect handles null source safely and preserves event metadata`() {
    val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_LONG_CLICKED).apply {
      packageName = "com.whatsapp.w4b"
      className = "android.widget.RelativeLayout"
      text.add("document.pdf")
      contentDescription = "Document attachment"
    }

    val captured = AccessibilityNodeInspector.inspect(event, nowMs = 1_700_000_000_000L)
    assertNotNull(captured)
    captured!!
    assertEquals("TYPE_VIEW_LONG_CLICKED", captured.eventTypeLabel)
    assertEquals("com.whatsapp.w4b", captured.packageName)
    assertFalse(captured.sourceAvailable)
    assertNull(captured.nodeText)
    assertEquals("document.pdf", captured.eventTextFallback)
    assertEquals("Document attachment", captured.eventContentDescriptionFallback)

    val formatted = AccessibilityNodeInspector.formatLogBlock(captured)
    assertTrue(formatted.contains("Event type          : TYPE_VIEW_LONG_CLICKED"))
    assertTrue(formatted.contains("Package name        : com.whatsapp.w4b"))
    assertTrue(formatted.contains("Node text           : <null>"))
    assertTrue(formatted.contains("Content description : <null>"))
    assertTrue(formatted.contains("Class name          : <null>"))
    assertTrue(formatted.contains("View ID             : <null>"))
    assertTrue(formatted.contains("Clickable status    : <unknown>"))
  }

  @Test
  fun `persisted logs survive store reload`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    AccessibilityLogStore.clear(context)

    val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_CLICKED).apply {
      packageName = "com.whatsapp.w4b"
      text.add("invoice.pdf")
    }
    val captured = AccessibilityNodeInspector.inspect(event, nowMs = 1_700_000_001_000L)!!
    AccessibilityLogStore.addLog(captured, context)
    AccessibilityLogStore.reloadFromDisk(context)

    val loaded = AccessibilityLogStore.logs.value
    assertEquals(1, loaded.size)
    assertEquals("com.whatsapp.w4b", loaded.first().packageName)
    assertEquals("invoice.pdf", loaded.first().eventTextFallback)
  }
}
