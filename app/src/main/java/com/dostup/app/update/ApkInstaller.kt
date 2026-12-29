package com.dostup.app.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File

internal data class ApkIdentity(
    val packageName: String, val version: String?, val code: Long, val signers: Set<String>,
) {
    fun accepts(candidate: ApkIdentity, expected: String): Boolean =
        candidate.packageName == packageName && candidate.version == expected &&
            candidate.code > code && signers.isNotEmpty() && candidate.signers == signers
}

internal object ApkInstaller {
    @Suppress("DEPRECATION")
    fun verify(context: Context, apk: File, version: String): Boolean = runCatching {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
            else PackageManager.GET_SIGNATURES
        val current = pm.getPackageInfo(context.packageName, flags)
        val update = pm.getPackageArchiveInfo(apk.absolutePath, flags) ?: return false
        if ((update.applicationInfo?.minSdkVersion ?: Int.MAX_VALUE) > Build.VERSION.SDK_INT) return false
        current.identity().accepts(update.identity(), version)
    }.getOrDefault(false)

    @Suppress("DEPRECATION")
    private fun PackageInfo.identity(): ApkIdentity {
        val current = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
        val code = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()
        return ApkIdentity(packageName, versionName, code, current.orEmpty().map { it.toCharsString() }.toSet())
    }

    fun open(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        context.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
    }
}
