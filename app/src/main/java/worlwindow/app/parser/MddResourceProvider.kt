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
}
