package worlwindow.app.parser

import android.net.Uri
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import worlwindow.app.data.local.entity.EntryContentFlags
import worlwindow.app.data.local.entity.EntryEntity
import worlwindow.app.data.repository.EntryContentLoader
import worlwindow.app.parser.mdx.MdxArticleParser
import worlwindow.app.util.AppLog

/**
 * 按需正文解析（索引导入的配套实现）。
 *
 * 只打开一次 MDX、解析一次文件头，按每条词条的记录位置读取原文并提取
 * 音标 / 中文释义 / 例句 / 词性 / sound:// 音频引用；不再把原文整库存入数据库。
 */
class MdxEntryContentLoader(
    private val parser: MdxParser,
) : EntryContentLoader {

    override suspend fun load(mdxUri: String, entries: List<EntryEntity>): List<EntryEntity> {
        if (entries.isEmpty()) return emptyList()
        val readStartedAt = System.currentTimeMillis()
        val articles = try {
            parser.readArticles(
                Uri.parse(mdxUri),
                entries.map { MdxKeyLocation(it.word, it.articleOffset, it.articleLength) },
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // 文件不可读等整体性失败：全部保持未解析状态，下次使用时再试。
            AppLog.w(
                TAG,
                "读取正文失败 ${entries.size} 条: ${error.message ?: error.javaClass.simpleName}",
            )
            return emptyList()
        }
        val readMs = System.currentTimeMillis() - readStartedAt
        var parseMs = 0L
        val result = entries.mapIndexed { index, entry ->
            val article = articles.getOrNull(index) ?: return@mapIndexed entry
            val parseStartedAt = System.currentTimeMillis()
            try {
                entry.withParsedArticle(article)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                // 单条异常 HTML 不影响其余词条，本行保持未解析（下次再试）。
                entry
            } finally {
                parseMs += System.currentTimeMillis() - parseStartedAt
            }
        }
        // 慢批日志分段：区分 SAF 读取与正文解析，定位“查词突然要等很久”。
        if (readMs + parseMs >= SLOW_BATCH_MS) {
            AppLog.d(TAG, "解析 ${entries.size} 条慢：读取 ${readMs}ms，解析 ${parseMs}ms")
        }
        return result
    }

    /**
     * 展示专用：只读原文并识别重定向，不做任何字段提取。
     *
     * 返回的 rawHtml / redirectTarget 只是内存副本，调用方不写回数据库。
     */
    override suspend fun loadForDisplay(
        mdxUri: String,
        entries: List<EntryEntity>,
    ): List<EntryEntity> {
        if (entries.isEmpty()) return emptyList()
        // 已有原文的旧数据不重复读文件。
        val pending = entries.indices.filter { entries[it].rawHtml.isBlank() }
        val articles: Map<Int, String> = if (pending.isEmpty()) {
            emptyMap()
        } else {
            val read: List<String> = try {
                parser.readArticles(
                    Uri.parse(mdxUri),
                    pending.map { index ->
                        val entry = entries[index]
                        MdxKeyLocation(entry.word, entry.articleOffset, entry.articleLength)
                    },
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // 文件不可读：保持原样，详情页显示旧数据或跳过。
                emptyList()
            }
            pending.mapIndexedNotNull { position, index ->
                read.getOrNull(position)?.let { index to it }
            }.toMap()
        }
        return entries.mapIndexed { index, entry ->
            val article = articles[index] ?: entry.rawHtml
            if (article.isBlank()) return@mapIndexed entry
            val redirect = entry.redirectTarget
                ?: MdxArticleParser.redirectTarget(article)
            // rawHtml 只在内存副本中填充：详情页据此渲染，不落库。
            entry.copy(rawHtml = article, redirectTarget = redirect)
        }
    }

    /**
     * 内容检查：只给词条打上“已检查 / 纯跳转”结论，不提取释义、不写回数据库。
     *
     * - 已解析过的词条直接使用库内 redirectTarget（权威结论），不再读 MDX；
     * - 其余词条按记录位置批量读取原文后检查；读不到的词条保持未检查，下次再试。
     */
    override suspend fun inspect(mdxUri: String, entries: List<EntryEntity>): List<EntryEntity> {
        if (entries.isEmpty()) return emptyList()
        // 只有“未解析且没有原文”的词条需要读 MDX（旧版本导入的数据可能还留着原文）。
        val pendingIndices = entries.indices.filter {
            !entries[it].contentParsed && entries[it].rawHtml.isBlank()
        }
        val articles: Map<Int, String> = if (pendingIndices.isEmpty()) {
            emptyMap()
        } else {
            val read = try {
                parser.readArticles(
                    Uri.parse(mdxUri),
                    pendingIndices.map { index ->
                        val entry = entries[index]
                        MdxKeyLocation(entry.word, entry.articleOffset, entry.articleLength)
                    },
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // 文件不可读等整体性失败：整批保持未检查，下次再试。
                emptyList()
            }
            pendingIndices.mapIndexedNotNull { position, index ->
                read.getOrNull(position)?.let { index to it }
            }.toMap()
        }
        return entries.mapIndexed { index, entry ->
            if (entry.contentParsed) {
                // 已解析词条的跳转结论已在库里；保留其它已检查位（如中文）。
                entry.copy(
                    contentFlags = (entry.contentFlags and EntryContentFlags.HAS_CHINESE) or
                        EntryContentFlags.CHECKED or
                        (if (entry.redirectTarget.isNullOrBlank()) 0 else EntryContentFlags.REDIRECT),
                )
            } else {
                val article = articles[index] ?: entry.rawHtml.takeIf { it.isNotBlank() }
                if (article == null) entry else entry.copy(contentFlags = inspectFlags(entry.word, article))
            }
        }
    }

    /** 检查一条原文：是否纯跳转（引用式跳转只对短词条完整确认，见 [MdxArticleParser.jumpTarget]）。 */
    private fun inspectFlags(word: String, article: String): Int {
        val redirect = MdxArticleParser.jumpTarget(word, article) != null
        return EntryContentFlags.CHECKED or (if (redirect) EntryContentFlags.REDIRECT else 0)
    }

    private fun EntryEntity.withParsedArticle(article: String): EntryEntity {
        // MDict 重定向词条：正文形如 `@@@LINK=目标词`，本身没有释义。
        // 记录目标词（查词时由数据层跳到真正词条），不再做无意义的释义提取。
        val redirect = MdxArticleParser.redirectTarget(article)
        if (redirect != null) {
            return copy(redirectTarget = redirect, contentParsed = true)
        }
        val (parsed, exampleAudio) = MdxArticleParser.parseWithAudio(
            word = word,
            rawHtml = article,
            articleOffset = articleOffset,
            articleLength = articleLength,
        )
        return copy(
            phoneticUk = parsed.phoneticUk,
            phoneticUs = parsed.phoneticUs,
            definitionsJson = JSONArray(parsed.definitions).toString(),
            examplesJson = JSONArray(parsed.examples).toString(),
            exampleAudioJson = JSONObject(exampleAudio).toString(),
            partOfSpeech = parsed.partOfSpeech,
            soundRefsJson = JSONArray(MdxArticleParser.soundRefs(article)).toString(),
            soundRefsByWordJson = JSONObject(MdxArticleParser.soundRefsByWord(article)).toString(),
            phoneticsByWordJson = JSONObject(
                MdxArticleParser.phoneticsByWord(article).mapValues { (_, phonetic) ->
                    JSONObject().apply {
                        phonetic.uk?.let { put("uk", it) }
                        phonetic.us?.let { put("us", it) }
                    }
                },
            ).toString(),
            contentParsed = true,
            // 只有引用、没有独立释义的词条（Refer to X / 参见 X / entry://X）
            // 与 @@@LINK= 一样记录目标词，查词/学习时由数据层跟随。
            redirectTarget = MdxArticleParser.referenceTarget(word, parsed.definitions, article),
        )
    }

    private companion object {
        const val TAG = "MDX"

        /** 单批读取+解析超过该耗时才写分段日志（正常只需几十毫秒）。 */
        const val SLOW_BATCH_MS = 300L
    }
}
