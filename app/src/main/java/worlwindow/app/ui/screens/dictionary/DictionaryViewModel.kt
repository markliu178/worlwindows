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
import worlwindow.app.parser.mdd.MddPairing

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

    /** 已设置的词典文件夹（SAF 树 URI）；null 表示尚未设置。 */
    private val _folderUri = MutableStateFlow<String?>(null)
    val folderUri: StateFlow<String?> = _folderUri.asStateFlow()

    /** 全局英式发音库 MDD URI（需求 十.5；第 9 层发音回退使用）。 */
    private val _globalBritishUri = MutableStateFlow<String?>(null)
    val globalBritishUri: StateFlow<String?> = _globalBritishUri.asStateFlow()

    /** 全局美式发音库 MDD URI（需求 十.5；第 9 层发音回退使用）。 */
    private val _globalAmericanUri = MutableStateFlow<String?>(null)
    val globalAmericanUri: StateFlow<String?> = _globalAmericanUri.asStateFlow()

    init {
        viewModelScope.launch {
            val settings = container.settingsRepository.load()
            val folder = settings.dictionaryFolderUri
            _folderUri.value = folder
            _globalBritishUri.value = settings.globalBritishAudioLibraryUri
            _globalAmericanUri.value = settings.globalAmericanAudioLibraryUri
            // 启动时自动扫描词典文件夹，导入新增的词典（需求：文件夹内所有词典自动可用）。
            folder?.let { scanFolder(Uri.parse(it), userInitiated = false) }
        }
    }

    /**
     * 选择并设置词典文件夹（需求变更：文件夹式导入）。
     * 持久化文件夹 URI 后扫描并导入其中全部 MDX；
     * 已就绪的同名词典跳过，解析失败的自动重试。
     */
    fun setFolder(treeUri: Uri) {
        if (_importing.value) return
        viewModelScope.launch {
            _folderUri.value = treeUri.toString()
            container.settingsRepository.setDictionaryFolderUri(treeUri.toString())
            scanFolder(treeUri, userInitiated = true)
        }
    }

    /** 手动重新扫描已设置的词典文件夹。 */
    fun rescanFolder() {
        val folder = _folderUri.value ?: return
        scanFolder(Uri.parse(folder), userInitiated = true)
    }

    /** 设置全局英式发音库 MDD（需求 十.5）；传 null 清除。 */
    fun setGlobalBritishLibrary(uri: Uri?) {
        viewModelScope.launch {
            container.settingsRepository
                .setGlobalBritishAudioLibraryUri(uri?.toString())
            _globalBritishUri.value = uri?.toString()
        }
    }

    /** 设置全局美式发音库 MDD（需求 十.5）；传 null 清除。 */
    fun setGlobalAmericanLibrary(uri: Uri?) {
        viewModelScope.launch {
            container.settingsRepository
                .setGlobalAmericanAudioLibraryUri(uri?.toString())
            _globalAmericanUri.value = uri?.toString()
        }
    }

    /** 扫描文件夹：导入新词典、重试失败词典；已就绪词典跳过。 */
    private fun scanFolder(treeUri: Uri, userInitiated: Boolean) {
        if (_importing.value) return
        viewModelScope.launch {
            _importing.value = true
            _message.value = null
            try {
                val scanned = container.dictionaryFolderScanner.scan(treeUri)
                if (scanned.isEmpty()) {
                    _message.value = "文件夹内未找到 MDX 词典"
                    return@launch
                }
                val existing = repository.getAll().associateBy { it.name }
                val pending = scanned.filter { scannedDict ->
                    val current = existing[MddPairing.mdxBaseName(scannedDict.mdxName)]
                    current == null || current.parseStatus == ParseStatus.FAILED.name
                }
                if (pending.isEmpty()) {
                    _message.value = if (userInitiated) {
                        "文件夹内没有新词典，共 ${scanned.size} 本已就绪"
                    } else {
                        null
                    }
                    return@launch
                }
                var totalEntries = 0L
                var failedCount = 0
                pending.forEach { scannedDict ->
                    when (
                        val result = container.dictionaryImporter.import(
                            scannedDict.mdxUri,
                            scannedDict.mddUris,
                        ) { update ->
                            _progress.value = _progress.value +
                                (update.dictionaryId to update.percent)
                            clearEntryPreview(update.dictionaryId)
                        }
                    ) {
                        is ImportResult.Success -> {
                            totalEntries += result.entryCount
                            clearEntryPreview(result.dictionaryId)
                        }

                        is ImportResult.Failure -> {
                            failedCount += 1
                            result.dictionaryId?.let(::clearEntryPreview)
                        }
                    }
                }
                _message.value = when {
                    failedCount == 0 ->
                        "导入完成 ${pending.size} 本，共 $totalEntries 条词条"

                    else ->
                        "导入完成 ${pending.size - failedCount} 本，$failedCount 本解析失败"
                }
            } catch (error: Exception) {
                _message.value = "文件夹扫描失败，请重新选择词典文件夹"
            } finally {
                _importing.value = false
                _progress.value = emptyMap()
            }
        }
    }

    /** 保留单文件导入：一次选择一本 MDX 及其 MDD（旧导入方式）。 */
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
