package app.m0.ui.preview

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.m0.core.domain.model.PreviewDocument
import app.m0.core.domain.repository.DocumentPreviewRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface PreviewDocumentState {
    data object Loading : PreviewDocumentState
    data class Ready(val document: PreviewDocument) : PreviewDocumentState
    data object Missing : PreviewDocumentState
}

class PreviewViewModel(
    private val repository: DocumentPreviewRepository
) : ViewModel() {

    private val _state = MutableStateFlow<PreviewDocumentState>(PreviewDocumentState.Loading)
    val state: StateFlow<PreviewDocumentState> = _state.asStateFlow()

    private var loadedDocumentId: String? = null
    private var loadJob: Job? = null

    fun load(documentId: String) {
        if (loadedDocumentId == documentId) return
        loadedDocumentId = documentId
        _state.value = PreviewDocumentState.Loading
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val state = repository.getDocument(documentId)
                ?.let(PreviewDocumentState::Ready)
                ?: PreviewDocumentState.Missing
            if (loadedDocumentId == documentId) {
                _state.value = state
            }
        }
    }
}
