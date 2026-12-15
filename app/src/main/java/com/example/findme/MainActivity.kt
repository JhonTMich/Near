package com.example.findme

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.example.findme.ui.screen.account.AccountScreen
import com.example.findme.ui.screen.account.AccountViewModel
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.findme.ui.components.AppUpdateDialog
import com.example.findme.ui.screen.UpdateViewModel
import com.example.findme.ui.theme.NearTheme
import com.example.findme.util.ApkUpdateInstaller
import com.example.findme.domain.model.ConfirmationLink
import androidx.compose.material3.AlertDialog
import com.example.findme.data.local.AccountSettingsRepository
import com.example.findme.data.local.AppTheme
import com.example.findme.util.NotificationHelper

private const val NOTIFICATION_PROMPT_SEEN = "notification_prompt_seen"

class MainActivity : ComponentActivity() {
    private var confirmationLink by mutableStateOf<ConfirmationLink?>(null)
    private var scheduleDate: java.time.LocalDate? = null
    private var notificationDestination by mutableStateOf<String?>(null)
    private val appSettings by lazy { AccountSettingsRepository(applicationContext) }
    private val updateViewModel: UpdateViewModel by viewModels()
    private val accountViewModel: AccountViewModel by viewModels()

    private val promptPreferences by lazy { getSharedPreferences("findme_prompts", MODE_PRIVATE) }
    private val requestPermissionLauncher =registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val installPermissionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (packageManager.canRequestPackageInstalls()) updateViewModel.requestInstallation()
        else updateViewModel.installationUnavailable()
    }
    private val installerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode != RESULT_OK) updateViewModel.installationCancelled()
    }

    private fun installDownloadedUpdate() {
        val file = updateViewModel.state.value.downloadedApk ?: return
        try {
            if (!packageManager.canRequestPackageInstalls()) {
                updateViewModel.permissionRequested()
                installPermissionLauncher.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")))
            } else {
                updateViewModel.installerOpened()
                installerLauncher.launch(ApkUpdateInstaller.intent(this, file))
            }
        } catch (_: ActivityNotFoundException) {
            updateViewModel.installationUnavailable()
        } catch (_: SecurityException) {
            updateViewModel.installationUnavailable()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        receiveConfirmation(intent)
        com.example.findme.util.NotificationHelper.createNotificationChannel(this)
        // Looks for a new version in the background too, and notifies it once.
        com.example.findme.util.UpdateCheckWorker.schedule(this)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            val theme by appSettings.theme.collectAsStateWithLifecycle(initialValue = AppTheme.Dark)
            // Status and navigation bar icons follow the theme so they stay visible on a light background.
            LaunchedEffect(theme) {
                val bars = if (theme == AppTheme.Light)
                    SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                    else SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            val accountState by accountViewModel.state.collectAsStateWithLifecycle()
            NearTheme(theme = theme) {
                val updateState by updateViewModel.state.collectAsStateWithLifecycle()
                // Defer the installer until this activity is visible; consume each request once.
                LifecycleResumeEffect(updateState.requestInstall) {
                    if (updateState.requestInstall) {
                        updateViewModel.consumeInstallRequest()
                        installDownloadedUpdate()
                    }
                    onPauseOrDispose { }
                }
                AppUpdateDialog(updateState, updateViewModel::update, updateViewModel::dismiss, updateViewModel::cancelDownload)
                // Ask for notifications only once signed in, after explaining what they are for.
                // A "not now" is remembered; the Profile screen still links to Android settings.
                var explainNotifications by remember { mutableStateOf(false) }
                LaunchedEffect(accountState.signedIn) {
                    explainNotifications = accountState.signedIn && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        androidx.core.content.ContextCompat.checkSelfPermission(this@MainActivity,
                            android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
                        !promptPreferences.getBoolean(NOTIFICATION_PROMPT_SEEN, false)
                }
                if (explainNotifications) {
                    val close = { explainNotifications = false; promptPreferences.edit().putBoolean(NOTIFICATION_PROMPT_SEEN, true).apply() }
                    AlertDialog(onDismissRequest = close,
                        title = { Text("¿Activar avisos?") },
                        text = { Text("Near te avisa cuando tu gente te envía un mensaje, empieza una actividad o comparte un cambio de planes.") },
                        confirmButton = { TextButton(onClick = {
                            close()
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                                requestPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        }) { Text("Activar") } },
                        dismissButton = { TextButton(onClick = close) { Text("Ahora no") } })
                }
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    confirmationLink?.let { link ->
                        AlertDialog(onDismissRequest = { confirmationLink = null },
                            title = { Text(if (link == ConfirmationLink.Failed) "Revisa tu confirmación" else "Continúa en Near") },
                            text = { Text(if (link == ConfirmationLink.Failed)
                                "El enlace no pudo completarse o ya venció. Solicita otro correo de confirmación."
                                else "El enlace se abrió en Near. Inicia sesión con el usuario y la contraseña que elegiste.") },
                            confirmButton = { TextButton(onClick = {
                                accountViewModel.finishRegistration()
                                confirmationLink = null
                            }) { Text("Continuar") } })
                    }
                    LaunchedEffect(notificationDestination, accountState.signedIn) {
                        if (accountState.signedIn) {
                            when (notificationDestination) {
                                NotificationHelper.OPEN_PEOPLE -> accountViewModel.openPeople()
                                NotificationHelper.OPEN_SCHEDULE -> accountViewModel.openSchedule(scheduleDate)
                            }
                            notificationDestination = null
                        }
                    }
                    AccountScreen(
                        accountViewModel,
                        updates = updateState,
                        onCheckUpdates = updateViewModel::check,
                        onInstallUpdate = updateViewModel::update
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receiveConfirmation(intent)
        setIntent(intent)
    }

    private fun receiveConfirmation(intent: Intent?) {
        if (intent?.action == NotificationHelper.OPEN_UPDATE) {
            // The dialog of the new version opens on its own once the check finds it.
            intent.action = null
            updateViewModel.check()
            return
        }
        if (intent != null && (intent.action == NotificationHelper.OPEN_PEOPLE ||
                intent.action == NotificationHelper.OPEN_SCHEDULE)) {
            scheduleDate = intent.getStringExtra(NotificationHelper.SCHEDULE_DATE)?.let {
                runCatching { java.time.LocalDate.parse(it) }.getOrNull()
            }
            notificationDestination = intent.action
            intent.action = null
            return
        }
        if (intent?.action != Intent.ACTION_VIEW) return
        com.example.findme.domain.model.RecoveryLink.parse(intent.dataString)?.let { link ->
            when (link) {
                is com.example.findme.domain.model.RecoveryLink.Code -> accountViewModel.completePasswordRecovery(link.value)
                com.example.findme.domain.model.RecoveryLink.Failed -> accountViewModel.recoveryLinkFailed()
            }
            // The code is single use; do not keep it in the activity's Intent.
            intent.data = null
            return
        }
        ConfirmationLink.parse(intent.dataString)?.let {
            confirmationLink = it
            // Do not retain callback fragments or tokens in the activity's Intent.
            intent.data = null
        }
    }
}
