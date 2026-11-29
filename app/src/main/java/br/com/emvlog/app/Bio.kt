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
    private const val CHAVE = "emv_bio_qr"
    private const val PREFS = "emv_bio"

    fun suporta(ctx: Context): Boolean =
        BiometricManager.from(ctx).canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    fun vinculado(ctx: Context): Boolean = prefs(ctx).getString("dados", null) != null

    fun pessoa(ctx: Context): String = prefs(ctx).getString("pessoa", "") ?: ""

    fun esquecer(ctx: Context) {
        prefs(ctx).edit().clear().apply()
        try { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(CHAVE) } catch (_: Exception) {}
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun novaChave(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        try { ks.deleteEntry(CHAVE) } catch (_: Exception) {}
        val b = KeyGenParameterSpec.Builder(CHAVE, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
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

    private fun chave(): SecretKey? {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return ks.getKey(CHAVE, null) as? SecretKey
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
    fun guardar(act: FragmentActivity, p: String, t: String, pessoa: String, local: String, fim: (String) -> Unit) {
        if (!suporta(act)) { fim("sem_biometria"); return }
        val cipher = try { Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, novaChave()) } }
        catch (e: Exception) { fim("erro"); return }
        prompt(act, "Ativar a entrada com digital/rosto", "Confirme para guardar o acesso de $pessoa neste celular", cipher, { c ->
            try {
                val dados = c.doFinal(JSONObject().put("p", p).put("t", t).toString().toByteArray())
                prefs(act).edit()
                    .putString("dados", Base64.encodeToString(dados, Base64.NO_WRAP))
                    .putString("iv", Base64.encodeToString(c.iv, Base64.NO_WRAP))
                    .putString("pessoa", pessoa).putString("local", local).apply()
                fim("ok")
            } catch (e: Exception) { fim("erro") }
        }, { cancel, _ -> fim(if (cancel) "cancelado" else "erro") })
    }

    /** Pede a digital/rosto e devolve (p, t) para entrar. null = cancelou/erro (abre o site normal). */
    fun abrir(act: FragmentActivity, fim: (Pair<String, String>?) -> Unit) {
        val pr = prefs(act)
        val dados = pr.getString("dados", null); val iv = pr.getString("iv", null)
        if (dados == null || iv == null) { fim(null); return }
        val cipher = try {
            val k = chave() ?: run { esquecer(act); fim(null); return }
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP))) }
        } catch (e: KeyPermanentlyInvalidatedException) { esquecer(act); fim(null); return }   // digital nova cadastrada no celular
        catch (e: Exception) { fim(null); return }
        val quem = pr.getString("pessoa", "") ?: ""; val local = pr.getString("local", "") ?: ""
        prompt(act, "Entrar na EMV", if (quem.isNotEmpty()) "$quem · $local" else "Use a digital ou o rosto", cipher, { c ->
            try {
                val j = JSONObject(String(c.doFinal(Base64.decode(dados, Base64.NO_WRAP))))
                fim(Pair(j.getString("p"), j.getString("t")))
            } catch (e: Exception) { fim(null) }
        }, { _, _ -> fim(null) })
    }
}
