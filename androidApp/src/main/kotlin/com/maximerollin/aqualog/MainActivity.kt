package com.maximerollin.aqualog

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.first
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.maximerollin.aqualog.shared.InvitationLink
import com.maximerollin.aqualog.sharing.SharingViewModel
import com.maximerollin.aqualog.ui.theme.AquaLogTheme
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val proPurchaseCoordinator by lazy {
        (application as AquaLogApplication).proPurchaseCoordinator(this)
    }
    private val reviewCoordinator by lazy {
        (application as AquaLogApplication).reviewCoordinator()
    }
    private val homeViewModel: HomeViewModel by viewModels {
        val application = application as AquaLogApplication
        HomeViewModel.factory(
            repository = application.aquariumRepository,
            taskReminderScheduler = application.taskReminderScheduler,
            accountCoordinator = application.accountCoordinator,
            accountControlCoordinator = application.accountControlCoordinator,
            proPurchaseCoordinator = proPurchaseCoordinator,
            productTelemetry = application.productTelemetry,
            crashReporter = application.crashReporter,
            feedbackGateway = application.feedbackGateway,
            reviewCoordinator = reviewCoordinator,
            onSyncRetryRequested = { AndroidSyncScheduler.requestImmediate(application) },
            currentTimeMillis = application.currentTimeMillis,
            currentTimeZoneId = application.currentTimeZoneId,
        )
    }

    private val sharingViewModel: SharingViewModel? by lazy {
        val application = application as AquaLogApplication
        application.sharingCoordinator?.let { coordinator ->
            ViewModelProvider(
                this,
                viewModelFactory {
                    initializer {
                        SharingViewModel(coordinator, canInvite = true, application.productTelemetry)
                    }
                },
            )[SharingViewModel::class.java]
        }
    }

    private val createExportDocument = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) {
            homeViewModel.cancelPortableDataOperation()
        } else {
            writePortableExport(uri)
        }
    }

    private val createSpreadsheetDocument = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        if (uri == null) {
            homeViewModel.cancelPortableDataOperation()
        } else {
            writeSpreadsheetExport(uri)
        }
    }

    private val openImportDocument = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) {
            homeViewModel.cancelPortableDataOperation()
        } else {
            readPortableImport(uri)
        }
    }

    private val requestNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /**
     * Once, after the first Session: from then on tests come due and the weekly summary has something to say, and
     * neither notification can be shown without the permission. Tasks still ask on their own screen.
     */
    private fun askForNotificationsAfterFirstSession() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (!(application as AquaLogApplication).runsForegroundPrompts) return
        val preferences = getSharedPreferences("prompts", MODE_PRIVATE)
        if (preferences.getBoolean(NOTIFICATIONS_ASKED, false)) return
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                homeViewModel.uiState.first { it.setup != null && it.latestSession != null && it.rapidSession == null }
                if (preferences.getBoolean(NOTIFICATIONS_ASKED, false)) return@repeatOnLifecycle
                preferences.edit().putBoolean(NOTIFICATIONS_ASKED, true).apply()
                if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
    }

    /** What another device changed is only read during a sync, so each return to the app starts one. */
    override fun onStart() {
        super.onStart()
        val application = application as AquaLogApplication
        if (application.runsForegroundPrompts) AndroidSyncScheduler.requestImmediate(application)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android 15+ draws behind the system bars on its own; before that the bars keep the theme's grey unless asked.
        enableEdgeToEdge()
        askForNotificationsAfterFirstSession()
        (application as AquaLogApplication).attachReviewActivity(this)
        proPurchaseCoordinator
        setContent {
            AquaLogTheme {
                LightSystemBarsInLightTheme()
                AquaLogApp(
                    viewModel = homeViewModel,
                    onExportData = {
                        homeViewModel.startPortableDataOperation()
                        createExportDocument.launch("aqualog-export-v1.json")
                    },
                    onExportSpreadsheet = {
                        homeViewModel.startPortableDataOperation()
                        createSpreadsheetDocument.launch("aquagenda-${java.time.LocalDate.now()}.csv")
                    },
                    onImportData = {
                        homeViewModel.startPortableDataOperation()
                        openImportDocument.launch(arrayOf("application/json"))
                    },
                    externalLinks = ExternalLinks(
                        privacyUrl = BuildConfig.PRIVACY_URL,
                        termsUrl = BuildConfig.TERMS_URL,
                        supportEmail = BuildConfig.SUPPORT_EMAIL,
                        appVersion = BuildConfig.VERSION_NAME,
                        appBuild = BuildConfig.VERSION_CODE.toString(),
                        open = ::openExternalLink,
                    ),
                    rateApp = ::openStoreListing,
                    sharingViewModel = sharingViewModel,
                    onShareText = ::shareText,
                    onScanInvitation = ::scanInvitation,
                )
            }
        }
        handleAuthenticationIntent(intent)
        // A recreation still carries the launch intent, whose extras were already handled.
        if (savedInstanceState == null) {
            handleWidgetIntent(intent)
            handleActivityIntent(intent)
            handleInvitationIntent(intent)
        }
        // Reads an invitation left unanswered, which a sign-in by e-mail or Android closing the app can interrupt.
        sharingViewModel
    }

    override fun onDestroy() {
        (application as AquaLogApplication).detachReviewActivity(this)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAuthenticationIntent(intent)
        handleWidgetIntent(intent)
        handleActivityIntent(intent)
        handleInvitationIntent(intent)
    }

    /** A participant's activity notification opens its Aquarium, like a widget, without interrupting an entry. */
    private fun handleActivityIntent(intent: Intent?) {
        val aquariumId = intent?.getStringExtra(EXTRA_ACTIVITY_AQUARIUM_ID) ?: return
        setIntent(Intent(this, MainActivity::class.java))
        homeViewModel.openFromWidget(aquariumId, WidgetTarget.HOME)
    }

    private fun handleInvitationIntent(intent: Intent?) {
        val link = intent?.data?.toString()?.takeIf(InvitationLink::isInvitation) ?: return
        // Reopened from the recent apps, Android sends the link again: it was answered the first time.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        setIntent(Intent(this, MainActivity::class.java))
        sharingViewModel?.openInvitation(link)
    }

    /** Google's own screen reads the code: the app neither asks for the camera nor sees the picture. */
    private fun scanInvitation() {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { code -> code.rawValue?.let { sharingViewModel?.openInvitation(it) } }
            .addOnFailureListener { sharingViewModel?.reportScannerUnavailable() }
    }

    private fun handleWidgetIntent(intent: Intent?) {
        val target = intent?.getStringExtra(EXTRA_WIDGET_TARGET)
            ?.let { name -> WidgetTarget.entries.firstOrNull { it.name == name } } ?: return
        val aquariumId = intent.getStringExtra(EXTRA_WIDGET_AQUARIUM_ID)
        setIntent(Intent(this, MainActivity::class.java))
        homeViewModel.openFromWidget(aquariumId, target)
    }

    /** Opens Aquagenda's Google Play page: the store app when present, the web page otherwise. */
    /** Opens a hosted page in the browser or a `mailto:` in the e-mail app; any other scheme is ignored. */
    private fun openExternalLink(link: String) {
        val action = when {
            link.startsWith("https://") -> Intent.ACTION_VIEW
            // SENDTO reaches e-mail apps only, never a generic share sheet.
            link.startsWith("mailto:") -> Intent.ACTION_SENDTO
            else -> return
        }
        try {
            startActivity(Intent(action, Uri.parse(link)))
        } catch (_: ActivityNotFoundException) {
            // No app answers: the dialog that asked stays open, and the support one shows the address to copy.
        }
    }

    private fun shareText(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, null))
    }

    private fun openStoreListing() {
        val id = packageName
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$id")))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$id")))
        }
    }

    private fun handleAuthenticationIntent(intent: Intent?) {
        val callback = intent?.data ?: return
        // Glance's widget taps carry their own data (glance-action:/CALLBACK?appWidgetId=…): only the auth redirect is a callback.
        val expected = Uri.parse(BuildConfig.AUTH_REDIRECT_URL)
        if (callback.scheme != expected.scheme || callback.host != expected.host || callback.path != expected.path) return
        val callbackUrl = callback.toString()
        setIntent(Intent(this, MainActivity::class.java))
        homeViewModel.completeAccountCallback(callbackUrl)
    }

    private fun writePortableExport(uri: Uri) {
        lifecycleScope.launch {
            val succeeded = try {
                withContext(Dispatchers.IO) {
                    val payload = (application as AquaLogApplication).portableDataService.export()
                    requireNotNull(contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use {
                        it.write(payload)
                    }
                }
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (succeeded) homeViewModel.completePortableExport() else homeViewModel.failPortableDataAccess()
        }
    }

    /** The journal as one CSV, in the app's language and the device's region (separators, time zone). */
    private fun writeSpreadsheetExport(uri: Uri) {
        lifecycleScope.launch {
            val succeeded = try {
                withContext(Dispatchers.IO) {
                    val application = application as AquaLogApplication
                    val csv = exportCsvJournal(
                        application.aquariumRepository,
                        java.time.ZoneId.of(application.currentTimeZoneId()),
                        ownAccountId = homeViewModel.uiState.value.accountSettings.identity?.accountId,
                    )
                    requireNotNull(contentResolver.openOutputStream(uri, "wt")).use { it.write(csv.toByteArray(Charsets.UTF_8)) }
                }
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (succeeded) homeViewModel.completePortableExport() else homeViewModel.failPortableDataAccess()
        }
    }

    private fun readPortableImport(uri: Uri) {
        lifecycleScope.launch {
            val payload = try {
                withContext(Dispatchers.IO) { readPortablePayload(uri) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                homeViewModel.failPortableDataAccess()
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                (application as AquaLogApplication).portableDataService.importData(payload)
            }
            homeViewModel.completePortableImport(result)
        }
    }

    private fun readPortablePayload(uri: Uri): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        requireNotNull(contentResolver.openInputStream(uri)).use { input ->
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                require(total <= MAX_PORTABLE_DATA_BYTES) { "Portable data file is too large" }
                output.write(buffer, 0, read)
            }
        }
        return output.toString(Charsets.UTF_8.name())
    }

    companion object {
        const val EXTRA_WIDGET_AQUARIUM_ID = "widget-aquarium-id"
        const val EXTRA_WIDGET_TARGET = "widget-target"
        const val EXTRA_ACTIVITY_AQUARIUM_ID = "activity-aquarium-id"
        private const val NOTIFICATIONS_ASKED = "notifications-asked"
        private const val MAX_PORTABLE_DATA_BYTES = 10 * 1024 * 1024
    }
}

@Composable
private fun LightSystemBarsInLightTheme() {
    val dark = isSystemInDarkTheme()
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window
        if (window != null) {
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
}
