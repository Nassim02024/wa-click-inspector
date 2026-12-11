package com.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import java.io.File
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
class SavedPdfManagerTest {

  @Test
  fun `handles missing persistable flag honestly without claiming persistence`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    SavedPdfRepository.clear(context)

    val tempPdf = File(context.cacheDir, "sample_input.pdf").apply {
      writeBytes("%PDF-1.5\nHello World".toByteArray())
    }
    val uri = Uri.fromFile(tempPdf)

    val saved =
      SavedPdfManager.persistAndSaveSelection(
        context = context,
        uri = uri,
        returnedFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION,
      )

    assertFalse(saved.persistableFlagOffered)
    assertFalse(saved.takePersistableSucceeded)
    assertNotNull(saved.takePersistableError)
    assertFalse(SavedPdfRepository.isNewAppSessionSinceSave(saved))
  }

  @Test
  fun `reopens saved URI without SAF, detects app restart session, and copies verified PDF to cache`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    SavedPdfRepository.clear(context)
    SavedPdfRepository.currentAppSessionToken = "session-1"

    val sourcePdf = File(context.filesDir, "Tous_les_series_en-US.pdf").apply {
      writeBytes("%PDF-1.7\n1 0 obj\n<<>>\nendobj\n".toByteArray())
    }
    val uri = Uri.fromFile(sourcePdf)

    val saved =
      SavedPdfManager.persistAndSaveSelection(
        context = context,
        uri = uri,
        returnedFlags =
          Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
      )
    assertTrue(saved.persistableFlagOffered)
    assertFalse(SavedPdfRepository.isNewAppSessionSinceSave(saved))

    // Simulate closing and reopening the app in a new OS process.
    SavedPdfRepository.currentAppSessionToken = "session-2"
    SavedPdfRepository.reload(context)
    val reloaded = SavedPdfRepository.savedRecord.value!!
    assertTrue(SavedPdfRepository.isNewAppSessionSinceSave(reloaded))

    val testResult = SavedPdfManager.testSavedFileAccess(context, reloaded)
    assertTrue(testResult.testedInNewAppSession)
    assertTrue(testResult.readSucceeded)
    assertTrue(testResult.hasPdfSignature)
    assertEquals("25 50 44 46 2D", testResult.firstFiveBytesHex)

    val copyResult = SavedPdfManager.copyVerifiedPdfToCache(context, reloaded)
    assertTrue(copyResult.copyAttempted)
    assertTrue(copyResult.copySucceeded)
    assertEquals(true, copyResult.cachedFileHasPdfSignature)
    assertNotNull(copyResult.cachedFilePath)
    val cachedFile = File(copyResult.cachedFilePath!!)
    assertTrue(cachedFile.exists())
    assertTrue(cachedFile.absolutePath.startsWith(context.cacheDir.absolutePath))
    assertEquals(sourcePdf.length(), copyResult.cachedFileSizeBytes)
  }

  @Test
  fun `fails copy and handles unreadable or non-PDF files cleanly`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    SavedPdfRepository.clear(context)

    val notPdf = File(context.filesDir, "fake.pdf").apply {
      writeText("<html>not a pdf</html>")
    }
    val saved =
      SavedPdfManager.persistAndSaveSelection(
        context = context,
        uri = Uri.fromFile(notPdf),
        returnedFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION,
      )

    val copyRes = SavedPdfManager.copyVerifiedPdfToCache(context, saved)
    assertTrue(copyRes.copyAttempted)
    assertFalse(copyRes.copySucceeded)
    assertNull(copyRes.cachedFilePath)
    assertNotNull(copyRes.copyError)

    val missingUri = Uri.parse("content://com.example.missing/document/999")
    val missingSaved =
      SavedPdfRecord(
        uriString = missingUri.toString(),
        displayName = "missing.pdf",
        sizeBytes = null,
        mimeType = "application/pdf",
        savedAtMs = 0L,
        savedSessionToken = "old-session",
        returnedFlags = 0,
        persistableFlagOffered = false,
        takePersistableSucceeded = false,
        takePersistableError = null,
        inPersistedUriPermissionsAtSave = false,
      )
    SavedPdfRepository.save(context, missingSaved)

    val failedRead = SavedPdfManager.testSavedFileAccess(context, missingSaved)
    assertFalse(failedRead.readSucceeded)
    assertFalse(failedRead.hasPdfSignature)
    assertFalse(failedRead.inPersistedUriPermissionsNow)
    assertNotNull(failedRead.readError)
  }

  @Test
  fun `sanitizes path traversal filenames before writing to cache`() {
    assertEquals("evil.pdf", SavedPdfManager.sanitizePdfFilename("../../evil.pdf"))
    assertEquals("report_2026.pdf", SavedPdfManager.sanitizePdfFilename("report 2026.pdf"))
    assertEquals("saved_document.pdf", SavedPdfManager.sanitizePdfFilename(".."))
  }
}
