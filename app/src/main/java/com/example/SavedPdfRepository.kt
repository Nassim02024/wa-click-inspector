package com.example

import android.content.Context
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

data class SavedFileTestResult(
  val testedAtMs: Long,
  val testedInNewAppSession: Boolean,
  val inPersistedUriPermissionsNow: Boolean,
  val readSucceeded: Boolean,
  val uriDisplayName: String?,
  val uriSizeBytes: Long?,
  val hasPdfSignature: Boolean,
  val firstFiveBytesHex: String?,
  val readError: String?,
  val copyAttempted: Boolean = false,
  val copySucceeded: Boolean = false,
  val cachedFileName: String? = null,
  val cachedFilePath: String? = null,
  val cachedFileSizeBytes: Long? = null,
  val cachedFileHasPdfSignature: Boolean? = null,
  val copyError: String? = null,
)

data class SavedPdfRecord(
  val uriString: String,
  val displayName: String?,
  val sizeBytes: Long?,
  val mimeType: String?,
  val savedAtMs: Long,
  val savedSessionToken: String,
  val returnedFlags: Int,
  val persistableFlagOffered: Boolean,
  val takePersistableSucceeded: Boolean,
  val takePersistableError: String?,
  val inPersistedUriPermissionsAtSave: Boolean,
  val lastTestResult: SavedFileTestResult? = null,
)

object SavedPdfRepository {
  private const val PREFS_NAME = "saved_pdf_persistence_experiment"
  private const val KEY_RECORD_JSON = "saved_pdf_record"

  // Unique token per OS process launch so we know truthfully whether an app restart occurred.
  @Volatile var currentAppSessionToken: String = UUID.randomUUID().toString()
    internal set

  private val lock = Any()
  @Volatile private var initialized = false

  private val _savedRecord = MutableStateFlow<SavedPdfRecord?>(null)
  val savedRecord: StateFlow<SavedPdfRecord?> = _savedRecord.asStateFlow()

  fun init(context: Context) {
    if (initialized) return
    synchronized(lock) {
      if (initialized) return
      reload(context)
      initialized = true
    }
  }

  fun reload(context: Context) {
    synchronized(lock) {
      val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      val raw = prefs.getString(KEY_RECORD_JSON, null)
      _savedRecord.value = if (raw.isNullOrBlank()) null else decodeRecord(raw)
      initialized = true
    }
  }

  fun save(context: Context, record: SavedPdfRecord) {
    synchronized(lock) {
      _savedRecord.value = record
      context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_RECORD_JSON, encodeRecord(record).toString())
        .apply()
      initialized = true
    }
  }

  fun updateTestResult(context: Context, result: SavedFileTestResult) {
    synchronized(lock) {
      val current = _savedRecord.value ?: return
      val updated = current.copy(lastTestResult = result)
      save(context, updated)
    }
  }

  fun clear(context: Context) {
    synchronized(lock) {
      _savedRecord.value = null
      context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .remove(KEY_RECORD_JSON)
        .apply()
    }
  }

  fun isNewAppSessionSinceSave(record: SavedPdfRecord): Boolean =
    record.savedSessionToken != currentAppSessionToken

  private fun encodeRecord(record: SavedPdfRecord): JSONObject =
    JSONObject().apply {
      put("uriString", record.uriString)
      put("displayName", record.displayName ?: JSONObject.NULL)
      put("sizeBytes", record.sizeBytes ?: JSONObject.NULL)
      put("mimeType", record.mimeType ?: JSONObject.NULL)
      put("savedAtMs", record.savedAtMs)
      put("savedSessionToken", record.savedSessionToken)
      put("returnedFlags", record.returnedFlags)
      put("persistableFlagOffered", record.persistableFlagOffered)
      put("takePersistableSucceeded", record.takePersistableSucceeded)
      put("takePersistableError", record.takePersistableError ?: JSONObject.NULL)
      put("inPersistedUriPermissionsAtSave", record.inPersistedUriPermissionsAtSave)
      put("lastTestResult", record.lastTestResult?.let(::encodeTestResult) ?: JSONObject.NULL)
    }

  private fun decodeRecord(raw: String): SavedPdfRecord? {
    return try {
      val obj = JSONObject(raw)
      SavedPdfRecord(
        uriString = obj.getString("uriString"),
        displayName = obj.optNullableString("displayName"),
        sizeBytes = if (obj.isNull("sizeBytes")) null else obj.optLong("sizeBytes"),
        mimeType = obj.optNullableString("mimeType"),
        savedAtMs = obj.optLong("savedAtMs", 0L),
        savedSessionToken = obj.optString("savedSessionToken", ""),
        returnedFlags = obj.optInt("returnedFlags", 0),
        persistableFlagOffered = obj.optBoolean("persistableFlagOffered", false),
        takePersistableSucceeded = obj.optBoolean("takePersistableSucceeded", false),
        takePersistableError = obj.optNullableString("takePersistableError"),
        inPersistedUriPermissionsAtSave =
          obj.optBoolean("inPersistedUriPermissionsAtSave", false),
        lastTestResult = decodeTestResult(obj.optJSONObject("lastTestResult")),
      )
    } catch (_: Exception) {
      null
    }
  }

  private fun encodeTestResult(res: SavedFileTestResult): JSONObject =
    JSONObject().apply {
      put("testedAtMs", res.testedAtMs)
      put("testedInNewAppSession", res.testedInNewAppSession)
      put("inPersistedUriPermissionsNow", res.inPersistedUriPermissionsNow)
      put("readSucceeded", res.readSucceeded)
      put("uriDisplayName", res.uriDisplayName ?: JSONObject.NULL)
      put("uriSizeBytes", res.uriSizeBytes ?: JSONObject.NULL)
      put("hasPdfSignature", res.hasPdfSignature)
      put("firstFiveBytesHex", res.firstFiveBytesHex ?: JSONObject.NULL)
      put("readError", res.readError ?: JSONObject.NULL)
      put("copyAttempted", res.copyAttempted)
      put("copySucceeded", res.copySucceeded)
      put("cachedFileName", res.cachedFileName ?: JSONObject.NULL)
      put("cachedFilePath", res.cachedFilePath ?: JSONObject.NULL)
      put("cachedFileSizeBytes", res.cachedFileSizeBytes ?: JSONObject.NULL)
      put(
        "cachedFileHasPdfSignature",
        res.cachedFileHasPdfSignature ?: JSONObject.NULL,
      )
      put("copyError", res.copyError ?: JSONObject.NULL)
    }

  private fun decodeTestResult(obj: JSONObject?): SavedFileTestResult? {
    if (obj == null) return null
    return SavedFileTestResult(
      testedAtMs = obj.optLong("testedAtMs", 0L),
      testedInNewAppSession = obj.optBoolean("testedInNewAppSession", false),
      inPersistedUriPermissionsNow = obj.optBoolean("inPersistedUriPermissionsNow", false),
      readSucceeded = obj.optBoolean("readSucceeded", false),
      uriDisplayName = obj.optNullableString("uriDisplayName"),
      uriSizeBytes = if (obj.isNull("uriSizeBytes")) null else obj.optLong("uriSizeBytes"),
      hasPdfSignature = obj.optBoolean("hasPdfSignature", false),
      firstFiveBytesHex = obj.optNullableString("firstFiveBytesHex"),
      readError = obj.optNullableString("readError"),
      copyAttempted = obj.optBoolean("copyAttempted", false),
      copySucceeded = obj.optBoolean("copySucceeded", false),
      cachedFileName = obj.optNullableString("cachedFileName"),
      cachedFilePath = obj.optNullableString("cachedFilePath"),
      cachedFileSizeBytes =
        if (obj.isNull("cachedFileSizeBytes")) null else obj.optLong("cachedFileSizeBytes"),
      cachedFileHasPdfSignature =
        if (obj.isNull("cachedFileHasPdfSignature")) null
        else obj.optBoolean("cachedFileHasPdfSignature"),
      copyError = obj.optNullableString("copyError"),
    )
  }

  private fun JSONObject.optNullableString(key: String): String? =
    if (isNull(key)) null else optString(key)
}
