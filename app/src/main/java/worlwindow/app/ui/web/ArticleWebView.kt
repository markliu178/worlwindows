package worlwindow.app.ui.web

import android.annotation.SuppressLint
import android.net.Uri
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import worlwindow.app.parser.MddResourceProvider
import worlwindow.app.util.AppLog
import java.util.Locale

/**
 * MDX 详情 WebView（需求 十一）。
 *
 * 允许词典自带的 JavaScript（许多词典用 JS 调整排版，如 OALDPEX），
 * 但保持断网：所有子资源都经 [LocalResourceInterceptor] 从当前词典文件夹
 * （CSS/JS/图片/字体）或 MDD 读取，外链与跨词条导航一律拒绝。
 */
@Composable
fun ArticleWebView(
    html: String,
    provider: MddResourceProvider?,
    modifier: Modifier = Modifier,
    // 第 12 层：详情配色跟随主题（自定义底色与亮暗模式）。
    backgroundColor: Color = MaterialTheme.colorScheme.background,
    textColor: Color = MaterialTheme.colorScheme.onBackground,
    linkColor: Color = MaterialTheme.colorScheme.primary,
    /** 点击词条内 sound:// 链接时的回调（由调用方从当前词典 MDD 播放）。 */
    onPlaySound: ((String) -> Unit)? = null,
    /** 点击词条内 entry:// / bword:// 链接时的回调（目标单词）；null 表示不跳转。 */
    onOpenWord: ((String) -> Unit)? = null,
) {
    val document = remember(html, backgroundColor, textColor, linkColor) {
        injectSoundBridge(buildArticleDocument(html, backgroundColor, textColor, linkColor))
    }
    val interceptor = remember(provider) { LocalResourceInterceptor(provider) }
    val soundBridge = remember(onPlaySound) { ArticleBridge(onPlaySound) }
    // 回调不进 key：WebView 不因导航 lambda 重建，但始终调用最新的外部回调。
    val currentOnOpenWord = rememberUpdatedState(onOpenWord)

    // 渲染进程崩溃后的重试：换一个新的 WebView，而不是让系统杀应用。
    var retryKey by remember(provider, onPlaySound) { mutableIntStateOf(0) }
    var rendererGone by remember(provider, onPlaySound) { mutableStateOf(false) }
    val handle = remember(provider, onPlaySound, retryKey) { WebViewHandle() }

    if (rendererGone) {
        Box(modifier = modifier.padding(16.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "页面渲染失败",
                    style = MaterialTheme.typography.titleMedium,
                )
                TextButton(onClick = {
                    rendererGone = false
                    retryKey++
                }) { Text("重新加载") }
            }
        }
    } else {
        // provider / 发音回调变化（切换词典）时重建 WebView，保证资源拦截器与桥接同步更新。
        key(provider, onPlaySound, retryKey) {
            AndroidView(
                modifier = modifier,
                factory = { context ->
                    createWebView(
                        context = context,
                        interceptor = interceptor,
                        soundBridge = soundBridge,
                        handle = handle,
                        onRendererGone = { rendererGone = true },
                        onOpenWord = { word -> currentOnOpenWord.value?.invoke(word) },
                    ).also { it.loadDocument(document) }
                },
                update = { webView ->
                    // 渲染进程崩溃后 WebView 已销毁，重组合期间不得再访问它。
                    if (!handle.isDestroyed && webView.tag != document) {
                        webView.loadDocument(document)
                    }
                },
                onRelease = { webView ->
                    // WebView 生命周期管理（需求 14.5）：离开组合即停止加载并销毁，避免泄漏。
                    handle.destroyOnce(webView)
                },
            )
        }
    }
}

/**
 * WebView 销毁句柄：渲染进程崩溃时由 [WebViewClient.onRenderProcessGone] 先销毁一次，
 * 随后组合离场时 onRelease 还会再调一次；这里保证只销毁一次，避免重复 destroy 崩溃。
 */
private class WebViewHandle {
    private var destroyed = false

    val isDestroyed: Boolean get() = destroyed

    fun destroyOnce(webView: WebView) {
        if (destroyed) return
        destroyed = true
        runCatching {
            webView.stopLoading()
            webView.clearHistory()
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.removeJavascriptInterface(BRIDGE_NAME)
            webView.destroy()
        }
    }
}

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
private fun createWebView(
    context: android.content.Context,
    interceptor: LocalResourceInterceptor,
    soundBridge: ArticleBridge,
    handle: WebViewHandle,
    onRendererGone: () -> Unit,
    onOpenWord: (String) -> Unit,
): WebView = WebView(context).apply {
    addJavascriptInterface(soundBridge, BRIDGE_NAME)
    // 词典自带脚本（如 oaldpex.js）需要执行；脚本读写 localStorage 用于配置记忆。
    settings.javaScriptEnabled = true
    settings.javaScriptCanOpenWindowsAutomatically = false
    settings.domStorageEnabled = true
    settings.allowContentAccess = false
    settings.allowFileAccess = true
    settings.blockNetworkLoads = true
    settings.blockNetworkImage = true
    settings.loadsImagesAutomatically = true
    settings.loadWithOverviewMode = true
    settings.useWideViewPort = true
    settings.builtInZoomControls = true
    settings.displayZoomControls = false
    settings.setSupportZoom(true)
    settings.mediaPlaybackRequiresUserGesture = true
    // 横屏常驻详情每次切卡都会重新加载；不走缓存可减少 WebView 侧的内存驻留。
    settings.cacheMode = WebSettings.LOAD_NO_CACHE
    setBackgroundColor(android.graphics.Color.TRANSPARENT)
    webViewClient = LocalOnlyWebViewClient(
        interceptor = interceptor,
        soundBridge = soundBridge,
        handle = handle,
        onRendererGone = onRendererGone,
        onOpenWord = onOpenWord,
    )
    // 词典脚本的 console 输出与未捕获异常统一进诊断日志。
    webChromeClient = object : android.webkit.WebChromeClient() {
        override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
            DictionaryDiagnostics.log(
                "console",
                "${message.messageLevel()} ${message.message()} @${message.sourceId()}:${message.lineNumber()}",
            )
            return true
        }
    }
}

private fun WebView.loadDocument(document: String) {
    tag = document
    loadDataWithBaseURL(
        LocalResourceInterceptor.BASE_URL,
        document,
        "text/html",
        "utf-8",
        null,
    )
}

/**
 * 词典 HTML 里的音标/例句喇叭常见几种写法：
 * - `<a href="sound://xxx">`、`mdict://sound://xxx`、`sound:xxx`（MDict / 欧路约定）；
 * - `onclick="play('media/xxx.mp3')"` 或词典自带 JS 里 `new Audio('sound://...')`；
 * - `<audio src="...">` / `Audio.src = ...` 后调用 play()。
 *
 * Android WebView 无法播放 `sound://` 这类自定义协议，相对路径音频也不一定
 * 能通过拦截器稳定解码，因此这里注入统一桥接：
 * 1. 捕获阶段监听点击，提取任意属性（含 onclick）里的 sound:// 或音频文件路径；
 * 2. 拦截 HTMLMediaElement.play() 与 play 事件，把 sound:// / 词典音频路由给原生；
 * 3. 原生按当前词典文件夹 / MDD 读取并播放（无资源静音）。
 * 脚本注入在 `<head>` 开头，确保先于词典自带 JS 执行。
 */
private fun injectSoundBridge(document: String): String {
    val script = """
        <script>
        (function () {
          if (window.__wwSoundBridgeInstalled) return;
          window.__wwSoundBridgeInstalled = true;
          var AUDIO_EXT = /\.(?:mp3|wav|ogg|oga|m4a|aac|flac|opus|amr)(?:[?#].*)?${'$'}/i;
          var SOUND_SCHEME = /^(?:sound:\/\/|mdict:\/\/sound:\/\/|gdau:\/\/sound:\/\/|gdau:\/\/|sound:)/i;
          function playNative(value) {
            try {
              if (value && window.WWBridge && WWBridge.playSound) WWBridge.playSound(String(value));
            } catch (err) {}
          }
          function canRouteNative(value) {
            if (!value) return false;
            var v = String(value).trim();
            if (!v) return false;
            if (SOUND_SCHEME.test(v)) return true;
            var lower = v.toLowerCase();
            if (lower.indexOf('http://') === 0 || lower.indexOf('https://') === 0 ||
                lower.indexOf('data:') === 0 || lower.indexOf('blob:') === 0 ||
                lower.indexOf('javascript:') === 0) {
              return false;
            }
            return AUDIO_EXT.test(v);
          }
          function extractSoundValue(text) {
            if (!text) return null;
            var value = String(text);
            var m = value.match(/(sound:\/\/[^'"<>\s)]+|mdict:\/\/sound:\/\/[^'"<>\s)]+|gdau:\/\/sound:\/\/[^'"<>\s)]+|gdau:\/\/[^'"<>\s)]+|sound:[^'"<>\s)]+)/i);
            if (m && canRouteNative(m[1])) return m[1];
            var m2 = value.match(/(?:^|['"(=\s])([^'"<>\s()=]+\.(?:mp3|wav|ogg|oga|m4a|aac|flac|opus|amr))(?=${'$'}|['")\s?#])/i);
            if (m2 && canRouteNative(m2[1])) return m2[1];
            return null;
          }
          function extractSound(node) {
            var attrs = ['href', 'xlink:href', 'data-sound', 'sound', 'data-audio',
              'data-audio-src', 'data-sound-href', 'data-src', 'data-href', 'data-url',
              'src', 'onclick', 'onmousedown', 'onmouseup', 'ontouchstart'];
            for (var i = 0; i < attrs.length; i++) {
              var value = node.getAttribute(attrs[i]);
              if (!value) continue;
              var found = extractSoundValue(value);
              if (found) return found;
            }
            return null;
          }
          document.addEventListener('click', function (e) {
            var node = e.target;
            while (node && node !== document) {
              if (node.nodeType === 1) {
                var sound = extractSound(node);
                if (sound) {
                  e.preventDefault();
                  e.stopPropagation();
                  playNative(sound);
                  return;
                }
              }
              node = node.parentNode;
            }
          }, true);
          function mediaSource(media) {
            if (!media) return '';
            var src = media.currentSrc || media.src || '';
            if (!src && media.getAttribute) src = media.getAttribute('src') || '';
            if (!src && media.querySelector) {
              var source = media.querySelector('source[src]');
              if (source) src = source.getAttribute('src') || '';
            }
            return src;
          }
          document.addEventListener('play', function (e) {
            var media = e.target;
            if (!media || !media.tagName) return;
            var tag = media.tagName.toUpperCase();
            if (tag !== 'AUDIO' && tag !== 'VIDEO') return;
            var src = mediaSource(media);
            if (canRouteNative(src)) {
              try { media.pause(); } catch (err) {}
              playNative(src);
            }
          }, true);
          if (window.HTMLMediaElement && HTMLMediaElement.prototype) {
            var originalPlay = HTMLMediaElement.prototype.play;
            HTMLMediaElement.prototype.play = function () {
              var src = mediaSource(this);
              if (canRouteNative(src)) {
                try { this.pause(); } catch (err) {}
                playNative(src);
                try { return Promise.resolve(); } catch (err) { return undefined; }
              }
              return originalPlay ? originalPlay.apply(this, arguments) : undefined;
            };
          }
          // 诊断：把页面未捕获错误与 warning/error 日志转发到原生日志。
          function diagSend(level, text) {
            try { if (window.WWBridge && WWBridge.log) WWBridge.log(level + ': ' + text); } catch (err) {}
          }
          window.addEventListener('error', function (e) {
            if (!e) return;
            diagSend('window.error', (e.message || '') + ' @' + (e.filename || '') + ':' + (e.lineno || ''));
          }, true);
          window.addEventListener('unhandledrejection', function (e) {
            var reason = e && e.reason ? (e.reason.message || e.reason) : '';
            diagSend('unhandledrejection', String(reason));
          });
          (function () {
            ['warn', 'error'].forEach(function (level) {
              var original = console[level];
              console[level] = function () {
                try {
                  var parts = Array.prototype.map.call(arguments, function (a) {
                    try { return (a && a.stack) ? a.stack : String(a); } catch (err) { return '[obj]'; }
                  });
                  diagSend(level, parts.join(' '));
                } catch (err) {}
                if (original) return original.apply(console, arguments);
              };
            });
          })();
        })();
        </script>
    """.trimIndent()
    // 必须先于词典自己的 JS 执行：优先插到 <head> 开始标签之后。
    val headOpen = Regex("<head\\b[^>]*>", RegexOption.IGNORE_CASE).find(document)
    if (headOpen != null) {
        val insertAt = headOpen.range.last + 1
        return document.substring(0, insertAt) + "\n" + script + "\n" + document.substring(insertAt)
    }
    val lower = document.lowercase(Locale.ROOT)
    val firstScript = lower.indexOf("<script")
    if (firstScript >= 0) {
        return document.substring(0, firstScript) + script + "\n" + document.substring(firstScript)
    }
    return insertBeforeBodyEnd(document, script)
}

/** WebView 中点击 sound:// 链接的桥接对象，同时转发页面诊断日志到原生。 */
@SuppressLint("JavascriptInterface")
private class ArticleBridge(private val onPlaySound: ((String) -> Unit)?) {
    @JavascriptInterface
    fun playSound(url: String) {
        onPlaySound?.invoke(url)
    }

    /** 词典自带 JS 的 console 输出 / 未捕获异常。 */
    @JavascriptInterface
    fun log(message: String) {
        DictionaryDiagnostics.log("js", message)
    }

    /** 页面加载完成后的运行环境探测结果。 */
    @JavascriptInterface
    fun diag(message: String) {
        DictionaryDiagnostics.log("probe", message)
    }
}

/** 所有子资源交给本地拦截器；主框架导航只允许页内锚点。 */
private class LocalOnlyWebViewClient(
    private val interceptor: LocalResourceInterceptor,
    private val soundBridge: ArticleBridge,
    private val handle: WebViewHandle,
    private val onRendererGone: () -> Unit,
    private val onOpenWord: (String) -> Unit,
) : WebViewClient() {

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest,
    ): WebResourceResponse? = interceptor.intercept(request.url.toString())

    override fun onPageFinished(view: WebView, url: String) {
        super.onPageFinished(view, url)
        // 页面脚本已执行完毕，探测词典运行环境并写入诊断日志。
        view.evaluateJavascript(PROBE_SCRIPT, null)
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError,
    ) {
        AppLog.w(
            "WEBVIEW",
            "加载失败 ${request.url}（主框架=${request.isForMainFrame}）" +
                " code=${error.errorCode} ${error.description}",
        )
    }

    /**
     * 渲染进程崩溃（词典 JS 死循环/内存耗尽时常见）：系统默认会直接杀掉整个应用。
     * 这里返回 true 表示自行处理：先安全销毁 WebView，再让界面显示“重新加载”占位。
     */
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        AppLog.e(
            "WEBVIEW",
            "渲染进程结束 didCrash=${detail.didCrash()} " +
                "priority=${detail.rendererPriorityAtExit()}",
        )
        handle.destroyOnce(view)
        onRendererGone()
        return true
    }

    override fun shouldOverrideUrlLoading(
        view: WebView,
        request: WebResourceRequest,
    ): Boolean {
        val url = request.url.toString()
        // 兜底：词典脚本未拦截点击时，导航到 sound:// 也交给原生播放器。
        if (isSoundUrl(url)) {
            soundBridge.playSound(url)
            return true
        }
        // 词条内跳转（entry://word、bword://word）：交给界面打开目标词条。
        val entryWord = entryLinkWord(url)
        if (entryWord != null) {
            AppLog.d("WEBVIEW", "词条内跳转 $url -> $entryWord")
            onOpenWord(entryWord)
            return true
        }
        return !LocalResourceInterceptor.isSamePageAnchor(url)
    }
}

/**
 * 词条内跳转链接解析：MDict 约定 `entry://word`，部分词典用 `bword://word`；
 * 支持 URL 编码与 `#锚点`（锚点暂不支持，只取单词）。非词条链接返回 null。
 */
internal fun entryLinkWord(url: String): String? {
    val match = ENTRY_LINK.find(url.trim()) ?: return null
    val raw = match.groupValues[1].substringBefore('#').trim()
    if (raw.isEmpty()) return null
    return Uri.decode(raw).trim().takeIf { it.isNotEmpty() }
}

private val ENTRY_LINK = Regex("^(?:entry|bword)://(.+)$", RegexOption.IGNORE_CASE)

/** JS 桥接对象名（注入脚本与原生注册共用）。 */
private const val BRIDGE_NAME = "WWBridge"

private val SOUND_URL_REGEX =
    Regex("^(sound://|mdict://sound://|gdau://|sound:)", RegexOption.IGNORE_CASE)

private fun isSoundUrl(url: String): Boolean = SOUND_URL_REGEX.containsMatchIn(url)

/**
 * 页面加载完成后的运行环境探测：把 jQuery / __oaldpexReady / oaldpeResource* 标记、
 * 例句喇叭与例句节点数量、脚本 src 列表写进诊断日志，用于判断词典脚本到底断在哪一步。
 */
private val PROBE_SCRIPT = """
(function () {
  try {
    if (!window.WWBridge || !WWBridge.diag) return;
    function t(name) { try { return typeof window[name]; } catch (e) { return 'err'; } }
    function c(selector) { try { return document.querySelectorAll(selector).length; } catch (e) { return -1; } }
    var scripts = [];
    try {
      var nodes = document.querySelectorAll('script[src]');
      for (var i = 0; i < nodes.length; i++) scripts.push(nodes[i].getAttribute('src'));
    } catch (e) {}
    var info = 'ready=' + t('__oaldpexReady') +
      ' jQuery=' + t('jQuery') + ' dollar=' + t('${'$'}') +
      ' rWord=' + t('oaldpeResourceWord') +
      ' rImage=' + t('oaldpeResourceImage') +
      ' rSentence=' + t('oaldpeResourceSentence') +
      ' rTTS=' + t('oaldpeResourceTTS') +
      ' sound=' + c('a.sound') + ' soundApp=' + c('a.sound.app') +
      ' examples=' + c('ul.examples') + ' exampleLi=' + c('ul.examples > li') +
      ' scripts=[' + scripts.join(' | ') + ']';
    WWBridge.diag(info);
  } catch (e) {
    try { WWBridge.log('probe failed: ' + e); } catch (err) {}
  }
})();
""".trimIndent()

/** MDX 片段补全为完整文档并注入基础可读性样式（配色跟随主题）；已是完整文档则原样渲染。 */
private fun buildArticleDocument(rawHtml: String, background: Color, foreground: Color, link: Color): String {
    val head = rawHtml.trimStart().take(64).lowercase(Locale.ROOT)
    if (head.startsWith("<!doctype") || "<html" in rawHtml.lowercase(Locale.ROOT)) {
        return rawHtml
    }

    return """
        <!DOCTYPE html>
        <html lang="zh-CN">
        <head>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=3">
        <style>
        html, body { background: ${background.toCssHex()}; color: ${foreground.toCssHex()}; }
        body {
            margin: 0; padding: 12px 14px 24px;
            font-size: 16px; line-height: 1.65;
            font-family: system-ui, -apple-system, "Noto Sans CJK SC", sans-serif;
            word-wrap: break-word;
        }
        img, video, audio { max-width: 100%; height: auto; }
        table { max-width: 100%; border-collapse: collapse; }
        td, th { border: 1px solid rgba(128, 128, 128, 0.35); padding: 4px 6px; }
        a { color: ${link.toCssHex()}; }
        </style>
        </head>
        <body>$rawHtml</body>
        </html>
    """.trimIndent()
}

private fun Color.toCssHex(): String =
    "#%06X".format(this.toArgb() and 0xFFFFFF)
