package worlwindow.app.ui.web

import android.annotation.SuppressLint
import android.net.Uri
import android.view.View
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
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
    /** 词典名：只用于资源诊断日志（详情页同时渲染多本词典）。 */
    dictionaryName: String = "",
    // 第 12 层：详情配色跟随主题（自定义底色与亮暗模式）。
    backgroundColor: Color = MaterialTheme.colorScheme.background,
    textColor: Color = MaterialTheme.colorScheme.onBackground,
    linkColor: Color = MaterialTheme.colorScheme.primary,
    /** 点击词条内 sound:// 链接时的回调（由调用方从当前词典 MDD 播放）。 */
    onPlaySound: ((String) -> Unit)? = null,
    /** 点击词条内 entry:// / bword:// 链接时的回调（目标单词）；null 表示不跳转。 */
    onOpenWord: ((String) -> Unit)? = null,
    /**
     * 是否显示。false 时 WebView 设为 INVISIBLE：仍参与测量、加载与布局，
     * 只是不绘制、不接收触摸，供详情页预热其它词典的 WebView。
     */
    visible: Boolean = true,
    /** 页面加载完成回调：预热队列据此保证一次只加载一本词典。 */
    onPageFinished: (() -> Unit)? = null,
) {
    // 深色模式与全局主题读取同一个结果（由主题背景亮度判断，自定义底色也正确）。
    val darkMode = MaterialTheme.colorScheme.background.luminance() < 0.5f
    // 文档拼装是多遍大字符串正则：放到后台线程，避免切换词典/进入详情时卡主线程。
    val document by produceState<String?>(
        initialValue = null,
        html,
        backgroundColor,
        textColor,
        linkColor,
        darkMode,
    ) {
        value = withContext(Dispatchers.Default) {
            // 先修复转换器生成的 <audio>/<video> 标记，再单遍替换发音图标，
            // 最后包成完整文档：不依赖图片加载结果，也没有二次正则扫描。
            var built = prepareSpeakerIcons(rewriteMediaTags(html, darkMode), darkMode)
            built = buildArticleDocument(built, backgroundColor, textColor, linkColor, darkMode)
            built = injectBaseStyle(built, backgroundColor, textColor, darkMode)
            built = injectSoundBridge(built)
            val ownDarkMode = hasOwnDarkMode(built)
            if (ownDarkMode) {
                // 词典自带暗色模式（如 oaldpex）：交给词典自己按 App 模式切换，
                // 不再叠加我们的整页反色，避免双重处理。
                built = injectOwnDarkModeHint(built, darkMode)
            } else if (darkMode) {
                built = injectDarkModeFix(built, backgroundColor)
            }
            built
        }
    }
    val interceptor = remember { LocalResourceInterceptor(provider, dictionaryName) }
    val soundBridge = remember { ArticleBridge() }
    // 拦截器与桥接在 WebView 生命周期内保持不变，依赖原地更新：
    // 切换词典只重载文档，不再重建 WebView（重建会触发 WebView 绘制层异常）。
    SideEffect {
        interceptor.provider = provider
        interceptor.label = dictionaryName
        soundBridge.onPlaySound = onPlaySound
    }
    // 回调不进 key：WebView 不因导航 lambda 重建，但始终调用最新的外部回调。
    val currentOnOpenWord = rememberUpdatedState(onOpenWord)
    val currentOnPageFinished = rememberUpdatedState(onPageFinished)

    // 渲染进程崩溃后的重试：换一个新的 WebView，而不是让系统杀应用。
    var retryKey by remember { mutableIntStateOf(0) }
    var rendererGone by remember { mutableStateOf(false) }
    val handle = remember(retryKey) { WebViewHandle() }

    val readyDocument = document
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
    } else if (readyDocument != null) {
        key(retryKey) {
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
                        onPageFinished = { currentOnPageFinished.value?.invoke() },
                    ).also { webView ->
                        webView.visibility = if (visible) View.VISIBLE else View.INVISIBLE
                        AppLog.v(TAG, "创建 WebView（HTML ${html.length} 字，retry=$retryKey）")
                        webView.loadDocument(readyDocument)
                    }
                },
                update = { webView ->
                    // 渲染进程崩溃后 WebView 已销毁，重组合期间不得再访问它。
                    if (!handle.isDestroyed) {
                        webView.visibility = if (visible) View.VISIBLE else View.INVISIBLE
                        if (webView.tag != readyDocument) {
                            AppLog.v(TAG, "重载文档（HTML ${readyDocument.length} 字）")
                            webView.loadDocument(readyDocument)
                        }
                    }
                },
                onRelease = { webView ->
                    AppLog.v(TAG, "释放 WebView")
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
    /** 创建时刻，用于记录页面加载总耗时。 */
    val createdAt: Long = android.os.SystemClock.uptimeMillis()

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
    onPageFinished: () -> Unit,
): WebView = WebView(context).apply {
    addJavascriptInterface(soundBridge, BRIDGE_NAME)
    // 词典自带脚本（如 oaldpex.js）需要执行；脚本读写 localStorage 用于配置记忆。
    settings.javaScriptEnabled = true
    settings.javaScriptCanOpenWindowsAutomatically = false
    settings.domStorageEnabled = true
    settings.allowContentAccess = false
    settings.allowFileAccess = true
    settings.blockNetworkLoads = true
    // 不要开 blockNetworkImage：实测它会把 file:// 图片也拦掉（<img> 永远 pending，
    // 请求根本不发到拦截器）。断网已由 blockNetworkLoads 与拦截器保证。
    settings.blockNetworkImage = false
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
        onPageFinished = onPageFinished,
    )
    // 词典脚本的 console 输出统一进诊断日志，但只保留警告/错误：
    // 普通 LOG 一行就是几百字符，会把真正有用的信息淹没。
    webChromeClient = object : android.webkit.WebChromeClient() {
        override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
            val level = message.messageLevel()
            if (level != android.webkit.ConsoleMessage.MessageLevel.WARNING &&
                level != android.webkit.ConsoleMessage.MessageLevel.ERROR
            ) {
                return true
            }
            DictionaryDiagnostics.log(
                "console",
                "$level ${message.message().take(MAX_CONSOLE_LOG_CHARS)} " +
                    "@${message.sourceId()}:${message.lineNumber()}",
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

/**
 * 基础样式：所有词条文档（含自带 `<html>` 的完整文档）都注入。
 *
 * - `html/body` 使用主题背景色，避免 WebView 透明背景透出应用的半透明白色遮罩；
 * - 浅色模式给出主题前景色；深色模式不预设文字色，由 [injectDarkModeFix] 反转原配色；
 * - 喇叭类图片加载失败时替换为内置喇叭字符，不再显示破图。
 */
private fun injectBaseStyle(
    document: String,
    background: Color,
    foreground: Color,
    darkMode: Boolean,
): String {
    val colorRule = if (darkMode) "" else " color: ${foreground.toCssHex()};"
    val ukSpeakerColor = if (darkMode) UK_DARK_COLOR else UK_COLOR
    val usSpeakerColor = if (darkMode) US_DARK_COLOR else US_COLOR
    val style = """
        <style id="ww-base-style">
        html, body { background: ${background.toCssHex()};$colorRule }
        .ww-speaker-fallback {
          display: inline-block; margin: 0 .1em;
          color: $ukSpeakerColor; vertical-align: -0.1em;
        }
        /* 我们已经插入图标：关掉词典 CSS 自带的伪元素喇叭，避免一链接两个图标。 */
        a.ww-speaker-filled::before,
        a.ww-speaker-filled::after { content: none !important; }
        /* LDOCE6++ 词频圆点（.level 内的 ●/○）：词典 CSS 为 font-size:160%，在 WebView 中
           圆点直径约放大一倍；由下方脚本识别纯圆点文本后打标，缩到欧路词典的显示尺寸与间距。 */
        .ww-freq-dots {
          font-size: 80% !important;
          letter-spacing: .5em !important;
          line-height: 1 !important;
        }
        </style>
    """.trimIndent()
    val script = """
        <script>
        (function () {
          if (window.__wwSpeakerFallbackInstalled) return;
          window.__wwSpeakerFallbackInstalled = true;
          try { if (window.WWBridge && WWBridge.diag) WWBridge.diag('speaker fallback installed'); } catch (e) {}
          var SPEAKER_SVG = '$SPEAKER_ICON_SVG';
          var UK_SPEAKER_COLOR = '$ukSpeakerColor';
          var US_SPEAKER_COLOR = '$usSpeakerColor';
          function speakerColor(img) {
            var ctx = img.getAttribute('src') || '';
            var node = img;
            for (var depth = 0; node && node.nodeType === 1 && depth < 4; depth++, node = node.parentNode) {
              ctx += ' ' + (node.getAttribute('href') || '') +
                ' ' + (node.className ? String(node.className) : '');
            }
            return /(pron-us|us_pron|_us_|\/us\/|\bame\b|american)/i.test(ctx)
              ? US_SPEAKER_COLOR : UK_SPEAKER_COLOR;
          }
          // 只给纯 ●/○ 文本的 .level 节点打标，避免误伤其它词典的同名等级标签。
          var FREQ_DOTS = /^[●○•◦\s]+${'$'}/;
          function tagFreqDots() {
            var nodes = document.querySelectorAll('.level');
            for (var i = 0; i < nodes.length; i++) {
              var text = (nodes[i].textContent || '').trim();
              if (text && FREQ_DOTS.test(text)) nodes[i].classList.add('ww-freq-dots');
            }
          }
          function speakerContext(img) {
            var node = img;
            for (var depth = 0; node && node.nodeType === 1 && depth < 4; depth++, node = node.parentNode) {
              var attrs = ['href', 'xlink:href', 'data-src', 'data-href', 'data-url',
                'onclick', 'onmousedown'];
              for (var i = 0; i < attrs.length; i++) {
                var value = node.getAttribute(attrs[i]);
                if (value && /(sound:|\.mp3|\.wav|\.ogg|\.m4a|play\s*\(|pron|speaker|spkr)/i.test(value)) {
                  return true;
                }
              }
              var className = node.className ? String(node.className) : '';
              if (/(spkr|speaker|pron|sound|audio)/i.test(className)) return true;
            }
            return false;
          }
          function namedSpeaker(img) {
            var src = (img.getAttribute('src') || '').toLowerCase();
            return /(spkr|speaker|sound|pron|audio)/.test(src);
          }
          function replaceBrokenSpeaker(img, reason) {
            if (!img || img.tagName !== 'IMG') return;
            if (!namedSpeaker(img) && !speakerContext(img)) return;
            try {
              if (window.WWBridge && WWBridge.diag) {
                WWBridge.diag('speaker fallback' + (reason ? '(' + reason + ')' : '') +
                  ': ' + (img.getAttribute('src') || '(no src)'));
              }
            } catch (e) {}
            img.style.display = 'none';
            var parent = img.parentNode;
            if (parent && !parent.querySelector('.ww-speaker-fallback')) {
              var span = document.createElement('span');
              span.className = 'ww-speaker-fallback';
              span.style.color = speakerColor(img);
              span.style.opacity = '.7';
              span.innerHTML = SPEAKER_SVG;
              parent.insertBefore(span, img);
            }
          }
          document.addEventListener('error', function (event) {
            replaceBrokenSpeaker(event.target, 'error');
          }, true);
          // 供内联 onerror 调用（属性里只放这个短函数调用，不放任何标记）。
          window.__wwSpeakerError = replaceBrokenSpeaker;
          // 兜底扫描：处理监听器安装前就已失败的图片、没有 src 的图片，
          // 以及请求一直 pending（既无 load 也无 error）的图片。
          function sweep(includePending) {
            tagFreqDots();
            var images = document.querySelectorAll('img');
            for (var i = 0; i < images.length; i++) {
              var img = images[i];
              var src = img.getAttribute('src');
              var failed = !src || (img.complete ?
                img.naturalWidth === 0 : includePending);
              if (failed) replaceBrokenSpeaker(img, includePending ? 'timeout' : 'sweep');
            }
          }
          if (document.readyState === 'loading') {
            document.addEventListener('DOMContentLoaded', function () { sweep(false); });
          } else {
            sweep(false);
          }
          // 资源请求可能因 SAF/MDD 解析而长时间 pending：超时后直接换成 SVG 喇叭，
          // 保证图标可见、可点击，同时日志会记录 speaker fallback(timeout)。
          setTimeout(function () { sweep(true); }, 1500);
        })();
        </script>
    """.trimIndent()
    return insertIntoHead(document, style + "\n" + script)
}

/**
 * 词典自带暗色模式能力（如 oaldpex：有 data-theme 暗色 CSS + JS 切换）。
 * 这类词典由自己处理深浅色，App 不再叠加整页反色。
 *
 * 注意：不能匹配我们通用注入的 __oaldpexReady（所有词典都会注入），
 * 否则会误伤无自带暗色模式的词典。
 */
private fun hasOwnDarkMode(document: String): Boolean {
    val lower = document.lowercase(Locale.ROOT)
    return "oaldpex.js" in lower ||
        "oaldpexconfig" in lower ||
        "oaldpex-nav" in lower ||
        "class=\"oaldpex" in lower ||
        "class='oaldpex" in lower
}

/**
 * 对自带暗色模式的词典，按 App 当前模式强制其主题，避免其脚本按系统自动检测。
 */
private fun injectOwnDarkModeHint(document: String, darkMode: Boolean): String {
    val theme = if (darkMode) "dark" else "light"
    val forceValue = if (darkMode) 2 else 0
    val script = """
        <script>
        (function () {
          var theme = '$theme';
          function apply() {
            try {
              var cfg = window.oaldpexConfig;
              if (cfg && cfg.otherFeatures && cfg.otherFeatures.autoDarkMode) {
                cfg.otherFeatures.autoDarkMode.selectedValue = $forceValue;
              }
              var nodes = document.querySelectorAll('.oaldpex');
              for (var i = 0; i < nodes.length; i++) {
                nodes[i].setAttribute('data-theme', theme);
              }
              var root = document.documentElement;
              if (root) root.style.colorScheme = theme;
            } catch (e) {}
          }
          apply();
          if (document.readyState === 'loading') {
            document.addEventListener('DOMContentLoaded', apply);
          }
          window.addEventListener('load', apply);
          var tries = 0;
          var timer = setInterval(function () {
            apply();
            if (++tries > 40) clearInterval(timer);
          }, 50);
        })();
        </script>
    """.trimIndent()
    return insertIntoHead(document, script)
}

/**
 * 深色模式：模仿欧路，对词典原始配色逐通道反转（含渐变与半透明色）。
 *
 * 不设 color-scheme: dark，否则未显式声明颜色的正文会先被浏览器变成浅色，
 * 再被反转成黑字；近黑文字反色后压到柔和灰白，避免纯白刺眼。
 * 先采集后应用，避免父元素改色影响子元素取值；每个元素只处理一次，
 * 并通过 MutationObserver / toggle 覆盖动态插入与折叠展开的内容。
 */
private fun injectDarkModeFix(document: String, background: Color): String {
    val style = """
        <style id="ww-dark-mode">
        html, body { background: ${background.toCssHex()} !important; }
        </style>
    """.trimIndent()
    val script = """
        <script>
        (function () {
          if (window.__wwDarkFixInstalled) return;
          window.__wwDarkFixInstalled = true;
          var MARK = 'data-ww-dark';
          var MAX_ELEMENTS = 8000;

          function parseColor(value) {
            if (!value) return null;
            var hex = value.match(/^#([0-9a-f]{3,8})$/i);
            if (hex) {
              var h = hex[1];
              if (h.length <= 4) h = h.replace(/./g, function (c) { return c + c; });
              return {
                r: parseInt(h.slice(0, 2), 16),
                g: parseInt(h.slice(2, 4), 16),
                b: parseInt(h.slice(4, 6), 16),
                a: h.length === 8 ? parseInt(h.slice(6, 8), 16) / 255 : 1
              };
            }
            var m = value.match(/rgba?\(([^)]+)\)/i);
            if (!m) return null;
            var p = m[1].split(',').map(parseFloat);
            if (p.length < 3 || isNaN(p[0])) return null;
            return { r: p[0], g: p[1], b: p[2], a: p.length > 3 && !isNaN(p[3]) ? p[3] : 1 };
          }
          function invert(c) { return { r: 255 - c.r, g: 255 - c.g, b: 255 - c.b, a: c.a }; }
          // 近黑文字（如词典默认继承的黑色）反色后压到欧路的柔和灰白，而非刺眼纯白。
          function invertText(c) {
            var v = invert(c);
            if (c.r < 40 && c.g < 40 && c.b < 40) {
              v.r = Math.min(v.r, 209);
              v.g = Math.min(v.g, 209);
              v.b = Math.min(v.b, 209);
            }
            return v;
          }
          function css(c) {
            var rgb = Math.round(c.r) + ',' + Math.round(c.g) + ',' + Math.round(c.b);
            return c.a < 1 ? 'rgba(' + rgb + ',' + c.a + ')' : 'rgb(' + rgb + ')';
          }
          function invertGradient(value) {
            if (!value || value.indexOf('gradient(') < 0) return null;
            var changed = false;
            // 跳过 url(...) 里的图片数据，只反转渐变色标。
            var parts = value.split(/(url\([^)]*\))/gi);
            for (var i = 0; i < parts.length; i++) {
              if (/^url\(/i.test(parts[i])) continue;
              parts[i] = parts[i].replace(/(#[0-9a-f]{3,8}|rgba?\([^)]+\))/gi, function (token) {
                var c = parseColor(token);
                if (!c) return token;
                changed = true;
                return css(invert(c));
              });
            }
            return changed ? parts.join('') : null;
          }
          function apply(entry) {
            var el = entry.el;
            if (entry.fg && entry.fg.a > 0) {
              el.style.setProperty('color', css(invertText(entry.fg)), 'important');
            }
            if (entry.bg && entry.bg.a > 0.01) {
              el.style.setProperty('background-color', css(invert(entry.bg)), 'important');
            }
            if (entry.grad) el.style.setProperty('background-image', entry.grad, 'important');
            el.setAttribute(MARK, '1');
          }
          // 先采集后应用：父元素改色不会影响子元素拿到的原始颜色。
          function run() {
            try {
              if (!document.body) return;
              var nodes = document.body.querySelectorAll('*');
              var limit = Math.min(nodes.length, MAX_ELEMENTS);
              var entries = [];
              for (var i = 0; i < limit; i++) {
                var el = nodes[i];
                if (el.hasAttribute(MARK)) continue;
                // App 内置喇叭已按深浅模式直接给目标色，不参与整页反色。
                if (el.closest && el.closest('.ww-speaker-fallback')) continue;
                var style = getComputedStyle(el);
                if (style.visibility === 'hidden' || style.display === 'none') continue;
                entries.push({
                  el: el,
                  fg: parseColor(style.color),
                  bg: parseColor(style.backgroundColor),
                  grad: invertGradient(style.backgroundImage)
                });
              }
              for (var j = 0; j < entries.length; j++) apply(entries[j]);
            } catch (err) {}
          }
          var scheduled = false;
          function schedule() {
            if (scheduled) return;
            scheduled = true;
            setTimeout(function () { scheduled = false; run(); }, 0);
          }
          // 等样式表加载完再取计算色，避免把未套用 CSS 的元素误判并打上标记。
          var started = false;
          function start() {
            if (started) return;
            started = true;
            run();
            if (window.MutationObserver) {
              new MutationObserver(schedule).observe(document.documentElement, { childList: true, subtree: true });
            }
            document.addEventListener('toggle', schedule, true);
          }
          if (document.readyState === 'complete') start();
          else window.addEventListener('load', start);
        })();
        </script>
    """.trimIndent()
    return insertIntoHead(document, style + "\n" + script)
}

/** 把内容插到 <head> 开头；没有 head 时插到 <body> 开头，再没有就放在文档最前。 */
private fun insertIntoHead(document: String, content: String): String {
    val headOpen = Regex("<head\\b[^>]*>", RegexOption.IGNORE_CASE).find(document)
    if (headOpen != null) {
        val insertAt = headOpen.range.last + 1
        return document.substring(0, insertAt) + "\n" + content + "\n" + document.substring(insertAt)
    }
    val bodyOpen = Regex("<body\\b[^>]*>", RegexOption.IGNORE_CASE).find(document)
    if (bodyOpen != null) {
        val insertAt = bodyOpen.range.last + 1
        return document.substring(0, insertAt) + "\n" + content + "\n" + document.substring(insertAt)
    }
    return content + "\n" + document
}

/** WebView 中点击 sound:// 链接的桥接对象，同时转发页面诊断日志到原生。 */
@SuppressLint("JavascriptInterface")
private class ArticleBridge {
    /**
     * 外部发音回调；切换词典时原地更新而不是重建桥接对象。
     * 由 WebView 的 JS 线程读取，因此用 @Volatile。
     */
    @Volatile
    var onPlaySound: ((String) -> Unit)? = null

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
    private val onPageFinished: () -> Unit,
) : WebViewClient() {

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest,
    ): WebResourceResponse? = interceptor.intercept(request.url.toString())

    override fun onPageFinished(view: WebView, url: String) {
        super.onPageFinished(view, url)
        // 记录“创建 WebView → 页面脚本执行完”的总耗时，区分 WebView 冷启动与资源读取。
        AppLog.d(
            "WEBVIEW",
            "页面完成 ${android.os.SystemClock.uptimeMillis() - handle.createdAt}ms ${url.take(80)}",
        )
        // 页面脚本已执行完毕，探测词典运行环境并写入诊断日志。
        view.evaluateJavascript(PROBE_SCRIPT, null)
        // 首次图片解析可能因大 MDD 查找而滞后：稍后再探一次，区分“加载中”与“最终失败”。
        view.postDelayed({
            if (handle.isDestroyed) return@postDelayed
            runCatching { view.evaluateJavascript(IMAGE_PROBE_SCRIPT, null) }
        }, IMAGE_PROBE_DELAY_MS)
        onPageFinished()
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

/** 日志标签。 */
private const val TAG = "WEBVIEW"

/** 单条 console 日志的最大长度：词典脚本常打印整段 HTML/对象。 */
private const val MAX_CONSOLE_LOG_CHARS = 400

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
    // 图片诊断只保留关键信息：完整 URL、data-src、是否加载完成。
    var imgState = [];
    try {
      var imgs = document.querySelectorAll('img');
      for (var j = 0; j < imgs.length && j < 12; j++) {
        var img = imgs[j];
        var src = img.currentSrc || img.src || '(none)';
        imgState.push(src + ':d=' + (img.getAttribute('data-src') || '-') + ':' +
          (img.complete ? (img.naturalWidth || 'err') : 'pending'));
      }
    } catch (e) {}
    var info = 'ready=' + t('__oaldpexReady') +
      ' jQuery=' + t('jQuery') + ' dollar=' + t('${'$'}') +
      ' rWord=' + t('oaldpeResourceWord') +
      ' rImage=' + t('oaldpeResourceImage') +
      ' rSentence=' + t('oaldpeResourceSentence') +
      ' rTTS=' + t('oaldpeResourceTTS') +
      ' sound=' + c('a.sound') + ' soundApp=' + c('a.sound.app') +
      ' examples=' + c('ul.examples') + ' exampleLi=' + c('ul.examples > li') +
      ' fallback=' + (window.__wwSpeakerFallbackInstalled ? 'on' : 'off') +
      ' imgs=[' + imgState.join(' | ') + ']' +
      ' scripts=[' + scripts.join(' | ') + ']';
    WWBridge.diag(info);
  } catch (e) {
    try { WWBridge.log('probe failed: ' + e); } catch (err) {}
  }
})();
""".trimIndent()

/** 页面稳定后的图片状态复查：只保留 URL、是否完成与原始尺寸。 */
private val IMAGE_PROBE_SCRIPT = """
(function () {
  try {
    if (!window.WWBridge || !WWBridge.diag) return;
    var state = [];
    var imgs = document.querySelectorAll('img');
    for (var i = 0; i < imgs.length && i < 12; i++) {
      var img = imgs[i];
      var src = img.currentSrc || img.src || '(none)';
      state.push(src + ':' + (img.complete ? (img.naturalWidth || 'err') : 'pending'));
    }
    WWBridge.diag('imgs-after-delay=[' + state.join(' | ') + ']');
  } catch (e) {}
})();
""".trimIndent()

/** 延迟复查图片状态的等待时间：覆盖首次 MDD 查找的常见耗时。 */
private const val IMAGE_PROBE_DELAY_MS = 5_000L

/**
 * MDX 片段补全为完整文档并注入基础可读性样式（配色跟随主题）；已是完整文档则原样返回。
 *
 * 深色模式不预设文字/链接颜色：词典原始配色由 [injectDarkModeFix] 统一反转，
 * 若这里先染成深色主题的浅色，反转后反而会变暗。
 */
private fun buildArticleDocument(
    rawHtml: String,
    background: Color,
    foreground: Color,
    link: Color,
    darkMode: Boolean,
): String {
    val head = rawHtml.trimStart().take(64).lowercase(Locale.ROOT)
    if (head.startsWith("<!doctype") || "<html" in rawHtml.lowercase(Locale.ROOT)) {
        return rawHtml
    }

    val colorRules = if (darkMode) {
        ""
    } else {
        "html, body { color: ${foreground.toCssHex()}; }\n a { color: ${link.toCssHex()}; }"
    }
    return """
        <!DOCTYPE html>
        <html lang="zh-CN">
        <head>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=3">
        <style>
        html, body { background: ${background.toCssHex()}; }
        $colorRules
        body {
            margin: 0; padding: 12px 14px 24px;
            font-size: 16px; line-height: 1.65;
            font-family: system-ui, -apple-system, "Noto Sans CJK SC", sans-serif;
            word-wrap: break-word;
        }
        img, video, audio { max-width: 100%; height: auto; }
        table { max-width: 100%; border-collapse: collapse; }
        td, th { border: 1px solid rgba(128, 128, 128, 0.35); padding: 4px 6px; }
        </style>
        </head>
        <body>$rawHtml</body>
        </html>
    """.trimIndent()
}

private fun Color.toCssHex(): String =
    "#%06X".format(this.toArgb() and 0xFFFFFF)
