package worlwindow.app.ui.screens.example

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import worlwindow.app.WorlWindowApplication
import worlwindow.app.audio.LocalTtsAudio
import worlwindow.app.data.local.entity.DictionaryEntity
import worlwindow.app.data.local.entity.EntryEntity
import worlwindow.app.data.settings.AppSettings
import worlwindow.app.util.AppLog
import java.util.Locale

/**
 * 例句学习的一条例句。
 *
 * 收集阶段不访问资源层：[soundRefs] 是官方音频 + 由文本算出的本地 TTS 候选，
 * 已按口音排好序；[ttsRefs] 是其中需要后台校验存在性的部分。
 */
data class ExampleItem(
    val wordKey: String,
    val dictionaryId: String,
    val text: String,
    val soundRefs: List<String> = emptyList(),
    val ttsRefs: List<String> = emptyList(),
)

/** 例句页加载状态。 */
sealed interface ExampleUiState {
    data object Loading : ExampleUiState
    data class Ready(val items: List<ExampleItem>) : ExampleUiState
    data object Empty : ExampleUiState
}

/**
 * 例句学习页：从词表随机抽 N 个词，收集典集词典中能提取到音频的全部例句。
 *
 * 只展示英文原文；音频按来源词典的 MDD/文件夹资源播放，支持暂停、倍速、
 * 自动连播与睡眠定时。
 */
class ExampleStudyViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as WorlWindowApplication).container
    private val dictionaryRepository = container.dictionaryRepository
    private val progressRepository = container.progressRepository
    private val settingsRepository = container.settingsRepository
    private val audioRepository = container.audioRepository

    private val _state = MutableStateFlow<ExampleUiState>(ExampleUiState.Loading)
    val state: StateFlow<ExampleUiState> = _state.asStateFlow()

    private val _currentIndex = MutableStateFlow<Int?>(null)
    val currentIndex: StateFlow<Int?> = _currentIndex.asStateFlow()

    private val _paused = MutableStateFlow(false)
    val paused: StateFlow<Boolean> = _paused.asStateFlow()

    private val _speed = MutableStateFlow(1f)
    val speed: StateFlow<Float> = _speed.asStateFlow()

    private val _timerRemainingSeconds = MutableStateFlow(0)
    val timerRemainingSeconds: StateFlow<Int> = _timerRemainingSeconds.asStateFlow()

    private val _timerActive = MutableStateFlow(false)
    val timerActive: StateFlow<Boolean> = _timerActive.asStateFlow()

    private var settings: AppSettings = AppSettings()
    private var playJob: Job? = null
    private var timerJob: Job? = null
    private var timerExpired = false

    init {
        viewModelScope.launch {
            try {
                load()
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Throwable) {
                AppLog.e(TAG, "加载例句失败", error)
                _state.value = ExampleUiState.Empty
            }
        }
    }

    private suspend fun load() {
        settings = settingsRepository.load()
        val dictionaries = dictionaryRepository.getReadyDictionaries()
        val selectedIds = settings.exampleDictionaryIds
            ?: setOfNotNull(settings.studyDictionaryId)
        val ordered = dictionaries.filter { it.id in selectedIds }
        // 只随机抽 N 个词；收集阶段不访问任何资源文件。
        val words = progressRepository.getAll()
            .filter {
                it.lastAction != null || it.familiarity > 0 ||
                    it.everMarkedVeryFamiliar || it.lastActionEpochDay > 0 ||
                    it.intervalDays > 0
            }
            .map { it.wordKey }
            .shuffled()
            .take(settings.exampleWordCount)
        if (words.isEmpty() || ordered.isEmpty()) {
            _state.value = ExampleUiState.Empty
            return
        }

        val entriesByWord = loadEntries(words, ordered)
        val items = mutableListOf<ExampleItem>()
        val seenTexts = HashSet<String>()
        words.forEach { word ->
            ordered.forEach { dictionary ->
                // 本地 TTS 音频只存在于带 .3.mdd 的词典（OALDPE）。
                val ttsEnabled = ttsMddUris(dictionary).isNotBlank()
                entriesByWord[word]?.get(dictionary.id).orEmpty().forEach { entry ->
                    val audioByExample = parseAudioMap(entry.exampleAudioJson)
                    parseExamples(entry.examplesJson).forEach exampleLoop@{ example ->
                        val key = normalizeExample(example)
                        if (key in seenTexts) return@exampleLoop
                        val official = audioByExample[example].orEmpty()
                        val tts = if (ttsEnabled) {
                            LocalTtsAudio.candidates(example, settings.accent)
                        } else {
                            emptyList()
                        }
                        if (official.isEmpty() && tts.isEmpty()) return@exampleLoop
                        // 合并后按口音排序：英音（官方或 TTS）都排在美音之前，
                        // 英音全部缺失时才回退美音。
                        val orderedRefs = audioRepository.orderSoundRefs(
                            official + tts,
                            settings.accent,
                        ).distinct()
                        seenTexts += key
                        items += ExampleItem(
                            wordKey = word,
                            dictionaryId = dictionary.id,
                            text = example,
                            soundRefs = orderedRefs,
                            ttsRefs = tts,
                        )
                    }
                }
            }
        }
        if (items.isEmpty()) {
            _state.value = ExampleUiState.Empty
            return
        }
        // 先显示，再后台批量校验 TTS 音频是否存在；没有音频的例句随后剔除。
        _state.value = ExampleUiState.Ready(items)
        validateAudio(items)
    }

    /**
     * 后台校验本地 TTS 音频：每个词典只打开一次 MDD，批量判断候选名是否存在。
     * 没有官方音频、TTS 也不存在的例句从列表移除。
     */
    private fun validateAudio(items: List<ExampleItem>) {
        viewModelScope.launch {
            try {
                val namesByDictionary = LinkedHashMap<String, MutableSet<String>>()
                items.forEach { item ->
                    if (item.ttsRefs.isEmpty()) return@forEach
                    namesByDictionary
                        .getOrPut(item.dictionaryId) { LinkedHashSet() }
                        .addAll(item.ttsRefs)
                }
                if (namesByDictionary.isEmpty()) return@launch
                val existingByDictionary = HashMap<String, Set<String>>()
                namesByDictionary.forEach { (dictionaryId, names) ->
                    val dictionary = dictionaryRepository.findById(dictionaryId) ?: return@forEach
                    val ttsUris = ttsMddUris(dictionary)
                    if (ttsUris.isBlank()) return@forEach
                    val provider = container.createDictionaryResourceProvider(
                        mddUris = ttsUris,
                        resourceFolderUri = null,
                    )
                    existingByDictionary[dictionaryId] = provider.existing(names)
                }
                val validated = items.mapNotNull { item ->
                    val existing = existingByDictionary[item.dictionaryId].orEmpty()
                    // TTS 候选只保留 MDD 里真实存在的；其它（官方）引用不动。
                    val soundRefs = item.soundRefs.filter { ref ->
                        ref !in item.ttsRefs || ref in existing
                    }
                    if (soundRefs.isEmpty()) {
                        null
                    } else {
                        item.copy(
                            soundRefs = soundRefs,
                            ttsRefs = item.ttsRefs.filter { it in existing },
                        )
                    }
                }
                _state.value = if (validated.isEmpty()) {
                    ExampleUiState.Empty
                } else {
                    ExampleUiState.Ready(validated)
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Throwable) {
                AppLog.w(TAG, "例句音频校验失败", error)
            }
        }
    }

    /** 该词典的本地 TTS 音频卷（OALDPE 为 .3.mdd）；没有返回空串。 */
    private fun ttsMddUris(dictionary: DictionaryEntity): String =
        dictionary.mddUris.lines()
            .map { it.trim() }
            .filter { it.endsWith(".3.mdd", ignoreCase = true) }
            .joinToString("\n")

    /** 逐本词典读取一批单词的词条（单次查询只涉及一本词典，避免一次爆量）。 */
    private suspend fun loadEntries(
        words: List<String>,
        dictionaries: List<DictionaryEntity>,
    ): Map<String, Map<String, List<EntryEntity>>> {
        val result = HashMap<String, MutableMap<String, MutableList<EntryEntity>>>()
        dictionaries.forEach { dictionary ->
            dictionaryRepository.findEntriesWithContent(
                words = words,
                dictionaryIds = listOf(dictionary.id),
            ).forEach { entry ->
                result
                    .getOrPut(entry.wordFolded) { HashMap() }
                    .getOrPut(dictionary.id) { mutableListOf() }
                    .add(entry)
            }
        }
        return result
    }

    /** 去重口径：大小写、空白差异不生成重复条目。 */
    private fun normalizeExample(text: String): String =
        text.lowercase(Locale.ROOT).replace(WHITESPACE_REGEX, " ").trim()

    /** 点击某句：从该句开始播放，并自动连播后续例句。 */
    fun play(index: Int) {
        val items = (state.value as? ExampleUiState.Ready)?.items ?: return
        if (index !in items.indices) return
        timerExpired = false
        _paused.value = false
        playJob?.cancel()
        playJob = viewModelScope.launch {
            var cursor = index
            while (cursor in items.indices && isActive) {
                _currentIndex.value = cursor
                val item = items[cursor]
                val duration = try {
                    item.soundRefs.firstNotNullOfOrNull { ref ->
                        audioRepository.playExampleAudio(
                            dictionaryId = item.dictionaryId,
                            soundRef = ref,
                            speed = _speed.value,
                        ).takeIf { played -> played > 0L }
                    } ?: 0L
                } catch (error: Throwable) {
                    AppLog.w(TAG, "播放例句失败: ${item.text}", error)
                    0L
                }
                if (duration <= 0L) {
                    cursor++
                    continue
                }
                audioRepository.awaitPlaybackFinished()
                if (timerExpired) return@launch
                waitWhilePaused()
                delay(settings.exampleAutoIntervalMs.toLong())
                waitWhilePaused()
                if (timerExpired) return@launch
                cursor++
            }
        }
    }

    /** 暂停 / 继续当前音频；暂停期间自动连播也停住。 */
    fun togglePause() {
        if (_paused.value) {
            _paused.value = false
            audioRepository.resumePlayback()
        } else {
            _paused.value = true
            audioRepository.pausePlayback()
        }
    }

    /** 倍速循环：0.6 / 0.75 / 0.9 / 1.0 / 1.2。 */
    fun cycleSpeed() {
        val speeds = SPEEDS
        val next = speeds[(speeds.indexOf(_speed.value) + 1).mod(speeds.size)]
        _speed.value = next
        audioRepository.setPlaybackSpeed(next)
    }

    /** 睡眠定时：秒数，0 表示取消。到点停止播放。 */
    fun setTimer(totalSeconds: Int) {
        timerJob?.cancel()
        if (totalSeconds <= 0) {
            _timerActive.value = false
            _timerRemainingSeconds.value = 0
            return
        }
        timerExpired = false
        _timerActive.value = true
        _timerRemainingSeconds.value = totalSeconds
        timerJob = viewModelScope.launch {
            while (_timerRemainingSeconds.value > 0) {
                delay(1000)
                _timerRemainingSeconds.value -= 1
            }
            timerExpired = true
            _timerActive.value = false
            _paused.value = false
            playJob?.cancel()
            audioRepository.stopPlayback()
        }
    }

    /** 离开页面：停止播放与定时。 */
    fun stop() {
        playJob?.cancel()
        timerJob?.cancel()
        _timerActive.value = false
        _timerRemainingSeconds.value = 0
        _paused.value = false
        audioRepository.stopPlayback()
        // 倍速只作用于例句页，离开时恢复，避免影响卡片发音。
        audioRepository.setPlaybackSpeed(1f)
    }

    override fun onCleared() {
        stop()
        super.onCleared()
    }

    private suspend fun waitWhilePaused() {
        while (_paused.value) delay(100)
    }

    private fun parseExamples(json: String): List<String> = runCatching {
        val array = JSONArray(json)
        buildList {
            for (index in 0 until array.length()) {
                array.optString(index).takeIf { it.isNotBlank() }?.let(::add)
            }
        }
    }.getOrDefault(emptyList())

    private fun parseAudioMap(json: String): Map<String, List<String>> = runCatching {
        val obj = JSONObject(json)
        obj.keys().asSequence().associateWith { key ->
            val refs = obj.optJSONArray(key) ?: return@associateWith emptyList()
            buildList {
                for (index in 0 until refs.length()) {
                    refs.optString(index).takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        }
    }.getOrDefault(emptyMap())

    private companion object {
        const val TAG = "ExampleStudy"

        val SPEEDS = listOf(0.6f, 0.75f, 0.9f, 1f, 1.2f)
        val WHITESPACE_REGEX = Regex("\\s+")
    }
}
