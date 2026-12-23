package worlwindow.app.ui.screens.dictionary

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import worlwindow.app.R
import worlwindow.app.WorlWindowApplication
import worlwindow.app.audio.GlobalAudioDictionaryInfo
import worlwindow.app.backup.BackupFiles
import worlwindow.app.backup.MergeResult
import worlwindow.app.data.local.entity.EntryEntity
import worlwindow.app.data.model.DictionarySummary
import worlwindow.app.data.model.ParseStatus
import worlwindow.app.data.settings.Accent
import worlwindow.app.parser.ImportResult
import worlwindow.app.parser.mdd.MddPairing
import worlwindow.app.util.AppLog
import worlwindow.app.util.TimeUtils
import java.util.Locale

class DictionaryViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as WorlWindowApplication).container
    private val repository = container.dictionaryRepository
    private val audioRepository = container.audioRepository

    val dictionaries = repository.observeDictionaries()
        // 改名/增删词典：立即重算已打开弹窗的显示名（不重新扫描）。
        .onEach { list -> refreshAudioDialogNames(list) }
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

    /** 英式发音库的两个文件夹（下标 0 = 第一，1 = 第二；null 表示未设置）。 */
    private val _globalBritish = MutableStateFlow<List<String?>>(emptyList())
    val globalBritish: StateFlow<List<String?>> = _globalBritish.asStateFlow()

    /** 美式发音库的两个文件夹（下标 0 = 第一，1 = 第二；null 表示未设置）。 */
    private val _globalAmerican = MutableStateFlow<List<String?>>(emptyList())
    val globalAmerican: StateFlow<List<String?>> = _globalAmerican.asStateFlow()

    /** 发音库设置弹窗；null 表示未打开。 */
    private val _audioDialog = MutableStateFlow<GlobalAudioDialogState?>(null)
    val audioDialog: StateFlow<GlobalAudioDialogState?> = _audioDialog.asStateFlow()

    /**
     * 发音库扫描缓存：文件夹列表 → 原始词典信息（未改名）。
     * 只在文件夹变化时清空；改名只重算显示名，不重新扫描。
     */
    private val audioScanCache = mutableMapOf<List<String?>, List<GlobalAudioDictionaryInfo>>()

    /** 外观设置（第 12 层）：底色、图片背景、遮罩强度，与学习 Tab 指向同一份设置。 */
    val appearance = container.settingsRepository.observe()
        .map { it.appearance }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            worlwindow.app.data.settings.AppearanceSettings(),
        )

    init {
        viewModelScope.launch {
            val settings = container.settingsRepository.load()
            val folder = settings.dictionaryFolderUri
            _folderUri.value = folder
            _globalBritish.value = listOf(
                settings.globalBritishAudioLibraryUri,
                settings.globalBritishAudioLibraryUri2,
                settings.globalBritishAudioLibraryUri3,
            )
            _globalAmerican.value = listOf(
                settings.globalAmericanAudioLibraryUri,
                settings.globalAmericanAudioLibraryUri2,
                settings.globalAmericanAudioLibraryUri3,
            )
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

    /** 设置某个口音的第 [slot] 个发音库文件夹（0 = 第一，1 = 第二）；传 null 清除该库。 */
    fun setGlobalAudioLibrary(accent: Accent, slot: Int, uri: Uri?) {
        viewModelScope.launch {
            val current = librariesOf(accent)
            val updated = current.toMutableList().apply {
                while (size <= slot) add(null)
                this[slot] = uri?.toString()
            }.dropLastWhile { it == null }
            if (updated == current) return@launch
            saveLibraries(accent, updated)
            refreshAudioDialog(accent)
        }
    }

    /** 清空当前弹窗口音的全部发音库。 */
    fun clearGlobalAudioLibraries() {
        val accent = _audioDialog.value?.accent ?: return
        viewModelScope.launch {
            saveLibraries(accent, emptyList())
            refreshAudioDialog(accent)
        }
    }

    /** 清空英式、美式两个口音的全部发音库（标题栏清除按钮）。 */
    fun clearAllGlobalAudioLibraries() {
        viewModelScope.launch {
            Accent.entries.forEach { saveLibraries(it, emptyList()) }
        }
    }

    /** 打开某个口音的发音库设置弹窗；有扫描缓存时立即显示，不重复扫描。 */
    fun openGlobalAudioDialog(accent: Accent) {
        val libraries = librariesOf(accent)
        val cached = audioScanCache[libraries]
        if (cached != null) {
            _audioDialog.value = GlobalAudioDialogState(
                accent = accent,
                libraryUris = libraries,
                dictionaries = renamed(cached, dictionaries.value),
            )
            return
        }
        _audioDialog.value = GlobalAudioDialogState(
            accent = accent,
            libraryUris = libraries,
            loading = libraries.any { it != null },
        )
        if (libraries.none { it != null }) return
        viewModelScope.launch {
            val scanned = audioRepository.scanGlobalDictionaries(libraries.filterNotNull())
            if (scanned.isNotEmpty()) audioScanCache[libraries] = scanned
            val current = _audioDialog.value
                ?.takeIf { it.accent == accent && it.libraryUris == libraries }
                ?: return@launch
            _audioDialog.value = current.copy(
                dictionaries = renamed(scanned, dictionaries.value),
                loading = false,
            )
        }
    }

    fun closeGlobalAudioDialog() {
        _audioDialog.value = null
    }

    private fun librariesOf(accent: Accent): List<String?> = when (accent) {
        Accent.BRITISH -> _globalBritish.value
        Accent.AMERICAN -> _globalAmerican.value
    }

    private suspend fun saveLibraries(accent: Accent, libraries: List<String?>) {
        // 文件夹变了：扫描结果失效，下次打开重新扫描。
        audioScanCache.clear()
        when (accent) {
            Accent.BRITISH -> {
                _globalBritish.value = libraries
                container.settingsRepository.setGlobalBritishAudioLibraryUri(libraries.getOrNull(0))
                container.settingsRepository.setGlobalBritishAudioLibraryUri2(libraries.getOrNull(1))
                container.settingsRepository.setGlobalBritishAudioLibraryUri3(libraries.getOrNull(2))
            }
            Accent.AMERICAN -> {
                _globalAmerican.value = libraries
                container.settingsRepository.setGlobalAmericanAudioLibraryUri(libraries.getOrNull(0))
                container.settingsRepository.setGlobalAmericanAudioLibraryUri2(libraries.getOrNull(1))
                container.settingsRepository.setGlobalAmericanAudioLibraryUri3(libraries.getOrNull(2))
            }
        }
    }

    private fun refreshAudioDialog(accent: Accent) {
        if (_audioDialog.value?.accent == accent) openGlobalAudioDialog(accent)
    }

    /**
     * 词典改名/增删：用缓存的扫描结果立即重算弹窗显示名，不重新扫描、不闪。
     */
    private fun refreshAudioDialogNames(list: List<DictionarySummary>) {
        val dialog = _audioDialog.value ?: return
        val raw = audioScanCache[dialog.libraryUris] ?: return
        val updated = renamed(raw, list)
        if (updated != dialog.dictionaries) {
            _audioDialog.value = dialog.copy(dictionaries = updated)
        }
    }

    /** 词典显示名与“百家词典”一致：优先按 MDX URI 匹配，其次按原始文件名匹配。 */
    private fun renamed(
        infos: List<GlobalAudioDictionaryInfo>,
        dictionaries: List<DictionarySummary>,
    ): List<GlobalAudioDictionaryInfo> {
        if (dictionaries.isEmpty()) return infos
        val byMdxUri = dictionaries.associateBy { it.mdxUri }
        val bySourceName = dictionaries.groupBy { it.sourceName.lowercase(Locale.ROOT) }
        return infos.map { info ->
            val name = byMdxUri[info.key]?.name
                ?: bySourceName[info.name.lowercase(Locale.ROOT)]?.firstOrNull()?.name
                ?: return@map info
            info.copy(name = name)
        }
    }

    // ------------------------------------------------- 备份与合并导入（第 11 层）

    /** 备份导出目标（SAF 新建文件）与范围：null 表示全部进度。 */
    private var pendingExportDictionaryId: String? = null

    /** 发起备份：打开系统“新建文件”选择器；[dictionaryId] 为 null 时备份全部进度。 */
    fun prepareExport(dictionaryId: String?): String {
        pendingExportDictionaryId = dictionaryId
        val prefix = if (dictionaryId == null) "worlwindow-backup-all" else "worlwindow-backup-$dictionaryId"
        return BackupFiles.defaultFileName(prefix, TimeUtils.todayEpochDay())
    }

    /** 用户选定了保存位置：生成 HTML 并写入（需求 十三.1–十三.2）。 */
    fun exportBackup(target: Uri) {
        val dictionaryId = pendingExportDictionaryId
        pendingExportDictionaryId = null
        viewModelScope.launch {
            try {
                val export = container.backupManager.buildExportHtml(dictionaryId)
                val ok = BackupFiles.write(getApplication(), target, export.html)
                _message.value = if (ok) {
                    getApplication<Application>().getString(R.string.backup_export_done, export.wordCount)
                } else {
                    getApplication<Application>().getString(R.string.backup_export_failed)
                }
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                _message.value = getApplication<Application>().getString(R.string.backup_export_failed)
            }
        }
    }

    /** 用户取消了保存位置。 */
    fun cancelExport() {
        pendingExportDictionaryId = null
    }

    /** 导入备份：读取 SAF 文件并合并（不覆盖；失败不破坏现有数据，需求 十三.3、十六.19）。 */
    fun importBackup(source: Uri) {
        viewModelScope.launch {
            try {
                val html = BackupFiles.read(getApplication(), source)
                when (val result = container.backupManager.importHtml(html)) {
                    is MergeResult.Success -> _message.value = getApplication<Application>().getString(
                        R.string.backup_import_done,
                        result.mergedWords,
                        result.addedWords,
                        result.mergedSessions,
                    )
                    is MergeResult.Failure -> _message.value = result.message
                }
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                _message.value = error.message ?: "导入失败，现有学习进度未被修改"
            }
        }
    }

    // ------------------------------------------------------------- 外观（第 12 层）

    /** 软件底色；null 恢复默认配色。 */
    fun setAppearanceBaseColor(dark: Boolean, argb: Int?) {
        viewModelScope.launch {
            if (dark) container.settingsRepository.setAppearanceBaseColorDark(argb)
            else container.settingsRepository.setAppearanceBaseColorLight(argb)
        }
    }

    /** 图片背景（SAF 持久化 URI）。 */
    fun setAppearanceBackgroundImage(uri: Uri?) {
        if (uri == null) return
        viewModelScope.launch {
            container.settingsRepository.setAppearanceBackgroundImageUri(uri.toString())
        }
    }

    /** 清除图片背景并释放持久化权限。 */
    fun clearAppearanceBackgroundImage() {
        viewModelScope.launch {
            val current = container.settingsRepository.load().appearance.backgroundImageUri
            container.settingsRepository.setAppearanceBackgroundImageUri(null)
            current?.let { uri ->
                runCatching { container.storageAccess.releasePersistedPermission(Uri.parse(uri)) }
            }
        }
    }

    /** 可读性遮罩强度（0–90）。 */
    fun setAppearanceMaskOpacity(percent: Int) {
        viewModelScope.launch { container.settingsRepository.setAppearanceMaskOpacity(percent) }
    }

    // ------------------------------------------------------------- 清除学习进度

    /**
     * 清除全部学习进度（两次确认后调用）：单词进度、每日记录、会话缓存与筛选统计。
     * 词典本身与学习设置不受影响。
     */
    fun clearStudyProgress() {
        viewModelScope.launch {
            try {
                // 两份数据库数据在同一事务里清除：要么都清，要么都不动。
                container.progressRepository.withTransaction {
                    container.progressRepository.clearAll()
                    container.sessionRepository.clearAll()
                }
                container.studySessionCache.clear()
                container.filterStatsCache.clear()
                worlwindow.app.util.AppLog.i("CLEAR", "用户清除了全部学习进度")
                _message.value = "已清除全部学习进度"
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                _message.value = "清除失败：${error.message ?: "未知错误"}"
            }
        }
    }

    /** 扫描串行化：启动自动扫描与用户手动扫描不会并发，后到的排队执行。 */
    private val scanMutex = Mutex()

    /**
     * 扫描文件夹：导入新词典、重试失败词典；已就绪词典跳过。
     *
     * 扫描阶段不置 [_importing]：启动时的自动扫描不应让界面按钮变灰；
     * 只有真正开始导入词典时才进入“导入中”。
     */
    private fun scanFolder(treeUri: Uri, userInitiated: Boolean) {
        if (_importing.value) return
        viewModelScope.launch {
            scanMutex.lock()
            _message.value = null
            try {
                val scanned = withContext(Dispatchers.IO) {
                    container.dictionaryFolderScanner.scan(treeUri)
                }
                if (scanned.isEmpty()) {
                    _message.value = "文件夹内未找到 MDX 词典"
                    return@launch
                }
                // 记录（或更新）每本词典**自己所在**的文件夹，供详情页读取其自带
                // CSS/JS/图片散文件；不同文件夹的词典互不借用资源，也不变成全局文件。
                // 按 MDX 原始名索引（显示名可能已被重命名）。
                val beforeUpdate = repository.getAll()
                    .associateBy { it.sourceName.ifBlank { it.name } }
                val now = System.currentTimeMillis()
                var folderUpdated = false
                scanned.forEach { scannedDict ->
                    val baseName = MddPairing.mdxBaseName(scannedDict.mdxName)
                        ?: return@forEach
                    val current = beforeUpdate[baseName] ?: return@forEach
                    val dictFolder = scannedDict.resourceFolderUri
                    if (current.resourceFolderUri != dictFolder) {
                        repository.setResourceFolderUri(
                            id = current.id,
                            folderUri = dictFolder,
                            updatedAt = now,
                        )
                        folderUpdated = true
                    }
                }
                val existing = if (folderUpdated) {
                    repository.getAll().associateBy { it.sourceName.ifBlank { it.name } }
                } else {
                    beforeUpdate
                }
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
                _importing.value = true
                try {
                    var totalEntries = 0L
                    var failedCount = 0
                    var firstFailureReason: String? = null
                    pending.forEach { scannedDict ->
                        when (
                            val result = container.dictionaryImporter.import(
                                mdxUri = scannedDict.mdxUri,
                                mddUris = scannedDict.mddUris,
                                resourceFolderUri = scannedDict.resourceFolderUri,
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
                                if (firstFailureReason.isNullOrBlank()) {
                                    firstFailureReason = result.message
                                }
                                result.dictionaryId?.let(::clearEntryPreview)
                            }
                        }
                    }
                    _message.value = when {
                        failedCount == 0 ->
                            "导入完成 ${pending.size} 本，共 $totalEntries 条词条"

                        firstFailureReason.isNullOrBlank() ->
                            "导入完成 ${pending.size - failedCount} 本，$failedCount 本解析失败"

                        else ->
                            "导入完成 ${pending.size - failedCount} 本，$failedCount 本解析失败：$firstFailureReason"
                    }
                } finally {
                    _importing.value = false
                    _progress.value = emptyMap()
                }
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                AppLog.e("DICT", "文件夹扫描/导入失败", error)
                _message.value = "文件夹扫描失败，请重新选择词典文件夹"
            } finally {
                scanMutex.unlock()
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

    /** 修改词典显示名：只改 name，学习/查词/详情等页面都读同一份数据。 */
    fun rename(id: String, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            repository.rename(id, trimmed)
            _message.value = "已重命名为“$trimmed”"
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
            runCatching { repository.getEntriesWithContent(id) }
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

/** 全局发音库设置弹窗：当前口音、三个发音库文件夹与其中的词典（按优先级排列）。 */
data class GlobalAudioDialogState(
    val accent: Accent,
    /** 第一、第二、第三发音库的文件夹 URI（下标 0/1/2，null = 未设置）。 */
    val libraryUris: List<String?> = emptyList(),
    val dictionaries: List<GlobalAudioDictionaryInfo> = emptyList(),
    val loading: Boolean = false,
)
