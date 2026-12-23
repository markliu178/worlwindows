package worlwindow.app.ui.web

import java.util.Locale

/**
 * 详情页图片资源名的候选生成。
 *
 * 词典 HTML 里的图片名是最初的英文名（如 `fullsize_vehicles_cars.png`），
 * 词典脚本会把它改成翻译版路径（如 `simplified/fullsize_vehicles_cars_simplified.png`），
 * 而 MDD / 词典文件夹中的实际资源可能只存在其中一种，甚至带目录或不同扩展名。
 * 因此按命中概率分两轮生成候选：
 *
 * 1. 主名：原样 → 去目录和 `_simplified`（通常就是 data-src）→ 只去 `_simplified` → 只去目录；
 * 2. 扩展名变体：主名全部落空后，再换 png/jpg/webp 等常见图片后缀。
 *
 * 只生成候选、不读取资源，便于单元测试。
 */
internal fun imageCandidateRounds(name: String): List<List<String>> {
    val primary = imagePrimaryNames(name)
    // 扩展名变体只对最有价值的两个名字做：原图名与翻译版名（均已去目录）。
    val variants = imageExtensionVariants(imageSuffixes(name)).filterNot { it in primary }
    return listOf(primary, variants).filter { it.isNotEmpty() }
}

/** 第一轮候选：原样、去掉目录与 `_simplified` 的组合，按命中概率排序。 */
internal fun imagePrimaryNames(name: String): List<String> {
    val basename = name.substringAfterLast('/')
    return linkedSetOf(
        name,
        withoutSimplifiedSuffix(basename),
        withoutSimplifiedSuffix(name),
        basename,
    ).toList()
}

/** 唯一后缀匹配用的名字：先试原图（data-src），再试翻译版。 */
internal fun imageSuffixes(name: String): List<String> {
    val basename = name.substringAfterLast('/')
    return linkedSetOf(withoutSimplifiedSuffix(basename), basename).toList()
}

private fun imageExtensionVariants(names: List<String>): List<String> {
    val result = mutableListOf<String>()
    names.forEach { variant ->
        val stem = variant.substringBeforeLast('.', variant)
        val extension = variant.substringAfterLast('.', "")
        IMAGE_EXTENSIONS
            .filter { !it.equals(extension, ignoreCase = true) }
            .forEach { result += "$stem.$it" }
    }
    return result.distinct()
}

/** `simplified/thumb_x_simplified.png` → `thumb_x.png`；没有该后缀时原样返回。 */
private fun withoutSimplifiedSuffix(value: String): String {
    val stem = value.substringBeforeLast('.', value)
    val extension = value.substringAfterLast('.', "")
    if (extension.isEmpty() || !SIMPLIFIED_SUFFIX.containsMatchIn(stem)) return value
    return SIMPLIFIED_SUFFIX.replace(stem, "") + "." + extension
}

internal fun isImageResourceName(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase(Locale.ROOT) in IMAGE_EXTENSIONS

internal val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "webp", "svg", "bmp")

/** OALDPE 简体资源名的后缀：`thumb_x_simplified.png` → `thumb_x.png`。 */
private val SIMPLIFIED_SUFFIX = Regex("_simplified$", RegexOption.IGNORE_CASE)
