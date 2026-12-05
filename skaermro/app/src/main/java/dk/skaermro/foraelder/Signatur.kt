package dk.skaermro.foraelder

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

/**
 * SHA-1-fingeraftrykket af nøglen, appen er signeret med. Google-login virker
 * kun, hvis det er tilføjet til Android-appen i Firebase-projektet.
 */
fun appensSha1(ctx: Context): String? = runCatching {
    val pm = ctx.packageManager
    val signaturer = if (Build.VERSION.SDK_INT >= 28) {
        val info = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
        if (info == null) null
        else if (info.hasMultipleSigners()) info.apkContentsSigners
        else info.signingCertificateHistory
    } else {
        @Suppress("DEPRECATION")
        pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES).signatures
    }
    val foerste = signaturer?.lastOrNull() ?: return null
    MessageDigest.getInstance("SHA-1").digest(foerste.toByteArray())
        .joinToString(":") { String.format("%02X", it) }
}.getOrNull()
