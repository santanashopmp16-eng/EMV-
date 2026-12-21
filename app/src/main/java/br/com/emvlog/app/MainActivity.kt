package br.com.emvlog.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.view.View
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import org.json.JSONObject

/**
 * App EMV: o sistema de sempre (emvlog.rf.gd) dentro de um WebView, com tudo funcionando igual,
 * MAIS o leitor nativo CameraX + ML Kit para a câmera (a página pede pela ponte; a câmera aparece atrás da página).
 */
class MainActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private lateinit var preview: PreviewView
    private lateinit var scanner: ScannerEngine
    private lateinit var arquivos: Arquivos
    private var ponte: Ponte? = null
    private var pendenteCamera: (() -> Unit)? = null
    private var pedidoWeb: PermissionRequest? = null
    private val host: String = Uri.parse(BuildConfig.SITE_URL).host ?: ""
    private var pendenteGps: (() -> Unit)? = null

    // v175 · localização do motorista: pede a permissão (e a de notificação no Android 13+) e liga o serviço
    private val permGps = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        val ok = r[Manifest.permission.ACCESS_FINE_LOCATION] == true || r[Manifest.permission.ACCESS_COARSE_LOCATION] == true || temGps()
        val acao = pendenteGps; pendenteGps = null
        if (ok) acao?.invoke()
        else {
            ponte?.enviar(JSONObject().put("evento", "gps").put("estado", "sem_permissao"))
            Toast.makeText(this, "Sem permissão de localização. Libere em Configurações › Apps › EMV › Permissões › Localização.", Toast.LENGTH_LONG).show()
        }
    }

    // v404 · voz: a caixa de fala do Android (Google) devolve o texto em português; a página interpreta o comando
    private val vozLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val lista = if (r.resultCode == RESULT_OK) r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS) else null
        val arr = org.json.JSONArray(); lista?.take(3)?.forEach { arr.put(it) }
        ponte?.enviar(JSONObject().put("evento", "voz").put("estado", if (arr.length() > 0) "ok" else "cancelado").put("textos", arr))
    }
    private fun vozOuvir(dica: String) {
        try {
            val it = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
                .putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, dica.ifBlank { "Fale o código e a quantidade" })
            vozLauncher.launch(it)
        } catch (e: Exception) {
            ponte?.enviar(JSONObject().put("evento", "voz").put("estado", "indisponivel"))
        }
    }

    private val permCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val acao = pendenteCamera; pendenteCamera = null
        pedidoWeb?.let { r -> if (ok) r.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) else r.deny(); pedidoWeb = null }
        if (ok) acao?.invoke()
        else if (acao != null) {
            ponte?.enviar(JSONObject().put("evento", "estado").put("estado", "sem_permissao"))
            Toast.makeText(this, "Sem permissão da câmera. Libere em Configurações › Apps › EMV › Permissões.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(estado: Bundle?) {
        super.onCreate(estado)
        setContentView(R.layout.activity_main)
        // Android 15 (Play Store): o app desenha até as bordas; a página fica fora da barra de status, da barra de
        // navegação e do teclado (o teclado empurra a página para cima, como antes)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.raiz)) { v, ins ->
            val b = ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.ime() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            androidx.core.view.WindowInsetsCompat.CONSUMED
        }
        preview = findViewById(R.id.preview)
        web = findViewById(R.id.web)
        arquivos = Arquivos(this)
        scanner = ScannerEngine(this, this, preview) { ev -> ponte?.enviar(ev) }
        configurarWeb()
        val link = intent?.data?.takeIf { interno(it) }
        if (link != null) web.loadUrl(link.toString())
        else if (estado != null) web.restoreState(estado)
        else if (Bio.vinculado(this)) entrarComBio()   // v191 · quem usa QR: digital/rosto e já abre a área dele
        else web.loadUrl(BuildConfig.SITE_URL)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = voltar()
        })
        Atualizador.verificar(this)   // v192 · versão nova do app? avisa ao abrir
        LinksPadrao.verificar(this)   // v202 · links da coleta abrem direto no app
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configurarWeb() {
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        val s = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.mediaPlaybackRequiresUserGesture = false          // rádio
        s.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        s.setSupportMultipleWindows(true)
        s.javaScriptCanOpenWindowsAutomatically = true
        s.allowFileAccess = false
        s.allowContentAccess = true
        s.mediaPlaybackRequiresUserGesture = false   // v196 · voz "Acesso liberado/negado" toca ao abrir pela digital
        s.userAgentString = s.userAgentString + " EMVApp/" + BuildConfig.VERSION_NAME
        getSharedPreferences("emv_app", MODE_PRIVATE).edit().putString("ua", s.userAgentString).apply()   // o GPS em segundo plano usa o mesmo
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.setBackgroundColor(Color.parseColor("#0B0B0C"))   // v394 · mesma cor do fundo do login: com o teclado abrindo não aparece faixa preta

        ponte = Ponte(web) { j -> mensagem(j) }.also { if (!it.instalar()) ponte = null }

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                if (interno(req.url)) return false
                externo(req.url)          // WhatsApp, telefone, mapas, outros sites: no app certo
                return true
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                ponte?.esquecer()
                // v394 · com a digital do EMV ativada, o preenchimento do Samsung Pass/Google não compete com ela na tela de login
                if (android.os.Build.VERSION.SDK_INT >= 26) web.importantForAutofill =
                    if (Bio.vinculado(this@MainActivity, "login")) android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS else android.view.View.IMPORTANT_FOR_AUTOFILL_AUTO
                if (::scanner.isInitialized) { scanner.parar(); transparente(false) }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                CookieManager.getInstance().flush()
                // a entrada pela digital só fica nesta página quando o administrador desligou o acesso: esquece no celular
                if (url != null && url.contains("/app_entrar.php")) Bio.esquecer(this@MainActivity)
                // v198 · tela de login com a digital ativada neste celular: pede a digital e entra sozinho
                if (url != null && url.contains("/login.php")) loginComBio(url) else if (url != null) tentouLogin = false
            }

            override fun onReceivedError(view: WebView, req: WebResourceRequest, erro: WebResourceError) {
                if (req.isForMainFrame) semInternet()
            }

            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                recreate(); return true
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(r: PermissionRequest) {
                // câmera do leitor web (reserva): só para o site da EMV
                if (r.origin.host != host || !r.resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) { r.deny(); return }
                if (temCamera()) r.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE))
                else { pedidoWeb = r; permCamera.launch(Manifest.permission.CAMERA) }
            }

            override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean =
                arquivos.escolher(cb, p)

            // window.open / target=_blank: link do sistema abre aqui mesmo; WhatsApp e outros sites, no app certo
            override fun onCreateWindow(view: WebView, dialogo: Boolean, gesto: Boolean, msg: Message): Boolean {
                val temp = WebView(this@MainActivity)
                temp.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                        abrir(req.url); v.destroy(); return true
                    }
                    override fun onPageStarted(v: WebView, url: String?, favicon: Bitmap?) {
                        if (url != null && url != "about:blank") { abrir(Uri.parse(url)); v.stopLoading(); v.destroy() }
                    }
                }
                (msg.obj as WebView.WebViewTransport).webView = temp
                msg.sendToTarget()
                return true
            }
        }

        web.setDownloadListener { url, ua, disp, mime, _ -> arquivos.baixar(url, ua, disp, mime) }
    }

    /** Abriu um link da EMV (ex.: o do motorista no WhatsApp) com o app já aberto. */
    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        i.data?.takeIf { interno(it) }?.let { web.loadUrl(it.toString()) }
    }

    private var tentouLogin = false
    /** Coloca login e senha (já abertos pela digital) no formulário da EMV e envia. */
    private fun injetarLogin(j: JSONObject) {
        val js = "(function(l,s){var f=document.querySelector('.auth-card form');if(!f)return;var a=f.querySelector('[name=login]'),b=f.querySelector('[name=senha]');" +
            "if(!a||!b)return;a.value=l;b.value=s;f.setAttribute('data-bio','1');if(f.requestSubmit)f.requestSubmit();else{var t=f.querySelector('button[type=submit]');if(t)t.click();}})(" +
            JSONObject.quote(j.optString("login")) + "," + JSONObject.quote(j.optString("senha")) + ");"
        web.evaluateJavascript(js, null)
    }

    private fun loginComBio(url: String) {
        if (tentouLogin || url.contains("saiu=1") || url.contains("admin") || !Bio.vinculado(this, "login")) return
        tentouLogin = true
        web.post { Bio.abrirJson(this, "login") { j -> if (j != null) injetarLogin(j) } }
    }

    /** v394 · botão "Entrar com a digital" da tela de login: abre a digital na hora e diz à página o que aconteceu. */
    private fun loginBioManual() {
        val resp = { st: String -> ponte?.enviar(JSONObject().put("evento", "login_bio").put("estado", st)); Unit }
        if (!Bio.suporta(this)) { resp("sem_biometria"); return }
        if (!Bio.vinculado(this, "login")) { resp("sem_vinculo"); return }
        web.post { Bio.abrirJson(this, "login") { j ->
            if (j == null) { resp(if (Bio.vinculado(this, "login")) "cancelado" else "sem_vinculo"); return@abrirJson }
            resp("ok"); injetarLogin(j)
        } }
    }

    /** Depois da senha certa (no app): oferece guardar login e senha trancados pela digital deste celular. */
    private fun loginGuardar(login: String, senha: String, forcar: Boolean = false) {
        val resp = { st: String -> ponte?.enviar(JSONObject().put("evento", "login").put("estado", st)); Unit }
        if (login.isBlank() || senha.isEmpty() || !Bio.suporta(this)) { resp("sem_biometria"); return }
        if (Bio.vinculado(this, "login") && Bio.pessoa(this, "login").equals(login, true)) { resp("ja"); return }
        val pr = getSharedPreferences("emv_app", MODE_PRIVATE)
        // v394 · "Agora não" vale 1 dia (era 7). Pedido feito pela pessoa no menu (forcar) pergunta sempre.
        if (!forcar && System.currentTimeMillis() - pr.getLong("login_bio_nao", 0) < 86400000L) { resp("nao"); return }
        // v397 · pedido pelo menu (a pessoa já confirmou a senha na tela): vai direto para a digital do Android, sem segunda pergunta
        if (forcar) { Bio.guardarJson(this, "login", JSONObject().put("login", login).put("senha", senha), login, "", "Confirme para guardar o acesso de $login") { st -> resp(st) }; return }
        android.app.AlertDialog.Builder(this)
            .setTitle("Entrar com a digital?")
            .setMessage("Da próxima vez, é só usar a digital (ou o rosto) deste celular para entrar como $login, sem digitar a senha. A senha fica guardada só neste celular, trancada pela sua biometria.")
            .setPositiveButton("Ativar") { _, _ ->
                Bio.guardarJson(this, "login", JSONObject().put("login", login).put("senha", senha), login, "", "Confirme para guardar o acesso de $login") { st -> resp(st) }
            }
            .setNegativeButton("Agora não") { _, _ -> pr.edit().putLong("login_bio_nao", System.currentTimeMillis()).apply(); resp("nao") }
            .setOnCancelListener { resp("nao") }
            .show()
    }

    /** Digital/rosto do celular → manda o código guardado para a EMV (POST) e abre a área da pessoa. */
    private fun entrarComBio() {
        web.loadDataWithBaseURL(BuildConfig.SITE_URL, "<html><body style='background:#05080E'></body></html>", "text/html", "utf-8", null)
        web.post { Bio.abrir(this) { r ->
            if (r == null) { web.loadUrl(BuildConfig.SITE_URL); return@abrir }
            val corpo = "p=" + Uri.encode(r.first) + "&t=" + Uri.encode(r.second)
            web.postUrl(BuildConfig.SITE_URL.trimEnd('/') + "/app_entrar.php", corpo.toByteArray())
        } }
    }

    private fun temGps() = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun gpsIniciar(t: String, k: String) {
        val tt = LocalizacaoService.limpo(t); val kk = LocalizacaoService.limpo(k)
        if (tt.length < 10 || kk.isEmpty()) return
        val liga: () -> Unit = {
            LocalizacaoService.iniciar(this, tt, kk)
            ponte?.enviar(JSONObject().put("evento", "gps").put("estado", "ligado"))
            semEconomiaDeBateria()
            Unit
        }
        val pedir = mutableListOf<String>()
        if (!temGps()) { pedir += Manifest.permission.ACCESS_FINE_LOCATION; pedir += Manifest.permission.ACCESS_COARSE_LOCATION }
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) pedir += Manifest.permission.POST_NOTIFICATIONS
        if (pedir.isEmpty()) liga() else { pendenteGps = liga; permGps.launch(pedir.toTypedArray()) }
    }

    /** v211 · pede UMA vez para o Android não pausar o app para economizar bateria (Samsung, Xiaomi, Motorola…):
        assim a localização continua em tempo real com a tela apagada ou com outro app aberto. */
    private fun semEconomiaDeBateria() {
        if (android.os.Build.VERSION.SDK_INT < 23) return
        try {
            val pm = getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
            if (pm.isIgnoringBatteryOptimizations(packageName)) return
            val pr = getSharedPreferences("emv_app", MODE_PRIVATE)
            if (System.currentTimeMillis() - pr.getLong("pediu_bateria", 0) < 24L * 3600 * 1000) return
            pr.edit().putLong("pediu_bateria", System.currentTimeMillis()).apply()
            startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {}
    }

    private fun interno(u: Uri): Boolean = (u.scheme == "https" || u.scheme == "http") && u.host == host

    private fun abrir(u: Uri) {
        if (interno(u)) { web.loadUrl(u.toString()); return }
        externo(u)
    }

    private fun externo(u: Uri) {
        try {
            val i = if (u.scheme == "intent") Intent.parseUri(u.toString(), Intent.URI_INTENT_SCHEME) else Intent(Intent.ACTION_VIEW, u)
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Nenhum app para abrir este link.", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {}
    }

    /** Mensagens da página (leitor.js / app-nativo.js). */
    private fun mensagem(j: JSONObject) {
        when (j.optString("acao")) {
            "ola" -> ponte?.enviar(JSONObject().put("evento", "ola").put("versao", BuildConfig.VERSION_NAME)
                .put("motor", "CameraX + ML Kit").put("camera", temCamera()))
            "iniciar" -> {
                val op = j.optJSONObject("op") ?: JSONObject()
                val liga = { transparente(true); scanner.iniciar(op) }
                if (temCamera()) liga() else { pendenteCamera = liga; permCamera.launch(Manifest.permission.CAMERA) }
            }
            "opcoes" -> scanner.opcoes(j.optJSONObject("op") ?: JSONObject())
            "mira" -> j.optJSONObject("mira")?.let { scanner.regiao(it) }
            "pausar" -> scanner.pausar(j.optBoolean("on", true))
            "parar" -> { scanner.parar(); transparente(false) }
            "lanterna" -> { val on = j.optBoolean("on"); val ok = scanner.lanterna(on); ponte?.enviar(JSONObject().put("evento", "lanterna").put("on", on && ok).put("ok", ok)) }
            "zoom" -> scanner.zoom(j.optDouble("r", 1.0).toFloat())
            "focar" -> scanner.focar(j.optDouble("x", -1.0), j.optDouble("y", -1.0), j.optDouble("vw", 0.0))
            "stats" -> ponte?.enviar(scanner.estatisticas())
            "arquivo" -> arquivos.salvarDataUrl(j.optString("dados"), j.optString("nome", "arquivo"))
            "gps_iniciar" -> gpsIniciar(j.optString("t"), j.optString("k"))
            "bio_estado" -> ponte?.enviar(JSONObject().put("evento", "bio").put("suporta", Bio.suporta(this)).put("vinculado", Bio.vinculado(this)))
            "bio_guardar" -> Bio.guardar(this, j.optString("p"), j.optString("t"), j.optString("pessoa"), j.optString("local")) { st ->
                ponte?.enviar(JSONObject().put("evento", "bio").put("estado", st))
            }
            "login_guardar" -> loginGuardar(j.optString("login"), j.optString("senha"), j.optBoolean("forcar"))
            "login_bio_abrir" -> loginBioManual()
            "voz_ouvir" -> vozOuvir(j.optString("dica"))
            "login_esquecer" -> Bio.esquecer(this, "login")
            "bio_esquecer" -> { Bio.esquecer(this); ponte?.enviar(JSONObject().put("evento", "bio").put("estado", "esquecido")) }
            "gps_parar" -> { LocalizacaoService.parar(this); ponte?.enviar(JSONObject().put("evento", "gps").put("estado", "parado")) }
            "gps_estado" -> ponte?.enviar(JSONObject().put("evento", "gps").put("estado", if (LocalizacaoService.ativo) "ligado" else "parado"))
            "externo" -> j.optString("url").takeIf { it.isNotBlank() }?.let { externo(Uri.parse(it)) }
        }
    }

    /** Com o leitor aberto, a página fica transparente e a câmera nativa aparece por trás dela. */
    private fun transparente(on: Boolean) {
        web.setBackgroundColor(if (on) Color.TRANSPARENT else Color.BLACK)
        if (!on) preview.visibility = if (preview.visibility == View.VISIBLE) View.INVISIBLE else preview.visibility
    }

    private fun temCamera() = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun voltar() {
        // 1º fecha o que estiver aberto na página (câmera, janelas); depois volta a página; por fim minimiza
        web.evaluateJavascript("(function(){var d=document.querySelectorAll('dialog[open]');if(d.length){var x=d[d.length-1];var e=new Event('cancel',{cancelable:true});x.dispatchEvent(e);if(!e.defaultPrevented&&x.open)x.close();return 1}return 0})()") { r ->
            if (r == "1") return@evaluateJavascript
            if (web.canGoBack()) web.goBack() else moveTaskToBack(true)
        }
    }

    private fun semInternet() {
        val html = """<!doctype html><html lang="pt-BR"><head><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>body{margin:0;background:#0A0A0B;color:#F5F5F7;font:16px system-ui,sans-serif;display:grid;place-items:center;height:100vh;text-align:center}
            button{margin-top:18px;padding:14px 26px;border-radius:999px;border:0;font:600 16px system-ui;background:#F5F5F7;color:#111}</style></head>
            <body><div><h2>Sem conexão</h2><p>Não consegui abrir a EMV. Confira a internet e tente de novo.</p>
            <button onclick="location.href='${BuildConfig.SITE_URL}'">Tentar de novo</button></div></body></html>"""
        web.loadDataWithBaseURL(BuildConfig.SITE_URL, html, "text/html", "utf-8", BuildConfig.SITE_URL)
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); web.saveState(out) }

    override fun onPause() { super.onPause(); CookieManager.getInstance().flush() }
    override fun onResume() { super.onResume(); Atualizador.aoVoltar(this) }
    override fun onStop() { super.onStop(); Atualizador.aoSair(this) }

    override fun onDestroy() {
        scanner.destruir()
        web.destroy()
        super.onDestroy()
    }
}
