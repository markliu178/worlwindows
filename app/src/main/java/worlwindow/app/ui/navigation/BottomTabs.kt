package worlwindow.app.ui.navigation

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import worlwindow.app.R
import worlwindow.app.ui.components.rememberColorfulTabIcons

/**
 * 底部三个一级 Tab（需求 三.1、三.3、14.7）。
 *
 * “图标 + 文字”：查词（词页 + 放大镜）、学习（打开的书本 + 生词卡）、词典（三本竖立的书 + 书签）。
 * 图标使用 Google 式多色画法（见 [rememberColorfulTabIcons]）：未选中为彩色线框，选中为彩色实心。
 *
 * 选中胶囊不再用主题的 secondaryContainer（它由用户自定义底色派生，底任意时可能和页面
 * 背景几乎同色、也可能和彩色图标串色），改为在背景上叠一层中性的 onSurface 12%：
 * 深底自动提亮、浅底自动压暗，任何底色下都能托住彩色图标。标签颜色仍走主题默认，选中加粗。
 */
enum class TopLevelDestination(
    val route: String,
    @StringRes val labelRes: Int,
) {
    Search(Routes.SEARCH, R.string.tab_search),
    Study(Routes.STUDY, R.string.tab_study),
    Dictionary(Routes.DICTIONARY, R.string.tab_dictionary),
}

@Composable
fun WorlWindowBottomBar(
    navController: NavController,
    currentRoute: String?,
    windowInsets: WindowInsets,
    onTabReselected: (TopLevelDestination) -> Unit = {},
) {
    val icons = rememberColorfulTabIcons()
    NavigationBar(windowInsets = windowInsets) {
        TopLevelDestination.entries.forEach { destination ->
            val selected = currentRoute == destination.route
            val icon = when (destination) {
                TopLevelDestination.Search -> if (selected) icons.searchSelected else icons.search
                TopLevelDestination.Study -> if (selected) icons.studySelected else icons.study
                TopLevelDestination.Dictionary ->
                    if (selected) icons.dictionarySelected else icons.dictionary
            }
            NavigationBarItem(
                selected = selected,
                onClick = {
                    // 已选中时再次点击：通知页面做“回到初始状态”（学习页据此收起所有设置分组）。
                    if (selected) onTabReselected(destination)
                    navController.navigate(destination.route) {
                        popUpTo(navController.graph.findStartDestination().id) {
                            saveState = true
                        }
                        launchSingleTop = true
                        restoreState = true
                    }
                },
                icon = {
                    Icon(
                        imageVector = icon,
                        contentDescription = stringResource(destination.labelRes),
                        // 彩色图标自带配色，不再套用主题内容色 tint。
                        tint = Color.Unspecified,
                    )
                },
                label = {
                    Text(
                        text = stringResource(destination.labelRes),
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    indicatorColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                ),
            )
        }
    }
}
