package com.dostup.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.dostup.app.R
import com.dostup.app.update.ApkInstaller
import com.dostup.app.update.DownloadProgress
import com.dostup.app.update.UpdateChecker
import com.dostup.app.update.UpdateRejected
import kotlinx.coroutines.CancellationException
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.Text
import java.io.File

private enum class Step {
    CHECK, CURRENT, CHECK_FAILED, AVAILABLE, DOWNLOAD, DOWNLOAD_FAILED, REJECTED, READY, INSTALL, INSTALL_FAILED,
}

@Composable
internal fun UpdateDialog(updates: UpdateChecker, fromSettings: Boolean, dismiss: () -> Unit) {
    val context = LocalContext.current
    var version by rememberSaveable { mutableStateOf(updates.newVersion.value) }
    var step by rememberSaveable { mutableStateOf(if (fromSettings || version == null) Step.CHECK else Step.AVAILABLE) }
    var progress by remember { mutableStateOf<DownloadProgress?>(null) }
    fun allowed() = context.packageManager.canRequestPackageInstalls()
    var permission by remember { mutableStateOf(allowed()) }
    val grant = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        permission = allowed()
        if (permission) step = Step.INSTALL
    }

    LaunchedEffect(step) {
        when (step) {
            Step.CHECK -> {
                if (updates.checkIfDue(force = true)) {
                    version = updates.newVersion.value
                    step = if (version == null) Step.CURRENT else Step.AVAILABLE
                } else step = Step.CHECK_FAILED
            }
            Step.DOWNLOAD, Step.INSTALL -> {
                val target = version ?: return@LaunchedEffect
                progress = null
                try {
                    val file = updates.downloader.fetch(
                        File(context.cacheDir, "updates"), target,
                        verify = { ApkInstaller.verify(context, it, target) },
                        progress = { progress = it },
                    )
                    permission = allowed()
                    if (step == Step.INSTALL && permission) {
                        ApkInstaller.open(context, file)
                        dismiss()
                    } else step = Step.READY
                } catch (e: CancellationException) {
                    throw e
                } catch (e: UpdateRejected) {
                    step = Step.REJECTED
                } catch (e: Exception) {
                    step = if (step == Step.INSTALL) Step.INSTALL_FAILED else Step.DOWNLOAD_FAILED
                }
            }
            else -> Unit
        }
    }
    val current = progress
    val fraction = current?.total?.let { (current.bytes.toFloat() / it).coerceIn(0f, 1f) }
    val summary = when (step) {
        Step.CHECK -> stringResource(R.string.update_checking)
        Step.CURRENT -> stringResource(R.string.update_current)
        Step.CHECK_FAILED -> stringResource(R.string.update_check_failed)
        Step.AVAILABLE -> stringResource(R.string.update_prompt)
        Step.DOWNLOAD -> when {
            current == null -> stringResource(R.string.update_preparing)
            current.verifying -> stringResource(R.string.update_verifying)
            fraction == null -> stringResource(R.string.update_bytes, current.bytes / 1048576.0)
            else -> stringResource(R.string.update_percent, (fraction * 100).toInt())
        }
        Step.DOWNLOAD_FAILED -> stringResource(R.string.update_download_failed)
        Step.REJECTED -> stringResource(R.string.update_rejected)
        Step.READY -> stringResource(if (permission) R.string.update_ready else R.string.update_permission)
        Step.INSTALL -> stringResource(R.string.update_verifying)
        Step.INSTALL_FAILED -> stringResource(R.string.update_install_failed)
    }
    UpdateWindow(
        title = version?.takeUnless { step == Step.CHECK || step == Step.CHECK_FAILED }
            ?.let { "ByeByeRKN $it" } ?: stringResource(R.string.update_check),
        summary = summary,
        onDismissRequest = dismiss,
    ) {
        if (step == Step.DOWNLOAD && fraction != null && !current.verifying) {
            val bar = Modifier.height(5.dp).clip(RoundedCornerShape(4.dp))
            Box(bar.fillMaxWidth().background(Palette.bgPanel)) {
                Box(bar.fillMaxWidth(fraction).background(Palette.brand))
            }
            Spacer(Modifier.height(16.dp))
        }
        when (step) {
            Step.AVAILABLE -> DialogButtons(stringResource(R.string.update_download), dismiss) { step = Step.DOWNLOAD }
            Step.READY -> DialogButtons(
                stringResource(if (permission) R.string.update_install else R.string.update_allow), dismiss,
            ) {
                if (allowed()) step = Step.INSTALL
                else runCatching {
                    grant.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
                }.onFailure { step = Step.INSTALL_FAILED }
            }
            Step.CHECK_FAILED, Step.REJECTED, Step.DOWNLOAD_FAILED, Step.INSTALL_FAILED -> {
                DialogButtons(stringResource(R.string.update_retry), dismiss) {
                    step = when (step) {
                        Step.CHECK_FAILED -> Step.CHECK
                        Step.INSTALL_FAILED -> Step.READY
                        else -> Step.DOWNLOAD
                    }
                }
            }
            else -> TextButton(
                text = stringResource(if (step == Step.CURRENT) android.R.string.ok else R.string.cancel),
                modifier = Modifier.fillMaxWidth(), onClick = dismiss,
            )
        }
    }
}

@Composable
private fun UpdateWindow(
    title: String, summary: String, onDismissRequest: () -> Unit, content: @Composable () -> Unit,
) {
    Dialog(onDismissRequest = onDismissRequest) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Palette.bgSurfaceAlt)
                .verticalScroll(rememberScrollState()).padding(20.dp),
        ) {
            Text(title, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = Palette.textPrimary)
            Spacer(Modifier.height(10.dp))
            Text(summary, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                fontSize = 15.sp, color = Palette.textSecondary)
            Spacer(Modifier.height(20.dp))
            content()
        }
    }
}
