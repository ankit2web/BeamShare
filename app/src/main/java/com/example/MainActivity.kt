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
import androidx.compose.runtime.remember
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
import com.example.ui.screens.QrScannerScreen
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
    val mediaState by viewModel.mediaState.collectAsStateWithLifecycle()
    val selectedItems by viewModel.selectedItems.collectAsStateWithLifecycle()
    val transfers by viewModel.transfers.collectAsStateWithLifecycle()
    val showTransfersSheet by viewModel.showTransfersSheet.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()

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
                    onCreateSession = {
                        requestNotificationPermissionIfNeeded()
                        viewModel.startHostSession()
                    },
                    onJoinSession = {
                        requestNotificationPermissionIfNeeded()
                        viewModel.openJoinScanner()
                    }
                )

                AppScreen.HOST_QR -> HostOfferQrScreen(
                    connectionState = connectionState,
                    onBack = viewModel::navigateBack,
                    onRetryCreate = viewModel::startHostSession,
                    onScanAnswerQr = viewModel::openHostAnswerScanner,
                    onPasteAnswerCode = viewModel::onAnswerCodeCaptured,
                    onCopiedFeedback = { viewModel.showSnackbar(copiedMessage) }
                )

                AppScreen.HOST_SCAN_ANSWER -> QrScannerScreen(
                    title = "Scan Answer QR #2",
                    subtitle = "Point at Device B's screen to complete the encrypted P2P handshake",
                    pasteDialogTitle = "Paste Peer's Answer Code (#2)",
                    pasteDialogHint = "Paste the BD1:... answer code copied from Device B",
                    onCodeScanned = viewModel::onAnswerCodeCaptured,
                    onBack = viewModel::navigateBack
                )

                AppScreen.JOIN_SCAN_OFFER -> QrScannerScreen(
                    title = "Scan Offer QR #1",
                    subtitle = "Point at Device A's screen to read the Offer & ECDH public key",
                    pasteDialogTitle = "Paste Host's Offer Code (#1)",
                    pasteDialogHint = "Paste the BD1:... offer code copied from Device A",
                    onCodeScanned = viewModel::onOfferCodeCaptured,
                    onBack = viewModel::navigateBack
                )

                AppScreen.JOIN_QR -> JoinAnswerQrScreen(
                    connectionState = connectionState,
                    onBack = viewModel::navigateBack,
                    onRescanOffer = viewModel::openJoinScanner,
                    onCopiedFeedback = { viewModel.showSnackbar(copiedMessage) }
                )

                AppScreen.CONNECTED_SHARE -> FileSharingScreen(
                    connectionState = connectionState,
                    mediaState = mediaState,
                    selectedItems = selectedItems,
                    transfers = transfers,
                    showTransfersSheet = showTransfersSheet,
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
}
