package br.com.emvlog.app

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * v206 · ATUALIZAÇÃO DO APP SOZINHA (de verdade).
 * O que muda no SISTEMA (o zip instalado em Admin › Atualizar) já aparece no app na hora, porque o app abre o site.
 * Versão nova do PRÓPRIO app (leitor, digital, localização…):
 *  1) ao abrir, o app confere no GitHub e BAIXA a versão nova em segundo plano, sem perguntar nada;
 *  2) quando a pessoa sai do app (tela de início / outro app), ele instala sozinho. No Android 12 ou mais novo, depois da
 *     primeira vez, não aparece nenhuma pergunta; na primeira vez (ou em Android antigo) o próprio Android mostra
 *     "Atualizar este app?" ao voltar para o app — um toque.
 *  3) nunca instala no meio de uma entrega (localização do motorista ligada): espera terminar.
 * O Android confere a assinatura: só aceita o arquivo se for da mesma chave do app instalado.
 * Instalado pela Play Store? Quem atualiza é a Play: aqui não faz nada.
 */
object Atualizador {
    private const val API = "https://api.github.com/repos/santanashopmp16-eng/EMV-/releases/latest"
    private const val INTERVALO = 60L * 60 * 1000          // confere no máximo 1 vez por hora
    private const val ACAO = "br.com.emvlog.app.ATUALIZOU"
    private val exec = Executors.newSingleThreadExecutor()
    @Volatile private var instalando = false
    private val mao = Handler(Looper.getMainLooper())
    private var agendado: Runnable? = null

    private fun daPlay(ctx: Context): Boolean = try {
        val pm = ctx.packageManager
        val inst = if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(ctx.packageName).installingPackageName
                   else @Suppress("DEPRECATION") pm.getInstallerPackageName(ctx.packageName)
        inst == "com.android.vending"
    } catch (_: Exception) { false }

    private fun numero(v: String): Int = Regex("(\\d+)\\s*$").find(v)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    private fun pasta(ctx: Context) = File(ctx.cacheDir, "atualiza").apply { mkdirs() }
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("emv_atualiza", Context.MODE_PRIVATE)
    private fun podeInstalar(ctx: Context) = Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    /** Arquivo da versão nova já baixado e pronto (ou null). */
    private fun pronto(ctx: Context): File? {
        val n = prefs(ctx).getInt("pronto_n", 0)
        if (n <= numero(BuildConfig.VERSION_NAME)) { pasta(ctx).listFiles()?.forEach { it.delete() }; return null }
        val f = File(pasta(ctx), "EMV-$n.apk")
        return if (f.isFile && f.length() > 100_000) f else null
    }

    /** Ao abrir o app: confere e baixa em segundo plano (sem perguntar). */
    fun verificar(act: Activity) {
        if (daPlay(act)) return
        val pr = prefs(act)
        val agora = System.currentTimeMillis()
        if (agora - pr.getLong("visto", 0) < INTERVALO) return
        pr.edit().putLong("visto", agora).apply()
        val ctx = act.applicationContext
        exec.execute {
            try {
                val c = URL(API).openConnection() as HttpURLConnection
                c.connectTimeout = 10_000; c.readTimeout = 15_000
                c.setRequestProperty("Accept", "application/vnd.github+json")
                c.setRequestProperty("User-Agent", "EMVApp/" + BuildConfig.VERSION_NAME)
                if (c.responseCode != 200) return@execute
                val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() }); c.disconnect()
                val tag = j.optString("tag_name")                       // ex.: app-1.0.7
                val n = numero(tag)
                if (n <= numero(BuildConfig.VERSION_NAME)) return@execute
                var apk = ""
                val a = j.optJSONArray("assets")
                if (a != null) for (i in 0 until a.length()) { val o = a.getJSONObject(i); if (o.optString("name") == "EMV.apk") apk = o.optString("browser_download_url") }
                if (!apk.startsWith("https://")) return@execute
                pr.edit().putString("link", apk).putString("tag", tag).apply()
                if (pronto(ctx) != null && prefs(ctx).getInt("pronto_n", 0) == n) return@execute
                // baixa (segue os redirecionamentos do GitHub, todos em https)
                val tmp = File(pasta(ctx), "baixando.apk"); tmp.delete()
                var url = URL(apk); var hops = 0
                while (true) {
                    val d = url.openConnection() as HttpURLConnection
                    d.instanceFollowRedirects = false; d.connectTimeout = 15_000; d.readTimeout = 60_000
                    d.setRequestProperty("User-Agent", "EMVApp/" + BuildConfig.VERSION_NAME)
                    val code = d.responseCode
                    if (code in 300..399 && hops++ < 6) { val loc = d.getHeaderField("Location") ?: return@execute; d.disconnect(); url = URL(url, loc); if (url.protocol != "https") return@execute; continue }
                    if (code != 200) { d.disconnect(); return@execute }
                    d.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                    d.disconnect(); break
                }
                if (tmp.length() < 100_000) { tmp.delete(); return@execute }
                pasta(ctx).listFiles()?.forEach { if (it.name != tmp.name) it.delete() }
                tmp.renameTo(File(pasta(ctx), "EMV-$n.apk"))
                pr.edit().putInt("pronto_n", n).apply()
            } catch (_: Exception) { /* sem internet: tenta na próxima abertura */ }
        }
    }

    /** Saiu do app: espera 1 minuto fora (não atrapalha câmera, arquivos ou WhatsApp abertos pelo app) e instala. */
    fun aoSair(act: Activity) {
        if (daPlay(act) || instalando || LocalizacaoService.ativo || pronto(act) == null) return
        agendado?.let { mao.removeCallbacks(it) }
        val r = Runnable { agendado = null; instalarJa(act) }
        agendado = r; mao.postDelayed(r, 60_000)
    }
    private fun instalarJa(act: Activity) {
        if (daPlay(act) || instalando || LocalizacaoService.ativo) return
        val f = pronto(act) ?: return
        if (!podeInstalar(act)) return
        val pr = prefs(act)
        if (System.currentTimeMillis() - pr.getLong("tentou", 0) < 30L * 60 * 1000) return   // recusou há pouco: não insiste
        pr.edit().putLong("tentou", System.currentTimeMillis()).apply()
        instalar(act.applicationContext, f)
    }

    /** Voltou para o app: se o Android pediu confirmação, mostra; se falta a permissão, pede UMA vez. */
    fun aoVoltar(act: Activity) {
        agendado?.let { mao.removeCallbacks(it) }; agendado = null
        if (daPlay(act)) return
        val pr = prefs(act)
        val conf = Receptor.confirmar
        if (conf != null) {
            Receptor.confirmar = null
            try { act.startActivity(conf.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Exception) {}
        }
        pronto(act) ?: return
        if (podeInstalar(act)) return   // instala sozinho quando sair do app
        if (System.currentTimeMillis() - pr.getLong("pediu_perm", 0) < 24L * 3600 * 1000) return
        pr.edit().putLong("pediu_perm", System.currentTimeMillis()).apply()
        if (act.isFinishing) return
        AlertDialog.Builder(act)
            .setTitle("Atualização automática do app")
            .setMessage("A versão " + (pr.getString("tag", "") ?: "").removePrefix("app-") + " do app EMV já foi baixada. Para o app se atualizar sozinho daqui para frente, permita UMA vez: na próxima tela, ligue \"Permitir desta fonte\" e volte.")
            .setPositiveButton("Permitir") { _, _ ->
                try { act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.packageName))) } catch (_: Exception) { instalarPeloNavegador(act) }
            }
            .setNegativeButton("Agora não", null)
            .show()
    }

    private fun instalarPeloNavegador(act: Activity) {
        val link = prefs(act).getString("link", "") ?: ""
        if (link.startsWith("https://")) try { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }

    private fun instalar(ctx: Context, f: File) {
        instalando = true
        exec.execute {
            try {
                val pi = ctx.packageManager.packageInstaller
                val p = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                p.setAppPackageName(ctx.packageName)
                if (Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                val id = pi.createSession(p)
                pi.openSession(id).use { s ->
                    s.openWrite("EMV.apk", 0, f.length()).use { o -> f.inputStream().use { it.copyTo(o) }; s.fsync(o) }
                    val it = Intent(ctx, Receptor::class.java).setAction(ACAO)
                    val fl = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    s.commit(PendingIntent.getBroadcast(ctx, id, it, fl).intentSender)
                }
            } catch (_: Exception) { instalando = false }
        }
    }

    /** Resposta do Android sobre a instalação. */
    class Receptor : BroadcastReceiver() {
        companion object { @Volatile var confirmar: Intent? = null }
        override fun onReceive(ctx: Context, i: Intent) {
            when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    // primeira vez / Android antigo: o Android quer um "Atualizar". Mostra quando a pessoa voltar ao app.
                    @Suppress("DEPRECATION") val c = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else i.getParcelableExtra(Intent.EXTRA_INTENT)
                    confirmar = c; instalando = false
                }
                PackageInstaller.STATUS_SUCCESS -> { instalando = false }
                else -> { instalando = false }
            }
        }
    }
}
