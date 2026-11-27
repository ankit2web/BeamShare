package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.qr.QrCodeGenerator
import com.example.webrtc.WebRtcConnectionState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostOfferQrScreen(
    connectionState: WebRtcConnectionState,
    onBack: () -> Unit,
    onRetryCreate: () -> Unit,
    onScanAnswerQr: () -> Unit,
    onPasteAnswerCode: (String) -> Unit,
    onCopiedFeedback: () -> Unit
) {
    BackHandler(onBack = onBack)

    var showPasteDialog by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Host Session • QR #1") },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("host_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                when (connectionState) {
                    is WebRtcConnectionState.GatheringOffer,
                    is WebRtcConnectionState.Idle -> {
                        LoadingStateCard(
                            title = "Gathering ICE Candidates...",
                            subtitle = "Contacting Google STUN servers & generating ephemeral ECDH P-256 keypair."
                        )
                    }

                    is WebRtcConnectionState.Connecting -> {
                        LoadingStateCard(
                            title = "Opening Encrypted Tunnel...",
                            subtitle = "Establishing direct WebRTC DataChannel with AES-256-GCM (${connectionState.safetyFingerprint})."
                        )
                    }

                    is WebRtcConnectionState.WaitingForAnswer -> {
                        Text(
                            text = "Step 1 of 2 — Ask Device B to scan this Offer QR code (or copy the code for emulator testing).",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )

                        QrCardContainer(
                            codeText = connectionState.compressedOffer,
                            badgeText = "OFFER QR #1 • ${connectionState.iceCandidateCount} ICE • ${connectionState.compressedOffer.length} chars"
                        )

                        // Copy Code Button (Emulator / Sauce Labs friendly)
                        FilledTonalButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(connectionState.compressedOffer))
                                onCopiedFeedback()
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("copy_offer_code_button")
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.size(8.dp))
                            Text(stringResource(R.string.copy_code))
                        }

                        // Step 2: Scan Answer QR #2
                        Button(
                            onClick = onScanAnswerQr,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(54.dp)
                                .testTag("scan_answer_qr_button")
                        ) {
                            Icon(Icons.Rounded.QrCodeScanner, contentDescription = null)
                            Spacer(modifier = Modifier.size(10.dp))
                            Text(stringResource(R.string.scan_answer_qr))
                        }

                        // Fallback Paste Answer Dialog Trigger
                        OutlinedButton(
                            onClick = { showPasteDialog = true },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("paste_answer_code_button")
                        ) {
                            Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.size(8.dp))
                            Text(stringResource(R.string.paste_answer_code))
                        }
                    }

                    is WebRtcConnectionState.Error -> {
                        ErrorStateCard(
                            message = connectionState.message,
                            onRetry = onRetryCreate
                        )
                    }

                    else -> Unit
                }
            }
        }
    }

    if (showPasteDialog) {
        PasteSessionCodeDialog(
            title = "Paste Peer's Answer Code (#2)",
            hint = "Paste the BD2:... code copied from Device B",
            onDismiss = { showPasteDialog = false },
            onSubmit = { pasted ->
                showPasteDialog = false
                onPasteAnswerCode(pasted)
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JoinAnswerQrScreen(
    connectionState: WebRtcConnectionState,
    onBack: () -> Unit,
    onRescanOffer: () -> Unit,
    onCopiedFeedback: () -> Unit
) {
    BackHandler(onBack = onBack)
    val clipboard = LocalClipboardManager.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Join Session • QR #2") },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("join_qr_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                when (connectionState) {
                    is WebRtcConnectionState.GatheringAnswer,
                    is WebRtcConnectionState.Idle -> {
                        LoadingStateCard(
                            title = "Generating Encrypted Answer...",
                            subtitle = "Deriving AES-256-GCM session key via ECDH & gathering ICE candidates."
                        )
                    }

                    is WebRtcConnectionState.WaitingForHostScan -> {
                        Text(
                            text = "Step 2 of 2 — Show this Answer QR #2 to Device A (Host). The tunnel will open automatically once scanned.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )

                        // E2EE fingerprint pill
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "E2EE KEY READY • ${connectionState.safetyFingerprint}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                            }
                        }

                        QrCardContainer(
                            codeText = connectionState.compressedAnswer,
                            badgeText = "ANSWER QR #2 • ${connectionState.iceCandidateCount} ICE • ${connectionState.compressedAnswer.length} chars"
                        )

                        Button(
                            onClick = {
                                clipboard.setText(AnnotatedString(connectionState.compressedAnswer))
                                onCopiedFeedback()
                            },
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(54.dp)
                                .testTag("copy_answer_code_button")
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null)
                            Spacer(modifier = Modifier.size(10.dp))
                            Text(stringResource(R.string.copy_code))
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Waiting for Device A to scan QR #2...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    is WebRtcConnectionState.Connecting -> {
                        LoadingStateCard(
                            title = "Connecting Peer-to-Peer...",
                            subtitle = "Completing DTLS + AES-256-GCM handshake (${connectionState.safetyFingerprint})."
                        )
                    }

                    is WebRtcConnectionState.Error -> {
                        ErrorStateCard(
                            message = connectionState.message,
                            onRetry = onRescanOffer
                        )
                    }

                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun QrCardContainer(
    codeText: String,
    badgeText: String
) {
    var qrBitmap by remember(codeText) { mutableStateOf<ImageBitmap?>(null) }
    var qrError by remember(codeText) { mutableStateOf<String?>(null) }
    var expandedFullscreen by remember { mutableStateOf(false) }

    LaunchedEffect(codeText) {
        qrError = null
        qrBitmap = runCatching {
            QrCodeGenerator.generateQrBitmap(codeText, targetSizePx = 1000)
        }.onFailure { err ->
            qrError = err.message ?: "QR too dense — use Copy Code below"
        }.getOrNull()
    }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Pure white quiet-zone container for crisp camera QR scanning; tap to expand full-screen
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color.White,
                onClick = { if (qrBitmap != null) expandedFullscreen = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = qrBitmap
                    val err = qrError
                    when {
                        bmp != null -> {
                            Image(
                                bitmap = bmp,
                                contentDescription = "Session QR Code — tap to expand",
                                filterQuality = androidx.compose.ui.graphics.FilterQuality.None,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("session_qr_image")
                            )
                        }
                        err != null -> {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF0B132B),
                                textAlign = TextAlign.Center
                            )
                        }
                        else -> {
                            CircularProgressIndicator(color = Color(0xFF0B132B))
                        }
                    }
                }
            }

            Text(
                text = "$badgeText • Tap QR to enlarge",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center
            )
        }
    }

    if (expandedFullscreen && qrBitmap != null) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { expandedFullscreen = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.White)
                    .padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Image(
                        bitmap = qrBitmap!!,
                        contentDescription = "Fullscreen Session QR Code",
                        filterQuality = androidx.compose.ui.graphics.FilterQuality.None,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                    )
                    FilledTonalButton(
                        onClick = { expandedFullscreen = false },
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("Close Fullscreen")
                    }
                }
            }
        }
    }
}

@Composable
private fun LoadingStateCard(
    title: String,
    subtitle: String
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp)
    ) {
        Column(
            modifier = Modifier.padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 3.5.dp,
                modifier = Modifier.size(48.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun ErrorStateCard(
    message: String,
    onRetry: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(40.dp)
            )
            Text(
                text = "Connection Handshake Error",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                modifier = Modifier.testTag("retry_session_button")
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.size(8.dp))
                Text("Try Again")
            }
        }
    }
}

@Composable
fun PasteSessionCodeDialog(
    title: String,
    hint: String,
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var text by remember {
        mutableStateOf(clipboard.getText()?.text?.trim().orEmpty())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text("BD2:...") },
                    minLines = 3,
                    maxLines = 5,
                    textStyle = MaterialTheme.typography.labelSmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("paste_code_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(text.trim()) },
                enabled = text.isNotBlank(),
                modifier = Modifier.testTag("confirm_paste_code_button")
            ) {
                Text("Connect")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
