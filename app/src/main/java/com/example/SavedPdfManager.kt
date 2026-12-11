package com.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

object SavedPdfManager {

  private const val CACHE_SUBDIR = "verified_pdfs"

  fun buildOpenPdfDocumentIntent(): Intent =
    Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
      addCategory(Intent.CATEGORY_OPENABLE)
      type = "application/pdf"
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
    }

  fun persistAndSaveSelection(
    context: Context,
    uri: Uri,
    returnedFlags: Int,
    nowMs: Long = System.currentTimeMillis(),
  ): SavedPdfRecord {
    val resolver = context.contentResolver
    val persistableOffered =
      (returnedFlags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0

    var takePersistableSucceeded = false
    var takePersistableError: String? = null

    if (persistableOffered) {
      val takeFlags =
        (returnedFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION).let {
          if (it != 0) it else Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
      try {
        resolver.takePersistableUriPermission(uri, takeFlags)
        takePersistableSucceeded = true
      } catch (e: SecurityException) {
        takePersistableError = "${e.javaClass.simpleName}: ${e.message ?: "Permission rejected"}"
      } catch (e: Exception) {
        takePersistableError = "${e.javaClass.simpleName}: ${e.message ?: "Failed to persist"}"
      }
    } else {
      takePersistableError =
        "Returned Intent flags ($returnedFlags) did not include FLAG_GRANT_PERSISTABLE_URI_PERMISSION."
    }

    val inPersistedList = hasPersistedReadPermission(context, uri)
    val metadata = queryOpenableMetadata(context, uri)
    val mimeType =
      try {
        resolver.getType(uri)
      } catch (_: Exception) {
        null
      }

    val record =
      SavedPdfRecord(
        uriString = uri.toString(),
        displayName = metadata.displayName,
        sizeBytes = metadata.sizeBytes,
        mimeType = mimeType,
        savedAtMs = nowMs,
        savedSessionToken = SavedPdfRepository.currentAppSessionToken,
        returnedFlags = returnedFlags,
        persistableFlagOffered = persistableOffered,
        takePersistableSucceeded = takePersistableSucceeded,
        takePersistableError = takePersistableError,
        inPersistedUriPermissionsAtSave = inPersistedList,
        lastTestResult = null,
      )
    SavedPdfRepository.save(context, record)
    return record
  }

  fun testSavedFileAccess(
    context: Context,
    record: SavedPdfRecord,
    nowMs: Long = System.currentTimeMillis(),
  ): SavedFileTestResult {
    val uri = Uri.parse(record.uriString)
    val isNewSession = SavedPdfRepository.isNewAppSessionSinceSave(record)
    val inPersistedNow = hasPersistedReadPermission(context, uri)

    val metadata = queryOpenableMetadata(context, uri)
    val headerCheck = readAndVerifyPdfHeader(context, uri)

    val previousCopy = record.lastTestResult
    val result =
      SavedFileTestResult(
        testedAtMs = nowMs,
        testedInNewAppSession = isNewSession,
        inPersistedUriPermissionsNow = inPersistedNow,
        readSucceeded = headerCheck.readable,
        uriDisplayName = metadata.displayName ?: record.displayName,
        uriSizeBytes = metadata.sizeBytes ?: record.sizeBytes,
        hasPdfSignature = headerCheck.hasPdfSignature,
        firstFiveBytesHex = headerCheck.firstFiveBytesHex,
        readError = headerCheck.errorMessage,
        copyAttempted = previousCopy?.copyAttempted ?: false,
        copySucceeded = previousCopy?.copySucceeded ?: false,
        cachedFileName = previousCopy?.cachedFileName,
        cachedFilePath = previousCopy?.cachedFilePath,
        cachedFileSizeBytes = previousCopy?.cachedFileSizeBytes,
        cachedFileHasPdfSignature = previousCopy?.cachedFileHasPdfSignature,
        copyError = previousCopy?.copyError,
      )
    SavedPdfRepository.updateTestResult(context, result)
    return result
  }

  fun copyVerifiedPdfToCache(
    context: Context,
    record: SavedPdfRecord,
    nowMs: Long = System.currentTimeMillis(),
  ): SavedFileTestResult {
    val uri = Uri.parse(record.uriString)
    val baseTest = testSavedFileAccess(context, record, nowMs)

    if (!baseTest.readSucceeded || !baseTest.hasPdfSignature) {
      val failedCopy =
        baseTest.copy(
          copyAttempted = true,
          copySucceeded = false,
          cachedFileName = null,
          cachedFilePath = null,
          cachedFileSizeBytes = null,
          cachedFileHasPdfSignature = false,
          copyError =
            baseTest.readError
              ?: "Cannot copy: file is either unreadable or failed the %PDF- header check.",
        )
      SavedPdfRepository.updateTestResult(context, failedCopy)
      return failedCopy
    }

    val cacheFolder = File(context.cacheDir, CACHE_SUBDIR).apply { mkdirs() }
    val safeName = sanitizePdfFilename(baseTest.uriDisplayName ?: record.displayName)
    val targetFile = File(cacheFolder, safeName)
    val tempFile = File(cacheFolder, "$safeName.tmp")

    return try {
      context.contentResolver.openInputStream(uri)?.use { input ->
        FileOutputStream(tempFile).use { output ->
          val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
          while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
          }
          output.flush()
        }
      } ?: throw IllegalStateException("ContentResolver.openInputStream returned null")

      val cachedHeader = FileInputStream(tempFile).use { PdfStorageLocator.verifyPdfHeader(it) }
      if (!cachedHeader.readable || !cachedHeader.hasPdfSignature) {
        tempFile.delete()
        val invalidCopy =
          baseTest.copy(
            copyAttempted = true,
            copySucceeded = false,
            cachedFileName = null,
            cachedFilePath = null,
            cachedFileSizeBytes = null,
            cachedFileHasPdfSignature = false,
            copyError = "Copied bytes failed %PDF- verification (${cachedHeader.firstFiveBytesHex}).",
          )
        SavedPdfRepository.updateTestResult(context, invalidCopy)
        return invalidCopy
      }

      if (targetFile.exists()) {
        targetFile.delete()
      }
      if (!tempFile.renameTo(targetFile)) {
        tempFile.copyTo(targetFile, overwrite = true)
        tempFile.delete()
      }

      val copiedResult =
        baseTest.copy(
          copyAttempted = true,
          copySucceeded = true,
          cachedFileName = targetFile.name,
          cachedFilePath = targetFile.absolutePath,
          cachedFileSizeBytes = targetFile.length(),
          cachedFileHasPdfSignature = true,
          copyError = null,
        )
      SavedPdfRepository.updateTestResult(context, copiedResult)
      copiedResult
    } catch (e: Exception) {
      tempFile.delete()
      val errResult =
        baseTest.copy(
          copyAttempted = true,
          copySucceeded = false,
          cachedFileName = null,
          cachedFilePath = null,
          cachedFileSizeBytes = null,
          cachedFileHasPdfSignature = null,
          copyError = "${e.javaClass.simpleName}: ${e.message ?: "Copy failed"}",
        )
      SavedPdfRepository.updateTestResult(context, errResult)
      errResult
    }
  }

  fun sanitizePdfFilename(rawName: String?): String {
    val leaf = rawName?.substringAfterLast('/')?.substringAfterLast('\\')?.trim().orEmpty()
    val cleaned = leaf.replace(Regex("""[^A-Za-z0-9._-]"""), "_")
    val base = if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "saved_document.pdf" else cleaned
    return if (base.endsWith(".pdf", ignoreCase = true)) base else "$base.pdf"
  }

  private fun hasPersistedReadPermission(context: Context, uri: Uri): Boolean {
    return try {
      context.contentResolver.persistedUriPermissions.any { perm ->
        perm.uri == uri && perm.isReadPermission
      }
    } catch (_: Exception) {
      false
    }
  }

  private data class OpenableMetadata(val displayName: String?, val sizeBytes: Long?)

  private fun queryOpenableMetadata(context: Context, uri: Uri): OpenableMetadata {
    return try {
      context.contentResolver
        .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
        ?.use { cursor ->
          if (cursor.moveToFirst()) {
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
            val name =
              if (nameIdx != -1 && !cursor.isNull(nameIdx)) cursor.getString(nameIdx) else null
            val size =
              if (sizeIdx != -1 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else null
            OpenableMetadata(name, size)
          } else {
            OpenableMetadata(null, null)
          }
        } ?: OpenableMetadata(null, null)
    } catch (_: Exception) {
      OpenableMetadata(null, null)
    }
  }

  private fun readAndVerifyPdfHeader(context: Context, uri: Uri): PdfHeaderCheckResult {
    return try {
      context.contentResolver.openInputStream(uri)?.use { stream ->
        PdfStorageLocator.verifyPdfHeader(stream)
      }
        ?: PdfHeaderCheckResult(
          readable = false,
          hasPdfSignature = false,
          firstFiveBytesHex = null,
          errorMessage = "ContentResolver.openInputStream returned null.",
        )
    } catch (e: SecurityException) {
      PdfHeaderCheckResult(
        readable = false,
        hasPdfSignature = false,
        firstFiveBytesHex = null,
        errorMessage = "SecurityException: ${e.message ?: "Read permission denied"}",
      )
    } catch (e: Exception) {
      PdfHeaderCheckResult(
        readable = false,
        hasPdfSignature = false,
        firstFiveBytesHex = null,
        errorMessage = "${e.javaClass.simpleName}: ${e.message ?: "Failed to read URI"}",
      )
    }
  }
}
