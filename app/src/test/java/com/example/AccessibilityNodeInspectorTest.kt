package com.example

import android.content.Context
import android.content.Intent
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
  fun `ignores non-PDF clicks to avoid logging unrelated chat messages or phone numbers`() {
    val nonPdfEvent = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_CLICKED).apply {
      packageName = "com.whatsapp.w4b"
      text.add("+1 555 019 2834 - Hey, see you tomorrow!")
    }

    val captured = AccessibilityNodeInspector.inspect(nonPdfEvent, nowMs = 1_700_000_000_000L)
    assertNull(captured)
  }

  @Test
  fun `inspect captures PDF click with event text list and parcelableData class name`() {
    val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_CLICKED).apply {
      packageName = "com.whatsapp.w4b"
      className = "android.widget.Button"
      text.add("Tous_les_series_en-US.pdf, 8 pages, 2.2 MB, PDF.")
      parcelableData = Intent("com.whatsapp.w4b.ACTION_TEST")
    }

    val captured = AccessibilityNodeInspector.inspect(event, nowMs = 1_700_000_000_000L)
    assertNotNull(captured)
    captured!!
    assertEquals("TYPE_VIEW_CLICKED", captured.eventTypeLabel)
    assertEquals("com.whatsapp.w4b", captured.packageName)
    assertEquals("Tous_les_series_en-US.pdf", captured.detectedPdfName)
    assertEquals(
      listOf("Tous_les_series_en-US.pdf, 8 pages, 2.2 MB, PDF."),
      captured.eventTextList,
    )
    assertEquals("android.content.Intent", captured.parcelableDataClassName)
    assertNull(captured.accessibleUriFound)

    val formatted = AccessibilityNodeInspector.formatLogBlock(captured)
    assertTrue(formatted.contains("Detected PDF filename : Tous_les_series_en-US.pdf"))
    assertTrue(formatted.contains("parcelableData class  : android.content.Intent"))
    assertTrue(formatted.contains("None exposed in event or inspected nodes"))
  }

  @Test
  fun `persisted logs survive store reload`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    AccessibilityLogStore.clear(context)

    val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_LONG_CLICKED).apply {
      packageName = "com.whatsapp.w4b"
      text.add("invoice.pdf")
    }
    val captured = AccessibilityNodeInspector.inspect(event, nowMs = 1_700_000_001_000L)!!
    AccessibilityLogStore.addLog(captured, context)
    AccessibilityLogStore.reloadFromDisk(context)

    val loaded = AccessibilityLogStore.logs.value
    assertEquals(1, loaded.size)
    assertEquals("com.whatsapp.w4b", loaded.first().packageName)
    assertEquals("invoice.pdf", loaded.first().detectedPdfName)
    assertEquals(listOf("invoice.pdf"), loaded.first().eventTextList)
  }
}
