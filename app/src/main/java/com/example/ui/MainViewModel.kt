package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.MediaRepository
import com.example.service.P2pSessionController
import com.example.service.TransferForegroundService
import com.example.transfer.MediaCategory
import com.example.transfer.ShareableItem
import com.example.transfer.TransferItem
import com.example.webrtc.WebRtcConnectionState
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AppScreen {
    HOME,
    HOST_QR,
    HOST_SCAN_ANSWER,
    JOIN_SCAN_OFFER,
    JOIN_QR,
    CONNECTED_SHARE
}

data class MediaLibraryState(
    val images: List<ShareableItem> = emptyList(),
    val videos: List<ShareableItem> = emptyList(),
    val apks: List<ShareableItem> = emptyList(),
    val docs: List<ShareableItem> = emptyList(),
    val audio: List<ShareableItem> = emptyList(),
    val isLoading: Boolean = false
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val mediaRepository = MediaRepository(appContext)

    val connectionState: StateFlow<WebRtcConnectionState>
    val transfers: StateFlow<List<TransferItem>>

    private val _currentScreen = MutableStateFlow(AppScreen.HOME)
    val currentScreen: StateFlow<AppScreen> = _currentScreen.asStateFlow()

    private val _mediaState = MutableStateFlow(MediaLibraryState())
    val mediaState: StateFlow<MediaLibraryState> = _mediaState.asStateFlow()

    private val _selectedItems = MutableStateFlow<Map<String, ShareableItem>>(emptyMap())
    val selectedItems: StateFlow<Map<String, ShareableItem>> = _selectedItems.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _showTransfersSheet = MutableStateFlow(false)
    val showTransfersSheet: StateFlow<Boolean> = _showTransfersSheet.asStateFlow()

    init {
        P2pSessionController.init(appContext)
        connectionState = P2pSessionController.webRtcManager.connectionState
        transfers = P2pSessionController.fileTransferManager.transfers
        observeConnectionForAutoNavigation()
    }

    private fun observeConnectionForAutoNavigation() {
        viewModelScope.launch {
            connectionState.collect { state ->
                if (state is WebRtcConnectionState.Connected && _currentScreen.value != AppScreen.CONNECTED_SHARE) {
                    _currentScreen.value = AppScreen.CONNECTED_SHARE
                    refreshAllMedia()
                }
            }
        }
    }

    fun startHostSession() {
        TransferForegroundService.start(appContext)
        _currentScreen.value = AppScreen.HOST_QR
        viewModelScope.launch {
            val result = P2pSessionController.webRtcManager.createSessionOffer()
            result.onFailure { err ->
                showSnackbar(err.message ?: "Failed to create P2P session")
            }
        }
    }

    fun openJoinScanner() {
        _currentScreen.value = AppScreen.JOIN_SCAN_OFFER
    }

    fun openHostAnswerScanner() {
        _currentScreen.value = AppScreen.HOST_SCAN_ANSWER
    }

    fun onOfferCodeCaptured(rawCode: String) {
        TransferForegroundService.start(appContext)
        _currentScreen.value = AppScreen.JOIN_QR
        viewModelScope.launch {
            val result = P2pSessionController.webRtcManager.joinSessionWithOffer(rawCode)
            result.onFailure { err ->
                showSnackbar(err.message ?: "Invalid Offer QR code")
                _currentScreen.value = AppScreen.JOIN_SCAN_OFFER
            }
        }
    }

    fun onAnswerCodeCaptured(rawCode: String) {
        _currentScreen.value = AppScreen.HOST_QR
        viewModelScope.launch {
            val result = P2pSessionController.webRtcManager.applyPeerAnswer(rawCode)
            result.onFailure { err ->
                showSnackbar(err.message ?: "Invalid Answer QR code")
            }
        }
    }

    fun navigateBack() {
        when (_currentScreen.value) {
            AppScreen.HOST_SCAN_ANSWER -> _currentScreen.value = AppScreen.HOST_QR
            AppScreen.HOST_QR,
            AppScreen.JOIN_SCAN_OFFER,
            AppScreen.JOIN_QR -> {
                P2pSessionController.endSession(appContext)
                _currentScreen.value = AppScreen.HOME
            }
            AppScreen.CONNECTED_SHARE -> {
                disconnectSession()
            }
            AppScreen.HOME -> Unit
        }
    }

    fun disconnectSession() {
        P2pSessionController.endSession(appContext)
        _selectedItems.value = emptyMap()
        _showTransfersSheet.value = false
        _currentScreen.value = AppScreen.HOME
        showSnackbar("P2P session disconnected")
    }

    fun refreshAllMedia() {
        viewModelScope.launch {
            _mediaState.update { it.copy(isLoading = true) }
            val imagesDef = async { mediaRepository.loadImages() }
            val videosDef = async { mediaRepository.loadVideos() }
            val apksDef = async { mediaRepository.loadApksAndInstalledApps() }
            val docsDef = async { mediaRepository.loadDocuments() }
            val audioDef = async { mediaRepository.loadAudio() }

            val images = imagesDef.await()
            val videos = videosDef.await()
            val apks = apksDef.await()
            val docs = docsDef.await()
            val audio = audioDef.await()

            _mediaState.update { prev ->
                // Preserve any previously SAF-picked docs/items not indexed in MediaStore
                val existingSafDocs = prev.docs.filter { it.id.startsWith("saf_") }
                val mergedDocs = (existingSafDocs + docs).distinctBy { it.id }
                val existingSafImgs = prev.images.filter { it.id.startsWith("saf_") }
                val mergedImgs = (existingSafImgs + images).distinctBy { it.id }
                val existingSafVids = prev.videos.filter { it.id.startsWith("saf_") }
                val mergedVids = (existingSafVids + videos).distinctBy { it.id }
                val existingSafAudio = prev.audio.filter { it.id.startsWith("saf_") }
                val mergedAudio = (existingSafAudio + audio).distinctBy { it.id }

                MediaLibraryState(
                    images = mergedImgs,
                    videos = mergedVids,
                    apks = apks,
                    docs = mergedDocs,
                    audio = mergedAudio,
                    isLoading = false
                )
            }
        }
    }

    fun onSystemFilesPicked(uris: List<Uri>, fallbackCategory: MediaCategory) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val resolved = mediaRepository.resolvePickedUris(uris, fallbackCategory)
            if (resolved.isEmpty()) return@launch

            _mediaState.update { state ->
                val newImages = (resolved.filter { it.category == MediaCategory.IMAGES } + state.images).distinctBy { it.id }
                val newVideos = (resolved.filter { it.category == MediaCategory.VIDEOS } + state.videos).distinctBy { it.id }
                val newApks = (resolved.filter { it.category == MediaCategory.APKS } + state.apks).distinctBy { it.id }
                val newDocs = (resolved.filter { it.category == MediaCategory.DOCS } + state.docs).distinctBy { it.id }
                val newAudio = (resolved.filter { it.category == MediaCategory.AUDIO } + state.audio).distinctBy { it.id }
                state.copy(
                    images = newImages,
                    videos = newVideos,
                    apks = newApks,
                    docs = newDocs,
                    audio = newAudio
                )
            }

            // Automatically select picked files so user can tap Send immediately
            _selectedItems.update { current ->
                val mutable = current.toMutableMap()
                resolved.forEach { mutable[it.id] = it }
                mutable
            }
            showSnackbar("Added ${resolved.size} file(s) to send queue")
        }
    }

    fun toggleItemSelection(item: ShareableItem) {
        _selectedItems.update { current ->
            val mutable = current.toMutableMap()
            if (mutable.containsKey(item.id)) {
                mutable.remove(item.id)
            } else {
                mutable[item.id] = item
            }
            mutable
        }
    }

    fun clearSelection() {
        _selectedItems.value = emptyMap()
    }

    fun sendSelectedFiles() {
        val items = _selectedItems.value.values.toList()
        if (items.isEmpty()) return
        P2pSessionController.fileTransferManager.enqueueFilesToSend(items)
        _selectedItems.value = emptyMap()
        _showTransfersSheet.value = true
        showSnackbar("Encrypting & sending ${items.size} file(s)...")
    }

    fun setTransfersSheetVisible(visible: Boolean) {
        _showTransfersSheet.value = visible
    }

    fun clearCompletedTransfers() {
        P2pSessionController.fileTransferManager.clearCompletedTransfers()
    }

    fun showSnackbar(message: String) {
        _snackbarMessage.value = message
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }
}
