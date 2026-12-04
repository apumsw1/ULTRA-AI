package com.ultra.assistant

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoMode
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.ultra.assistant.data.AiOperatingMode
import com.ultra.assistant.data.AiSpeedProfile
import com.ultra.assistant.data.UltraSettings
import com.ultra.assistant.evolution.LivingAgentState
import com.ultra.assistant.firebase.configureAppCheck
import com.ultra.assistant.firebase.onGoogleSignInClicked
import com.ultra.assistant.firebase.signOut
import com.ultra.assistant.permissions.PermissionManager
import com.ultra.assistant.tools.PermissionRequirement
import com.ultra.assistant.ui.AppStrings
import com.ultra.assistant.ui.UiCopy
import com.ultra.assistant.ui.UltraViewModel
import com.ultra.assistant.ui.apps.AppManagerScreen
import com.ultra.assistant.ui.automation.AutomationScreen
import com.ultra.assistant.ui.components.AmbientEdgeGlow
import com.ultra.assistant.ui.components.ChatBackgroundLayer
import com.ultra.assistant.ui.components.SensitiveConfirmationDialog
import com.ultra.assistant.ui.home.HomeScreen
import com.ultra.assistant.ui.intelligence.IntelligenceScreen
import com.ultra.assistant.ui.settings.LocalModelSettingsScreen
import com.ultra.assistant.ui.settings.SettingsScreen
import com.ultra.assistant.ui.theme.UltraTheme
import com.ultra.assistant.ui.tools.ToolsAndControlScreen
import com.ultra.assistant.ui.voice.VoiceScreen
import com.ultra.assistant.voice.VoiceAudioController

object UltraRoutes {
    const val HOME = "home"
    const val BRAIN = "brain"
    const val VOICE = "voice"
    const val CONTROL = "control"
    const val AUTOMATION = "automation"
    const val APPS = "apps"
    const val SETTINGS = "settings"
    const val FREE_BRAIN = "free_brain"
}

private data class NavTab(
    val route: String,
    val label: String,
    val icon: ImageVector
)

private fun phonePrimaryTabs(copy: UiCopy) = listOf(
    NavTab(UltraRoutes.HOME, copy.tabChat, Icons.AutoMirrored.Filled.Chat),
    NavTab(UltraRoutes.BRAIN, copy.tabBrain, Icons.Default.Psychology),
    NavTab(UltraRoutes.VOICE, copy.tabVoice, Icons.Default.Mic),
    NavTab(UltraRoutes.CONTROL, copy.tabControl, Icons.Default.Build),
    NavTab(UltraRoutes.AUTOMATION, copy.tabAuto, Icons.Default.AutoMode),
    NavTab(UltraRoutes.SETTINGS, copy.tabSettings, Icons.Default.Settings)
)

private fun railPrimaryTabs(copy: UiCopy) = listOf(
    NavTab(UltraRoutes.HOME, copy.tabChat, Icons.AutoMirrored.Filled.Chat),
    NavTab(UltraRoutes.BRAIN, copy.tabBrain, Icons.Default.Psychology),
    NavTab(UltraRoutes.VOICE, copy.tabVoice, Icons.Default.Mic),
    NavTab(UltraRoutes.CONTROL, copy.tabControl, Icons.Default.Build),
    NavTab(UltraRoutes.AUTOMATION, copy.tabAuto, Icons.Default.AutoMode),
    NavTab(UltraRoutes.APPS, copy.tabApps, Icons.Default.Apps),
    NavTab(UltraRoutes.SETTINGS, copy.tabSettings, Icons.Default.Settings)
)

class MainActivity : ComponentActivity() {
    private val pendingRoute = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Mandatory: configure App Check with launch intent before any Compose UI or ViewModels
        configureAppCheck(this, intent)
        pendingRoute.value = intent?.getStringExtra("open_route")
        enableEdgeToEdge()
        setContent {
            val rootSettings by UltraRuntime.settingsRepository(applicationContext)
                .settingsFlow
                .collectAsStateWithLifecycle(initialValue = UltraSettings())

            UltraTheme(themeStyle = rootSettings.uiThemeStyle) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    UltraAppRoot(
                        requestedRoute = pendingRoute.value,
                        onRouteConsumed = { pendingRoute.value = null }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra("open_route")?.let {
            pendingRoute.value = it
        }
    }

    override fun onDestroy() {
        if (isFinishing && !VoiceAssistantService.isRunning) {
            UltraRuntime.clearEphemeralSession(applicationContext)
        }
        super.onDestroy()
    }
}

@Composable
fun UltraAppRoot(
    requestedRoute: String? = null,
    onRouteConsumed: () -> Unit = {}
) {
    // Direct startup into ULTRA AI — no unnecessary Local Mode / Auth launch screen.
    UltraAuthenticatedShell(
        currentUserId = "local_session",
        requestedRoute = requestedRoute,
        onRouteConsumed = onRouteConsumed
    )
}

@Composable
fun UltraAuthenticatedShell(
    currentUserId: String,
    requestedRoute: String? = null,
    onRouteConsumed: () -> Unit = {}
) {
    val context = LocalContext.current

    val viewModel: UltraViewModel = viewModel(
        key = currentUserId,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                val settingsRepo = UltraRuntime.settingsRepository(app)
                val cloudRepo = UltraRuntime.cloudSyncRepository(app)
                val memoryMgr = UltraRuntime.memoryManager(app)
                val agentMgr = UltraRuntime.agentManager(app)
                val netMon = UltraRuntime.networkMonitor(app)
                UltraViewModel(
                    appContext = app.applicationContext,
                    currentUserId = currentUserId,
                    settingsRepository = settingsRepo,
                    cloudSyncRepository = cloudRepo,
                    memoryManager = memoryMgr,
                    agentManager = agentMgr,
                    networkMonitor = netMon
                )
            }
        }
    )

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val isOnline by viewModel.isOnline.collectAsStateWithLifecycle()
    val isReconnecting by viewModel.isReconnecting.collectAsStateWithLifecycle()
    val memories by viewModel.memories.collectAsStateWithLifecycle()
    val sessions by viewModel.sessions.collectAsStateWithLifecycle()
    val activeSessionId by viewModel.activeSessionId.collectAsStateWithLifecycle()
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val auditLogs by viewModel.auditLogs.collectAsStateWithLifecycle()
    val automationRules by viewModel.automationRules.collectAsStateWithLifecycle()
    val latestReport by viewModel.latestAgentReport.collectAsStateWithLifecycle()
    val pendingConfirmation by viewModel.pendingConfirmation.collectAsStateWithLifecycle()
    val streamingReply by viewModel.streamingReply.collectAsStateWithLifecycle()
    val isStreaming by viewModel.isStreaming.collectAsStateWithLifecycle()
    val liveAgentStatus by viewModel.liveAgentStatus.collectAsStateWithLifecycle()
    val onlineDiagnostic by viewModel.onlineDiagnostic.collectAsStateWithLifecycle()
    val lastUsedProvider by viewModel.lastUsedProvider.collectAsStateWithLifecycle()
    val workerHealthStatus by viewModel.workerHealthStatus.collectAsStateWithLifecycle()
    val workerHealthSnapshot by viewModel.workerHealthSnapshot.collectAsStateWithLifecycle()
    val notifications by viewModel.notifications.collectAsStateWithLifecycle()
    val screenSnapshot by viewModel.screenSnapshot.collectAsStateWithLifecycle()
    val isBusy by viewModel.isAgentBusy.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
    val permissions by viewModel.permissionSnapshot.collectAsStateWithLifecycle()
    val pendingReminders by viewModel.pendingReminders.collectAsStateWithLifecycle()
    val statusBanner by viewModel.statusBanner.collectAsStateWithLifecycle()
    val filteredMemories by viewModel.filteredMemories.collectAsStateWithLifecycle()
    val memorySearchQuery by viewModel.memorySearchQuery.collectAsStateWithLifecycle()
    val brainTelemetry by viewModel.brainTelemetry.collectAsStateWithLifecycle()
    val researchState by viewModel.researchState.collectAsStateWithLifecycle()
    val savedResearchReports by viewModel.savedResearchReports.collectAsStateWithLifecycle()
    val awarenessSnapshot by viewModel.awarenessSnapshot.collectAsStateWithLifecycle()
    val securityAudit by viewModel.securityAudit.collectAsStateWithLifecycle()
    val feedbackStats by viewModel.feedbackStats.collectAsStateWithLifecycle()
    val isGoogleSignedIn by viewModel.isGoogleSignedIn.collectAsStateWithLifecycle()
    val signedInEmail by viewModel.signedInEmail.collectAsStateWithLifecycle()
    val cloudMemoryStatus by viewModel.cloudMemoryStatus.collectAsStateWithLifecycle()
    val cloudMemoryStatusMessage by viewModel.cloudMemoryStatusMessage.collectAsStateWithLifecycle()
    val providerHealthMap by viewModel.providerHealthMap.collectAsStateWithLifecycle()
    val activeBrainEngine by viewModel.activeBrainEngine.collectAsStateWithLifecycle()
    val routingNote by viewModel.routingNote.collectAsStateWithLifecycle()
    val installedLocalModels by viewModel.installedLocalModels.collectAsStateWithLifecycle()
    val localDownloadState by viewModel.localDownloadState.collectAsStateWithLifecycle()
    val loadedLocalModelId by viewModel.loadedLocalModelId.collectAsStateWithLifecycle()
    val deviceCapabilities by viewModel.deviceCapabilities.collectAsStateWithLifecycle()
    val connectionTestResults by viewModel.connectionTestResults.collectAsStateWithLifecycle()
    val discoveredOllamaModels by viewModel.discoveredOllamaModels.collectAsStateWithLifecycle()
    val isTestingConnections by viewModel.isTestingConnections.collectAsStateWithLifecycle()
    val evolutionLivingState by viewModel.evolutionLivingState.collectAsStateWithLifecycle()
    val evolutionCycleState by viewModel.evolutionCycleState.collectAsStateWithLifecycle()
    val gitHubRepoStatus by viewModel.gitHubRepoStatus.collectAsStateWithLifecycle()
    val developmentMemories by viewModel.developmentMemories.collectAsStateWithLifecycle()
    val evolutionHistory by viewModel.evolutionHistory.collectAsStateWithLifecycle()
    val voiceLevel by VoiceAssistantService.voiceLevelFlow.collectAsStateWithLifecycle()
    val authScope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }
    val handleGoogleSignIn: () -> Unit = {
        onGoogleSignInClicked(
            context = context,
            credentialManager = credentialManager,
            onAuthSuccess = { viewModel.onGoogleSignInResult(true) },
            onAuthError = { err -> viewModel.onGoogleSignInResult(false, err) },
            scope = authScope,
            onAuthCancelled = { viewModel.onGoogleSignInResult(false, "Google Sign-In cancelled.") }
        )
    }
    val handleGoogleSignOut: () -> Unit = {
        signOut(
            credentialManager = credentialManager,
            scope = authScope,
            onSignOutComplete = { viewModel.onGoogleSignedOut() }
        )
    }
    val uiCopy = remember(settings.appUiLanguage) { AppStrings.forLanguage(settings.appUiLanguage) }
    val phoneTabs = remember(uiCopy) { phonePrimaryTabs(uiCopy) }
    val tabletTabs = remember(uiCopy) { railPrimaryTabs(uiCopy) }

    var isServiceRunning by remember { mutableStateOf(VoiceAssistantService.isRunning) }
    var isSessionListening by remember { mutableStateOf(VoiceAssistantService.isSessionListening) }
    var voiceState by remember { mutableStateOf(VoiceAssistantService.currentState) }
    var audioHardwareSummary by remember { mutableStateOf(VoiceAssistantService.latestHardwareStatus.summaryLabel()) }
    var partialTranscript by remember { mutableStateOf("") }
    var lastRecognizedText by remember { mutableStateOf("") }
    var lastAgentReply by remember { mutableStateOf("") }
    var pendingDotLaunch by remember { mutableStateOf(false) }
    var hasSpokenLaunchGreeting by rememberSaveable { mutableStateOf(false) }

    val greetingAudioController = remember(context) { VoiceAudioController(context.applicationContext) }
    val launchTtsHolder = remember { arrayOfNulls<TextToSpeech>(1) }
    DisposableEffect(context) {
        onDispose {
            runCatching { launchTtsHolder[0]?.stop() }
            runCatching { launchTtsHolder[0]?.shutdown() }
            launchTtsHolder[0] = null
        }
    }
    val speakGreetingWithPlatformTts: (UltraSettings) -> Unit = { s ->
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val ringerNormal = am == null || am.ringerMode == AudioManager.RINGER_MODE_NORMAL
        if (s.voiceGreetingEnabled && ringerNormal && !VoiceAssistantService.isRunning) {
            val greetingLine = if (s.userDisplayName.isNotBlank()) {
                context.getString(R.string.home_living_greeting_speech, s.userDisplayName)
            } else {
                context.getString(R.string.home_living_greeting_speech_anon)
            }
            runCatching {
                launchTtsHolder[0]?.stop()
                launchTtsHolder[0]?.shutdown()
                var createdTts: TextToSpeech? = null
                createdTts = TextToSpeech(context.applicationContext) { status ->
                    val ttsInstance = createdTts
                    if (status == TextToSpeech.SUCCESS && ttsInstance != null) {
                        greetingAudioController.speakNaturally(
                            tts = ttsInstance,
                            rawText = greetingLine,
                            languageSetting = s.language,
                            gender = s.voiceGender,
                            speed = s.voiceSpeed,
                            userPitch = s.voicePitch,
                            volume = s.voiceVolume,
                            preferOffline = s.operatingMode == AiOperatingMode.OFFLINE,
                            explicitVoiceName = null,
                            flushQueue = true,
                            utterancePrefix = "ultra_launch_greeting"
                        )
                    }
                }
                launchTtsHolder[0] = createdTts
            }
        }
    }

    LaunchedEffect(settings.voiceGreetingEnabled) {
        if (!hasSpokenLaunchGreeting && settings.voiceGreetingEnabled && conversations.isEmpty()) {
            hasSpokenLaunchGreeting = true
            speakGreetingWithPlatformTts(settings)
        }
    }

    val livingAgentState = remember(
        evolutionLivingState,
        voiceState,
        isSessionListening,
        isBusy,
        isStreaming,
        brainTelemetry.livingState
    ) {
        when {
            evolutionLivingState != null -> evolutionLivingState!!
            voiceState.equals("ERROR", true) -> LivingAgentState.ERROR
            voiceState.equals("SPEAKING", true) -> LivingAgentState.SPEAKING
            isSessionListening || voiceState.equals("LISTENING", true) || voiceState.equals("USER_SPEAKING", true) ->
                LivingAgentState.LISTENING
            isBusy || isStreaming ->
                if (brainTelemetry.livingState != LivingAgentState.IDLE) brainTelemetry.livingState else LivingAgentState.THINKING
            else -> LivingAgentState.IDLE
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(statusBanner) {
        val msg = statusBanner
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusBanner()
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isServiceRunning = VoiceAssistantService.isRunning
                isSessionListening = VoiceAssistantService.isSessionListening
                voiceState = VoiceAssistantService.currentState
                audioHardwareSummary = VoiceAssistantService.latestHardwareStatus.summaryLabel()
                viewModel.refreshSystemState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    VoiceAssistantService.BROADCAST_VOICE_STATE -> {
                        voiceState = intent.getStringExtra("state") ?: "IDLE"
                        isServiceRunning = VoiceAssistantService.isRunning
                        isSessionListening = VoiceAssistantService.isSessionListening
                    }
                    VoiceAssistantService.BROADCAST_VOICE_PARTIAL -> {
                        partialTranscript = intent.getStringExtra("text").orEmpty()
                    }
                    VoiceAssistantService.BROADCAST_VOICE_TEXT -> {
                        partialTranscript = ""
                        lastRecognizedText = intent.getStringExtra("text").orEmpty()
                    }
                    VoiceAssistantService.BROADCAST_AGENT_REPLY -> {
                        lastAgentReply = intent.getStringExtra("reply").orEmpty()
                    }
                    VoiceAssistantService.BROADCAST_AUDIO_STATUS -> {
                        audioHardwareSummary = intent.getStringExtra("summary").orEmpty()
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(VoiceAssistantService.BROADCAST_VOICE_STATE)
            addAction(VoiceAssistantService.BROADCAST_VOICE_PARTIAL)
            addAction(VoiceAssistantService.BROADCAST_VOICE_TEXT)
            addAction(VoiceAssistantService.BROADCAST_AGENT_REPLY)
            addAction(VoiceAssistantService.BROADCAST_AUDIO_STATUS)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    val safeStartActivity: (Intent) -> Unit = { targetIntent ->
        runCatching { context.startActivity(targetIntent) }.onFailure {
            Toast.makeText(context, "This settings screen is unavailable on this device.", Toast.LENGTH_SHORT).show()
        }
    }

    val dispatchVoiceIntent: (Intent) -> Boolean = { svcIntent ->
        runCatching {
            if (VoiceAssistantService.isRunning) {
                context.startService(svcIntent)
            } else {
                ContextCompat.startForegroundService(context, svcIntent)
            }
        }.isSuccess
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        viewModel.refreshSystemState()
        val micGranted = PermissionManager.hasMicrophone(context)
        if (micGranted || results.values.all { it }) {
            val action = if (pendingDotLaunch) VoiceAssistantService.ACTION_SHOW_DOT else VoiceAssistantService.ACTION_START
            pendingDotLaunch = false
            val started = dispatchVoiceIntent(Intent(context, VoiceAssistantService::class.java).setAction(action))
            isServiceRunning = started || VoiceAssistantService.isRunning
            if (action == VoiceAssistantService.ACTION_SHOW_DOT && started) {
                viewModel.updateAssistantBehavior(true, settings.continuousListening, settings.requireCallConfirmation)
                Toast.makeText(context, "Floating assistant active", Toast.LENGTH_SHORT).show()
            } else if (started) {
                Toast.makeText(context, "ULTRA AI voice active", Toast.LENGTH_SHORT).show()
            }
        } else {
            pendingDotLaunch = false
            Toast.makeText(context, "Microphone permission is required for voice control", Toast.LENGTH_LONG).show()
        }
    }

    val contactsPhoneLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshSystemState()
    }

    val startVoiceAssistant: () -> Unit = {
        val missing = PermissionManager.missing(context)
        if (missing.isNotEmpty()) {
            pendingDotLaunch = false
            permissionLauncher.launch(missing.toTypedArray())
        } else {
            val started = dispatchVoiceIntent(
                Intent(context, VoiceAssistantService::class.java).setAction(VoiceAssistantService.ACTION_START)
            )
            isServiceRunning = started
            if (!started) {
                Toast.makeText(context, "Unable to start foreground voice service.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val stopVoiceAssistant: () -> Unit = {
        val action = if (settings.floatingAssistantEnabled) {
            VoiceAssistantService.ACTION_PAUSE_SESSION
        } else {
            VoiceAssistantService.ACTION_STOP
        }
        runCatching {
            context.startService(Intent(context, VoiceAssistantService::class.java).setAction(action))
        }.onFailure {
            runCatching { context.stopService(Intent(context, VoiceAssistantService::class.java)) }
        }
        isSessionListening = false
        if (!settings.floatingAssistantEnabled) isServiceRunning = false
        voiceState = if (settings.floatingAssistantEnabled) "STOPPED" else "IDLE"
    }

    val interruptVoiceAssistant: () -> Unit = {
        if (VoiceAssistantService.isRunning) {
            runCatching {
                context.startService(Intent(context, VoiceAssistantService::class.java).setAction(VoiceAssistantService.ACTION_INTERRUPT))
            }
        } else {
            startVoiceAssistant()
        }
    }

    val stopSpeakingOnly: () -> Unit = {
        if (VoiceAssistantService.isRunning) {
            runCatching {
                context.startService(Intent(context, VoiceAssistantService::class.java).setAction(VoiceAssistantService.ACTION_STOP_SPEAKING))
            }
        }
    }

    val speakTextOutLoud: (String) -> Unit = { text ->
        if (PermissionManager.hasMicrophone(context)) {
            dispatchVoiceIntent(
                Intent(context, VoiceAssistantService::class.java)
                    .setAction(VoiceAssistantService.ACTION_SPEAK_TEXT)
                    .putExtra(VoiceAssistantService.EXTRA_SPEAK_TEXT, text)
            )
        } else {
            val missing = PermissionManager.missing(context)
            if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
        }
    }

    val testVoicePreview: () -> Unit = {
        if (PermissionManager.hasMicrophone(context)) {
            dispatchVoiceIntent(
                Intent(context, VoiceAssistantService::class.java).setAction(VoiceAssistantService.ACTION_TEST_VOICE)
            )
        } else {
            val missing = PermissionManager.missing(context)
            if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
        }
    }

    val enableFloatingDot: () -> Unit = {
        if (!PermissionManager.hasOverlay(context)) {
            safeStartActivity(PermissionManager.overlaySettingsIntent(context))
        } else if (!PermissionManager.hasMicrophone(context)) {
            pendingDotLaunch = true
            permissionLauncher.launch(PermissionManager.missing(context).toTypedArray())
        } else {
            val ok = dispatchVoiceIntent(
                Intent(context, VoiceAssistantService::class.java).setAction(VoiceAssistantService.ACTION_SHOW_DOT)
            )
            if (ok) {
                viewModel.updateAssistantBehavior(true, settings.continuousListening, settings.requireCallConfirmation)
                Toast.makeText(context, "Floating assistant enabled", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "Unable to enable floating overlay.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val disableFloatingDot: () -> Unit = {
        if (VoiceAssistantService.isRunning) {
            runCatching {
                context.startService(Intent(context, VoiceAssistantService::class.java).setAction(VoiceAssistantService.ACTION_HIDE_DOT))
            }
        }
        viewModel.updateAssistantBehavior(false, settings.continuousListening, settings.requireCallConfirmation)
    }

    val fixMissingPermission: (PermissionRequirement) -> Unit = { req ->
        when (req) {
            PermissionRequirement.ACCESSIBILITY -> safeStartActivity(PermissionManager.accessibilitySettingsIntent())
            PermissionRequirement.NOTIFICATION_LISTENER -> safeStartActivity(PermissionManager.notificationListenerSettingsIntent())
            PermissionRequirement.OVERLAY -> safeStartActivity(PermissionManager.overlaySettingsIntent(context))
            PermissionRequirement.DEVICE_ADMIN -> safeStartActivity(PermissionManager.deviceAdminActivateIntent(context))
            PermissionRequirement.MICROPHONE, PermissionRequirement.POST_NOTIFICATIONS -> {
                val missing = PermissionManager.missing(context)
                if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
                else safeStartActivity(PermissionManager.appDetailsIntent(context))
            }
            PermissionRequirement.READ_CONTACTS, PermissionRequirement.CALL_PHONE -> {
                val missingCp = PermissionManager.missingContactsAndPhone(context)
                if (missingCp.isNotEmpty()) contactsPhoneLauncher.launch(missingCp.toTypedArray())
                else safeStartActivity(PermissionManager.appDetailsIntent(context))
            }
            PermissionRequirement.DEFAULT_SMS_APP -> safeStartActivity(PermissionManager.appDetailsIntent(context))
        }
    }

    val requestAllRuntimePermissions: () -> Unit = {
        val allMissing = (PermissionManager.missing(context) + PermissionManager.missingContactsAndPhone(context)).distinct()
        if (allMissing.isNotEmpty()) {
            permissionLauncher.launch(allMissing.toTypedArray())
        } else {
            Toast.makeText(context, "All runtime permissions are already granted.", Toast.LENGTH_SHORT).show()
        }
    }

    val stopAgentExecutionEverywhere: () -> Unit = {
        viewModel.stopAgentExecution()
        if (VoiceAssistantService.isRunning) {
            runCatching {
                context.startService(
                    Intent(context, VoiceAssistantService::class.java).setAction(VoiceAssistantService.ACTION_CANCEL_AGENT)
                )
            }
        }
    }

    val exportMemoriesAction: () -> Unit = {
        viewModel.exportMemoriesJson { json ->
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("ULTRA AI Memories", json))
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_SUBJECT, "ULTRA AI Memories Backup")
                putExtra(Intent.EXTRA_TEXT, json)
            }
            runCatching {
                context.startActivity(Intent.createChooser(shareIntent, "Export ULTRA AI Memories"))
            }
        }
    }

    pendingConfirmation?.let { pending ->
        SensitiveConfirmationDialog(
            confirmation = pending,
            onApprove = { viewModel.resolveConfirmation(true) },
            onDeny = { viewModel.resolveConfirmation(false) }
        )
    }

    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: UltraRoutes.HOME

    LaunchedEffect(requestedRoute) {
        if (!requestedRoute.isNullOrBlank()) {
            navController.navigate(requestedRoute) {
                popUpTo(UltraRoutes.HOME) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
            onRouteConsumed()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        ChatBackgroundLayer(backgroundStyle = settings.backgroundStyle)

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useNavRail = maxWidth >= 600.dp

            Scaffold(
                containerColor = Color.Transparent,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                contentWindowInsets = WindowInsets.safeDrawing,
                bottomBar = {
                    if (!useNavRail) {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                            tonalElevation = NavigationBarDefaults.Elevation,
                            modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars)
                        ) {
                            phoneTabs.forEach { tab ->
                                NavigationBarItem(
                                    selected = currentRoute == tab.route,
                                    onClick = {
                                        navController.navigate(tab.route) {
                                            popUpTo(UltraRoutes.HOME) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    icon = { Icon(tab.icon, contentDescription = tab.label) },
                                    label = { Text(tab.label, maxLines = 1) }
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (useNavRail) {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)
                        ) {
                            tabletTabs.forEach { tab ->
                                NavigationRailItem(
                                    selected = currentRoute == tab.route,
                                    onClick = {
                                        navController.navigate(tab.route) {
                                            popUpTo(UltraRoutes.HOME) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    icon = { Icon(tab.icon, contentDescription = tab.label) },
                                    label = { Text(tab.label) }
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        NavHost(
                            navController = navController,
                            startDestination = UltraRoutes.HOME
                        ) {
                            composable(UltraRoutes.HOME) {
                                HomeScreen(
                                    isServiceRunning = isSessionListening,
                                    voiceState = voiceState,
                                    partialTranscript = partialTranscript,
                                    isOnline = isOnline,
                                    isReconnecting = isReconnecting,
                                    settings = settings,
                                    permissions = permissions,
                                    isBusy = isBusy,
                                    isStreaming = isStreaming,
                                    streamingReply = streamingReply,
                                    liveAgentStatus = liveAgentStatus,
                                    onlineDiagnostic = onlineDiagnostic,
                                    lastUsedProvider = lastUsedProvider,
                                    workerHealthSnapshot = workerHealthSnapshot,
                                    latestReport = latestReport,
                                    conversations = conversations,
                                    sessions = sessions,
                                    activeSessionId = activeSessionId,
                                    onStartAssistant = startVoiceAssistant,
                                    onStopAssistant = stopVoiceAssistant,
                                    onStopSpeaking = stopSpeakingOnly,
                                    onInterruptVoice = interruptVoiceAssistant,
                                    onStopAgentExecution = stopAgentExecutionEverywhere,
                                    onEnableFloatingDot = {
                                        if (settings.floatingAssistantEnabled) disableFloatingDot() else enableFloatingDot()
                                    },
                                    onOpenVoiceScreen = {
                                        navController.navigate(UltraRoutes.VOICE) {
                                            popUpTo(UltraRoutes.HOME) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    onSubmitCommand = { cmd ->
                                        viewModel.submitCommand(cmd) { report ->
                                            if (report.voiceConfigChanged && VoiceAssistantService.isRunning) {
                                                runCatching {
                                                    context.startService(
                                                        Intent(context, VoiceAssistantService::class.java)
                                                            .setAction(VoiceAssistantService.ACTION_REFRESH_VOICE)
                                                    )
                                                }
                                            }
                                            if (settings.autoSpeakChatReplies && report.finalReply.isNotBlank()) {
                                                speakTextOutLoud(report.finalReply)
                                            }
                                        }
                                    },
                                    onSpeakText = speakTextOutLoud,
                                    onStartNewChat = viewModel::startNewConversation,
                                    onSelectSession = viewModel::selectConversationSession,
                                    onDeleteSession = viewModel::deleteConversationSession,
                                    onFixPermission = fixMissingPermission,
                                    onCycleOperatingMode = {
                                        val nextMode = when (settings.operatingMode) {
                                            AiOperatingMode.AUTO -> AiOperatingMode.ONLINE
                                            AiOperatingMode.ONLINE -> AiOperatingMode.OFFLINE
                                            AiOperatingMode.OFFLINE -> AiOperatingMode.AUTO
                                        }
                                        viewModel.updateOperatingMode(nextMode)
                                    },
                                    onCycleSpeedProfile = {
                                        val nextProfile = when (settings.aiSpeedProfile) {
                                            AiSpeedProfile.TURBO -> AiSpeedProfile.BALANCED
                                            AiSpeedProfile.BALANCED -> AiSpeedProfile.DEEP_THINK
                                            AiSpeedProfile.DEEP_THINK -> AiSpeedProfile.TURBO
                                        }
                                        viewModel.updateSpeedProfile(nextProfile)
                                    },
                                    onRequestAllRuntimePermissions = requestAllRuntimePermissions,
                                    onOpenBatterySettings = { safeStartActivity(PermissionManager.batteryOptimizationSettingsIntent()) },
                                    onOpenBrainScreen = {
                                        navController.navigate(UltraRoutes.BRAIN) {
                                            popUpTo(UltraRoutes.HOME) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    onSubmitFeedback = viewModel::submitFeedbackRating,
                                    livingAgentState = livingAgentState,
                                    voiceLevel = voiceLevel,
                                    onToggleVoiceGreetingMute = {
                                        val nextEnabled = !settings.voiceGreetingEnabled
                                        viewModel.updateVoiceGreetingEnabled(nextEnabled)
                                        if (!nextEnabled) {
                                            runCatching { launchTtsHolder[0]?.stop() }
                                        }
                                    },
                                    onTapLivingAgent = {
                                        if (isSessionListening) {
                                            stopVoiceAssistant()
                                        } else if (PermissionManager.hasMicrophone(context)) {
                                            startVoiceAssistant()
                                        } else {
                                            speakGreetingWithPlatformTts(settings)
                                        }
                                    }
                                )
                            }
                            composable(UltraRoutes.BRAIN) {
                                IntelligenceScreen(
                                    copy = uiCopy,
                                    settings = settings,
                                    brainTelemetry = brainTelemetry,
                                    feedbackStats = feedbackStats,
                                    researchState = researchState,
                                    savedResearchReports = savedResearchReports,
                                    memories = filteredMemories,
                                    memorySearchQuery = memorySearchQuery,
                                    awareness = awarenessSnapshot,
                                    securityAudit = securityAudit,
                                    isGoogleSignedIn = isGoogleSignedIn,
                                    cloudMemoryStatus = cloudMemoryStatus,
                                    onSyncCloudMemoryNow = viewModel::syncCloudMemoryNow,
                                    onRunResearch = viewModel::runResearch,
                                    onDeleteResearchReport = viewModel::deleteResearchReport,
                                    onOpenUrl = viewModel::openBrowserUrl,
                                    onMemorySearchChange = viewModel::updateMemorySearchQuery,
                                    onSaveMemory = viewModel::saveLongTermMemory,
                                    onTogglePinMemory = viewModel::togglePinMemory,
                                    onDeleteMemory = viewModel::deleteMemory,
                                    onExportMemories = exportMemoriesAction,
                                    onClearAllMemories = viewModel::clearAllPersistedAndSessionMemories,
                                    onRunRetentionPurge = viewModel::runRetentionPurge,
                                    onOpenFreeBrainSettings = {
                                        viewModel.refreshLocalAiCapabilities()
                                        navController.navigate(UltraRoutes.FREE_BRAIN) {
                                            launchSingleTop = true
                                        }
                                    },
                                    evolutionCycleState = evolutionCycleState,
                                    gitHubRepoStatus = gitHubRepoStatus,
                                    developmentMemories = developmentMemories,
                                    evolutionHistory = evolutionHistory,
                                    onRunEvolutionCycle = viewModel::runEvolutionCycleNow,
                                    onPauseEvolutionCycle = viewModel::pauseEvolutionCycle,
                                    onResumeEvolutionCycle = viewModel::resumeEvolutionCycle,
                                    onCancelEvolutionCycle = viewModel::cancelEvolutionCycle,
                                    onRefreshGitHubStatus = viewModel::refreshGitHubStatus,
                                    onProposeDraftPr = viewModel::proposeDraftPrForDiscovery,
                                    onSaveGitHubToken = viewModel::saveRuntimeGitHubToken,
                                    onClearGitHubToken = viewModel::clearRuntimeGitHubToken,
                                    onUpdateEvolutionConfig = viewModel::updateEvolutionConfig
                                )
                            }
                            composable(UltraRoutes.VOICE) {
                                VoiceScreen(
                                    isServiceRunning = isServiceRunning,
                                    isSessionListening = isSessionListening,
                                    voiceState = voiceState,
                                    voiceLevel = 0f,
                                    audioHardwareSummary = audioHardwareSummary,
                                    partialTranscript = partialTranscript,
                                    lastRecognizedText = lastRecognizedText,
                                    lastAgentReply = lastAgentReply,
                                    streamingReply = streamingReply,
                                    isOnline = isOnline,
                                    isReconnecting = isReconnecting,
                                    settings = settings,
                                    onStartVoice = startVoiceAssistant,
                                    onStopVoice = stopVoiceAssistant,
                                    onInterruptVoice = interruptVoiceAssistant,
                                    onStopSpeaking = stopSpeakingOnly,
                                    onEnableFloatingDot = enableFloatingDot,
                                    onTestVoice = testVoicePreview,
                                    onSelectVoiceGender = { gender ->
                                        viewModel.updateVoiceGender(gender)
                                        if (VoiceAssistantService.isRunning) {
                                            runCatching {
                                                context.startService(
                                                    Intent(context, VoiceAssistantService::class.java)
                                                        .setAction(VoiceAssistantService.ACTION_REFRESH_VOICE)
                                                )
                                            }
                                        }
                                    },
                                    onSelectLanguage = viewModel::updateLanguage,
                                    onUpdateWakePhrase = viewModel::updateWakePhrase,
                                    onUpdateVoiceTuning = viewModel::updateVoiceTuning,
                                    onUpdateVoiceVolume = viewModel::updateVoiceVolume,
                                    onToggleContinuousListening = { cont ->
                                        viewModel.updateAssistantBehavior(
                                            settings.floatingAssistantEnabled,
                                            cont,
                                            settings.requireCallConfirmation
                                        )
                                    }
                                )
                            }
                            composable(UltraRoutes.CONTROL) {
                                ToolsAndControlScreen(
                                    tools = viewModel.registeredTools,
                                    permissions = permissions,
                                    screenSnapshot = screenSnapshot,
                                    notifications = notifications,
                                    smsCaps = viewModel.smsCapabilities(),
                                    onRunToolTest = viewModel::runToolDirectly,
                                    onInspectScreen = viewModel::inspectCurrentScreen,
                                    onOpenAccessibilitySettings = { safeStartActivity(PermissionManager.accessibilitySettingsIntent()) },
                                    onOpenNotificationSettings = { safeStartActivity(PermissionManager.notificationListenerSettingsIntent()) },
                                    onClearNotifications = viewModel::clearNotifications,
                                    onPrepareSmsDraft = viewModel::prepareSmsDraft,
                                    installedApps = installedApps,
                                    onLaunchApp = viewModel::launchApp,
                                    onOpenAppInfo = viewModel::openAppInfo
                                )
                            }
                            composable(UltraRoutes.AUTOMATION) {
                                AutomationScreen(
                                    rules = automationRules,
                                    pendingReminders = pendingReminders,
                                    auditLogs = auditLogs,
                                    onScheduleReminder = viewModel::scheduleReminder,
                                    onCancelReminder = viewModel::cancelReminder,
                                    onAddRule = viewModel::addAutomationRule,
                                    onToggleRule = viewModel::toggleAutomationRule,
                                    onDeleteRule = viewModel::deleteAutomationRule,
                                    onClearAuditLogs = viewModel::clearAuditLogs
                                )
                            }
                            composable(UltraRoutes.APPS) {
                                AppManagerScreen(
                                    apps = installedApps,
                                    onLaunchApp = viewModel::launchApp,
                                    onOpenAppInfo = viewModel::openAppInfo
                                )
                            }
                            composable(UltraRoutes.SETTINGS) {
                                SettingsScreen(
                                    copy = uiCopy,
                                    isOnline = isOnline,
                                    isReconnecting = isReconnecting,
                                    settings = settings,
                                    permissions = permissions,
                                    deviceInfo = viewModel.deviceInfo(),
                                    deviceAdminExplanation = viewModel.deviceAdminExplanation(),
                                    memories = memories,
                                    sessions = sessions,
                                    onlineDiagnostic = onlineDiagnostic,
                                    workerHealthStatus = workerHealthStatus,
                                    workerHealthSnapshot = workerHealthSnapshot,
                                    isGoogleSignedIn = isGoogleSignedIn,
                                    signedInEmail = signedInEmail,
                                    cloudMemoryStatus = cloudMemoryStatus,
                                    cloudMemoryStatusMessage = cloudMemoryStatusMessage,
                                    onGoogleSignIn = handleGoogleSignIn,
                                    onGoogleSignOut = handleGoogleSignOut,
                                    onUpdateCloudSyncConfig = viewModel::updateCloudSyncConfig,
                                    onSyncCloudMemoryNow = viewModel::syncCloudMemoryNow,
                                    onPullCloudMemoryNow = viewModel::pullCloudMemoriesNow,
                                    onUpdateUserDisplayName = viewModel::updateUserDisplayName,
                                    onSelectAppUiLanguage = viewModel::updateAppUiLanguage,
                                    onUpdatePersonality = viewModel::updatePersonalityConfig,
                                    onUpdateLongTermMemoryConfig = viewModel::updateLongTermMemoryConfig,
                                    onRunRetentionPurge = viewModel::runRetentionPurge,
                                    onUpdateOperatingMode = viewModel::updateOperatingMode,
                                    onUpdateSpeedProfile = viewModel::updateSpeedProfile,
                                    onUpdateAiConfig = viewModel::updateAiConfig,
                                    onTestWorkerConnection = viewModel::testWorkerConnection,
                                    onOpenFreeBrainSettings = {
                                        viewModel.refreshLocalAiCapabilities()
                                        navController.navigate(UltraRoutes.FREE_BRAIN) {
                                            launchSingleTop = true
                                        }
                                    },
                                    onUpdateVoiceGender = viewModel::updateVoiceGender,
                                    onSelectLanguage = viewModel::updateLanguage,
                                    onUpdateLanguageAutoDetect = viewModel::updateLanguageAutoDetect,
                                    onUpdateAutoSpeakChatReplies = viewModel::updateAutoSpeakChatReplies,
                                    onUpdateWakePhrase = viewModel::updateWakePhrase,
                                    onUpdateVoiceTuning = viewModel::updateVoiceTuning,
                                    onUpdateVoiceVolume = viewModel::updateVoiceVolume,
                                    onUpdateVoiceGreetingEnabled = viewModel::updateVoiceGreetingEnabled,
                                    onTestVoice = testVoicePreview,
                                    onUpdateAppearance = viewModel::updateAppearanceConfig,
                                    onUpdateBehavior = { floating, continuous, callConfirm ->
                                        viewModel.updateAssistantBehavior(floating, continuous, callConfirm)
                                        if (floating) {
                                            enableFloatingDot()
                                        } else if (VoiceAssistantService.isRunning) {
                                            runCatching {
                                                context.startService(
                                                    Intent(context, VoiceAssistantService::class.java)
                                                        .setAction(VoiceAssistantService.ACTION_HIDE_DOT)
                                                )
                                            }
                                        }
                                    },
                                    onLaunchFloatingDot = enableFloatingDot,
                                    onUpdatePrivacyConfig = viewModel::updatePrivacyConfig,
                                    onDeleteMemory = viewModel::deleteMemory,
                                    onExportMemories = exportMemoriesAction,
                                    onClearAllMemories = viewModel::clearAllMemories,
                                    onStartNewChat = viewModel::startNewConversation,
                                    onClearConversationHistory = viewModel::clearConversationHistoryOnly,
                                    onRequestAllRuntimePermissions = requestAllRuntimePermissions,
                                    onRequestContactsAndPhone = {
                                        val missingCp = PermissionManager.missingContactsAndPhone(context)
                                        if (missingCp.isNotEmpty()) {
                                            contactsPhoneLauncher.launch(missingCp.toTypedArray())
                                        } else {
                                            safeStartActivity(PermissionManager.appDetailsIntent(context))
                                        }
                                    },
                                    onOpenMicAppSettings = { safeStartActivity(PermissionManager.appDetailsIntent(context)) },
                                    onOpenOverlaySettings = { safeStartActivity(PermissionManager.overlaySettingsIntent(context)) },
                                    onOpenAccessibilitySettings = { safeStartActivity(PermissionManager.accessibilitySettingsIntent()) },
                                    onOpenNotificationSettings = { safeStartActivity(PermissionManager.notificationListenerSettingsIntent()) },
                                    onOpenBatterySettings = { safeStartActivity(PermissionManager.batteryOptimizationSettingsIntent()) },
                                    onActivateDeviceAdmin = { safeStartActivity(PermissionManager.deviceAdminActivateIntent(context)) },
                                    onOpenSecuritySettings = { safeStartActivity(PermissionManager.securitySettingsIntent()) }
                                )
                            }
                            composable(UltraRoutes.FREE_BRAIN) {
                                LocalModelSettingsScreen(
                                    settings = settings,
                                    capabilities = deviceCapabilities,
                                    providerHealth = providerHealthMap,
                                    activeEngine = activeBrainEngine,
                                    routingNote = routingNote,
                                    installedModels = installedLocalModels,
                                    downloadState = localDownloadState,
                                    loadedLocalModelId = loadedLocalModelId,
                                    discoveredOllamaModels = discoveredOllamaModels,
                                    connectionTestResults = connectionTestResults,
                                    isTestingConnections = isTestingConnections,
                                    onNavigateBack = { navController.popBackStack() },
                                    onToggleEngine = viewModel::toggleBrainEngine,
                                    onToggleAutoFallback = viewModel::updateAutoFallback,
                                    onMovePriority = viewModel::moveBrainPriority,
                                    onApplyPriorityPreset = viewModel::applyPriorityPreset,
                                    onUpdateWorkersAiModel = viewModel::updateWorkersAiModel,
                                    onUpdateOllamaConfig = viewModel::updateOllamaConfig,
                                    onApplyModalDeepSeekPreset = viewModel::applyModalDeepSeekPreset,
                                    onDiscoverOllamaModels = viewModel::discoverOllamaModels,
                                    onSelectLocalModel = viewModel::selectLocalModel,
                                    onUpdateAutoUnloadMinutes = viewModel::updateLocalAutoUnloadMinutes,
                                    onDownloadLocalModel = viewModel::downloadLocalModel,
                                    onCancelDownload = viewModel::cancelLocalModelDownload,
                                    onVerifyLocalModel = viewModel::verifyLocalModel,
                                    onDeleteLocalModel = viewModel::deleteLocalModel,
                                    onUnloadLocalModel = viewModel::unloadLocalModel,
                                    onTestAllConnections = viewModel::testAllBrainConnections,
                                    onClearTemporaryErrors = viewModel::clearTemporaryProviderErrors
                                )
                            }
                        }
                    }
                }
            }
        }

        // Subtle animated edge glow around perimeter while active
        AmbientEdgeGlow(
            isActive = isSessionListening || isBusy || isStreaming || voiceState == "SPEAKING" || voiceState == "ERROR",
            voiceState = voiceState,
            enabled = settings.ambientEdgeGlowEnabled
        )
    }
}
