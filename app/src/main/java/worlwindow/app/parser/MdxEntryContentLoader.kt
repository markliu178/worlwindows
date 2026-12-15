package worlwindow.app.parser

import android.net.Uri
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import worlwindow.app.data.local.entity.EntryEntity
import worlwindow.app.data.repository.EntryContentLoader
import worlwindow.app.parser.mdx.MdxArticleParser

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
        val articles = try {
            parser.readArticles(
                Uri.parse(mdxUri),
                entries.map { MdxKeyLocation(it.word, it.articleOffset, it.articleLength) },
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // 文件不可读等整体性失败：全部保持未解析状态，下次使用时再试。
            return emptyList()
        }
        return entries.mapIndexed { index, entry ->
            val article = articles.getOrNull(index) ?: return@mapIndexed entry
            entry.withParsedArticle(article)
        }
    }

    private fun EntryEntity.withParsedArticle(article: String): EntryEntity {
        val parsed = MdxArticleParser.parse(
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
            partOfSpeech = parsed.partOfSpeech,
            soundRefsJson = JSONArray(MdxArticleParser.soundRefs(article)).toString(),
            contentParsed = true,
        )
    }
}
