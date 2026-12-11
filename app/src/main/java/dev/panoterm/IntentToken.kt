package dev.panoterm

import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * MainActivity is exported (launcher, "Share" menu), so any app can start it with extras. The
 * extras that open a session or connect to a host only count when they carry this random
 * secret, which only PanoTerm's own shortcuts and notifications have. Without it another app
 * that learned a host id could make PanoTerm connect.
 */
object IntentToken {
    private const val EXTRA = "dev.panoterm.token"
    private const val PREFS = "intent_token"
    @Volatile private var cached: String? = null

    @Synchronized
    fun get(ctx: Context): String {
        cached?.let { return it }
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val t = prefs.getString("token", null) ?: run {
            val b = ByteArray(24).also { SecureRandom().nextBytes(it) }
            Base64.getUrlEncoder().withoutPadding().encodeToString(b).also { prefs.edit { putString("token", it) } }
        }
        cached = t
        return t
    }

    fun add(ctx: Context, i: Intent): Intent = i.putExtra(EXTRA, get(ctx))

    /** The intent came from one of PanoTerm's own shortcuts or notifications. */
    fun valid(ctx: Context, i: Intent): Boolean {
        val t = i.getStringExtra(EXTRA) ?: return false
        return MessageDigest.isEqual(t.toByteArray(), get(ctx).toByteArray())
    }
}
