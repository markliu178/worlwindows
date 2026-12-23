package worlwindow.app.ui.web

import android.net.Uri
import java.util.Locale

/**
 * 词典文件夹中的 JS 脚本自动装配与运行环境预置。
 *
 * 有些 MDX 词条 HTML 不包含 `<script src="xxx.js">`，但词典文件夹里带有自己的
 * JS（例如 oaldpex.js），提供折叠、切换、例句发音等交互；oaldpex.js 还额外要求
 * 页面预先准备好 `window.__oaldpexReady`、jQuery 以及离线资源标记
 * （oaldpeResourceWord / Image / Sentence / TTS）。
 *
 * 这里在词条 HTML 中：
 * - 头部预置最小运行环境（不覆盖词典脚本自己已定义的值）；
 * - 自动注入文件夹内未引用的依赖库（jquery 等）与词典脚本：
 *   - 依赖库插到第一个现有 script 之前，保证词典脚本执行时 `$` 已存在；
 *   - 词典脚本插到 </body> 之前，保证伪页脚等占位模板已进入 DOM；
 * - 已在 HTML 中通过可用相对路径引用的脚本不重复注入。
 */
fun enhanceDictionaryArticle(
    html: String,
    dictionaryName: String,
    mddUris: String,
    folderFiles: List<String>,
    preferBritishExamples: Boolean = true,
): String {
    val withPrelude = injectDictionaryPrelude(html, mddUris, preferBritishExamples)
    val scripts = selectDictionaryScriptsToInject(folderFiles, dictionaryName, html)
    if (scripts.isEmpty()) return withPrelude
    val dependencies = scripts.filter(::isDependencyScript)
    val mainScripts = scripts.filterNot(::isDependencyScript)
    var enhanced = withPrelude
    if (dependencies.isNotEmpty()) {
        enhanced = injectBeforeFirstScriptOrStart(enhanced, scriptTags(dependencies))
    }
    if (mainScripts.isNotEmpty()) {
        enhanced = insertBeforeBodyEnd(enhanced, "\n" + scriptTags(mainScripts) + "\n")
    }
    return enhanced
}

/**
 * 从文件夹散文件里挑出需要注入的 JS 脚本。
 * - 依赖库（jquery / zepto）即使名称不匹配也会带上；
 * - 其余优先选择与词典名匹配的脚本，无匹配时回退为该文件夹内全部未引用的 JS。
 */
fun selectDictionaryScriptsToInject(
    folderFiles: List<String>,
    dictionaryName: String,
    html: String,
): List<String> {
    val scripts = folderFiles
        .map { it.replace('\\', '/').trimStart('/') }
        .filter { it.isNotBlank() && it.endsWith(".js", ignoreCase = true) }
        .distinctBy { it.lowercase(Locale.ROOT) }
    if (scripts.isEmpty()) return emptyList()

    // 已被词条 HTML 通过可用的相对路径 / BASE_URL 引用的脚本不重复注入；
    // 外链或指向设备绝对路径（无法被本地拦截器读取）的引用不算已加载。
    val referencedNames = SCRIPT_SRC.findAll(html).mapNotNull { match ->
        val raw = match.groupValues[1].trim()
        val lower = raw.lowercase(Locale.ROOT)
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("//")) {
            return@mapNotNull null
        }
        if (lower.startsWith("file://") &&
            !lower.startsWith(LocalResourceInterceptor.BASE_URL)
        ) {
            return@mapNotNull null
        }
        Uri.decode(raw.substringBefore('#').substringBefore('?'))
            .replace('\\', '/')
            .trimStart('/')
            .removePrefix("./")
            .substringAfterLast('/')
            .lowercase(Locale.ROOT)
            .takeIf { it.isNotEmpty() }
    }.toSet()
    val unreferenced = scripts.filterNot { script ->
        script.substringAfterLast('/').lowercase(Locale.ROOT) in referencedNames
    }
    if (unreferenced.isEmpty()) return emptyList()

    val dependencies = unreferenced.filter(::isDependencyScript)
    val dictionary = dictionaryName.lowercase(Locale.ROOT)
    val dictTokens = dictionary
        .split(NON_ALNUM)
        .filter { it.length >= 3 }
    val matched = unreferenced.filterNot(::isDependencyScript).filter { script ->
        val fileName = script.substringAfterLast('/')
        val stem = fileName.substringBeforeLast('.', fileName).lowercase(Locale.ROOT)
        if (stem.isEmpty()) return@filter false
        dictionary.contains(stem) || dictTokens.any { token ->
            token.contains(stem) || stem.contains(token)
        }
    }
    val others = unreferenced.filterNot(::isDependencyScript)
    return (dependencies + matched.ifEmpty { others }).distinct()
}

private fun isDependencyScript(script: String): Boolean {
    val fileName = script.substringAfterLast('/')
    val stem = fileName.substringBeforeLast('.', fileName).lowercase(Locale.ROOT)
    return DEPENDENCY_SCRIPT.matches(stem) || stem.contains("jquery") || stem == "zepto"
}

/**
 * 注入词典脚本运行环境（放在所有现有脚本之前）：
 * - `__oaldpexReady`：oaldpex.js 未检测到会直接 throw，导致例句喇叭/例句发音全部不生效；
 * - `oaldpeResource*`：oaldpex.js 用它们判断离线资源是否存在。缺失时它会退回在线发音
 *   （oxford 外链 / Edge TTS WebSocket），在断网 WebView 中必然无声。这里按当前词典
 *   实际配对的 oaldpex.1/2/3.mdd 分卷设置对应离线标记。
 */
private fun injectDictionaryPrelude(
    html: String,
    mddUris: String,
    preferBritishExamples: Boolean,
): String {
    val volumes = mddVolumeIndexes(mddUris)
    val accent = if (preferBritishExamples) "uk" else "us"
    val js = buildString {
        append("(function(){try{")
        append("if(!window.__oaldpexReady)window.__oaldpexReady=true;")
        if (1 in volumes) {
            append("if(typeof window.oaldpeResourceWord==='undefined')window.oaldpeResourceWord=true;")
            append("if(typeof window.oaldpeResourceImage==='undefined')window.oaldpeResourceImage=true;")
        }
        if (2 in volumes) {
            append("if(typeof window.oaldpeResourceSentence==='undefined')window.oaldpeResourceSentence=true;")
        }
        if (3 in volumes) {
            append("if(typeof window.oaldpeResourceTTS==='undefined')window.oaldpeResourceTTS=true;")
        }
        // 例句喇叭口音：oaldpex.js 初始化后再覆盖 pron 属性（只作用于 OALDPE 页面）。
        append("function wwApplyExampleAccent(){try{var el=document.querySelector('.oaldpex');")
        append("if(el)el.setAttribute('pron','$accent');}catch(e){}}")
        append("if(document.readyState==='loading'){")
        append("document.addEventListener('DOMContentLoaded',wwApplyExampleAccent);")
        append("}else{wwApplyExampleAccent();}")
        append("}catch(e){}})();")
    }
    return insertIntoHeadOrStart(html, "<script>\n$js\n</script>\n")
}

private fun mddVolumeIndexes(mddUris: String): Set<Int> {
    val result = mutableSetOf<Int>()
    mddUris.lines().forEach { line ->
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return@forEach
        val name = Uri.decode(trimmed)
            .replace('\\', '/')
            .substringAfterLast('/')
            .lowercase(Locale.ROOT)
        val match = MDD_VOLUME.find(name) ?: return@forEach
        match.groupValues[1].toIntOrNull()?.let(result::add)
    }
    return result
}

private fun scriptTags(scripts: List<String>): String = scripts.joinToString("\n") { script ->
    val encodedPath = script.split('/').joinToString("/") { segment -> Uri.encode(segment) }
    "<script src=\"$encodedPath\"></script>"
}

/** 插到第一个现有 `<script>` 之前；没有 script 时插到 `<head>` 末尾或文档最前。 */
private fun injectBeforeFirstScriptOrStart(document: String, snippet: String): String {
    val lower = document.lowercase(Locale.ROOT)
    val firstScript = lower.indexOf("<script")
    if (firstScript >= 0) {
        return document.substring(0, firstScript) + snippet + "\n" + document.substring(firstScript)
    }
    val headOpen = Regex("<head\\b[^>]*>", RegexOption.IGNORE_CASE).find(document)
    if (headOpen != null) {
        val insertAt = headOpen.range.last + 1
        return document.substring(0, insertAt) + "\n" + snippet + "\n" + document.substring(insertAt)
    }
    val bodyOpen = Regex("<body\\b[^>]*>", RegexOption.IGNORE_CASE).find(document)
    if (bodyOpen != null) {
        val insertAt = bodyOpen.range.last + 1
        return document.substring(0, insertAt) + "\n" + snippet + "\n" + document.substring(insertAt)
    }
    return snippet + document
}

/** 插到 `<head>` 开始标签之后；没有 head 时插到第一个 script 之前或文档最前。 */
internal fun insertIntoHeadOrStart(document: String, snippet: String): String {
    val headOpen = Regex("<head\\b[^>]*>", RegexOption.IGNORE_CASE).find(document)
    if (headOpen != null) {
        val insertAt = headOpen.range.last + 1
        return document.substring(0, insertAt) + "\n" + snippet + document.substring(insertAt)
    }
    val lower = document.lowercase(Locale.ROOT)
    val firstScript = lower.indexOf("<script")
    if (firstScript >= 0) {
        return document.substring(0, firstScript) + snippet + document.substring(firstScript)
    }
    return snippet + document
}

/** 在最后一个 `</body>` 前插入片段；没有 body 结束标签时追加到末尾。 */
internal fun insertBeforeBodyEnd(document: String, snippet: String): String {
    val index = document.lowercase(Locale.ROOT).lastIndexOf("</body>")
    return if (index >= 0) {
        document.substring(0, index) + snippet + document.substring(index)
    } else {
        document + snippet
    }
}

private val NON_ALNUM = Regex("[^a-z0-9]+")
private val DEPENDENCY_SCRIPT = Regex("(?:^|[._-])(?:jquery|zepto)(?:$|[._-])")
private val MDD_VOLUME = Regex("\\.(\\d+)\\.mdd$")
private val SCRIPT_SRC = Regex(
    "<script\\b[^>]*\\bsrc\\s*=\\s*[\"']([^\"']+)[\"']",
    RegexOption.IGNORE_CASE,
)
