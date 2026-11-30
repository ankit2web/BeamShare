package com.example

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.transfer.TransferDirection
import com.example.transfer.TransferItem
import com.example.transfer.TransferStatus
import com.example.ui.MediaLibraryState
import com.example.ui.screens.FileSharingScreen
import com.example.ui.theme.BeamDropTheme
import com.example.webrtc.PeerRole
import com.example.webrtc.WebRtcConnectionState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FileSharingUiCrashTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun activeTransferCompletingDoesNotCrashExitAnimation() {
        var transfers by mutableStateOf(
            listOf(
                TransferItem(
                    fileId = "file-1",
                    fileName = "holiday_video.mp4",
                    mimeType = "video/mp4",
                    totalBytes = 10_000_000L,
                    transferredBytes = 5_000_000L,
                    direction = TransferDirection.SENDING,
                    status = TransferStatus.IN_PROGRESS,
                    speedBytesPerSec = 4_500_000L
                )
            )
        )

        composeRule.setContent {
            BeamDropTheme {
                FileSharingScreen(
                    connectionState = WebRtcConnectionState.Connected(PeerRole.HOST, "ABCD-1234"),
                    mediaState = MediaLibraryState(),
                    selectedItems = emptyMap(),
                    transfers = transfers,
                    showTransfersSheet = false,
                    onToggleItem = {},
                    onClearSelection = {},
                    onSendSelected = {},
                    onRefreshMedia = {},
                    onSystemFilesPicked = { _, _ -> },
                    onSetTransfersSheetVisible = {},
                    onClearCompletedTransfers = {},
                    onDisconnect = {}
                )
            }
        }

        composeRule.waitForIdle()

        // Transition IN_PROGRESS -> COMPLETED so activeTransfers becomes empty while
        // AnimatedVisibility runs its exit animation. Must NOT throw NoSuchElementException!
        composeRule.runOnIdle {
            transfers = listOf(
                transfers.first().copy(
                    transferredBytes = 10_000_000L,
                    status = TransferStatus.COMPLETED
                )
            )
        }

        // Advance Compose animation clock through exit animation frames
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
    }

    @Test
    fun rapidMultiFileStatusTransitionsInTransfersSheetDoNotCrash() {
        var transfers by mutableStateOf(
            listOf(
                TransferItem(
                    fileId = "f1",
                    fileName = "a.jpg",
                    mimeType = "image/jpeg",
                    totalBytes = 1024L,
                    transferredBytes = 512L,
                    direction = TransferDirection.SENDING,
                    status = TransferStatus.IN_PROGRESS
                ),
                TransferItem(
                    fileId = "f2",
                    fileName = "b.jpg",
                    mimeType = "image/jpeg",
                    totalBytes = 2048L,
                    transferredBytes = 0L,
                    direction = TransferDirection.SENDING,
                    status = TransferStatus.QUEUED
                )
            )
        )

        composeRule.setContent {
            BeamDropTheme {
                FileSharingScreen(
                    connectionState = WebRtcConnectionState.Connected(PeerRole.JOINER, "9988-7766"),
                    mediaState = MediaLibraryState(),
                    selectedItems = emptyMap(),
                    transfers = transfers,
                    showTransfersSheet = true,
                    onToggleItem = {},
                    onClearSelection = {},
                    onSendSelected = {},
                    onRefreshMedia = {},
                    onSystemFilesPicked = { _, _ -> },
                    onSetTransfersSheetVisible = {},
                    onClearCompletedTransfers = {},
                    onDisconnect = {}
                )
            }
        }

        composeRule.waitForIdle()

        // Gap between file 1 completing and file 2 starting
        composeRule.runOnIdle {
            transfers = listOf(
                transfers[0].copy(transferredBytes = 1024L, status = TransferStatus.COMPLETED),
                transfers[1].copy(status = TransferStatus.QUEUED)
            )
        }
        composeRule.mainClock.advanceTimeBy(100L)

        // File 2 starts and fails mid-way
        composeRule.runOnIdle {
            transfers = listOf(
                transfers[0],
                transfers[1].copy(transferredBytes = 1000L, status = TransferStatus.IN_PROGRESS)
            )
        }
        composeRule.mainClock.advanceTimeBy(100L)

        composeRule.runOnIdle {
            transfers = listOf(
                transfers[0],
                transfers[1].copy(status = TransferStatus.FAILED, errorMessage = "Connection dropped")
            )
        }
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
    }
}
