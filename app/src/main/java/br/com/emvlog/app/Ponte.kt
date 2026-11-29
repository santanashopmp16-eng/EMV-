package br.com.emvlog.app

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/**
 * PONTE página ⇄ app, SEGURA: só o site da EMV (mesma origem do SITE_URL), só a página principal (não iframes).
 * Na página aparece como window.EMVNativoMsg (postMessage / onmessage). O leitor.js usa isso quando existe.
 */
class Ponte(
    private val web: WebView,
    private val aoMensagem: (JSONObject) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var resposta: JavaScriptReplyProxy? = null

    val origem: String = Uri.parse(BuildConfig.SITE_URL).let { it.scheme + "://" + it.host }

    fun instalar(): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return false
        WebViewCompat.addWebMessageListener(web, "EMVNativoMsg", setOf(origem)) { _: WebView, msg: WebMessageCompat, _: Uri, principal: Boolean, proxy: JavaScriptReplyProxy ->
            if (!principal) return@addWebMessageListener
            resposta = proxy
            val dados = msg.data ?: return@addWebMessageListener
            val j = try { JSONObject(dados) } catch (_: Exception) { return@addWebMessageListener }
            aoMensagem(j)
        }
        return true
    }

    /** Página nova (navegou): a resposta antiga não vale mais. */
    fun esquecer() { resposta = null }

    fun enviar(j: JSONObject) {
        val txt = j.toString()
        main.post { try { resposta?.postMessage(txt) } catch (_: Exception) {} }
    }
}
