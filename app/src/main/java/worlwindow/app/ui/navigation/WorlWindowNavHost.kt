package worlwindow.app.ui.navigation

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import worlwindow.app.ui.screens.card.CardScreen
import worlwindow.app.ui.screens.detail.DetailScreen
import worlwindow.app.ui.screens.dictionary.DictionaryScreen
import worlwindow.app.ui.screens.search.SearchScreen
import worlwindow.app.ui.screens.study.StudyScreen

/**
 * 应用导航骨架。
 *
 * 底部 Tab 只在三个一级页面显示；卡片页、详情页、背屏页为全屏路由。
 */
@Composable
fun WorlWindowNavHost(
    navController: NavHostController = rememberNavController(),
) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val isTopLevel = TopLevelDestination.entries.any { it.route == currentRoute }

    Scaffold(
        // 背景由 AppBackground（底色/图片/遮罩）统一绘制，容器保持透明。
        containerColor = Color.Transparent,
        bottomBar = {
            if (isTopLevel) {
                WorlWindowBottomBar(navController = navController, currentRoute = currentRoute)
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = Routes.SEARCH,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable(Routes.SEARCH) {
                SearchScreen(
                    onOpenWord = { dictionaryId, word ->
                        navController.navigate(Routes.detail(word, dictionaryId))
                    },
                )
            }
            composable(Routes.STUDY) {
                StudyScreen(onStartStudy = { navController.navigate(Routes.CARD) })
            }
            composable(Routes.DICTIONARY) {
                DictionaryScreen()
            }
            composable(Routes.CARD) {
                CardScreen(
                    onBack = { navController.popBackStack() },
                    onOpenDetail = { word, dictionaryId, origin ->
                        navController.navigate(Routes.detail(word, dictionaryId, origin))
                    },
                )
            }
            composable(
                route = Routes.DETAIL,
                arguments = listOf(
                    navArgument(Routes.ARG_WORD) { type = NavType.StringType },
                    navArgument(Routes.ARG_DICTIONARY_ID) {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    },
                    navArgument(Routes.ARG_ORIGIN) {
                        type = NavType.StringType
                        defaultValue = Routes.ORIGIN_NONE
                    },
                ),
            ) { entry ->
                DetailScreen(
                    word = entry.arguments?.getString(Routes.ARG_WORD).orEmpty(),
                    dictionaryId = entry.arguments?.getString(Routes.ARG_DICTIONARY_ID),
                    origin = entry.arguments?.getString(Routes.ARG_ORIGIN) ?: Routes.ORIGIN_NONE,
                    onBack = { navController.popBackStack() },
                )
            }
        }
    }
}
