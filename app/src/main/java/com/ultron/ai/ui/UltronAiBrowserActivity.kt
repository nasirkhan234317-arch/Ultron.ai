package com.ultron.ai.ui

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.gson.Gson
import com.ultron.ai.controller.UltronWebBridge
import com.ultron.ai.databinding.ActivityAiBrowserBinding
import com.ultron.ai.service.UltronCoreService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Built-in Autonomous AI Tool Browser controlled directly by Ultron's Gemini Agent
 * via surgical JavaScript DOM inspection, React/Gradio-compatible prompt injection,
 * button clicking, output reading, and automatic media downloads.
 */
class UltronAiBrowserActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAiBrowserBinding
    private val gson = Gson()

    @Volatile
    var isInForeground: Boolean = false
        private set

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAiBrowserBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBrowserBack.setOnClickListener {
            if (binding.aiWebView.canGoBack()) {
                binding.aiWebView.goBack()
            } else {
                finish()
            }
        }

        binding.btnBrowserStop.setOnClickListener {
            UltronCoreService.dispatchAction(this, UltronCoreService.ACTION_ABORT)
            binding.tvAutopilotStatus.text = "Autopilot stopped by Boss"
        }

        configureWebView(binding.aiWebView)
        UltronWebBridge.attach(this)

        val initialUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        val initialTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "ULTRON AI TOOL" }
        binding.tvBrowserTitle.text = initialTitle
        if (initialUrl.isNotBlank()) {
            binding.aiWebView.loadUrl(initialUrl)
        }
    }

    override fun onResume() {
        super.onResume()
        isInForeground = true
        UltronWebBridge.attach(this)
    }

    override fun onPause() {
        isInForeground = false
        super.onPause()
    }

    override fun onDestroy() {
        isInForeground = false
        UltronWebBridge.detach(this)
        binding.aiWebView.destroy()
        super.onDestroy()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(wv: WebView) {
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = true
            allowContentAccess = true
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString =
                "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                return !(url.startsWith("http://") || url.startsWith("https://"))
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                binding.browserProgress.visibility = View.GONE
                val title = view?.title?.takeIf { it.isNotBlank() } ?: url.orEmpty()
                binding.tvBrowserTitle.text = title
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.browserProgress.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                binding.browserProgress.progress = newProgress
            }
        }

        wv.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            try {
                val fileName = URLUtil.guessFileName(url, contentDisposition, mimetype)
                val req = DownloadManager.Request(Uri.parse(url)).apply {
                    setMimeType(mimetype)
                    addRequestHeader("User-Agent", userAgent)
                    setTitle("ULTRON AI: $fileName")
                    setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "UltronAI/$fileName")
                }
                val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                dm.enqueue(req)
                Toast.makeText(this, "Downloading $fileName to Downloads/UltronAI/", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
            }
        }
    }

    fun loadUrlOnUi(url: String, title: String) {
        runOnUiThread {
            binding.tvBrowserTitle.text = title
            binding.tvAutopilotStatus.text = "Loading $url..."
            binding.aiWebView.loadUrl(url)
        }
    }

    fun updateAutopilotStatus(status: String) {
        runOnUiThread {
            binding.tvAutopilotStatus.text = status
        }
    }

    private suspend fun evalJs(script: String): String = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            try {
                binding.aiWebView.evaluateJavascript(script) { raw ->
                    val decoded = try {
                        if (raw == null || raw == "null") ""
                        else gson.fromJson(raw, String::class.java) ?: raw
                    } catch (_: Exception) {
                        raw.orEmpty()
                    }
                    if (cont.isActive) cont.resume(decoded)
                }
            } catch (e: Exception) {
                if (cont.isActive) cont.resume("JS error: ${e.message}")
            }
        }
    }

    /**
     * Scans the live AI web tool DOM (including shadow roots / Gradio inputs) and tags every
     * visible interactive element with data-ultron-id so Gemini can type & click with 100% accuracy.
     */
    suspend fun inspectDomSnapshot(): String {
        val js = """
            (function() {
              try {
                var idCounter = 1;
                var lines = [];
                var images = [];
                var seen = new Set();

                function collect(root) {
                  if (!root) return;
                  var nodes = root.querySelectorAll('textarea, input, button, [role="button"], a, select, [contenteditable="true"], img, video, audio');
                  for (var i = 0; i < nodes.length && lines.length < 75; i++) {
                    var el = nodes[i];
                    if (seen.has(el)) continue;
                    seen.add(el);
                    var rect = el.getBoundingClientRect();
                    if (rect.width < 4 || rect.height < 4) continue;
                    var style = window.getComputedStyle(el);
                    if (style.visibility === 'hidden' || style.display === 'none' || parseFloat(style.opacity) === 0) continue;

                    var tag = el.tagName.toLowerCase();
                    if (tag === 'img') {
                      if (el.naturalWidth >= 180 && el.src && (el.src.startsWith('http') || el.src.startsWith('data:image'))) {
                        if (images.length < 5) images.push(el.src.substring(0, 260));
                      }
                      continue;
                    }
                    if (tag === 'video' || tag === 'audio') {
                      if (el.src && images.length < 5) images.push(tag + ':' + el.src.substring(0, 260));
                      continue;
                    }

                    var label = (el.innerText || el.value || el.placeholder || el.getAttribute('aria-label') || el.title || '').replace(/\s+/g, ' ').trim();
                    if (!label && tag === 'a') continue;
                    var uid = idCounter++;
                    el.setAttribute('data-ultron-id', String(uid));
                    var kind = (tag === 'textarea' || (tag === 'input' && el.type !== 'submit' && el.type !== 'button' && el.type !== 'checkbox') || el.isContentEditable) ? 'INPUT' : tag.toUpperCase();
                    lines.push('[#' + uid + '] <' + kind + '> ' + (label ? '"' + label.substring(0, 80) + '"' : '(unlabeled)'));
                  }
                  var all = root.querySelectorAll('*');
                  for (var j = 0; j < all.length; j++) {
                    if (all[j].shadowRoot) collect(all[j].shadowRoot);
                  }
                }
                collect(document);

                var pageText = (document.body && document.body.innerText ? document.body.innerText : '').replace(/\s+/g, ' ').trim().substring(0, 900);
                var out = 'URL: ' + location.href + '\nTITLE: ' + document.title + '\nELEMENTS:\n' + (lines.join('\n') || '(No interactive DOM elements yet - page may still be loading)');
                if (images.length > 0) out += '\nGENERATED_MEDIA:\n' + images.join('\n');
                out += '\nVISIBLE_PAGE_TEXT:\n' + pageText;
                return out;
              } catch (e) {
                return 'DOM inspect error: ' + e.message;
              }
            })();
        """.trimIndent()
        return evalJs(js)
    }

    suspend fun clickDomElement(domId: Int): String {
        val js = """
            (function() {
              function findByUid(root, id) {
                var el = root.querySelector('[data-ultron-id="' + id + '"]');
                if (el) return el;
                var all = root.querySelectorAll('*');
                for (var i = 0; i < all.length; i++) {
                  if (all[i].shadowRoot) {
                    var found = findByUid(all[i].shadowRoot, id);
                    if (found) return found;
                  }
                }
                return null;
              }
              var target = findByUid(document, $domId);
              if (!target) return 'DOM element [#$domId] not found';
              target.scrollIntoView({behavior: 'smooth', block: 'center'});
              target.focus();
              target.click();
              return 'Clicked web element [#$domId]';
            })();
        """.trimIndent()
        return evalJs(js)
    }

    suspend fun typeIntoDomElement(domId: Int, text: String, submit: Boolean): String {
        val escapedJson = gson.toJson(text)
        val submitFlag = if (submit) "true" else "false"
        val js = """
            (function() {
              function findByUid(root, id) {
                var el = root.querySelector('[data-ultron-id="' + id + '"]');
                if (el) return el;
                var all = root.querySelectorAll('*');
                for (var i = 0; i < all.length; i++) {
                  if (all[i].shadowRoot) {
                    var found = findByUid(all[i].shadowRoot, id);
                    if (found) return found;
                  }
                }
                return null;
              }
              var el = findByUid(document, $domId);
              if (!el) return 'DOM input [#$domId] not found';
              el.scrollIntoView({behavior: 'smooth', block: 'center'});
              el.focus();
              var value = $escapedJson;
              if (el.isContentEditable) {
                el.innerText = value;
                el.dispatchEvent(new InputEvent('input', {bubbles: true, data: value}));
              } else {
                var proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                var setter = Object.getOwnPropertyDescriptor(proto, 'value');
                if (setter && setter.set) {
                  setter.set.call(el, value);
                } else {
                  el.value = value;
                }
                el.dispatchEvent(new Event('input', {bubbles: true}));
                el.dispatchEvent(new Event('change', {bubbles: true}));
              }
              if ($submitFlag) {
                el.dispatchEvent(new KeyboardEvent('keydown', {key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true}));
                el.dispatchEvent(new KeyboardEvent('keyup', {key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true}));
                if (el.form) { try { el.form.requestSubmit(); } catch(e) {} }
              }
              return 'Typed prompt into web input [#$domId]';
            })();
        """.trimIndent()
        return evalJs(js)
    }

    suspend fun scrollWebPage(direction: String): String {
        val dy = if (direction.equals("up", true)) -650 else 650
        return evalJs("(function(){ window.scrollBy({top: $dy, behavior: 'smooth'}); return 'Scrolled page $direction'; })();")
    }

    suspend fun extractVisibleResults(): String {
        val js = """
            (function() {
              var txt = (document.body && document.body.innerText ? document.body.innerText : '').replace(/\s+/g, ' ').trim();
              var imgs = Array.from(document.querySelectorAll('img'))
                .filter(function(i){ return i.naturalWidth >= 200 && i.src && i.src.startsWith('http'); })
                .slice(0, 5)
                .map(function(i){ return i.src; });
              return 'TEXT:\n' + txt.substring(0, 1800) + (imgs.length ? '\nMEDIA_URLS:\n' + imgs.join('\n') : '');
            })();
        """.trimIndent()
        return evalJs(js)
    }

    companion object {
        const val EXTRA_URL = "extra_url"
        const val EXTRA_TITLE = "extra_title"
    }
}
