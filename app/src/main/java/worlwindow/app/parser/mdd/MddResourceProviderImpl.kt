package worlwindow.app.parser.mdd

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import worlwindow.app.parser.MddResourceProvider
import worlwindow.app.parser.mdx.MdxParseException
import worlwindow.app.parser.mdx.openMdictInput
import worlwindow.app.parser.mdx.withMdictChannel
import java.io.FilterInputStream
import java.io.InputStream

/** 单个 MDD 的按需资源读取器。 */
class MddResourceProviderImpl(
    context: Context,
    private val uri: Uri,
) : MddResourceProvider {
    private val appContext = context.applicationContext
    private val indexMutex = Mutex()
    @Volatile
    private var cachedIndex: MddIndex? = null

    override suspend fun listFiles(): List<String> = requireIndex().listFiles()

    /**
     * 只校验文件头、校验和与索引块布局，不读取全部文件名。
     * 导入时用它代替 [listFiles]：带大量音频/图片的 MDD 不再因建全量索引拖慢导入。
     */
    suspend fun validate() {
        withContext(Dispatchers.IO) {
            withMdictChannel(appContext, uri) { channel -> MddIndex.validate(channel) }
        }
    }

    override suspend fun open(name: String): InputStream? {
        val index = requireIndex()
        if (index.find(name) == null) return null
        return withContext(Dispatchers.IO) {
            val input = openMdictInput(appContext, uri)
            try {
                val resource = index.open(input.channel, name) ?: throw MdxParseException()
                object : FilterInputStream(resource) {
                    override fun close() {
                        runCatching { super.close() }
                        input.close()
                    }
                }
            } catch (error: Exception) {
                runCatching { input.close() }
                throw error
            }
        }
    }

    private suspend fun requireIndex(): MddIndex = withContext(Dispatchers.IO) {
        cachedIndex ?: indexMutex.withLock {
            cachedIndex ?: withMdictChannel(appContext, uri) { channel ->
                MddIndex.read(channel)
            }.also { cachedIndex = it }
        }
    }
}

/** 按 base MDD、.1.mdd、.2.mdd… 的顺序合并查找，所有分卷均可命中。 */
class CompositeMddResourceProvider(
    private val providers: List<MddResourceProvider>,
) : MddResourceProvider {
    override suspend fun listFiles(): List<String> {
        val result = LinkedHashMap<String, String>()
        providers.forEach { provider ->
            provider.listFiles().forEach { name ->
                result.putIfAbsent(MddIndex.normalizeName(name), name)
            }
        }
        return result.values.toList()
    }

    override suspend fun open(name: String): InputStream? {
        // 1. 先在所有来源中做精确匹配：文件夹里的近似名兜底不得挡住 MDD/其它分卷中
        //    同名资源的真实匹配（例如 oaldpex 的 oaldpex_sen.js 常在 MDD 内）。
        providers.forEach { provider ->
            provider.openExact(name)?.let { return it }
        }
        // 2. 精确匹配全部落空后，再做近似名兜底（仅文件夹提供者会用到）。
        providers.forEach { provider ->
            provider.open(name)?.let { return it }
        }
        return null
    }
}
