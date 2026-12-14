package worlwindow.app.parser

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import worlwindow.app.parser.mdd.MddPairing

/**
 * 词典文件夹扫描器（需求变更：文件夹式导入）。
 *
 * 用户选择一个文件夹后，软件将其识别为“词典文件夹”：
 * 文件夹内所有 .mdx 文件各为一本词典，同名 .mdd（含 demo.1.mdd 分卷）
 * 自动配对，无需逐本选择导入。
 *
 * 只扫描所选文件夹本层，不递归子文件夹。
 */
class DictionaryFolderScanner(private val context: Context) {

    /** 扫描到的待导入词典。 */
    data class ScannedDictionary(
        val mdxUri: Uri,
        val mdxName: String,
        val mddUris: List<Uri>,
    )

    /** 扫描文件夹内的全部 MDX 并配对 MDD；无权限或空文件夹返回空列表。 */
    fun scan(treeUri: Uri): List<ScannedDictionary> {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
        val files = root.listFiles().filter { it.isFile }
        val namedMdds = files.mapNotNull { file ->
            val name = file.name ?: return@mapNotNull null
            if (!name.endsWith(MDD_SUFFIX, ignoreCase = true)) return@mapNotNull null
            NamedMdd(file.uri, name)
        }
        return files.mapNotNull { mdx ->
            val name = mdx.name ?: return@mapNotNull null
            if (!name.endsWith(MDX_SUFFIX, ignoreCase = true)) return@mapNotNull null
            val pairedMdds = MddPairing.pair(name, namedMdds) { it.name }
            ScannedDictionary(
                mdxUri = mdx.uri,
                mdxName = name,
                mddUris = pairedMdds.map { it.uri },
            )
        }
    }

    private data class NamedMdd(val uri: Uri, val name: String)

    private companion object {
        const val MDX_SUFFIX = ".mdx"
        const val MDD_SUFFIX = ".mdd"
    }
}
