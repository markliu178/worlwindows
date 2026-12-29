package worlwindow.app.data.session

/**
 * 当前进行中的卡片学习会话（进程内状态）。
 *
 * 会话以进入卡片页那天的 EpochDay 为「会话日」，跨 00:00 仍归属该会话日；
 * 结算与次日计划生成延后到退出卡片页时执行（见 CardViewModel.requestExit）。
 * 活跃期间冻结学习 Tab 的自然日结算/建计划/缓存清理，避免两套日期口径并行。
 * 进程被杀时该内存状态自然消失，下次打开由 StudyViewModel 兜底结算。
 */
class ActiveStudySession {
    @Volatile
    var sessionEpochDay: Long? = null
        private set

    val isActive: Boolean get() = sessionEpochDay != null

    fun start(epochDay: Long) {
        sessionEpochDay = epochDay
    }

    fun end() {
        sessionEpochDay = null
    }
}
