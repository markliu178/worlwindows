package worlwindow.app.ui.screens.card

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import worlwindow.app.R
import worlwindow.app.data.settings.Accent
import worlwindow.app.data.settings.QuickButton
import worlwindow.app.domain.search.SearchResultGroup
import worlwindow.app.parser.MddResourceProvider
import worlwindow.app.ui.components.QuickButtonOrientation
import worlwindow.app.ui.components.SearchResultOverlay
import worlwindow.app.ui.components.StudyQuickButtons
import worlwindow.app.ui.components.SwipeableStudyCard
import worlwindow.app.ui.components.VerticalSearchBox
import worlwindow.app.ui.components.VerticalSearchBoxPlaceholder
import worlwindow.app.ui.components.WordCard
import worlwindow.app.ui.web.ArticleWebView
import worlwindow.app.util.AppLog

/** 横屏搜索结果点击后详情栏指向的目标（单词 + 词典）。 */
private data class DetailTarget(val word: String, val dictionaryId: String?)

/**
 * 横屏四栏布局（第 8 层，需求 十二 全部、十六.17/18）。
 *
 * 1. 最左：竖向搜索框（a/b；点击变空白进入搜索，退出恢复；搜索期间暂停快速学习）；
 * 2. 中左：当前单词完整 MDX 详情（WebView，规则同竖屏详情页）；
 * 3. 中右：学习卡片（无顶部搜索框与例句；保留熟悉度、单词、音标、释义最多 6 行）；
 * 4. 最右：竖排快捷按钮（默认不认识、快速学习、发音、交换；长按拖拽自定义顺序）。
 *
 * 横屏取消下滑进详情；左右滑生效、上下滑不生效（需求 十二.6）。
 * 搜索层只覆盖“最左搜索框 + 中左详情区”，点外部或返回键关闭（需求 十二.7–8）。
 */
@Composable
fun CardScreenLandscape(
    ui: CardUiState,
    card: CardContent?,
    viewModel: CardViewModel,
    pronouncing: Boolean = false,
) {
    var searchActive by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<SearchResultGroup>>(emptyList()) }

    // 常驻详情目标：null = 跟随当前卡；点击搜索结果后指向目标词，
    // 下一次卡片切换时回到当前卡（需求 十二.8：退出搜索后恢复卡片与 a/b）。
    var detailTarget by remember { mutableStateOf<DetailTarget?>(null) }
    LaunchedEffect(card?.wordKey) {
        detailTarget = null
    }

    val detailWord = detailTarget?.word ?: card?.displayWord
    val detailDictionaryId = detailTarget?.dictionaryId ?: ui.dictionaryId
    // 稳定回调，避免 ArticleWebView 因 lambda 每次重组而重建。
    val onPlaySound = remember(viewModel, detailDictionaryId) {
        { url: String -> viewModel.playArticleSound(url, detailDictionaryId) }
    }

    var article by remember { mutableStateOf<CardViewModel.LandscapeArticle?>(null) }
    var articleLoading by remember { mutableStateOf(true) }
    var articleProvider by remember { mutableStateOf<MddResourceProvider?>(null) }

    LaunchedEffect(detailWord, detailDictionaryId) {
        articleLoading = true
        article = try {
            detailWord?.let { viewModel.loadArticle(it, detailDictionaryId) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            AppLog.e("CardScreenLandscape", "加载常驻详情失败: $detailWord", error)
            CardViewModel.LandscapeArticle.ParseFailed
        }
        articleProvider = try {
            viewModel.mddProviderFor(detailDictionaryId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            AppLog.e("CardScreenLandscape", "创建资源提供者失败: $detailDictionaryId", error)
            null
        }
        articleLoading = false
    }

    fun closeSearch() {
        searchActive = false
        searchQuery = ""
        searchResults = emptyList()
        viewModel.onSearchInactive()
    }

    // 返回键：先关搜索层（需求 十二.8），退出学习由外层 BackHandler 处理。
    BackHandler(searchActive) { closeSearch() }

    Row(modifier = Modifier.fillMaxSize()) {
        // ------------------------------------------------ 左两栏：搜索框 + 常驻详情
        Box(
            modifier = Modifier
                .weight(1.5f)
                .fillMaxSize(),
        ) {
            Row(modifier = Modifier.fillMaxSize()) {
                if (searchActive) {
                    VerticalSearchBoxPlaceholder(modifier = Modifier.width(SEARCH_COLUMN_WIDTH))
                } else {
                    VerticalSearchBox(
                        a = ui.a,
                        b = ui.b,
                        onActivateSearch = {
                            searchActive = true
                            viewModel.onSearchActive()
                        },
                        modifier = Modifier.width(SEARCH_COLUMN_WIDTH),
                    )
                }

                // 中左：常驻完整 MDX 详情（WebView 规则同详情页，需求 十二.3）。
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                ) {
                    when {
                        articleLoading -> Box(
                            Modifier.fillMaxSize(), contentAlignment = Alignment.Center,
                        ) { CircularProgressIndicator() }
                        article is CardViewModel.LandscapeArticle.Content -> {
                            val html = (article as CardViewModel.LandscapeArticle.Content).html
                            ArticleWebView(
                                html = html,
                                provider = articleProvider,
                                onPlaySound = onPlaySound,
                                // 词条内跳转：详情栏显示目标词，下一次换卡回到当前卡。
                                onOpenWord = { word -> detailTarget = DetailTarget(word, null) },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        article is CardViewModel.LandscapeArticle.ParseFailed -> CardMessage(
                            text = stringResource(R.string.search_parse_failed),
                        )
                        else -> CardMessage(text = stringResource(R.string.search_no_result))
                    }
                }
            }

            // 搜索层只覆盖左两栏：最左搜索框 + 中左详情区（需求 十二.7）。
            if (searchActive) {
                SearchResultOverlay(
                    query = searchQuery,
                    results = searchResults,
                    onQueryChange = { query ->
                        searchQuery = query
                        if (query.isBlank()) {
                            searchResults = emptyList()
                        } else {
                            viewModel.search(query) { searchResults = it }
                        }
                    },
                    onClose = { closeSearch() },
                    onResultClick = { group ->
                        val entry = group.entries.firstOrNull() ?: return@SearchResultOverlay
                        detailTarget = DetailTarget(entry.word, group.dictionaryId)
                        closeSearch()
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // ---------------------------------------- 右两栏：卡片 + 竖排按钮
        Box(modifier = Modifier.weight(1f)) {
            Row(modifier = Modifier.fillMaxSize()) {
                // 中右：卡片占满本栏空区（无例句无搜索框，需求 十二.4；左右滑生效，上下滑不生效）。
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clipToBounds()
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .holdToPauseQuickLearn(
                            onPress = viewModel::onHoldPress,
                            onRelease = viewModel::onHoldRelease,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        ui.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                        ui.emptyQueue -> CardMessage(text = stringResource(R.string.card_empty_queue))
                        ui.exhausted -> CardMessage(text = stringResource(R.string.card_queue_done))
                        else -> {
                            SwipeableStudyCard(
                                card = card,
                                gestureAngleDegrees = ui.gestureAngleDegrees,
                                exitDirection = SwipeDirection.RIGHT,
                                onSwipe = viewModel::onSwipe,
                                allowedDirections = HORIZONTAL_SWIPE_ONLY,
                                modifier = Modifier.fillMaxSize(),
                            ) { content ->
                                WordCard(
                                    content = content,
                                    contentOrder = ui.contentOrder,
                                    onPronounceUk = {
                                        viewModel.onPhoneticPronounce(Accent.BRITISH)
                                    },
                                    onPronounceUs = {
                                        viewModel.onPhoneticPronounce(Accent.AMERICAN)
                                    },
                                    showExample = false,
                                    letterSpacingEm = ui.wordLetterSpacingEm,
                                )
                            }
                        }
                    }
                }

                // 最右：竖排快捷按钮（需求 十二.5、七 按钮自定义 5）。
                StudyQuickButtons(
                    order = ui.landscapeButtonOrder,
                    quickLearnEnabled = ui.quickLearnEnabled,
                    pronouncing = pronouncing,
                    onClick = { button ->
                        when (button) {
                            QuickButton.EXCHANGE -> viewModel.onExchange()
                            QuickButton.PRONOUNCE -> viewModel.onPronounce()
                            QuickButton.QUICK_LEARN -> viewModel.onToggleQuickLearn()
                            QuickButton.UNKNOWN -> viewModel.onUnknown()
                        }
                    },
                    onOrderChanged = viewModel::onLandscapeButtonOrderChanged,
                    orientation = QuickButtonOrientation.VERTICAL,
                    modifier = Modifier.width(BUTTON_COLUMN_WIDTH),
                )
            }

            // 搜索开启时：点右两栏（卡片/按钮区域）关闭搜索层（需求 十二.8）。
            if (searchActive) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures { closeSearch() }
                        },
                )
            }
        }
    }
}

private val SEARCH_COLUMN_WIDTH = 88.dp
private val BUTTON_COLUMN_WIDTH = 84.dp

/** 横屏仅左右滑生效（需求 十二.6）。 */
private val HORIZONTAL_SWIPE_ONLY = setOf(SwipeDirection.LEFT, SwipeDirection.RIGHT)
