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

    /** 按文件名打开资源；不存在时返回 null。 */
    suspend fun open(name: String): InputStream?
}
