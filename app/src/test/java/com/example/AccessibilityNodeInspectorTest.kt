package com.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.accessibility.AccessibilityEvent
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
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
  fun `inspect captures PDF click with detected size, event text list, and parcelableData class name`() {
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
    assertEquals("2.2 MB", captured.detectedSizeText)
    assertEquals(
      listOf("Tous_les_series_en-US.pdf, 8 pages, 2.2 MB, PDF."),
      captured.eventTextList,
    )
    assertEquals("android.content.Intent", captured.parcelableDataClassName)
    assertNull(captured.accessibleUriFound)
  }

  @Test
  fun `verifies PDF magic bytes and rejects non-PDF content`() {
    val validPdf = PdfStorageLocator.verifyPdfHeader(ByteArrayInputStream("%PDF-1.7\n...".toByteArray()))
    assertTrue(validPdf.readable)
    assertTrue(validPdf.hasPdfSignature)
    assertEquals("25 50 44 46 2D", validPdf.firstFiveBytesHex)

    val htmlFile = PdfStorageLocator.verifyPdfHeader(ByteArrayInputStream("<html>not pdf".toByteArray()))
    assertTrue(htmlFile.readable)
    assertFalse(htmlFile.hasPdfSignature)

    val tinyFile = PdfStorageLocator.verifyPdfHeader(ByteArrayInputStream("%PDF".toByteArray()))
    assertTrue(tinyFile.readable)
    assertFalse(tinyFile.hasPdfSignature)
  }

  @Test
  fun `compares filename and size and never assumes match on filename alone`() {
    assertEquals(true, PdfStorageLocator.isSizeConsistent("2.2 MB", 2_200_000L))
    assertEquals(true, PdfStorageLocator.isSizeConsistent("2.2 MB", 2_306_867L))
    assertEquals(false, PdfStorageLocator.isSizeConsistent("2.2 MB", 500_000L))

    val validHeader = PdfHeaderCheckResult(true, true, "25 50 44 46 2D")
    val fakeUri = Uri.parse("content://com.android.externalstorage.documents/document/123")

    val sizeMismatchResult =
      PdfStorageLocator.evaluateVerification(
        expectedFilename = "Tous_les_series_en-US.pdf",
        expectedSizeText = "2.2 MB",
        uri = fakeUri,
        source = StorageSource.SAF_PICKER,
        uriDisplayName = "Tous_les_series_en-US.pdf",
        uriSizeBytes = 500_000L,
        headerCheck = validHeader,
      )
    assertEquals(StorageMatchStatus.SIZE_MISMATCH, sizeMismatchResult.status)

    val fullMatchResult =
      PdfStorageLocator.evaluateVerification(
        expectedFilename = "Tous_les_series_en-US.pdf",
        expectedSizeText = "2.2 MB",
        uri = fakeUri,
        source = StorageSource.SAF_PICKER,
        uriDisplayName = "Tous_les_series_en-US.pdf",
        uriSizeBytes = 2_240_000L,
        headerCheck = validHeader,
      )
    assertEquals(StorageMatchStatus.VERIFIED_MATCH, fullMatchResult.status)
    assertTrue(fullMatchResult.uriAvailable)
    assertTrue(fullMatchResult.hasPdfSignature)
  }

  @Test
  fun `persisted logs and updated verification survive store reload`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    AccessibilityLogStore.clear(context)

    val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_LONG_CLICKED).apply {
      packageName = "com.whatsapp.w4b"
      text.add("invoice.pdf, 120 KB, PDF")
    }
    val captured = AccessibilityNodeInspector.inspect(event, nowMs = 1_700_000_001_000L)!!
    AccessibilityLogStore.addLog(captured, context)

    val mediaStoreResult = PdfStorageLocator.locateInMediaStore(context, captured)
    assertEquals(StorageMatchStatus.NOT_FOUND_IN_MEDIASTORE, mediaStoreResult.status)
    assertFalse(mediaStoreResult.uriAvailable)
    assertNull(mediaStoreResult.matchedUri)

    AccessibilityLogStore.updateStorageVerification(captured.id, mediaStoreResult, context)
    AccessibilityLogStore.reloadFromDisk(context)

    val loaded = AccessibilityLogStore.logs.value
    assertEquals(1, loaded.size)
    assertEquals("120 KB", loaded.first().detectedSizeText)
    assertEquals(
      StorageMatchStatus.NOT_FOUND_IN_MEDIASTORE,
      loaded.first().storageVerification?.status,
    )
  }
}
