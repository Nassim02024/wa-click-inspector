package com.example

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.InputStream
import kotlin.math.roundToLong

enum class StorageSource {
  NONE,
  MEDIASTORE,
  SAF_PICKER,
}

enum class StorageMatchStatus {
  SEARCHING_MEDIASTORE,
  VERIFIED_MATCH,
  VERIFIED_NAME_AND_SIGNATURE_SIZE_UNKNOWN,
  SIZE_MISMATCH,
  NAME_MISMATCH,
  INVALID_PDF_SIGNATURE,
  URI_UNREADABLE,
  NOT_FOUND_IN_MEDIASTORE,
}

data class StorageVerificationResult(
  val status: StorageMatchStatus,
  val source: StorageSource,
  val matchedUri: String?,
  val uriAvailable: Boolean,
  val uriDisplayName: String?,
  val uriSizeBytes: Long?,
  val filenameMatches: Boolean?,
  val sizeMatches: Boolean?,
  val uriReadable: Boolean,
  val hasPdfSignature: Boolean,
  val firstFiveBytesHex: String?,
  val diagnosticMessage: String,
)

data class PdfHeaderCheckResult(
  val readable: Boolean,
  val hasPdfSignature: Boolean,
  val firstFiveBytesHex: String?,
  val errorMessage: String? = null,
)

object PdfStorageLocator {

  private val PDF_MAGIC_BYTES = "%PDF-".toByteArray(Charsets.US_ASCII)
  private val SIZE_TEXT_REGEX =
    Regex("""\b(\d+(?:[.,]\d+)?)\s*(B|Bytes|KB|KiB|MB|MiB|GB|GiB)\b""", RegexOption.IGNORE_CASE)

  fun extractSizeText(candidates: List<String?>): String? {
    for (raw in candidates) {
      val text = raw?.trim() ?: continue
      val match = SIZE_TEXT_REGEX.find(text) ?: continue
      val numberPart = match.groupValues[1].replace(',', '.')
      val unitPart = match.groupValues[2].uppercase()
      return "$numberPart $unitPart"
    }
    return null
  }

  /**
   * Computes an inclusive byte range covering both decimal (1000) and binary (1024) unit
   * conventions plus display rounding tolerance (e.g., "2.2 MB" covers 2.15..2.25 MB/MiB).
   */
  fun parseSizeRangeBytes(sizeText: String?): LongRange? {
    val raw = sizeText?.trim() ?: return null
    val match = SIZE_TEXT_REGEX.find(raw) ?: return null
    val numericStr = match.groupValues[1].replace(',', '.')
    val value = numericStr.toDoubleOrNull() ?: return null
    val unit = match.groupValues[2].uppercase()

    val decimals = numericStr.substringAfter('.', missingDelimiterValue = "").length
    val step = Math.pow(10.0, -decimals.toDouble())
    val halfStep = step / 2.0
    val minValue = (value - halfStep).coerceAtLeast(0.0)
    val maxValue = value + halfStep

    val (minMultiplier, maxMultiplier) =
      when (unit) {
        "B", "BYTES" -> 1.0 to 1.0
        "KB" -> 1000.0 to 1024.0
        "KIB" -> 1024.0 to 1024.0
        "MB" -> 1_000_000.0 to (1024.0 * 1024.0)
        "MIB" -> (1024.0 * 1024.0) to (1024.0 * 1024.0)
        "GB" -> 1_000_000_000.0 to (1024.0 * 1024.0 * 1024.0)
        "GIB" -> (1024.0 * 1024.0 * 1024.0) to (1024.0 * 1024.0 * 1024.0)
        else -> return null
      }

    val low = (minValue * minMultiplier).roundToLong().coerceAtLeast(0L)
    val high = (maxValue * maxMultiplier).roundToLong().coerceAtLeast(low)
    return low..high
  }

  fun isSizeConsistent(reportedSizeText: String?, actualBytes: Long?): Boolean? {
    if (reportedSizeText == null || actualBytes == null || actualBytes < 0L) return null
    val range = parseSizeRangeBytes(reportedSizeText) ?: return null
    return actualBytes in range
  }

  fun formatBytesHuman(bytes: Long?): String {
    if (bytes == null || bytes < 0L) return "<unknown>"
    return when {
      bytes < 1000L -> "$bytes B"
      bytes < 1_000_000L -> String.format(java.util.Locale.US, "%.1f KB (%d B)", bytes / 1000.0, bytes)
      bytes < 1_000_000_000L ->
        String.format(java.util.Locale.US, "%.2f MB (%d B)", bytes / 1_000_000.0, bytes)
      else ->
        String.format(
          java.util.Locale.US,
          "%.2f GB (%d B)",
          bytes / 1_000_000_000.0,
          bytes,
        )
    }
  }

  fun verifyPdfHeader(inputStream: InputStream): PdfHeaderCheckResult {
    return try {
      val buffer = ByteArray(5)
      var totalRead = 0
      while (totalRead < 5) {
        val read = inputStream.read(buffer, totalRead, 5 - totalRead)
        if (read == -1) break
        totalRead += read
      }
      if (totalRead == 0) {
        PdfHeaderCheckResult(
          readable = true,
          hasPdfSignature = false,
          firstFiveBytesHex = "<empty stream>",
          errorMessage = "File stream is empty (0 bytes).",
        )
      } else {
        val slice = buffer.copyOf(totalRead)
        val hex = slice.joinToString(" ") { b -> String.format(java.util.Locale.US, "%02X", b) }
        val isPdf = totalRead == 5 && slice.contentEquals(PDF_MAGIC_BYTES)
        PdfHeaderCheckResult(
          readable = true,
          hasPdfSignature = isPdf,
          firstFiveBytesHex = hex,
          errorMessage = if (isPdf) null else "First bytes do not match %PDF-.",
        )
      }
    } catch (e: Exception) {
      PdfHeaderCheckResult(
        readable = false,
        hasPdfSignature = false,
        firstFiveBytesHex = null,
        errorMessage = "${e.javaClass.simpleName}: ${e.message ?: "Read failed"}",
      )
    }
  }

  fun evaluateVerification(
    expectedFilename: String,
    expectedSizeText: String?,
    uri: Uri,
    source: StorageSource,
    uriDisplayName: String?,
    uriSizeBytes: Long?,
    headerCheck: PdfHeaderCheckResult,
  ): StorageVerificationResult {
    val filenameMatches = uriDisplayName?.equals(expectedFilename, ignoreCase = false)
    val sizeMatches = isSizeConsistent(expectedSizeText, uriSizeBytes)

    val status =
      when {
        !headerCheck.readable -> StorageMatchStatus.URI_UNREADABLE
        !headerCheck.hasPdfSignature -> StorageMatchStatus.INVALID_PDF_SIGNATURE
        filenameMatches != true -> StorageMatchStatus.NAME_MISMATCH
        sizeMatches == false -> StorageMatchStatus.SIZE_MISMATCH
        sizeMatches == true -> StorageMatchStatus.VERIFIED_MATCH
        else -> StorageMatchStatus.VERIFIED_NAME_AND_SIGNATURE_SIZE_UNKNOWN
      }

    val message =
      when (status) {
        StorageMatchStatus.VERIFIED_MATCH ->
          "Verified via $source: filename, size, and %PDF- signature all match."
        StorageMatchStatus.VERIFIED_NAME_AND_SIGNATURE_SIZE_UNKNOWN ->
          "Filename and %PDF- signature verified via $source (file size comparison unavailable)."
        StorageMatchStatus.SIZE_MISMATCH ->
          "Filename and %PDF- match, but file size (${formatBytesHuman(uriSizeBytes)}) does not match detected size ($expectedSizeText)."
        StorageMatchStatus.NAME_MISMATCH ->
          "Selected file name (${uriDisplayName ?: "<null>"}) does not match expected PDF ($expectedFilename)."
        StorageMatchStatus.INVALID_PDF_SIGNATURE ->
          "URI opened, but header bytes (${headerCheck.firstFiveBytesHex ?: "<none>"}) do not start with %PDF-."
        StorageMatchStatus.URI_UNREADABLE ->
          "URI could not be opened by ContentResolver (${headerCheck.errorMessage ?: "permission denied"})."
        StorageMatchStatus.NOT_FOUND_IN_MEDIASTORE,
        StorageMatchStatus.SEARCHING_MEDIASTORE -> ""
      }

    return StorageVerificationResult(
      status = status,
      source = source,
      matchedUri = if (headerCheck.readable) uri.toString() else null,
      uriAvailable = headerCheck.readable,
      uriDisplayName = uriDisplayName,
      uriSizeBytes = uriSizeBytes,
      filenameMatches = filenameMatches,
      sizeMatches = sizeMatches,
      uriReadable = headerCheck.readable,
      hasPdfSignature = headerCheck.hasPdfSignature,
      firstFiveBytesHex = headerCheck.firstFiveBytesHex,
      diagnosticMessage = message,
    )
  }

  /**
   * Queries accessible Android MediaStore collections without requesting broad all-files access.
   * On Android 10 (API 29) Scoped Storage, other apps' files in Downloads/WhatsApp Documents
   * may not be visible without SAF; when no accessible verified match is found, returns
   * NOT_FOUND_IN_MEDIASTORE so the UI offers the ACTION_OPEN_DOCUMENT fallback.
   */
  fun locateInMediaStore(context: Context, log: CapturedClickLog): StorageVerificationResult {
    val resolver = context.contentResolver
    val collections = buildList {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        add(MediaStore.Downloads.EXTERNAL_CONTENT_URI)
      }
      add(MediaStore.Files.getContentUri("external"))
    }

    val projection =
      arrayOf(
        MediaStore.MediaColumns._ID,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.SIZE,
      )
    val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
    val selectionArgs = arrayOf(log.detectedPdfName)

    val seenUris = mutableSetOf<Uri>()
    var fallbackCandidate: StorageVerificationResult? = null

    for (collectionUri in collections) {
      try {
        resolver
          .query(collectionUri, projection, selection, selectionArgs, null)
          ?.use { cursor ->
            val idCol = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
            val nameCol = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)

            while (cursor.moveToNext()) {
              if (idCol == -1) continue
              val id = cursor.getLong(idCol)
              val itemUri = ContentUris.withAppendedId(collectionUri, id)
              if (!seenUris.add(itemUri)) continue

              val displayName =
                if (nameCol != -1 && !cursor.isNull(nameCol)) cursor.getString(nameCol) else null
              val sizeBytes =
                if (sizeCol != -1 && !cursor.isNull(sizeCol)) cursor.getLong(sizeCol) else null

              val result =
                verifyDocumentUri(
                  context = context,
                  uri = itemUri,
                  log = log,
                  source = StorageSource.MEDIASTORE,
                  knownDisplayName = displayName,
                  knownSizeBytes = sizeBytes,
                )

              if (result.status == StorageMatchStatus.VERIFIED_MATCH ||
                result.status == StorageMatchStatus.VERIFIED_NAME_AND_SIGNATURE_SIZE_UNKNOWN
              ) {
                return result
              }
              if (fallbackCandidate == null) {
                fallbackCandidate = result
              }
            }
          }
      } catch (_: SecurityException) {
        // Expected on Android 10 Scoped Storage if collection is restricted; fall through cleanly.
      } catch (_: Exception) {
        // Ignore provider-specific query failures and fall back to SAF.
      }
    }

    return fallbackCandidate
      ?: StorageVerificationResult(
        status = StorageMatchStatus.NOT_FOUND_IN_MEDIASTORE,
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
        diagnosticMessage =
          "No accessible matching PDF returned by MediaStore (Android 10 Scoped Storage restricts other apps' documents). Use the manual SAF picker fallback.",
      )
  }

  fun verifyDocumentUri(
    context: Context,
    uri: Uri,
    log: CapturedClickLog,
    source: StorageSource,
    knownDisplayName: String? = null,
    knownSizeBytes: Long? = null,
  ): StorageVerificationResult {
    val resolver = context.contentResolver
    var displayName = knownDisplayName
    var sizeBytes = knownSizeBytes

    if (displayName == null || sizeBytes == null) {
      try {
        resolver
          .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
          ?.use { cursor ->
            if (cursor.moveToFirst()) {
              val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
              val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
              if (displayName == null && nameIdx != -1 && !cursor.isNull(nameIdx)) {
                displayName = cursor.getString(nameIdx)
              }
              if (sizeBytes == null && sizeIdx != -1 && !cursor.isNull(sizeIdx)) {
                sizeBytes = cursor.getLong(sizeIdx)
              }
            }
          }
      } catch (_: Exception) {
        // Proceed to stream check; readable state will reflect actual accessibility.
      }
    }

    val headerCheck =
      try {
        resolver.openInputStream(uri)?.use { stream -> verifyPdfHeader(stream) }
          ?: PdfHeaderCheckResult(
            readable = false,
            hasPdfSignature = false,
            firstFiveBytesHex = null,
            errorMessage = "ContentResolver.openInputStream returned null.",
          )
      } catch (e: Exception) {
        PdfHeaderCheckResult(
          readable = false,
          hasPdfSignature = false,
          firstFiveBytesHex = null,
          errorMessage = "${e.javaClass.simpleName}: ${e.message ?: "Unable to open URI"}",
        )
      }

    return evaluateVerification(
      expectedFilename = log.detectedPdfName,
      expectedSizeText = log.detectedSizeText,
      uri = uri,
      source = source,
      uriDisplayName = displayName,
      uriSizeBytes = sizeBytes,
      headerCheck = headerCheck,
    )
  }
}
