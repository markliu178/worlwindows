package worlwindow.app.ui.screens.dictionary

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import worlwindow.app.WorlWindowApplication
import worlwindow.app.data.local.entity.EntryEntity
import worlwindow.app.data.model.ParseStatus
import worlwindow.app.parser.ImportResult

class DictionaryViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as WorlWindowApplication).container
    private val repository = container.dictionaryRepository

    val dictionaries = repository.observeDictionaries()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing.asStateFlow()

    private val _progress = MutableStateFlow<Map<String, Int>>(emptyMap())
    val progress: StateFlow<Map<String, Int>> = _progress.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _expandedEntries = MutableStateFlow<Set<String>>(emptySet())
    val expandedEntries: StateFlow<Set<String>> = _expandedEntries.asStateFlow()

    private val _entries = MutableStateFlow<Map<String, List<EntryEntity>>>(emptyMap())
    val entries: StateFlow<Map<String, List<EntryEntity>>> = _entries.asStateFlow()

    fun import(mdxUri: Uri, mddUris: List<Uri>) {
        if (_importing.value) return
        viewModelScope.launch {
            _importing.value = true
            _message.value = null
            try {
                when (val result = container.dictionaryImporter.import(mdxUri, mddUris) { update ->
                    _progress.value = _progress.value + (update.dictionaryId to update.percent)
                    clearEntryPreview(update.dictionaryId)
                }) {
                    is ImportResult.Success -> {
                        clearEntryPreview(result.dictionaryId)
                        _message.value = "导入完成，共 ${result.entryCount} 条词条"
                    }
                    is ImportResult.Failure -> {
                        result.dictionaryId?.let(::clearEntryPreview)
                        _message.value = result.message
                    }
                }
            } finally {
                _importing.value = false
                _progress.value = emptyMap()
            }
        }
    }

    fun move(id: String, moveUp: Boolean) {
        if (_importing.value) return
        viewModelScope.launch {
            repository.move(id, moveUp, System.currentTimeMillis())
        }
    }

    fun delete(id: String) {
        if (_importing.value) return
        viewModelScope.launch {
            val deleted = repository.deleteById(id) ?: return@launch
            _expandedEntries.value = _expandedEntries.value - id
            _entries.value = _entries.value - id
            val remaining = repository.getAll()
            val referencedUris = remaining.flatMap { dictionary ->
                listOf(dictionary.mdxUri) + dictionary.mddUris.lines().filter { it.isNotBlank() }
            }.toSet()
            (listOf(deleted.mdxUri) + deleted.mddUris.lines().filter { it.isNotBlank() })
                .filterNot { it in referencedUris }
                .forEach { uri -> container.storageAccess.releasePersistedPermission(Uri.parse(uri)) }
            _message.value = "已删除词典，单词学习进度已保留"
        }
    }

    fun toggleEntries(id: String, status: ParseStatus) {
        if (id in _expandedEntries.value) {
            _expandedEntries.value = _expandedEntries.value - id
            return
        }
        if (status != ParseStatus.READY) return
        _expandedEntries.value = _expandedEntries.value + id
        if (_entries.value.containsKey(id)) return
        viewModelScope.launch {
            runCatching { repository.getEntries(id) }
                .onSuccess { result -> _entries.value = _entries.value + (id to result) }
                .onFailure { _message.value = "解析失败" }
        }
    }

    fun showStoragePermissionError() {
        _message.value = "需要存储权限才能导入词典"
    }

    private fun clearEntryPreview(id: String) {
        _expandedEntries.value = _expandedEntries.value - id
        _entries.value = _entries.value - id
    }

    fun consumeMessage() {
        _message.value = null
    }
}
