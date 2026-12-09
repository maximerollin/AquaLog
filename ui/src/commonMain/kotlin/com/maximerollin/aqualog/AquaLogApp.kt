package com.maximerollin.aqualog

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Links configured by the host app and how to open them. A page counts as configured only when it is an `https://` URL, the
 * support address only when it is a plain e-mail address; anything else, blank included, is not configured.
 */
class ExternalLinks(
    val privacyUrl: String = "",
    val termsUrl: String = "",
    val supportEmail: String = "",
    /** The app's version, said in the subject of a support e-mail. */
    val appVersion: String = "",
    /** The build number, shown with [appVersion] at the foot of More. */
    val appBuild: String = "",
    val open: (String) -> Unit = {},
) {
    /** Opens the privacy policy, or null when no page is configured. */
    val openPrivacy: (() -> Unit)? get() = opener(privacyUrl)

    /** Opens the terms of use, or null when no page is configured. */
    val openTerms: (() -> Unit)? get() = opener(termsUrl)

    /** The support address, or null when none is configured. */
    val configuredSupportEmail: String? get() = supportEmail.takeIf(SupportEmail::matches)

    private fun opener(url: String): (() -> Unit)? = if (url.startsWith("https://")) ({ open(url) }) else null
}

private val SupportEmail = Regex("""[^\s@?&#%]+@[^\s@?&#%]+""")

/** The `mailto:` URI of a support e-mail to [email] whose subject is [subject]; the body is left empty for the user. */
internal fun supportMailto(email: String, subject: String): String = "mailto:$email?subject=${subject.percentEncoded()}"

private fun String.percentEncoded(): String = buildString {
    this@percentEncoded.encodeToByteArray().forEach { byte ->
        val char = byte.toInt().toChar()
        if (byte >= 0 && (char.isLetterOrDigit() || char in "-._~")) {
            append(char)
        } else {
            append('%').append((byte.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0'))
        }
    }
}

@Composable
fun AquaLogApp(
    viewModel: HomeViewModel,
    onExportData: () -> Unit,
    onImportData: () -> Unit,
    externalLinks: ExternalLinks,
    rateApp: (() -> Unit)? = null,
    onExportSpreadsheet: () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // A notification tap brings back a home computed on an earlier day.
    LifecycleStartEffect(viewModel) {
        viewModel.refreshForToday()
        onStopOrDispose { }
    }
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
    ) { contentPadding ->
        AquaLogContent(
            state = uiState,
            viewModel = viewModel,
            onExportData = onExportData,
            onExportSpreadsheet = onExportSpreadsheet,
            onImportData = onImportData,
            externalLinks = externalLinks,
            rateApp = rateApp,
            contentPadding = contentPadding,
        )
    }
}
