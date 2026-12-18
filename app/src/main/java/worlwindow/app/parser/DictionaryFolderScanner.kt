package worlwindow.app.parser

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import worlwindow.app.parser.mdd.MddPairing

/**
 * 词典文件夹扫描器（需求变更：文件夹式导入）。
 *
 * 用户选择一个根文件夹后，软件递归识别其中每个子文件夹为一本“词典文件夹”：
 * - 每个 .mdx 各为一本词典；
 * - 与之同名的 .mdd（含 base.1.mdd 等分卷）只在同一文件夹内配对；
 * - 该文件夹同时记录为该词典的 [ScannedDictionary.resourceFolderUri]，
 *   详情页只读**这本词典自己文件夹内**的 CSS/JS/PNG/字体散文件，
 *   不会把别的词典（或用户另外发来的文件）当成全局资源。
 *
 * 递归深度有限制，避免误扫整个存储。
 */
class DictionaryFolderScanner(private val context: Context) {

    /** 扫描到的待导入词典。 */
    data class ScannedDictionary(
        val mdxUri: Uri,
        val mdxName: String,
        val mddUris: List<Uri>,
        /** 该词典所在文件夹（SAF 树/文档 URI），供详情页读取自带散文件。 */
        val resourceFolderUri: String,
    )

    /** 扫描文件夹内（含子文件夹）的全部 MDX 并就地配对 MDD；无权限或空文件夹返回空列表。 */
    fun scan(treeUri: Uri): List<ScannedDictionary> {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
        val result = ArrayList<ScannedDictionary>()
        collect(root, treeUri.toString(), depth = 0, result = result)
        return result
    }

    private fun collect(
        directory: DocumentFile,
        folderUri: String,
        depth: Int,
        result: MutableList<ScannedDictionary>,
    ) {
        if (depth > MAX_DEPTH) return
        val children = runCatching { directory.listFiles() }.getOrNull() ?: return
        val files = children.filter { it.isFile }
        val namedMdds = files.mapNotNull { file ->
            val name = file.name ?: return@mapNotNull null
            if (!name.endsWith(MDD_SUFFIX, ignoreCase = true)) return@mapNotNull null
            NamedMdd(file.uri, name)
        }
        files.forEach { mdx ->
            val name = mdx.name ?: return@forEach
            if (!name.endsWith(MDX_SUFFIX, ignoreCase = true)) return@forEach
            val pairedMdds = MddPairing.pair(name, namedMdds) { it.name }
            result += ScannedDictionary(
                mdxUri = mdx.uri,
                mdxName = name,
                mddUris = pairedMdds.map { it.uri },
                resourceFolderUri = folderUri,
            )
        }
        children.filter { it.isDirectory }.forEach { child ->
            collect(child, child.uri.toString(), depth + 1, result)
        }
    }

    private data class NamedMdd(val uri: Uri, val name: String)

    private companion object {
        const val MDX_SUFFIX = ".mdx"
        const val MDD_SUFFIX = ".mdd"
        const val MAX_DEPTH = 4
    }
}
