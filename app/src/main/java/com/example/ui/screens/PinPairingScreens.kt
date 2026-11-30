package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.SignalingSettings
import com.example.ui.PinPairingPhase
import com.example.ui.PinPairingState
import com.example.ui.theme.JetBrainsMonoFamily

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PinHostScreen(
    pairingState: PinPairingState,
    settings: SignalingSettings,
    onBack: () -> Unit,
    onRegeneratePin: () -> Unit,
    onPinCopied: () -> Unit
) {
    BackHandler(onBack = onBack)
    val clipboard = LocalClipboardManager.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Send / Host • 4-Digit PIN") },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("pin_host_back_button")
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
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                Text(
                    text = "Share this 4-digit PIN with the receiving device. Pairing completes automatically.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                // Large High-Contrast 4-Digit PIN Display Card
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(vertical = 26.dp, horizontal = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        Text(
                            text = "PAIRING PIN",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.testTag("host_pin_display")
                        ) {
                            val paddedPin = pairingState.pin.padEnd(4, '-')
                            paddedPin.forEach { digit ->
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.background,
                                    border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)),
                                    modifier = Modifier.size(width = 64.dp, height = 78.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = digit.toString(),
                                            fontFamily = JetBrainsMonoFamily,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 36.sp,
                                            color = MaterialTheme.colorScheme.onBackground
                                        )
                                    }
                                }
                            }
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(pairingState.pin))
                                    onPinCopied()
                                },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("copy_pin_button")
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.size(8.dp))
                                Text("Copy PIN")
                            }

                            OutlinedButton(
                                onClick = onRegeneratePin,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("regenerate_pin_button")
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.size(6.dp))
                                Text("New")
                            }
                        }
                    }
                }

                // Live Status Pill / Timeout / Error Card
                PinStatusFeedbackBlock(
                    pairingState = pairingState,
                    onRetry = onRegeneratePin
                )

                // Workspace Secret Reminder Pill
                WorkspaceContextPill(settings = settings)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PinJoinScreen(
    pairingState: PinPairingState,
    settings: SignalingSettings,
    onPrewarmJoin: () -> Unit,
    onConnectPin: (String) -> Unit,
    onRetryReset: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    var enteredPin by remember { mutableStateOf("") }
    var hasPrewarmed by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val isConnecting = pairingState.phase == PinPairingPhase.WAITING_FOR_PEER ||
        pairingState.phase == PinPairingPhase.PIN_MATCHED ||
        pairingState.phase == PinPairingPhase.ICE_PUNCHING ||
        pairingState.phase == PinPairingPhase.TUNNEL_READY

    LaunchedEffect(pairingState.phase) {
        if (pairingState.phase == PinPairingPhase.IDLE) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Receive / Join • Enter PIN") },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("pin_join_back_button")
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
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                Text(
                    text = "Enter the 4-digit PIN displayed on the Host device. Connecting starts automatically on the 4th digit.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                // 4-Digit PIN Input Card
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(vertical = 26.dp, horizontal = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        Text(
                            text = "ENTER 4-DIGIT PIN",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary
                        )

                        BasicTextField(
                            value = enteredPin,
                            onValueChange = { raw ->
                                if (!isConnecting) {
                                    val digits = raw.filter { it.isDigit() }.take(4)
                                    enteredPin = digits
                                    if (digits.length == 3 && !hasPrewarmed) {
                                        hasPrewarmed = true
                                        onPrewarmJoin()
                                    } else if (digits.length < 3) {
                                        hasPrewarmed = false
                                    }
                                    if (digits.length == 4) {
                                        onConnectPin(digits)
                                    }
                                }
                            },
                            enabled = !isConnecting,
                            singleLine = true,
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.secondary),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.NumberPassword,
                                imeAction = ImeAction.Done
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    if (enteredPin.length == 4 && !isConnecting) {
                                        onConnectPin(enteredPin)
                                    }
                                }
                            ),
                            modifier = Modifier
                                .focusRequester(focusRequester)
                                .testTag("join_pin_input"),
                            decorationBox = {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    repeat(4) { index ->
                                        val char = enteredPin.getOrNull(index)
                                        val isActiveBox = index == enteredPin.length && !isConnecting
                                        Surface(
                                            shape = RoundedCornerShape(16.dp),
                                            color = MaterialTheme.colorScheme.background,
                                            border = BorderStroke(
                                                width = if (isActiveBox || char != null) 2.dp else 1.dp,
                                                color = when {
                                                    isActiveBox -> MaterialTheme.colorScheme.secondary
                                                    char != null -> MaterialTheme.colorScheme.primary
                                                    else -> MaterialTheme.colorScheme.outline
                                                }
                                            ),
                                            modifier = Modifier.size(width = 64.dp, height = 78.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = char?.toString() ?: "",
                                                    fontFamily = JetBrainsMonoFamily,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 36.sp,
                                                    color = MaterialTheme.colorScheme.onBackground
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        )

                        Button(
                            onClick = { onConnectPin(enteredPin) },
                            enabled = enteredPin.length == 4 && !isConnecting,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .testTag("pin_connect_button")
                        ) {
                            Text(if (isConnecting) "Connecting..." else "Connect")
                        }
                    }
                }

                // Live Status Pill / Timeout / Error Card
                if (pairingState.phase != PinPairingPhase.IDLE) {
                    PinStatusFeedbackBlock(
                        pairingState = pairingState,
                        onRetry = {
                            if (enteredPin.length == 4) {
                                onConnectPin(enteredPin)
                            } else {
                                onRetryReset()
                            }
                        }
                    )
                }

                WorkspaceContextPill(settings = settings)
            }
        }
    }
}

@Composable
private fun PinStatusFeedbackBlock(
    pairingState: PinPairingState,
    onRetry: () -> Unit
) {
    when (pairingState.phase) {
        PinPairingPhase.WAITING_FOR_PEER,
        PinPairingPhase.PIN_MATCHED,
        PinPairingPhase.ICE_PUNCHING,
        PinPairingPhase.TUNNEL_READY -> {
            val isReady = pairingState.phase == PinPairingPhase.TUNNEL_READY
            val statusLabel = when (pairingState.phase) {
                PinPairingPhase.WAITING_FOR_PEER -> "Waiting for peer..."
                PinPairingPhase.PIN_MATCHED -> {
                    val ms = pairingState.matchLatencyMs
                    if (ms != null) "PIN matched (${ms}ms)" else "PIN matched"
                }
                PinPairingPhase.ICE_PUNCHING -> "ICE punching..."
                PinPairingPhase.TUNNEL_READY -> {
                    val totalMs = pairingState.totalLatencyMs
                    if (totalMs != null) "Tunnel Ready (${totalMs}ms)" else "Tunnel Ready"
                }
                else -> ""
            }
            val pillAccent = if (isReady) {
                MaterialTheme.colorScheme.tertiary
            } else {
                MaterialTheme.colorScheme.primary
            }
            val pillContainer = if (isReady) {
                MaterialTheme.colorScheme.tertiary.copy(alpha = 0.18f)
            } else {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = pillContainer,
                    border = BorderStroke(1.dp, pillAccent.copy(alpha = 0.5f)),
                    modifier = Modifier.testTag("pin_status_pill")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (isReady) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = pillAccent,
                                modifier = Modifier.size(18.dp)
                            )
                        } else {
                            CircularProgressIndicator(
                                strokeWidth = 2.5.dp,
                                color = pillAccent,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = pillAccent
                        )
                    }
                }

                if (pairingState.phase == PinPairingPhase.ICE_PUNCHING && pairingState.matchLatencyMs != null) {
                    Text(
                        text = buildString {
                            append("PIN matched (${pairingState.matchLatencyMs}ms)")
                            if (pairingState.iceCandidatesSent > 0) {
                                append(" • ${pairingState.iceCandidatesSent} ICE trickled")
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("pin_substatus_label")
                    )
                }

                if (pairingState.safetyFingerprint.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.4f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "AES-256-GCM • ${pairingState.safetyFingerprint}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }
                }
            }
        }

        PinPairingPhase.TIMEOUT,
        PinPairingPhase.ERROR -> {
            val isTimeout = pairingState.phase == PinPairingPhase.TIMEOUT
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = if (isTimeout) Icons.Rounded.HourglassEmpty else Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(32.dp)
                    )
                    Text(
                        text = if (isTimeout) "Pairing Timed Out" else "Pairing Error",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = pairingState.errorMessage ?: "Unable to establish P2P tunnel.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Button(
                        onClick = onRetry,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.testTag("pin_retry_button")
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.size(8.dp))
                        Text("Retry")
                    }
                }
            }
        }

        PinPairingPhase.IDLE -> Unit
    }
}

@Composable
private fun WorkspaceContextPill(settings: SignalingSettings) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Key,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = "Workspace: ${settings.topicSecret}  •  ${settings.ntfyServerUrl.removePrefix("https://").removePrefix("http://")}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
