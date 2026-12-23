package worlwindow.app.ui.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import worlwindow.app.ui.common.rememberStableSystemBars
import worlwindow.app.ui.screens.card.CardScreen
import worlwindow.app.ui.screens.detail.DetailScreen
import worlwindow.app.ui.screens.dictionary.DictionaryScreen
import worlwindow.app.ui.screens.example.ExampleStudyScreen
import worlwindow.app.ui.screens.search.SearchScreen
import worlwindow.app.ui.screens.study.StudyScreen
import worlwindow.app.ui.screens.study.StudyViewModel
import worlwindow.app.ui.screens.study.WordListScreen
import worlwindow.app.util.AppLog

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
    // 键盘期间冻结系统栏高度：系统导航栏随键盘出现/隐藏时，页面不上下跳动。
    val systemBars = rememberStableSystemBars()

    LaunchedEffect(currentRoute) {
        currentRoute?.let { AppLog.i("NAV", "route=$it") }
    }

    Scaffold(
        // 背景由 AppBackground（底色/图片/遮罩）统一绘制，容器保持透明。
        containerColor = Color.Transparent,
        // 透明容器推导不出内容色（Unspecified 会退回黑色文字），显式给出。
        contentColor = MaterialTheme.colorScheme.onBackground,
        contentWindowInsets = systemBars,
        bottomBar = {
            if (isTopLevel) {
                WorlWindowBottomBar(
                    navController = navController,
                    currentRoute = currentRoute,
                    windowInsets = systemBars.only(
                        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
                    ),
                )
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = Routes.SEARCH,
            modifier = Modifier.padding(innerPadding),
            // navigation-compose 默认是 700ms 交叉淡入淡出：既慢，又会让两个页面
            // （含 WebView）长时间重叠显示，表现为“残影”和高内存峰值。
            // 这里改为“先快速淡出，再淡入”：退出 90ms，进入 180ms（延迟 90ms），
            // 总时长约 270ms，且两页几乎不重叠。
            enterTransition = { fadeIn(tween(durationMillis = 180, delayMillis = 90)) },
            exitTransition = { fadeOut(tween(durationMillis = 90)) },
            popEnterTransition = { fadeIn(tween(durationMillis = 180, delayMillis = 90)) },
            popExitTransition = { fadeOut(tween(durationMillis = 90)) },
        ) {
            composable(Routes.SEARCH) {
                SearchScreen(
                    onOpenWord = { dictionaryId, word ->
                        // 连点同一条结果时不叠加多个相同的详情页。
                        navController.navigate(Routes.detail(word, dictionaryId)) {
                            launchSingleTop = true
                        }
                    },
                )
            }
            composable(Routes.STUDY) {
                StudyScreen(
                    onStartStudy = {
                        // 快速连点/事件积压时不叠加多个卡片页（否则会创建多个学习会话实例）。
                        navController.navigate(Routes.CARD) { launchSingleTop = true }
                    },
                    onOpenWordList = {
                        navController.navigate(Routes.WORD_LIST) { launchSingleTop = true }
                    },
                )
            }
            composable(Routes.WORD_LIST) { entry ->
                // 与学习 Tab 共用同一个 ViewModel：词典卡、统计与设置保持一致。
                val studyEntry = remember(entry) {
                    navController.getBackStackEntry(Routes.STUDY)
                }
                val studyViewModel: StudyViewModel = viewModel(viewModelStoreOwner = studyEntry)
                WordListScreen(
                    viewModel = studyViewModel,
                    onBack = { navController.popBackStack() },
                    onOpenDetail = { word, dictionaryId ->
                        navController.navigate(Routes.detail(word, dictionaryId)) {
                            launchSingleTop = true
                        }
                    },
                    onStartReview = {
                        navController.navigate(Routes.CARD) { launchSingleTop = true }
                    },
                    onOpenExampleStudy = {
                        navController.navigate(Routes.EXAMPLE) { launchSingleTop = true }
                    },
                )
            }
            composable(Routes.EXAMPLE) {
                ExampleStudyScreen(onBack = { navController.popBackStack() })
            }
            composable(Routes.DICTIONARY) {
                DictionaryScreen()
            }
            composable(Routes.CARD) {
                CardScreen(
                    onBack = { navController.popBackStack() },
                    onOpenDetail = { word, dictionaryId, origin ->
                        navController.navigate(Routes.detail(word, dictionaryId, origin)) {
                            launchSingleTop = true
                        }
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
                val origin = entry.arguments?.getString(Routes.ARG_ORIGIN) ?: Routes.ORIGIN_NONE
                DetailScreen(
                    word = entry.arguments?.getString(Routes.ARG_WORD).orEmpty(),
                    dictionaryId = entry.arguments?.getString(Routes.ARG_DICTIONARY_ID),
                    origin = origin,
                    onBack = { navController.popBackStack() },
                    onOpenWord = { target ->
                        // 词条内链接：压入目标词条详情，返回键回到原词条。
                        navController.navigate(Routes.detail(target, null, origin)) {
                            launchSingleTop = true
                        }
                    },
                )
            }
        }
    }
}
