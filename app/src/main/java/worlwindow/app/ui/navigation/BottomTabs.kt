package worlwindow.app.ui.navigation

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import worlwindow.app.R
import worlwindow.app.ui.components.AppIcons

/**
 * 底部三个一级 Tab（需求 三.1、三.3、14.7）。
 *
 * “图标 + 文字”：查词（放大镜叠加小词条/书页）、学习（打开的书本，书页上有一张卡片）、
 * 词典（三本竖立的书，最前一本有书签）；未选中线性、选中填充（需求 14.6）。
 */
enum class TopLevelDestination(
    val route: String,
    @StringRes val labelRes: Int,
    val icon: ImageVector,
    val selectedIcon: ImageVector,
) {
    Search(
        Routes.SEARCH,
        R.string.tab_search,
        AppIcons.TabSearch,
        AppIcons.TabSearchFilled,
    ),
    Study(
        Routes.STUDY,
        R.string.tab_study,
        AppIcons.TabStudy,
        AppIcons.TabStudyFilled,
    ),
    Dictionary(
        Routes.DICTIONARY,
        R.string.tab_dictionary,
        AppIcons.TabDictionary,
        AppIcons.TabDictionaryFilled,
    ),
}

@Composable
fun WorlWindowBottomBar(
    navController: NavController,
    currentRoute: String?,
    windowInsets: WindowInsets,
) {
    NavigationBar(windowInsets = windowInsets) {
        TopLevelDestination.entries.forEach { destination ->
            val selected = currentRoute == destination.route
            NavigationBarItem(
                selected = selected,
                onClick = {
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
                        imageVector = if (selected) destination.selectedIcon else destination.icon,
                        contentDescription = stringResource(destination.labelRes),
                    )
                },
                label = { Text(stringResource(destination.labelRes)) },
            )
        }
    }
}
