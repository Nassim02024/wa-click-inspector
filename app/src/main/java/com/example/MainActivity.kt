package com.example

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import kotlinx.coroutines.launch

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

  DisposableEffect(lifecycleOwner, context) {
    AccessibilityLogStore.init(context)
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        isEnabledInSettings = AccessibilityStatusHelper.isServiceEnabled(context)
        AccessibilityLogStore.reloadFromDisk(context)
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
        EnableInstructionsCard()
      }

      item {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = "Captured Events (${logs.size})",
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
          CapturedLogCard(entry = entry)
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
        text = "4. Open WhatsApp or WhatsApp Business and click or long-press a PDF message, then return here or run:",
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
          "MIUI note: If MIUI stops the service in the background, set Battery saver to \"No restrictions\" for WA Click Inspector.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Text(
        text =
          "Scope: Logs UI AccessibilityNodeInfo metadata only. No overlays, file sharing, or PDF file/URI capture are implemented.",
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
        text = "No WhatsApp click events captured yet.",
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium,
      )
      Text(
        text =
          "Only TYPE_VIEW_CLICKED and TYPE_VIEW_LONG_CLICKED events from com.whatsapp and com.whatsapp.w4b are recorded.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun CapturedLogCard(entry: CapturedClickLog) {
  Card(modifier = Modifier.fillMaxWidth()) {
    Column(
      modifier = Modifier.padding(12.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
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

      HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

      LogFieldRow("Event type", "${entry.eventTypeLabel} (${entry.eventType})")
      LogFieldRow("Package name", entry.packageName)
      LogFieldRow(
        "Source node",
        if (entry.sourceAvailable) "present" else "NULL (event.source was null)",
      )
      LogFieldRow("Node text", entry.nodeText ?: "<null>")
      LogFieldRow("Content desc", entry.contentDescription ?: "<null>")
      LogFieldRow("Class name", entry.className ?: "<null>")
      LogFieldRow("View ID", entry.viewIdResourceName ?: "<null>")
      LogFieldRow("Clickable", entry.isClickable?.toString() ?: "<unknown>")

      if (entry.childTexts.isNotEmpty()) {
        LogFieldRow("Child texts", entry.childTexts.joinToString(" | "))
      }

      if (!entry.sourceAvailable && entry.eventTextFallback != null) {
        LogFieldRow("Event text", entry.eventTextFallback)
      }
      if (!entry.sourceAvailable && entry.eventClassNameFallback != null) {
        LogFieldRow("Event class", entry.eventClassNameFallback)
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
      modifier = Modifier.weight(0.36f),
      style = MaterialTheme.typography.bodySmall,
      fontWeight = FontWeight.SemiBold,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
      text = value,
      modifier = Modifier.weight(0.64f),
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
          formattedTime = "11:34:05.123",
          eventType = 1,
          eventTypeLabel = "TYPE_VIEW_CLICKED",
          packageName = "com.whatsapp",
          sourceAvailable = true,
          nodeText = "invoice_2026.pdf",
          contentDescription = null,
          className = "android.widget.RelativeLayout",
          viewIdResourceName = "com.whatsapp:id/document_content",
          isClickable = true,
          isLongClickable = true,
          eventTextFallback = null,
          eventContentDescriptionFallback = null,
          eventClassNameFallback = "android.widget.RelativeLayout",
          childTexts = listOf("invoice_2026.pdf", "184 KB · PDF"),
        )
    )
  }
}
