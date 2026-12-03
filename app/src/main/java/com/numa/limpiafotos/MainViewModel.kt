package com.numa.limpiafotos

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface ScanState {
    data object Idle : ScanState
    data class Scanning(val progress: Float, val label: String) : ScanState
    data class Done(val result: ScanResult) : ScanState
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow<ScanState>(ScanState.Idle)
    val state: StateFlow<ScanState> = _state.asStateFlow()

    private val _selected = MutableStateFlow<Set<Long>>(emptySet())
    val selected: StateFlow<Set<Long>> = _selected.asStateFlow()

    /** false = papelera del sistema (30 días); true = borrado definitivo. */
    val deleteForever = MutableStateFlow(false)

    private var pending: Set<Long> = emptySet()
    private var job: Job? = null

    fun scan() {
        if (job?.isActive == true) return
        job = viewModelScope.launch {
            _selected.value = emptySet()
            try {
                val r = Scanner(getApplication<Application>().contentResolver).scan { p, label ->
                    _state.value = ScanState.Scanning(p, label)
                }
                _state.value = ScanState.Done(r)
                // Solo se preseleccionan los duplicados exactos (dejando la original)
                _selected.value = r.duplicates
                    .flatMap { g -> g.photos.filter { it.id != g.keeperId } }
                    .map { it.id }
                    .toSet()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = ScanState.Idle
            }
        }
    }

    fun toggle(id: Long) = _selected.update { if (id in it) it - id else it + id }

    fun select(ids: Collection<Long>, on: Boolean) =
        _selected.update { if (on) it + ids else it - ids.toSet() }

    fun prepareDelete(): List<Uri> {
        val r = (_state.value as? ScanState.Done)?.result ?: return emptyList()
        pending = _selected.value
        return pending.mapNotNull { r.byId[it]?.uri }
    }

    /** Llamar cuando el sistema confirma el borrado. Devuelve bytes liberados. */
    fun confirmDeleted(): Long {
        val s = _state.value as? ScanState.Done ?: return 0L
        val ids = pending
        val freed = ids.sumOf { s.result.byId[it]?.size ?: 0L }
        _state.value = ScanState.Done(s.result.without(ids))
        _selected.update { it - ids }
        pending = emptySet()
        return freed
    }

    fun cancelDelete() {
        pending = emptySet()
    }
}
