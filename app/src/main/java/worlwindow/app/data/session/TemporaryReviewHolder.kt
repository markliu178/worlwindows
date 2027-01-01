package worlwindow.app.data.session

/**
 * 从词表发起的临时复习队列（内存态）。
 *
 * 不写学习会话缓存：进程被杀即丢失；与每日目标会话完全隔离，
 * 卡片页只在 [session] 非空时进入临时模式。
 */
class TemporaryReviewHolder {

    data class Session(
        /** 按词表当前顺序排列的全部单词。 */
        val queue: List<String>,
        /** 点击的单词在队列中的下标，决定进度条初始位置。 */
        val startIndex: Int,
        /** 每个单词优先用于展示/发音的词典。 */
        val dictionaryByWord: Map<String, String>,
        /** 每个单词的展示文本（词典中的原始大小写）。 */
        val displayWords: Map<String, String>,
        /** 是否为听写练习：除“不认识”外不更新熟悉度。 */
        val dictation: Boolean = false,
    )

    @Volatile
    var session: Session? = null

    fun start(session: Session) {
        this.session = session
    }

    fun clear() {
        session = null
    }
}
