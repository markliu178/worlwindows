package worlwindow.app.data.session

import worlwindow.app.engine.DailyGoalEvaluator
import worlwindow.app.engine.WordProgressSnapshot

/**
 * 移除缓存队列中的 [removed] 并追加 [added]，保持当前指向同一张未学卡。
 *
 * 被移除的词若位于已学部分（下标 < [CachedStudySession.currentIndex]），
 * 当前下标同步递减；否则已学位置不变。这样删除个别词的进度不会把整份队列
 * 连同学习位置一起清掉。
 */
fun CachedStudySession.updatedWords(
    removed: Set<String> = emptySet(),
    added: List<String> = emptyList(),
): CachedStudySession {
    if (removed.isEmpty() && added.isEmpty()) return this
    val done = queueWords.take(currentIndex).filterNot { it in removed }
    val rest = queueWords.drop(currentIndex).filterNot { it in removed }
    val queue = done + rest + added
    return copy(
        queueWords = queue,
        currentIndex = done.size.coerceIn(0, queue.size),
    )
}

/** 队列里第一张今天尚未完成的卡的下标；全部完成返回队列长度。 */
fun firstUnfinishedIndex(
    queueWords: List<String>,
    todayEpochDay: Long,
    progress: Map<String, WordProgressSnapshot>,
): Int {
    val index = queueWords.indexOfFirst { word ->
        !DailyGoalEvaluator.isWordCompleted(progress[word], todayEpochDay)
    }
    return if (index < 0) queueWords.size else index
}
