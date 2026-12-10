// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.feature.album

import com.xsh.lunaalbum.core.device.AppPhase
import com.xsh.lunaalbum.core.device.CameraGateway
import com.xsh.lunaalbum.core.device.CameraNotice
import com.xsh.lunaalbum.core.device.ControlState
import com.xsh.lunaalbum.core.device.FailureKeys
import com.xsh.lunaalbum.core.device.ProvisionSteps
import com.xsh.lunaalbum.core.media.CameraFile
import com.xsh.lunaalbum.core.media.DownloadStatus
import com.xsh.lunaalbum.core.media.ListState
import com.xsh.lunaalbum.core.media.MediaCatalogState
import com.xsh.lunaalbum.core.media.MediaKind
import com.xsh.lunaalbum.core.media.MediaMediator
import com.xsh.lunaalbum.core.media.MediaNotice
import com.xsh.lunaalbum.core.media.TransfersState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AlbumDisconnectTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun disconnectClearsPreviewAndCatalogAndTimeoutReturnsToConnectScreen() = runTest(testDispatcher) {
        val gateway = FakeGateway()
        val media = FakeMediaMediator()
        val vm = AlbumViewModel(gateway, media)
        val collector = backgroundScope.launch { vm.uiState.collect {} }

        gateway.emitConnected()
        advanceUntilIdle()
        assertEquals(AlbumView.Connected, vm.uiState.value.view)
        assertEquals(2, vm.uiState.value.catalog.files.size)

        vm.onTileTap("VID_001.mp4")
        advanceUntilIdle()
        assertEquals(0, vm.uiState.value.previewIndex)

        gateway.emitReconnecting(attempt = 1, max = 30)
        advanceUntilIdle()
        val offline = vm.uiState.value
        assertEquals(AlbumView.Offline, offline.view)
        assertNull(offline.previewIndex)
        assertFalse(offline.selectMode)
        assertTrue(offline.catalog.files.isEmpty())
        assertEquals(1, offline.control.reconnectAttempt)
        assertEquals(30, offline.control.reconnectMax)

        gateway.emitReconnectTimeout()
        advanceUntilIdle()
        val timedOut = vm.uiState.value
        assertEquals(AlbumView.Disconnected, timedOut.view)
        assertEquals(FailureKeys.RECONNECT_TIMEOUT, timedOut.connect.steps.errorKey)
        assertFalse(timedOut.control.offline)
        assertTrue(timedOut.catalog.files.isEmpty())

        collector.cancel()
    }

    @Test
    fun reconnectSuccessReloadsCatalog() = runTest(testDispatcher) {
        val gateway = FakeGateway()
        val media = FakeMediaMediator()
        val vm = AlbumViewModel(gateway, media)
        val collector = backgroundScope.launch { vm.uiState.collect {} }

        gateway.emitConnected()
        advanceUntilIdle()
        gateway.emitReconnecting(attempt = 2, max = 30)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.catalog.files.isEmpty())

        gateway.emitConnected()
        advanceUntilIdle()
        assertEquals(AlbumView.Connected, vm.uiState.value.view)
        assertEquals(2, vm.uiState.value.catalog.files.size)
        assertEquals(2, media.refreshCount)

        collector.cancel()
    }

    private class FakeGateway : CameraGateway {
        private val p = MutableStateFlow(AppPhase.Idle)
        private val s = MutableStateFlow(ProvisionSteps())
        private val c = MutableStateFlow(ControlState())
        private val n = MutableSharedFlow<CameraNotice>(extraBufferCapacity = 4)

        override val phase: StateFlow<AppPhase> = p.asStateFlow()
        override val steps: StateFlow<ProvisionSteps> = s.asStateFlow()
        override val control: StateFlow<ControlState> = c.asStateFlow()
        override val notices: SharedFlow<CameraNotice> = n

        fun emitConnected() {
            c.value = ControlState(firmware = "v1.2.7", offline = false, reconnectAttempt = 0, reconnectMax = 0)
            p.value = AppPhase.Connected
        }

        fun emitReconnecting(attempt: Int, max: Int) {
            c.value = c.value.copy(offline = true, reconnectAttempt = attempt, reconnectMax = max)
            p.value = AppPhase.Reconnecting
        }

        fun emitReconnectTimeout() {
            c.value = ControlState()
            s.value = ProvisionSteps(connecting = false, errorKey = FailureKeys.RECONNECT_TIMEOUT)
            p.value = AppPhase.Failed
        }

        override fun connect() = Unit
        override fun reconnect() = Unit
        override suspend fun fileList(): Result<List<CameraFile>> = Result.success(emptyList())
        override suspend fun fileThumbnail(uri: String): Result<ByteArray> =
            Result.failure(UnsupportedOperationException())
        override fun shutdown() = Unit
    }

    private class FakeMediaMediator : MediaMediator {
        private val cat = MutableStateFlow(MediaCatalogState(state = ListState.EMPTY))
        private val tr = MutableStateFlow(TransfersState())
        private val nt = MutableSharedFlow<MediaNotice>(extraBufferCapacity = 4)

        var refreshCount = 0

        override val catalog: StateFlow<MediaCatalogState> = cat.asStateFlow()
        override val transfers: StateFlow<TransfersState> = tr.asStateFlow()
        override val notices: SharedFlow<MediaNotice> = nt

        override fun refresh() {
            refreshCount += 1
            cat.value = MediaCatalogState(
                state = ListState.OK,
                files = listOf(
                    CameraFile(
                        id = "VID_001.mp4",
                        kind = MediaKind.VIDEO,
                        uri = "/storage_internal/DCIM/Camera01/VID_001.mp4",
                        day = "12-10",
                        caption = "12-10 · 1K",
                        duration = "0:10",
                        sizeBytes = 1000L,
                        status = DownloadStatus.Undownloaded,
                    ),
                    CameraFile(
                        id = "IMG_002.jpg",
                        kind = MediaKind.PHOTO,
                        uri = "/storage_internal/DCIM/Camera01/IMG_002.jpg",
                        day = "12-10",
                        caption = "12-10 · 500B",
                        duration = "",
                        sizeBytes = 500L,
                        status = DownloadStatus.Undownloaded,
                    ),
                ),
            )
        }

        override fun clear() {
            cat.value = MediaCatalogState(state = ListState.EMPTY, files = emptyList())
        }

        override fun setLocation(sd: Boolean) = Unit
        override fun enqueueDownloads(files: List<CameraFile>, preferRaw: Boolean) = Unit
        override fun deleteFiles(files: List<CameraFile>) = Unit
    }
}
