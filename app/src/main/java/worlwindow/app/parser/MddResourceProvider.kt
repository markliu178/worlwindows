package worlwindow.app.parser

import java.io.InputStream

/**
 * MDD 资源提供者。
 *
 * 第 3 层实现：单个 MDD 索引；多 MDD 合并由上层按顺序串联。
 */
interface MddResourceProvider {

    /** MDD 内文件名列表（供图片/音频/样式匹配）。 */
    suspend fun listFiles(): List<String>

    /** 按文件名打开资源；不存在时返回 null（允许实现做近似名兜底）。 */
    suspend fun open(name: String): InputStream?

    /**
     * 只做精确名匹配、不做近似名兜底；默认回退到 [open]。
     *
     * 合并多来源（词典文件夹 + 多个 MDD）时先用它做精确查找，避免某个来源的
     * 近似名兜底（例如把 `oaldpex.js` 当成 `oaldpex_sen.js`）抢先命中，
     * 挡住另一个来源里真实存在的同名资源。
     */
    suspend fun openExact(name: String): InputStream? = open(name)

    /**
     * 只做近似名兜底（仅文件夹来源需要）；默认不支持。
     *
     * 合并来源时精确查找全部落空后才调用它，避免为了近似名再去打开/扫描一遍
     * 每个 MDD（MDD 查找本身是精确匹配，第二轮没有意义）。
     */
    suspend fun openApproximate(name: String): InputStream? = null

    /**
     * 按候选顺序做严格近似匹配，返回第一个命中的名字与流。
     *
     * 只在来源已有全量索引时命中（不会为了猜测而遍历大 MDD）；
     * 默认逐个 [openApproximate]，合并来源按来源顺序调用。
     */
    suspend fun openApproximateFirst(names: List<String>): Pair<String, InputStream>? {
        for (name in names) {
            openApproximate(name)?.let { return name to it }
        }
        return null
    }

    /**
     * 依次尝试多个候选名，返回第一个命中的名字与流；全部落空返回 null。
     *
     * 发音查找用它：只在词块索引上逐个二分，不建立 MDD 全量索引。
     * 默认实现逐个 [openExact]；MDD 实现会复用同一个已打开的文件。
     */
    suspend fun openFirst(names: List<String>): Pair<String, InputStream>? {
        for (name in names) {
            openExact(name)?.let { return name to it }
        }
        return null
    }

    /**
     * 批量检查资源是否存在（不保留内容）。
     *
     * 默认逐个 [openExact] 后立即关闭；MDD 实现会一次打开文件、批量解析，
     * 供例句音频的后台校验使用。
     */
    suspend fun existing(names: Collection<String>): Set<String> {
        val result = LinkedHashSet<String>()
        for (name in names) {
            val stream = openExact(name) ?: continue
            stream.close()
            result += name
        }
        return result
    }

    /**
     * 唯一后缀匹配：资源名与 MDD/文件夹中某个键的结尾一致时返回该键。
     *
     * 只在精确名全部失败后使用（如 `simplified/b.png` 实际存为 `img/b.png`）；
     * 多个候选时返回 null，绝不猜。默认不支持。
     */
    suspend fun findUniqueSuffix(suffix: String): String? = null
}
