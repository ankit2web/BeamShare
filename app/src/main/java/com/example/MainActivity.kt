package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.service.P2pSessionController
import com.example.ui.AppScreen
import com.example.ui.MainViewModel
import com.example.ui.screens.FileSharingScreen
import com.example.ui.screens.HomeConnectScreen
import com.example.ui.screens.HostOfferQrScreen
import com.example.ui.screens.JoinAnswerQrScreen
import com.example.ui.screens.OfflineQrChooserSheet
import com.example.ui.screens.PairingHelpDialog
import com.example.ui.screens.PinHostScreen
import com.example.ui.screens.PinJoinScreen
import com.example.ui.screens.QrScannerScreen
import com.example.ui.screens.SettingsModalSheet
import com.example.ui.theme.BeamDropTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        P2pSessionController.init(applicationContext)
        enableEdgeToEdge()
        setContent {
            BeamDropTheme {
                BeamDropApp()
            }
        }
    }
}

@Composable
fun BeamDropApp(
    viewModel: MainViewModel = viewModel()
) {
    val context = LocalContext.current
    val currentScreen by viewModel.currentScreen.collectAsStateWithLifecycle()
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val pinPairingState by viewModel.pinPairingState.collectAsStateWithLifecycle()
    val mediaState by viewModel.mediaState.collectAsStateWithLifecycle()
    val selectedItems by viewModel.selectedItems.collectAsStateWithLifecycle()
    val transfers by viewModel.transfers.collectAsStateWithLifecycle()
    val showTransfersSheet by viewModel.showTransfersSheet.collectAsStateWithLifecycle()
    val chatMessages by viewModel.chatMessages.collectAsStateWithLifecycle()
    val chatSkin by viewModel.chatSkin.collectAsStateWithLifecycle()
    val unreadChatCount by viewModel.unreadChatCount.collectAsStateWithLifecycle()
    val isPeerTyping by viewModel.isPeerTyping.collectAsStateWithLifecycle()
    val replyingToMessage by viewModel.replyingToMessage.collectAsStateWithLifecycle()
    val clearChatOnDisconnect by viewModel.clearChatOnDisconnect.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()

    var showSettingsSheet by remember { mutableStateOf(false) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var showOfflineQrChooser by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }
    val copiedMessage = stringResource(R.string.code_copied)

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* Foreground service runs regardless, notification shown if granted */ }

    fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeSnackbar()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = currentScreen,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "screenTransition",
            modifier = Modifier.fillMaxSize()
        ) { screen ->
            when (screen) {
                AppScreen.HOME -> HomeConnectScreen(
                    settings = settings,
                    onHostPinSession = {
                        requestNotificationPermissionIfNeeded()
                        viewModel.startPinHostSession()
                    },
                    onJoinPinSession = {
                        requestNotificationPermissionIfNeeded()
                        viewModel.openPinJoinScreen()
                    },
                    onOpenOfflineQrMode = { showOfflineQrChooser = true },
                    onOpenSettings = { showSettingsSheet = true },
                    onOpenHelp = { showHelpDialog = true }
                )

                AppScreen.PIN_HOST -> PinHostScreen(
                    pairingState = pinPairingState,
                    settings = settings,
                    onBack = viewModel::navigateBack,
                    onRegeneratePin = viewModel::startPinHostSession,
                    onPinCopied = { viewModel.showSnackbar("4-digit PIN copied to clipboard") }
                )

                AppScreen.PIN_JOIN -> PinJoinScreen(
                    pairingState = pinPairingState,
                    settings = settings,
                    onPrewarmJoin = viewModel::prewarmJoinSession,
                    onConnectPin = viewModel::connectWithPin,
                    onRetryReset = viewModel::resetPinJoinToIdle,
                    onBack = viewModel::navigateBack
                )

                AppScreen.HOST_QR -> HostOfferQrScreen(
                    connectionState = connectionState,
                    onBack = viewModel::navigateBack,
                    onRetryCreate = viewModel::startHostQrSession,
                    onScanAnswerQr = viewModel::openHostAnswerScanner,
                    onPasteAnswerCode = viewModel::onAnswerCodeCaptured,
                    onCopiedFeedback = { viewModel.showSnackbar(copiedMessage) }
                )

                AppScreen.HOST_SCAN_ANSWER -> QrScannerScreen(
                    title = "Scan Answer QR #2",
                    subtitle = "Point at Device B's screen to complete the encrypted P2P handshake",
                    pasteDialogTitle = "Paste Peer's Answer Code (#2)",
                    pasteDialogHint = "Paste the BD2:... answer code copied from Device B",
                    onCodeScanned = viewModel::onAnswerCodeCaptured,
                    onBack = viewModel::navigateBack
                )

                AppScreen.JOIN_SCAN_OFFER -> QrScannerScreen(
                    title = "Scan Offer QR #1",
                    subtitle = "Point at Device A's screen to read the Offer & ECDH public key",
                    pasteDialogTitle = "Paste Host's Offer Code (#1)",
                    pasteDialogHint = "Paste the BD2:... offer code copied from Device A",
                    onCodeScanned = viewModel::onOfferCodeCaptured,
                    onBack = viewModel::navigateBack
                )

                AppScreen.JOIN_QR -> JoinAnswerQrScreen(
                    connectionState = connectionState,
                    onBack = viewModel::navigateBack,
                    onRescanOffer = viewModel::openJoinQrScanner,
                    onCopiedFeedback = { viewModel.showSnackbar(copiedMessage) }
                )

                AppScreen.CONNECTED_SHARE -> FileSharingScreen(
                    connectionState = connectionState,
                    mediaState = mediaState,
                    selectedItems = selectedItems,
                    transfers = transfers,
                    showTransfersSheet = showTransfersSheet,
                    chatMessages = chatMessages,
                    chatSkin = chatSkin,
                    unreadChatCount = unreadChatCount,
                    isPeerTyping = isPeerTyping,
                    replyingToMessage = replyingToMessage,
                    clearChatOnDisconnect = clearChatOnDisconnect,
                    onSelectChatSkin = viewModel::setChatSkin,
                    onToggleClearChatOnDisconnect = viewModel::setClearChatOnDisconnect,
                    onClearChatNow = viewModel::clearChatHistory,
                    onChatTabVisibilityChanged = viewModel::setChatTabVisible,
                    onChatInputChanged = viewModel::onChatInputChanged,
                    onSendChatMessage = viewModel::sendChatMessage,
                    onSetReplyingToMessage = viewModel::setReplyingToMessage,
                    onChatAttachFiles = viewModel::sendChatAttachedFiles,
                    onToggleItem = viewModel::toggleItemSelection,
                    onClearSelection = viewModel::clearSelection,
                    onSendSelected = viewModel::sendSelectedFiles,
                    onRefreshMedia = viewModel::refreshAllMedia,
                    onSystemFilesPicked = viewModel::onSystemFilesPicked,
                    onSetTransfersSheetVisible = viewModel::setTransfersSheetVisible,
                    onClearCompletedTransfers = viewModel::clearCompletedTransfers,
                    onDisconnect = viewModel::disconnectSession
                )
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 84.dp)
        )
    }

    if (showSettingsSheet) {
        SettingsModalSheet(
            currentSettings = settings,
            onGenerateRandomSecret = viewModel::generateRandomTopicSecret,
            onSave = viewModel::saveSignalingSettings,
            onCopiedSecret = { viewModel.showSnackbar("Topic Secret copied to clipboard") },
            onDismiss = { showSettingsSheet = false }
        )
    }

    if (showHelpDialog) {
        PairingHelpDialog(onDismiss = { showHelpDialog = false })
    }

    if (showOfflineQrChooser) {
        OfflineQrChooserSheet(
            onHostQr = {
                requestNotificationPermissionIfNeeded()
                viewModel.startHostQrSession()
            },
            onJoinQr = {
                requestNotificationPermissionIfNeeded()
                viewModel.openJoinQrScanner()
            },
            onDismiss = { showOfflineQrChooser = false }
        )
    }
}
