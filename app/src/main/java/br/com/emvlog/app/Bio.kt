package br.com.emvlog.app

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * v191 · ENTRAR PELO QR COM A DIGITAL / ROSTO DO CELULAR.
 * O código do aparelho (vindo da EMV) fica cifrado com uma chave do Android Keystore que SÓ abre depois da
 * biometria forte do celular (digital, ou rosto quando o aparelho tem rosto seguro). Ninguém lê o código
 * sem a digital/rosto do dono — nem outro app, nem quem pegar o celular desbloqueado.
 * Se a pessoa cadastrar uma digital nova no celular, a chave é invalidada e precisa ativar de novo (segurança).
 */
object Bio {
    // v198 · dois cofres: "qr" (quem entra pelo QR) e "login" (login + senha de quem entra pela tela de login)
    private fun CHAVE(slot: String) = if (slot == "qr") "emv_bio_qr" else "emv_bio_$slot"
    private fun PREFS(slot: String) = if (slot == "qr") "emv_bio" else "emv_bio_$slot"

    fun suporta(ctx: Context): Boolean =
        BiometricManager.from(ctx).canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    fun vinculado(ctx: Context, slot: String = "qr"): Boolean = prefs(ctx, slot).getString("dados", null) != null

    fun pessoa(ctx: Context, slot: String = "qr"): String = prefs(ctx, slot).getString("pessoa", "") ?: ""

    fun esquecer(ctx: Context, slot: String = "qr") {
        prefs(ctx, slot).edit().clear().apply()
        try { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(CHAVE(slot)) } catch (_: Exception) {}
    }

    private fun prefs(ctx: Context, slot: String = "qr") = ctx.getSharedPreferences(PREFS(slot), Context.MODE_PRIVATE)

    private fun novaChave(slot: String): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        try { ks.deleteEntry(CHAVE(slot)) } catch (_: Exception) {}
        val b = KeyGenParameterSpec.Builder(CHAVE(slot), KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= 30) b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(b.build())
        return g.generateKey()
    }

    private fun chave(slot: String): SecretKey? {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return ks.getKey(CHAVE(slot), null) as? SecretKey
    }

    private fun prompt(act: FragmentActivity, titulo: String, sub: String, cipher: Cipher,
                       ok: (Cipher) -> Unit, falhou: (cancelado: Boolean, msg: String) -> Unit) {
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(titulo).setSubtitle(sub)
            .setNegativeButtonText("Agora não")
            .setAllowedAuthenticators(BIOMETRIC_STRONG)
            .build()
        val bp = BiometricPrompt(act, ContextCompat.getMainExecutor(act), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) {
                val c = r.cryptoObject?.cipher
                if (c == null) falhou(false, "Biometria sem chave.") else ok(c)
            }
            override fun onAuthenticationError(code: Int, msg: CharSequence) {
                val cancel = code == BiometricPrompt.ERROR_NEGATIVE_BUTTON || code == BiometricPrompt.ERROR_USER_CANCELED || code == BiometricPrompt.ERROR_CANCELED
                falhou(cancel, msg.toString())
            }
        })
        bp.authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }

    /** Guarda o acesso (p = código do QR, t = código deste aparelho) depois da digital/rosto. */
    fun guardar(act: FragmentActivity, p: String, t: String, pessoa: String, local: String, fim: (String) -> Unit) =
        guardarJson(act, "qr", JSONObject().put("p", p).put("t", t), pessoa, local, "Confirme para guardar o acesso de $pessoa neste celular", fim)

    fun guardarJson(act: FragmentActivity, slot: String, conteudo: JSONObject, pessoa: String, local: String, sub: String, fim: (String) -> Unit) {
        if (!suporta(act)) { fim("sem_biometria"); return }
        val cipher = try { Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, novaChave(slot)) } }
        catch (e: Exception) { fim("erro"); return }
        prompt(act, "Ativar a entrada com digital/rosto", sub, cipher, { c ->
            try {
                val dados = c.doFinal(conteudo.toString().toByteArray())
                prefs(act, slot).edit()
                    .putString("dados", Base64.encodeToString(dados, Base64.NO_WRAP))
                    .putString("iv", Base64.encodeToString(c.iv, Base64.NO_WRAP))
                    .putString("pessoa", pessoa).putString("local", local).apply()
                fim("ok")
            } catch (e: Exception) { fim("erro") }
        }, { cancel, _ -> fim(if (cancel) "cancelado" else "erro") })
    }

    /** Pede a digital/rosto e devolve (p, t) para entrar. null = cancelou/erro (abre o site normal). */
    fun abrir(act: FragmentActivity, fim: (Pair<String, String>?) -> Unit) =
        abrirJson(act, "qr") { j -> fim(if (j == null) null else try { Pair(j.getString("p"), j.getString("t")) } catch (_: Exception) { null }) }

    fun abrirJson(act: FragmentActivity, slot: String, fim: (JSONObject?) -> Unit) {
        val pr = prefs(act, slot)
        val dados = pr.getString("dados", null); val iv = pr.getString("iv", null)
        if (dados == null || iv == null) { fim(null); return }
        val cipher = try {
            val k = chave(slot) ?: run { esquecer(act, slot); fim(null); return }
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP))) }
        } catch (e: KeyPermanentlyInvalidatedException) { esquecer(act, slot); fim(null); return }   // digital nova cadastrada no celular
        catch (e: Exception) { fim(null); return }
        val quem = pr.getString("pessoa", "") ?: ""; val local = pr.getString("local", "") ?: ""
        prompt(act, "Entrar na EMV", if (quem.isNotEmpty()) (if (local.isNotEmpty()) "$quem · $local" else quem) else "Use a digital ou o rosto", cipher, { c ->
            try { fim(JSONObject(String(c.doFinal(Base64.decode(dados, Base64.NO_WRAP))))) } catch (e: Exception) { fim(null) }
        }, { _, _ -> fim(null) })
    }
}
