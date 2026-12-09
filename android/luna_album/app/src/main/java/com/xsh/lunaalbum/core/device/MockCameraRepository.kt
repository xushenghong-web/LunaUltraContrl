// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.device
import com.xsh.lunaalbum.core.media.CameraFile
import com.xsh.lunaalbum.core.media.specFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * UI-SPEC oracle twin: reproduces the prototype's connect script exactly
 * (same delays, same values) so interaction TCs generated from the design
 * draft run unchanged against the app in mock mode
 * (`am start --ez aad_mock true`, debug builds only). No hardware involved.
 * Media listing (m_load_list) joins in Stage 2 with the catalog layer.
 */
class MockCameraRepository(
    private val scope: CoroutineScope,
) : CameraGateway {

    private val mutablePhase = MutableStateFlow(AppPhase.Idle)
    override val phase: StateFlow<AppPhase> = mutablePhase.asStateFlow()

    private val mutableSteps = MutableStateFlow(
        // UI-SPEC states.P1: s1 active, others pending
        ProvisionSteps(
            s1 = StepState.Active, s2 = StepState.Pending, s3 = StepState.Pending,
            s4 = StepState.Pending, s5 = StepState.Pending,
        ),
    )
    override val steps: StateFlow<ProvisionSteps> = mutableSteps.asStateFlow()

    private val mutableControl = MutableStateFlow(
        // UI-SPEC states.P1 defaults
        ControlState(firmware = "fw v1.1.22", offline = false),
    )
    override val control: StateFlow<ControlState> = mutableControl.asStateFlow()

    private val mutableNotices = MutableSharedFlow<CameraNotice>(extraBufferCapacity = 16)
    override val notices: SharedFlow<CameraNotice> = mutableNotices

    /** mock.m_scan → m_keyx → m_confirm → m_wifi → m_tcp, same delays. */
    override fun connect() {
        if (mutablePhase.value == AppPhase.Provisioning) return
        mutablePhase.value = AppPhase.Provisioning
        mutableSteps.value = mutableSteps.value.copy(connecting = true, errorKey = null)
        scope.launch { runScriptedConnect() }
    }

    private suspend fun runScriptedConnect() {
        val steps = mutableSteps
        steps.value = steps.value.copy(s1 = StepState.Active)
        delay(M_SCAN_MS)
        steps.value = steps.value.copy(s1 = StepState.Done, s2 = StepState.Active)
        delay(M_KEYX_MS)
        steps.value = steps.value.copy(s2 = StepState.Done, s3 = StepState.Active)
        delay(M_CONFIRM_MS)
        steps.value = steps.value.copy(s3 = StepState.Done, s4 = StepState.Active)
        delay(M_WIFI_MS)
        steps.value = steps.value.copy(s4 = StepState.Done, s5 = StepState.Active)
        delay(M_TCP_MS)
        steps.value = steps.value.copy(s5 = StepState.Done, connecting = false)
        mutablePhase.value = AppPhase.Connected
    }

    /** m_reconnect: offline → connected after 1200 ms, same as the prototype. */
    override fun reconnect() {
        if (!mutableControl.value.offline) return
        scope.launch {
            delay(M_RECONNECT_MS)
            mutableControl.value = mutableControl.value.copy(offline = false)
            mutablePhase.value = AppPhase.Connected
            mutableNotices.tryEmit(CameraNotice.Reconnected)
        }
    }

    /** Mock twin: the UI-SPEC catalog is served instantly (state timing lives in MockMediaMediator). */
    override suspend fun fileList(): Result<List<CameraFile>> = Result.success(specFiles())

    override suspend fun fileThumbnail(uri: String): Result<ByteArray> =
        Result.failure(UnsupportedOperationException("mock thumbnails are synthesized locally"))

    override fun shutdown() = Unit

    private companion object {
        /** UI-SPEC mock table delays (m_scan..m_tcp, m_reconnect). */
        const val M_SCAN_MS = 900L
        const val M_KEYX_MS = 800L
        const val M_CONFIRM_MS = 1_300L
        const val M_WIFI_MS = 900L
        const val M_TCP_MS = 900L
        const val M_RECONNECT_MS = 1_200L
    }
}
