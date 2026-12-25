package worlwindow.app.ui.web

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import worlwindow.app.parser.MddResourceProvider

/** 详情页里一本词典的 WebView 内容。 */
data class WarmArticleSection(
    val dictionaryId: String,
    val html: String,
    val provider: MddResourceProvider?,
    /** 词典名：资源诊断日志据此标出来源。 */
    val dictionaryName: String = "",
)

/**
 * 详情正文宿主：每本词典一个常驻 WebView，切换词典只切换可见性，不重载文档。
 *
 * 参考词悦（Ciyue）的 KeepAlive 做法：词典 Tab 的 WebView 一直活着。
 * 预热按优先级串行进行：
 * - 当前选中的词典最先创建并独占资源，保证首屏；
 * - 前一页 `onPageFinished` 之后才创建下一本，其余词典在后台慢慢渲染；
 * - 用户切到未预热的词典时，它立即插到队首（当前页可抢占）；
 * - 最多 [maxWarm] 个；[trimTick] 变化（系统内存紧张）时临时收缩到当前词典，
 *   冷却后按上限自动恢复预热，避免切后台回来后切词反复重载；
 * - 未选中的 WebView 设为 INVISIBLE：仍参与加载与布局，但不绘制、不接收触摸。
 */
@Composable
fun WarmArticleHost(
    sections: List<WarmArticleSection>,
    selectedDictionaryId: String?,
    modifier: Modifier = Modifier,
    maxWarm: Int = DEFAULT_MAX_WARM,
    trimTick: Int = 0,
    onPlaySound: (url: String, dictionaryId: String) -> Unit = { _, _ -> },
    onOpenWord: (String) -> Unit = {},
    /** 某本词典开始预热时回调（详情页据此只对需要的词典做资源预取）。 */
    onSectionWarm: (String) -> Unit = {},
) {
    val sectionIds = sections.map { it.dictionaryId }
    val selected = selectedDictionaryId
        ?.takeIf { it in sectionIds }
        ?: sectionIds.firstOrNull()

    // 已创建 WebView 的词典 id：队首是当前词典，其余按预热先后排列。
    var warmedIds by remember { mutableStateOf(emptyList<String>()) }
    // 已经完成页面加载的 id：只有全部完成才继续预热下一本。
    var finishedIds by remember { mutableStateOf(emptySet<String>()) }
    // 收到内存压力后临时暂停预热，冷却后恢复，避免刚释放又立刻占回去。
    var warmingEnabled by remember { mutableStateOf(true) }
    LaunchedEffect(trimTick) {
        if (trimTick <= 0) return@LaunchedEffect
        warmingEnabled = false
        delay(WARM_RECOVER_DELAY_MS)
        warmingEnabled = true
    }

    LaunchedEffect(sectionIds, selected, maxWarm, trimTick) {
        if (selected == null) {
            warmedIds = emptyList()
            finishedIds = emptySet()
            return@LaunchedEffect
        }
        // 词条集合变化（换词/删词典）时丢掉已不存在的 id。
        warmedIds = warmedIds.filter { it in sectionIds }
        finishedIds = finishedIds.filter { it in warmedIds }.toSet()
        if (!warmingEnabled) {
            if (warmedIds != listOf(selected)) warmedIds = listOf(selected)
            finishedIds = finishedIds.filter { it == selected }.toSet()
            return@LaunchedEffect
        }
        // 当前词典必须最先可用，并视作最近使用；超出上限时淘汰队尾。
        warmedIds = (listOf(selected) + warmedIds.filter { it != selected })
            .distinct()
            .take(maxWarm)
        finishedIds = finishedIds.filter { it in warmedIds }.toSet()
    }

    // 串行预热：当前批次全部完成后再创建下一本，避免多页同时抢 CPU / I/O。
    LaunchedEffect(sectionIds, warmedIds, finishedIds, maxWarm, warmingEnabled) {
        if (!warmingEnabled) return@LaunchedEffect
        if (warmedIds.size >= maxWarm) return@LaunchedEffect
        if (warmedIds.any { it !in finishedIds }) return@LaunchedEffect
        val next = sectionIds.firstOrNull { it !in warmedIds } ?: return@LaunchedEffect
        delay(WARM_IDLE_MS)
        if (next !in warmedIds && warmedIds.size < maxWarm) {
            warmedIds = warmedIds + next
        }
    }

    // 兜底：某页因渲染错误一直不回调 onPageFinished 时，不能让预热队列永远停住。
    LaunchedEffect(warmedIds, finishedIds) {
        val pending = warmedIds.filter { it !in finishedIds }
        if (pending.isEmpty()) return@LaunchedEffect
        delay(WARM_TIMEOUT_MS)
        finishedIds = finishedIds + pending.filter { it !in finishedIds }
    }

    Box(modifier = modifier.fillMaxSize()) {
        sections.forEach { section ->
            if (section.dictionaryId !in warmedIds) return@forEach
            key(section.dictionaryId) {
                val dictionaryId = section.dictionaryId
                // 只在这本真正开始预热时预取资源；其余词典排在后面，不抢首屏 I/O。
                LaunchedEffect(dictionaryId) { onSectionWarm(dictionaryId) }
                // 每本词典的回调保持稳定：WebView 不因选中状态变化而重建。
                val playSound = remember(dictionaryId, onPlaySound) {
                    { url: String -> onPlaySound(url, dictionaryId) }
                }
                ArticleWebView(
                    html = section.html,
                    provider = section.provider,
                    dictionaryName = section.dictionaryName,
                    onPlaySound = playSound,
                    onOpenWord = onOpenWord,
                    visible = dictionaryId == selected,
                    onPageFinished = { finishedIds = finishedIds + dictionaryId },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/**
 * 把内存压力事件转成单调递增的计数：每个详情页从 0 开始，
 * 只响应自己打开期间收到的事件，不复用旧的压力值。
 */
@Composable
fun rememberTrimTick(events: Flow<Int>?): Int {
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(events) {
        events?.collect { tick++ }
    }
    return tick
}

/** 默认预热上限：首本 + 另外两本，共 3 本常驻 WebView。 */
const val DEFAULT_MAX_WARM = 3

/** 前一页完成后的短暂空闲再创建下一本，给首屏绘制留出时间。 */
private const val WARM_IDLE_MS = 200L

/** 内存压力后恢复预热的冷却时间，避免切后台回来立刻反复重载。 */
private const val WARM_RECOVER_DELAY_MS = 1_500L

/** 单页预热的最长等待：超时视为完成，避免渲染错误让队列永远停住。 */
private const val WARM_TIMEOUT_MS = 8_000L
