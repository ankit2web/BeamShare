package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.SettingsRepository
import com.example.data.SignalingSettings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsModalSheet(
    currentSettings: SignalingSettings,
    onGenerateRandomSecret: () -> String,
    onSave: (topicSecret: String, ntfyServerUrl: String, onDone: (Boolean, String?) -> Unit) -> Unit,
    onCopiedSecret: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val clipboard = LocalClipboardManager.current

    var topicSecret by remember(currentSettings) { mutableStateOf(currentSettings.topicSecret) }
    var serverUrl by remember(currentSettings) { mutableStateOf(currentSettings.ntfyServerUrl) }
    var validationError by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Signaling & Privacy Settings",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Configure your shared workspace secret and ntfy relay for 4-digit PIN pairing.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // 1. Workspace / Topic Secret
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = topicSecret,
                    onValueChange = {
                        topicSecret = it
                        validationError = null
                    },
                    label = { Text("Workspace / Topic Secret") },
                    placeholder = { Text(SettingsRepository.DEFAULT_TOPIC_SECRET) },
                    leadingIcon = {
                        Icon(Icons.Rounded.Key, contentDescription = null)
                    },
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                val effective = topicSecret.trim().ifBlank { SettingsRepository.DEFAULT_TOPIC_SECRET }
                                clipboard.setText(AnnotatedString(effective))
                                onCopiedSecret()
                            },
                            modifier = Modifier.testTag("copy_topic_secret_button")
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy Topic Secret")
                        }
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.labelMedium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("topic_secret_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            topicSecret = onGenerateRandomSecret()
                            validationError = null
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("generate_random_secret_button")
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.size(6.dp))
                        Text("Generate Random Secret")
                    }
                }
            }

            // 2. ntfy Server URL
            OutlinedTextField(
                value = serverUrl,
                onValueChange = {
                    serverUrl = it
                    validationError = null
                },
                label = { Text("ntfy Server URL (optional)") },
                placeholder = { Text(SettingsRepository.DEFAULT_NTFY_SERVER_URL) },
                leadingIcon = {
                    Icon(Icons.Rounded.Dns, contentDescription = null)
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.labelMedium,
                isError = validationError != null,
                supportingText = validationError?.let { err -> { Text(err) } },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ntfy_server_url_input")
            )

            // Helper Note Card
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(18.dp)
                    )
                    Text(
                        text = "Both devices must use the same Topic Secret to pair via 4-digit PIN. All signaling offers, answers, and file chunks remain end-to-end encrypted with ECDH + AES-256-GCM, and the ntfy stream closes the instant the direct P2P tunnel opens.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Save / Reset Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        topicSecret = SettingsRepository.DEFAULT_TOPIC_SECRET
                        serverUrl = SettingsRepository.DEFAULT_NTFY_SERVER_URL
                        validationError = null
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .height(50.dp)
                        .testTag("reset_settings_button")
                ) {
                    Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text("Reset")
                }

                Button(
                    onClick = {
                        onSave(topicSecret, serverUrl) { ok, err ->
                            if (ok) {
                                onDismiss()
                            } else {
                                validationError = err
                            }
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                        .testTag("save_settings_button")
                ) {
                    Text("Save Settings")
                }
            }
        }
    }
}

@Composable
fun PairingHelpDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "How BeamDrop Pairing Works",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                HelpStepRow(
                    number = "1",
                    title = "Fast 4-Digit PIN (via ntfy)",
                    body = "Host generates a 4-digit PIN and listens on a SHA-256 derived topic. Joiner enters the PIN, and both devices exchange ECDH keys + AES-256-GCM encrypted WebRTC offers automatically."
                )
                HelpStepRow(
                    number = "2",
                    title = "100% Direct Peer-to-Peer Transfer",
                    body = "The moment the WebRTC DataChannel opens, the signaling stream closes immediately. All 64 KB file chunks stream directly phone-to-phone with AES-256-GCM encryption."
                )
                HelpStepRow(
                    number = "3",
                    title = "Offline 2-Way QR Fallback",
                    body = "Working air-gapped or without internet? Use Offline Mode to exchange compact Base45 Offer & Answer QR codes directly between screens."
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Got It")
            }
        }
    )
}

@Composable
private fun HelpStepRow(number: String, title: String, body: String) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = number,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.primary
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineQrChooserSheet(
    onHostQr: () -> Unit,
    onJoinQr: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Offline Mode • 2-Way QR Pairing",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Zero-internet, air-gapped LAN pairing using compact Offer & Answer QR codes (with Copy/Paste fallback).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            OfflineQrOptionCard(
                title = "Create Offer QR (#1)",
                subtitle = "Act as Device A (Host) and show Offer QR #1",
                icon = Icons.Rounded.QrCode2,
                accentColor = MaterialTheme.colorScheme.primary,
                testTag = "offline_create_qr_button",
                onClick = {
                    onDismiss()
                    onHostQr()
                }
            )

            OfflineQrOptionCard(
                title = "Scan Offer QR (#1)",
                subtitle = "Act as Device B (Joiner), scan QR #1 & show Answer QR #2",
                icon = Icons.Rounded.QrCodeScanner,
                accentColor = MaterialTheme.colorScheme.secondary,
                testTag = "offline_join_qr_button",
                onClick = {
                    onDismiss()
                    onJoinQr()
                }
            )
        }
    }
}

@Composable
private fun OfflineQrOptionCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accentColor: Color,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .minimumInteractiveComponentSize()
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accentColor.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = accentColor,
                    modifier = Modifier.size(26.dp)
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
