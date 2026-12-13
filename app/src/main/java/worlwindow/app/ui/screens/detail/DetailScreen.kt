package worlwindow.app.ui.screens.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import worlwindow.app.R
import worlwindow.app.ui.web.ArticleWebView

/**
 * 单词详情页（需求 十一、十六.16）。
 *
 * 顶部返回按钮 + 当前词典名；正文 WebView 禁 JavaScript、禁网络，
 * 只渲染本地 MDX 内容并从 MDD 读取图片/音频。
 * 从查词进入时不存在任何滑动手势（滑动逻辑仅在学习卡片入口接入）。
 */
@Composable
fun DetailScreen(
    word: String,
    dictionaryId: String?,
    onBack: () -> Unit,
    viewModel: DetailViewModel = viewModel(
        key = "detail:$word:${dictionaryId.orEmpty()}",
        factory = DetailViewModel.factory(word, dictionaryId),
    ),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val content = state as? DetailUiState.Content
    val selectedSection = content?.sections
        ?.firstOrNull { it.dictionaryId == content.selectedDictionaryId }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.back),
                )
            }
            Text(
                text = selectedSection?.dictionaryName ?: word,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
            )
        }

        when (val current = state) {
            DetailUiState.Loading -> CenteredBox(Modifier.weight(1f)) {
                CircularProgressIndicator()
            }
            DetailUiState.NotFound -> CenteredBox(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.search_no_result),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            DetailUiState.ParseFailed -> CenteredBox(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.search_parse_failed),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            is DetailUiState.Content -> {
                if (current.sections.size > 1) {
                    DictionarySelector(
                        sections = current.sections,
                        selectedDictionaryId = current.selectedDictionaryId,
                        onSelect = viewModel::select,
                    )
                }
                val section = current.sections.firstOrNull {
                    it.dictionaryId == current.selectedDictionaryId
                } ?: current.sections.first()
                ArticleWebView(
                    html = section.html,
                    provider = viewModel.mddProvider(section.dictionaryId),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
            }
        }
    }
}

@Composable
private fun CenteredBox(
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** 多词典命中时的词典切换条；默认选中 priority 最高的一本。 */
@Composable
private fun DictionarySelector(
    sections: List<DetailSection>,
    selectedDictionaryId: String,
    onSelect: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        sections.forEach { section ->
            val selected = section.dictionaryId == selectedDictionaryId
            Text(
                text = section.dictionaryName,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (selected) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        },
                    )
                    .clickable { onSelect(section.dictionaryId) }
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }
    }
}
