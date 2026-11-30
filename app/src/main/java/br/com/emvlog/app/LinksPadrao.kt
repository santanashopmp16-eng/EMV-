package br.com.emvlog.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * v202 · LINKS DA EMV ABRINDO DIRETO NO APP (Android 12+).
 * O link da coleta chega no WhatsApp do motorista; para ele abrir no app (e a localização seguir com a tela
 * bloqueada e outros apps abertos), o Android precisa que "emvlog.rf.gd" esteja marcado em "Abrir por padrão".
 * Pergunta uma vez e leva direto para essa tela.
 */
object LinksPadrao {
    fun verificar(act: Activity) {
        if (Build.VERSION.SDK_INT < 31) return
        val pr = act.getSharedPreferences("emv_app", Context.MODE_PRIVATE)
        if (pr.getBoolean("links_perguntado", false)) return
        val st = try { act.getSystemService(DomainVerificationManager::class.java)?.getDomainVerificationUserState(act.packageName) } catch (_: Exception) { null } ?: return
        val s = st.hostToStateMap["emvlog.rf.gd"]
        if (s == DomainVerificationUserState.DOMAIN_STATE_SELECTED || s == DomainVerificationUserState.DOMAIN_STATE_VERIFIED) return
        pr.edit().putBoolean("links_perguntado", true).apply()
        AlertDialog.Builder(act)
            .setTitle("Abrir os links da EMV no app")
            .setMessage("Assim, o link de coleta que chega pelo WhatsApp abre direto aqui no app, e a coleta e a entrega são registradas mesmo com outros apps abertos ou a tela bloqueada.\n\nNa próxima tela, toque em \"Adicionar link\" e marque emvlog.rf.gd.")
            .setPositiveButton("Configurar") { _, _ ->
                try { act.startActivity(Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, Uri.parse("package:" + act.packageName))) }
                catch (_: Exception) { try { act.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + act.packageName))) } catch (_: Exception) {} }
            }
            .setNegativeButton("Agora não", null)
            .show()
    }
}
