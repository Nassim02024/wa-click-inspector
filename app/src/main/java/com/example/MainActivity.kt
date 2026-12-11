package com.example

import android.app.Activity
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      MyApplicationTheme {
        WhatsAppInspectorScreen()
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhatsAppInspectorScreen() {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val clipboardManager = LocalClipboardManager.current
  val snackbarHostState = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()

  var isEnabledInSettings by remember {
    mutableStateOf(AccessibilityStatusHelper.isServiceEnabled(context))
  }
  val isServiceBound by AccessibilityLogStore.serviceConnected.collectAsState()
  val logs by AccessibilityLogStore.logs.collectAsState()
  val lastSystemEvent by AccessibilityLogStore.lastSystemEvent.collectAsState()
  val savedRecord by SavedPdfRepository.savedRecord.collectAsState()
  var pendingSafTarget by remember { mutableStateOf<CapturedClickLog?>(null) }

  val openPdfLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      val target = pendingSafTarget
      pendingSafTarget = null
      val dataIntent = result.data
      val uri = if (result.resultCode == Activity.RESULT_OK) dataIntent?.data else null
      if (uri != null && dataIntent != null) {
        val returnedFlags = dataIntent.flags
        scope.launch {
          val saved =
            withContext(Dispatchers.IO) {
              SavedPdfManager.persistAndSaveSelection(
                context = context,
                uri = uri,
                returnedFlags = returnedFlags,
              )
            }

          if (target != null) {
            val verification =
              withContext(Dispatchers.IO) {
                PdfStorageLocator.verifyDocumentUri(
                  context = context,
                  uri = uri,
                  log = target,
                  source = StorageSource.SAF_PICKER,
                )
              }
            AccessibilityLogStore.updateStorageVerification(
              logId = target.id,
              verification = verification,
              context = context,
            )
            snackbarHostState.showSnackbar(verification.diagnosticMessage)
          } else {
            val persistMsg =
              if (saved.takePersistableSucceeded) {
                "Saved URI & persisted read permission. Restart app and tap Test Saved File Access."
              } else {
                "Saved URI, but persistable permission failed: ${saved.takePersistableError}"
              }
            snackbarHostState.showSnackbar(persistMsg)
          }
        }
      }
    }

  DisposableEffect(lifecycleOwner, context) {
    AccessibilityLogStore.init(context)
    SavedPdfRepository.init(context)
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        isEnabledInSettings = AccessibilityStatusHelper.isServiceEnabled(context)
        AccessibilityLogStore.reloadFromDisk(context)
        SavedPdfRepository.reload(context)
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  Scaffold(
    modifier = Modifier.fillMaxSize(),
    topBar = {
      TopAppBar(
        title = {
          Text(
            text = "WA Click Inspector",
            style = MaterialTheme.typography.titleLarge,
          )
        },
      )
    },
    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
  ) { innerPadding ->
    LazyColumn(
      modifier = Modifier.fillMaxSize().padding(innerPadding),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item {
        ServiceStatusCard(
          isEnabledInSettings = isEnabledInSettings,
          isServiceBound = isServiceBound,
          lastSystemEvent = lastSystemEvent,
          onOpenSettings = { AccessibilityStatusHelper.openAccessibilitySettings(context) },
          onRefreshStatus = {
            isEnabledInSettings = AccessibilityStatusHelper.isServiceEnabled(context)
          },
        )
      }

      item {
        SavedPdfPersistenceCard(
          savedRecord = savedRecord,
          onSelectPdfViaSaf = {
            pendingSafTarget = null
            openPdfLauncher.launch(SavedPdfManager.buildOpenPdfDocumentIntent())
          },
          onTestSavedAccess = { record ->
            scope.launch {
              val res =
                withContext(Dispatchers.IO) {
                  SavedPdfManager.testSavedFileAccess(context, record)
                }
              val msg =
                when {
                  !res.readSucceeded -> "Saved file read failed: ${res.readError}"
                  !res.hasPdfSignature -> "Read succeeded, but %PDF- header failed."
                  res.testedInNewAppSession && res.inPersistedUriPermissionsNow ->
                    "Persistent access & %PDF- verified after app restart!"
                  else -> "File readable in same session. Close & reopen app to confirm persistence."
                }
              snackbarHostState.showSnackbar(msg)
            }
          },
          onCopyToCache = { record ->
            scope.launch {
              val res =
                withContext(Dispatchers.IO) {
                  SavedPdfManager.copyVerifiedPdfToCache(context, record)
                }
              val msg =
                if (res.copySucceeded) {
                  "Copied verified PDF to cache: ${res.cachedFileName}"
                } else {
                  "Copy failed: ${res.copyError}"
                }
              snackbarHostState.showSnackbar(msg)
            }
          },
          onClearSaved = { SavedPdfRepository.clear(context) },
        )
      }

      item {
        EnableInstructionsCard()
      }

      item {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = "Captured PDF Events (${logs.size})",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
          )
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(
              enabled = logs.isNotEmpty(),
              onClick = {
                clipboardManager.setText(AnnotatedString(AccessibilityLogStore.formatAllLogs()))
                scope.launch {
                  snackbarHostState.showSnackbar("Copied ${logs.size} log(s) to clipboard")
                }
              },
            ) {
              Text("Copy")
            }
            TextButton(
              enabled = logs.isNotEmpty(),
              onClick = { AccessibilityLogStore.clear(context) },
            ) {
              Text("Clear")
            }
          }
        }
      }

      if (logs.isEmpty()) {
        item {
          EmptyLogsCard()
        }
      } else {
        items(items = logs, key = { "${it.timestampMs}_${it.id}" }) { entry ->
          CapturedLogCard(
            entry = entry,
            onPickWithSaf = { target ->
              pendingSafTarget = target
              openPdfLauncher.launch(SavedPdfManager.buildOpenPdfDocumentIntent())
            },
            onRetryMediaStore = { target ->
              scope.launch {
                val result =
                  withContext(Dispatchers.IO) {
                    PdfStorageLocator.locateInMediaStore(context, target)
                  }
                AccessibilityLogStore.updateStorageVerification(target.id, result, context)
                snackbarHostState.showSnackbar(result.diagnosticMessage)
              }
            },
          )
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SavedPdfPersistenceCard(
  savedRecord: SavedPdfRecord?,
  onSelectPdfViaSaf: () -> Unit,
  onTestSavedAccess: (SavedPdfRecord) -> Unit,
  onCopyToCache: (SavedPdfRecord) -> Unit,
  onClearSaved: () -> Unit,
) {
  Card(
    modifier = Modifier.fillMaxWidth(),
    colors =
      CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
      ),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "Saved PDF Persistence Test (SAF)",
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold,
        )
        if (savedRecord != null) {
          TextButton(onClick = onClearSaved) {
            Text("Clear")
          }
        }
      }

      if (savedRecord == null) {
        Text(
          text =
            "Select a PDF using ACTION_OPEN_DOCUMENT to test takePersistableUriPermission, reopening after app restart, and copying to private app cache.",
          style = MaterialTheme.typography.bodySmall,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Button(onClick = onSelectPdfViaSaf) {
          Text("Select & Save PDF (SAF)")
        }
      } else {
        val isNewSession = SavedPdfRepository.isNewAppSessionSinceSave(savedRecord)
        val lastTest = savedRecord.lastTestResult

        LogFieldRow("Saved name", savedRecord.displayName ?: "<null>")
        LogFieldRow("Saved size", PdfStorageLocator.formatBytesHuman(savedRecord.sizeBytes))
        LogFieldRow("Saved URI", savedRecord.uriString)
        LogFieldRow(
          "Persistable flag",
          if (savedRecord.persistableFlagOffered) "Allowed in Intent flags" else "NOT offered in Intent flags",
        )
        LogFieldRow(
          "takePersistable",
          if (savedRecord.takePersistableSucceeded) {
            "Succeeded (in persisted list=${savedRecord.inPersistedUriPermissionsAtSave})"
          } else {
            "FAILED: ${savedRecord.takePersistableError ?: "Unknown error"}"
          },
        )
        LogFieldRow(
          "App session",
          if (isNewSession) {
            "New app process since selection (ready for restart test)"
          } else {
            "Same session as selection — close & reopen app before claiming persistence"
          },
        )

        if (lastTest != null) {
          HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
          val persistenceVerdict =
            when {
              !lastTest.readSucceeded ->
                "FAILED (${lastTest.readError ?: "Cannot read saved URI"})"
              !lastTest.hasPdfSignature ->
                "READABLE BUT NOT %PDF- (${lastTest.firstFiveBytesHex ?: "<empty>"})"
              lastTest.testedInNewAppSession && lastTest.inPersistedUriPermissionsNow ->
                "VERIFIED AFTER APP RESTART (persisted + readable + %PDF-)"
              lastTest.testedInNewAppSession ->
                "READABLE AFTER RESTART, but URI missing from persistedUriPermissions"
              else ->
                "READABLE IN SAME SESSION ONLY (restart app & re-test to confirm persistence)"
            }

          LogFieldRow("Persistent access", persistenceVerdict)
          LogFieldRow(
            "Persisted list now",
            if (lastTest.inPersistedUriPermissionsNow) "YES" else "NO",
          )
          LogFieldRow(
            "Reopen & read",
            if (lastTest.readSucceeded) {
              "SUCCEEDED (${lastTest.uriDisplayName ?: "<null>"}, ${PdfStorageLocator.formatBytesHuman(lastTest.uriSizeBytes)})"
            } else {
              "FAILED: ${lastTest.readError ?: "Unknown"}"
            },
          )
          LogFieldRow(
            "%PDF- signature",
            if (lastTest.readSucceeded) {
              "${if (lastTest.hasPdfSignature) "VALID" else "INVALID"} (${lastTest.firstFiveBytesHex ?: "<none>"})"
            } else {
              "Not checked (read failed)"
            },
          )

          if (lastTest.copyAttempted) {
            LogFieldRow(
              "Copy to cache",
              if (lastTest.copySucceeded) {
                "SUCCEEDED (${PdfStorageLocator.formatBytesHuman(lastTest.cachedFileSizeBytes)}, %PDF- verified=${lastTest.cachedFileHasPdfSignature})"
              } else {
                "FAILED: ${lastTest.copyError ?: "Unknown"}"
              },
            )
            if (lastTest.copySucceeded && lastTest.cachedFilePath != null) {
              LogFieldRow("Cached path", lastTest.cachedFilePath)
            }
          }
        }

        Spacer(modifier = Modifier.height(4.dp))
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Button(onClick = { onTestSavedAccess(savedRecord) }) {
            Text("Test Saved File Access")
          }
          OutlinedButton(onClick = { onCopyToCache(savedRecord) }) {
            Text("Copy PDF to App Cache")
          }
          OutlinedButton(onClick = onSelectPdfViaSaf) {
            Text("Pick Another PDF (SAF)")
          }
        }
      }
    }
  }
}

@Composable
private fun ServiceStatusCard(
  isEnabledInSettings: Boolean,
  isServiceBound: Boolean,
  lastSystemEvent: String?,
  onOpenSettings: () -> Unit,
  onRefreshStatus: () -> Unit,
) {
  val containerColor =
    if (isEnabledInSettings) {
      MaterialTheme.colorScheme.secondaryContainer
    } else {
      MaterialTheme.colorScheme.errorContainer
    }
  val contentColor =
    if (isEnabledInSettings) {
      MaterialTheme.colorScheme.onSecondaryContainer
    } else {
      MaterialTheme.colorScheme.onErrorContainer
    }

  Card(
    modifier = Modifier.fillMaxWidth(),
    colors =
      CardDefaults.cardColors(
        containerColor = containerColor,
        contentColor = contentColor,
      ),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Text(
        text =
          if (isEnabledInSettings) {
            "Accessibility Service: ENABLED"
          } else {
            "Accessibility Service: NOT ENABLED"
          },
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
      )

      Text(
        text =
          "Service connection: ${if (isServiceBound) "Connected (WhatsApp & WhatsApp Business)" else "Not currently bound"}",
        style = MaterialTheme.typography.bodyMedium,
      )

      Text(
        text =
          "Device: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}",
        style = MaterialTheme.typography.bodySmall,
      )

      if (!lastSystemEvent.isNullOrBlank()) {
        Text(
          text = "Last service event: $lastSystemEvent",
          style = MaterialTheme.typography.bodySmall,
        )
      }

      Spacer(modifier = Modifier.height(4.dp))

      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = onOpenSettings) {
          Text("Open Accessibility Settings")
        }
        OutlinedButton(onClick = onRefreshStatus) {
          Text("Refresh")
        }
      }
    }
  }
}

@Composable
private fun EnableInstructionsCard() {
  Card(
    modifier = Modifier.fillMaxWidth(),
    colors =
      CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
      ),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Text(
        text = "How to Enable & Test (Android 10 / Redmi 9C)",
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
      )
      Text(
        text = "1. Tap \"Open Accessibility Settings\" above.",
        style = MaterialTheme.typography.bodyMedium,
      )
      Text(
        text = "2. On Redmi 9C (MIUI 12), open \"Downloaded apps\" or \"More downloaded services\".",
        style = MaterialTheme.typography.bodyMedium,
      )
      Text(
        text = "3. Select \"WA Click Inspector\", switch it ON, and confirm \"Allow\".",
        style = MaterialTheme.typography.bodyMedium,
      )
      Text(
        text = "4. To test persistent SAF access: select a PDF via SAF, force-close & reopen this app, then tap \"Test Saved File Access\" (without opening SAF again).",
        style = MaterialTheme.typography.bodyMedium,
      )
      Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.small,
      ) {
        Text(
          text = "adb logcat -s ${WhatsAppClickLoggerService.TAG}",
          modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
          fontFamily = FontFamily.Monospace,
          style = MaterialTheme.typography.bodySmall,
        )
      }
      Text(
        text =
          "Scope: No broad storage permission, automatic saved-URI matching, or drag-and-drop. Persistent access is only marked verified after an app restart.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun EmptyLogsCard() {
  Card(modifier = Modifier.fillMaxWidth()) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Text(
        text = "No WhatsApp PDF click events captured yet.",
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium,
      )
      Text(
        text =
          "Only TYPE_VIEW_CLICKED and TYPE_VIEW_LONG_CLICKED events containing a .pdf filename from com.whatsapp or com.whatsapp.w4b are recorded.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun CapturedLogCard(
  entry: CapturedClickLog,
  onPickWithSaf: (CapturedClickLog) -> Unit,
  onRetryMediaStore: (CapturedClickLog) -> Unit,
) {
  Card(modifier = Modifier.fillMaxWidth()) {
    Column(
      modifier = Modifier.padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text = entry.eventTypeLabel,
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold,
          color = MaterialTheme.colorScheme.primary,
        )
        Text(
          text = entry.formattedTime,
          style = MaterialTheme.typography.bodySmall,
          fontFamily = FontFamily.Monospace,
        )
      }

      HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))

      LogFieldRow("Package name", entry.packageName)
      LogFieldRow("PDF filename", entry.detectedPdfName)
      LogFieldRow("Detected size", entry.detectedSizeText ?: "<not exposed>")
      LogFieldRow(
        "Event text list",
        if (entry.eventTextList.isEmpty()) "<empty>" else entry.eventTextList.joinToString(" | "),
      )
      LogFieldRow("parcelableData", entry.parcelableDataClassName ?: "<null>")

      StorageVerificationBox(
        entry = entry,
        onPickWithSaf = { onPickWithSaf(entry) },
        onRetryMediaStore = { onRetryMediaStore(entry) },
      )

      if (entry.sourceNode != null) {
        NodeSection(title = "Source Node", nodes = listOf(entry.sourceNode))
      } else {
        LogFieldRow("Source node", "NULL (event.source was null)")
      }

      if (entry.parentChain.isNotEmpty()) {
        NodeSection(
          title = "Parent Chain (${entry.parentChain.size}, max depth ${AccessibilityNodeInspector.MAX_TRAVERSAL_DEPTH})",
          nodes = entry.parentChain,
        )
      }

      if (entry.childNodes.isNotEmpty()) {
        NodeSection(
          title = "Nearby Child Nodes (${entry.childNodes.size}, max depth ${AccessibilityNodeInspector.MAX_TRAVERSAL_DEPTH})",
          nodes = entry.childNodes,
        )
      }
    }
  }
}

@Composable
private fun StorageVerificationBox(
  entry: CapturedClickLog,
  onPickWithSaf: () -> Unit,
  onRetryMediaStore: () -> Unit,
) {
  val verification = entry.storageVerification
  val isVerified =
    verification?.status == StorageMatchStatus.VERIFIED_MATCH ||
      verification?.status == StorageMatchStatus.VERIFIED_NAME_AND_SIGNATURE_SIZE_UNKNOWN

  val boxColor =
    when {
      isVerified -> MaterialTheme.colorScheme.secondaryContainer
      verification?.status == StorageMatchStatus.SEARCHING_MEDIASTORE ->
        MaterialTheme.colorScheme.surfaceVariant
      else -> MaterialTheme.colorScheme.tertiaryContainer
    }

  Surface(
    color = boxColor,
    shape = MaterialTheme.shapes.small,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier.padding(10.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Text(
        text = "Storage & PDF Verification",
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Bold,
      )

      if (verification == null) {
        Text(
          text = "No storage search recorded yet.",
          style = MaterialTheme.typography.bodySmall,
        )
      } else {
        LogFieldRow("Result", "${verification.status} (${verification.source})")
        LogFieldRow(
          "URI available",
          if (verification.uriAvailable) "YES" else "NO",
        )
        LogFieldRow("Content URI", verification.matchedUri ?: "<none>")
        LogFieldRow("URI filename", verification.uriDisplayName ?: "<null>")
        LogFieldRow(
          "URI file size",
          PdfStorageLocator.formatBytesHuman(verification.uriSizeBytes),
        )
        LogFieldRow(
          "Name match",
          verification.filenameMatches?.toString() ?: "<not checked>",
        )
        LogFieldRow(
          "Size match",
          verification.sizeMatches?.toString() ?: "<unavailable>",
        )
        LogFieldRow(
          "%PDF- check",
          if (verification.uriReadable) {
            "${if (verification.hasPdfSignature) "VALID %PDF-" else "INVALID"} (${verification.firstFiveBytesHex ?: "<none>"})"
          } else {
            "Not readable"
          },
        )
        if (verification.diagnosticMessage.isNotBlank()) {
          Text(
            text = verification.diagnosticMessage,
            style = MaterialTheme.typography.bodySmall,
          )
        }
      }

      Spacer(modifier = Modifier.height(2.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = onPickWithSaf) {
          Text("Select PDF manually (SAF)")
        }
        OutlinedButton(onClick = onRetryMediaStore) {
          Text("Retry MediaStore")
        }
      }
    }
  }
}

@Composable
private fun NodeSection(title: String, nodes: List<InspectedNodeInfo>) {
  Spacer(modifier = Modifier.height(2.dp))
  Text(
    text = title,
    style = MaterialTheme.typography.labelLarge,
    fontWeight = FontWeight.SemiBold,
    color = MaterialTheme.colorScheme.secondary,
  )
  nodes.forEach { node ->
    Surface(
      color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
      shape = MaterialTheme.shapes.small,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier.padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        Text(
          text = "${node.role} · depth=${node.depth}",
          style = MaterialTheme.typography.labelMedium,
          fontFamily = FontFamily.Monospace,
          fontWeight = FontWeight.Bold,
        )
        LogFieldRow("Class name", node.className ?: "<null>")
        LogFieldRow("Text", node.text ?: "<null>")
        LogFieldRow("Content desc", node.contentDescription ?: "<null>")
        LogFieldRow("View ID", node.viewIdResourceName ?: "<null>")
        LogFieldRow("Clickable", node.isClickable.toString())
        LogFieldRow(
          "Actions",
          if (node.actions.isEmpty()) "<none>" else node.actions.joinToString(", "),
        )
        LogFieldRow("Bounds", node.boundsInScreen)
      }
    }
  }
}

@Composable
private fun LogFieldRow(label: String, value: String) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text(
      text = "$label:",
      modifier = Modifier.weight(0.34f),
      style = MaterialTheme.typography.bodySmall,
      fontWeight = FontWeight.SemiBold,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
      text = value,
      modifier = Modifier.weight(0.66f),
      style = MaterialTheme.typography.bodySmall,
      fontFamily = FontFamily.Monospace,
    )
  }
}

@Preview(showBackground = true)
@Composable
fun WhatsAppInspectorPreview() {
  MyApplicationTheme {
    CapturedLogCard(
      entry =
        CapturedClickLog(
          id = 1L,
          timestampMs = 0L,
          formattedTime = "13:12:05.123",
          eventType = 1,
          eventTypeLabel = "TYPE_VIEW_CLICKED",
          packageName = "com.whatsapp.w4b",
          detectedPdfName = "Tous_les_series_en-US.pdf",
          detectedSizeText = "2.2 MB",
          eventTextList = listOf("Tous_les_series_en-US.pdf, 8 pages, 2.2 MB, PDF."),
          parcelableDataClassName = null,
          accessibleUriFound = null,
          sourceNode =
            InspectedNodeInfo(
              role = "SOURCE",
              depth = 0,
              className = "android.widget.Button",
              text = null,
              contentDescription = null,
              viewIdResourceName = "com.whatsapp.w4b:id/content",
              isClickable = true,
              actions = listOf("ACTION_CLICK", "ACTION_LONG_CLICK"),
              boundsInScreen = "[48, 620 - 672, 790] (624x170)",
            ),
          parentChain = emptyList(),
          childNodes = emptyList(),
          storageVerification =
            StorageVerificationResult(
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
              diagnosticMessage = "No accessible matching PDF returned by MediaStore. Use SAF.",
            ),
        ),
      onPickWithSaf = {},
      onRetryMediaStore = {},
    )
  }
}
