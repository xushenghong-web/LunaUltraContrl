// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.feature.settings
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xsh.lunaalbum.core.di.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/** P2 设置 Tab UI state: persisted download path preset + strategy default. */
data class SettingsUiState(
    val downloadPath: String = SettingsStore.PATH_DCIM,
    val strategy: String = SettingsStore.STRATEGY_RAW,
)

class SettingsViewModel(private val store: SettingsStore) : ViewModel() {

    private val mutable = MutableStateFlow(
        SettingsUiState(downloadPath = store.downloadPath, strategy = store.downloadStrategy),
    )

    val uiState: StateFlow<SettingsUiState> =
        mutable.stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIBE_STOP_MS), mutable.value)

    /** FR-017: persists the path preset; only future downloads move. */
    fun onPickPath(path: String) {
        store.downloadPath = path
        mutable.update { it.copy(downloadPath = path) }
    }

    /** FR-009 default strategy switch; the album tab chip reads it on next start. */
    fun onPickStrategy(strategy: String) {
        store.downloadStrategy = strategy
        mutable.update { it.copy(strategy = strategy) }
    }

    private companion object {
        const val SUBSCRIBE_STOP_MS = 5_000L
    }
}
