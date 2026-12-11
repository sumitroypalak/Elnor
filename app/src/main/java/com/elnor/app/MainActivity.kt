@file:OptIn(ExperimentalMaterial3Api::class)

package com.elnor.app

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// ---------------------------------------------------------------------------
// ✏️ DEVELOPER INFO — change these 4 lines to your own details
// ---------------------------------------------------------------------------
internal const val DEVELOPER_NAME = "Sumit Roy"
internal const val DEVELOPER_ROLE = "Developer"
internal const val DEVELOPER_GITHUB = "https://github.com/sumitroypalak"
internal const val APP_VERSION = "1.0"
// ----------------------------- Activity & root -----------------------------

// FragmentActivity (a ComponentActivity too) is needed by the system unlock dialog of the app lock
class MainActivity : FragmentActivity() {

    // One editor ViewModel for the whole activity. It survives screen rotation.
    private val editorViewModel: NoteEditorViewModel by viewModels {
        NoteEditorViewModel.factory(applicationContext)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // The last run ended with a crash: show its reason first (see CrashLog). Nothing else of
        // the app is started here, so the same crash cannot happen again before it is read.
        // "Open Elnor" removes the report and starts this activity again, normally.
        val crashReport = CrashLog.read(CrashLog.file(this))
        if (crashReport != null) {
            setContent {
                CrashReportScreen(
                    report = crashReport,
                    onCopy = { copyCrashReport(this, crashReport) },
                    onShare = { shareCrashReport(this, crashReport) },
                    onContinue = {
                        CrashLog.clear(CrashLog.file(this))
                        recreate()
                    }
                )
            }
            return
        }

        enableEdgeToEdge()

        // Read the saved theme before anything is drawn, and paint the window (colour and
        // status/navigation bar icons) at once. So the first frame never shows the wrong theme.
        val initialThemeMode = loadThemeMode(applicationContext)
        val systemDark =
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        val initialDark = initialThemeMode.isDark(systemDark)
        // The page colour of the theme in use: the wallpaper colours when the user turned them on
        // (Android 12+), otherwise the Elnor colours. The same one ElnorTheme will use.
        val initialColors = elnorColorScheme(
            initialDark, this, loadDynamicColor(applicationContext), initialThemeMode.isAmoled
        )
        applyWindowTheme(window, window.decorView, initialDark, initialColors.background)

        // The saved haptic switch, read before the first screen is drawn
        HapticSettings.enabled = loadHapticEnabled(applicationContext)

        // Reads the app lock settings. A cold start with the lock on starts locked.
        AppLock.init(applicationContext)

        // While the App lock is on, the window is secure: the Recent Apps thumbnail is blank and
        // screenshots / screen recording are blocked. It is set before the first frame, and
        // follows the switch in Settings > App lock at once (the app is not locked yet at the
        // moment it goes to the background, so the lock screen alone cannot hide the note).
        updateSecureWindow(AppLock.enabled.value)
        lifecycleScope.launch {
            AppLock.enabled.collect { updateSecureWindow(it) }
        }

        lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                when (event) {
                    // Auto-save when the app goes to the background, and note when it left
                    Lifecycle.Event.ON_STOP -> {
                        editorViewModel.onStop()
                        AppLock.onAppStopped()
                    }
                    // Back on screen: lock if it was away longer than "Automatically lock"
                    Lifecycle.Event.ON_START -> AppLock.onAppStarted()
                    // Ask the phone to unlock as soon as the locked app is visible
                    Lifecycle.Event.ON_RESUME -> showUnlockPrompt(automatic = true)
                    else -> Unit
                }
            }
        )

        val repository = RoomNoteRepository.get(applicationContext)
        val taskRepository = RoomTaskRepository.get(applicationContext)
        // Notes that have been in the Trash for the chosen time (default 30 days, Settings > Trash)
        // are deleted for good when the app starts
        repository.purgeExpiredTrashInBackground()

        // The launcher shortcut or the Quick Settings tile asked for a new note (see QuickNote)
        handleQuickNoteIntent(intent, isRestored = savedInstanceState != null)

        setContent {
            ElnorRoot(
                repository = repository,
                taskRepository = taskRepository,
                editorViewModel = editorViewModel,
                initialThemeMode = initialThemeMode,
                onUnlockClick = { showUnlockPrompt(automatic = false) }
            )
        }
    }

    /** Elnor was already open and was started again by the shortcut or the tile. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleQuickNoteIntent(intent, isRestored = false)
    }

    /**
     * Turns a "new note" intent into a request. The home screen answers it (it also leaves
     * Settings and the like first), so it works both from a cold start and while Elnor is open.
     * The App lock is not skipped: the lock screen stays over everything until the user unlocks.
     */
    private fun handleQuickNoteIntent(intent: Intent?, isRestored: Boolean) {
        if (QuickNote.shouldStartNewNote(intent?.action, isRestored)) {
            QuickNote.requests.request()
        }
    }

    /** FLAG_SECURE on = blank Recent Apps thumbnail and no screenshots. Only while the App lock is on. */
    private fun updateSecureWindow(secure: Boolean) {
        if (secure) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    /**
     * Opens the phone's unlock dialog when the app is locked. [automatic] is true when the app
     * itself opens it (not the Unlock button): after the user cancelled it, it does not pop up
     * again by itself until the app has been away once more.
     */
    private fun showUnlockPrompt(automatic: Boolean) {
        if (!AppLock.locked.value || AppLock.promptShowing) return
        if (automatic && !AppLock.autoPromptAllowed) return

        when (AppLockAuth.availability(this)) {
            AppLockAuth.Availability.PERMANENTLY_UNAVAILABLE -> {
                // The phone's screen lock was removed after the app lock was turned on. Nothing is
                // left to ask for, so the lock is turned off instead of locking the user out for good.
                AppLock.setUnlockTemporarilyUnavailable(false)
                AppLock.setEnabled(applicationContext, false)
                return
            }
            AppLockAuth.Availability.TEMPORARILY_UNAVAILABLE -> {
                // A passing problem (for example the sensor is busy). The lock must NOT be turned
                // off: the app stays locked and the lock screen asks the user to try again later.
                AppLock.setUnlockTemporarilyUnavailable(true)
                return
            }
            AppLockAuth.Availability.AVAILABLE -> AppLock.setUnlockTemporarilyUnavailable(false)
        }

        AppLock.promptShowing = true
        AppLockAuth.authenticate(
            activity = this,
            title = "Unlock Elnor",
            onSuccess = {
                AppLock.promptShowing = false
                AppLock.unlock()
            },
            onError = { userCancelled ->
                AppLock.promptShowing = false
                if (userCancelled) {
                    AppLock.autoPromptAllowed = false
                } else {
                    // The unlock really failed (for example too many wrong tries): a short "no"
                    performHaptic(window.decorView, HapticKind.REJECT)
                }
            }
        )
    }
}

/** The screens the user can open from the home screen. */
private enum class AppScreen { HOME, SETTINGS, TRASH, ARCHIVE, APP_LOCK, BACKUP }

/**
 * How deep a screen is. A screen with a bigger number than the one before slides in from the
 * right (going in), a smaller number slides back to the left (going out).
 */
private val AppScreen.depth: Int
    get() = when (this) {
        AppScreen.HOME -> 0
        AppScreen.SETTINGS, AppScreen.TRASH, AppScreen.ARCHIVE -> 1
        AppScreen.APP_LOCK, AppScreen.BACKUP -> 2
    }

@Composable
fun ElnorRoot(
    repository: NoteRepository,
    taskRepository: TaskRepository,
    editorViewModel: NoteEditorViewModel,
    initialThemeMode: ThemeMode,
    onUnlockClick: () -> Unit = {}
) {
    val context = LocalContext.current
    // The size of the window, worked out once here and given to every screen below
    // (LocalWindowClass). It follows rotation, split screen, window resize and foldables.
    val windowClass = rememberWindowClass()
    // Changes by itself when the phone switches between light and dark
    val systemDark = isSystemInDarkTheme()
    var themeMode by remember { mutableStateOf(initialThemeMode) }
    // How long deleted notes stay in the Trash (Settings > Trash)
    var trashRetention by remember { mutableStateOf(loadTrashRetention(context)) }
    val darkTheme = themeMode.isDark(systemDark)
    // The size of all text (Settings > Appearance > Font size)
    var fontSize by remember { mutableStateOf(loadFontSizeChoice(context)) }
    // The colours of the wallpaper (Settings > Appearance > Dynamic colour). Only Android 12+ can.
    val dynamicColorSupported = remember { isDynamicColorSupported() }
    var dynamicColor by remember { mutableStateOf(loadDynamicColor(context)) }
    // The light vibrations (Settings > Appearance > Haptic feedback). The value is also kept in
    // HapticSettings, where every screen reads it when it asks for a vibration.
    var hapticEnabled by remember { mutableStateOf(HapticSettings.enabled) }
    val view = LocalView.current
    var screen by rememberSaveable { mutableStateOf(AppScreen.HOME) }
    // A "new note" request (launcher shortcut, Quick Settings tile) always goes to the home screen,
    // from Settings, Trash and the others too. The home screen then opens the empty note.
    val newNoteWaiting by QuickNote.requests.pending.collectAsState()
    LaunchedEffect(newNoteWaiting) {
        if (newNoteWaiting) screen = AppScreen.HOME
    }
    val locked by AppLock.locked.collectAsState()
    val appLockEnabled by AppLock.enabled.collectAsState()
    val focusManager = LocalFocusManager.current

    // The keyboard of an open note must not stay up over the lock screen
    LaunchedEffect(locked) {
        if (locked) focusManager.clearFocus(force = true)
    }

    CompositionLocalProvider(LocalWindowClass provides windowClass) {
    ElnorTheme(
        darkTheme = darkTheme,
        fontScale = fontSize.scale,
        dynamicColor = dynamicColor,
        amoled = themeMode.isAmoled
    ) {
        Box(Modifier.fillMaxSize()) {
            // The screens stay composed while locked (an open note is still there after unlocking),
            // but they are hidden from touch and from screen readers by the lock screen above.
            Box(
                Modifier
                    .fillMaxSize()
                    .then(if (locked) Modifier.clearAndSetSemantics { } else Modifier)
            ) {
                // Back goes one step up. These are here, outside the animation, and look at the
                // screen that is being opened: while a screen is still sliding out, it must not
                // answer Back a second time.
                // Predictive back: with the Back gesture the screen follows the finger and the
                // screen behind it is already visible (see PredictiveBack.kt). The home screen has
                // no handler here, so the system shows its own "back to the phone's home" preview.
                val backTarget = when (screen) {
                    AppScreen.SETTINGS, AppScreen.ARCHIVE, AppScreen.TRASH -> AppScreen.HOME
                    AppScreen.BACKUP, AppScreen.APP_LOCK -> AppScreen.SETTINGS
                    AppScreen.HOME -> AppScreen.HOME
                }
                val screenGesture = remember { BackGesture() }
                PredictiveBackHandler(enabled = screen != AppScreen.HOME) { progress ->
                    try {
                        progress.collect { event ->
                            screenGesture.update(
                                event.progress, event.swipeEdge == BackEventCompat.EDGE_RIGHT, event.touchY
                            )
                        }
                        // Order matters: change the screen first, then end the gesture
                        screen = backTarget
                        screenGesture.end()
                    } catch (e: CancellationException) {
                        screenGesture.cancel()
                        throw e
                    }
                }
                val screenTransition = rememberBackTransition(
                    target = screen,
                    backTarget = backTarget,
                    canGoBack = screen != AppScreen.HOME,
                    gesture = screenGesture,
                    label = "screen"
                )

                // A screen opens with a small slide and a fade (to the right going in, back to the
                // left going out). The background behind keeps the page colour while two screens
                // fade over each other.
                screenTransition.AnimatedContent(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background),
                    // Going in slides a little; going back (arrow, button or gesture) is the preview
                    transitionSpec = {
                        if (targetState.depth > initialState.depth) Motion.sideways(forward = true)
                        else Motion.backPreview()
                    }
                ) { shownScreen ->
                // Going back: the screen that is left closes like a photo (see BackPreviewLayer)
                val goingBack = screenTransition.targetState.depth < screenTransition.currentState.depth
                BackPreviewLayer(
                    leavingByBack = goingBack && shownScreen == screenTransition.currentState,
                    enteringByBack = goingBack && shownScreen == screenTransition.targetState,
                    gesture = screenGesture
                ) {
                when (shownScreen) {
                    AppScreen.SETTINGS -> {
                        SettingsScreen(
                            themeMode = themeMode,
                            onThemeModeChange = {
                                themeMode = it
                                saveThemeMode(context, it)
                            },
                            trashRetention = trashRetention,
                            onTrashRetentionChange = {
                                trashRetention = it
                                saveTrashRetention(context, it)
                                // Notes older than the new time go for good now, not at the next start
                                repository.purgeExpiredTrashInBackground()
                            },
                            appLockEnabled = appLockEnabled,
                            onOpenAppLock = { screen = AppScreen.APP_LOCK },
                            onOpenBackup = { screen = AppScreen.BACKUP },
                            onBack = { screen = AppScreen.HOME },
                            fontSize = fontSize,
                            onFontSizeChange = {
                                fontSize = it
                                saveFontSizeChoice(context, it)
                            },
                            dynamicColorSupported = dynamicColorSupported,
                            dynamicColor = dynamicColor,
                            onDynamicColorChange = {
                                dynamicColor = it
                                saveDynamicColor(context, it)
                            },
                            hapticEnabled = hapticEnabled,
                            onHapticEnabledChange = {
                                hapticEnabled = it
                                HapticSettings.enabled = it
                                saveHapticEnabled(context, it)
                                // A short tick so the user feels what was just switched on
                                if (it) performHaptic(view, HapticKind.CONFIRM)
                            }
                        )
                    }

                    AppScreen.BACKUP -> {
                        BackupScreen(
                            repository = repository,
                            onBack = { screen = AppScreen.SETTINGS }
                        )
                    }

                    AppScreen.APP_LOCK -> {
                        AppLockScreen(onBack = { screen = AppScreen.SETTINGS })
                    }

                    AppScreen.ARCHIVE -> {
                        ArchiveScreen(
                            repository = repository,
                            editorViewModel = editorViewModel,
                            onBack = { screen = AppScreen.HOME }
                        )
                    }

                    AppScreen.TRASH -> {
                        TrashScreen(
                            repository = repository,
                            onBack = { screen = AppScreen.HOME }
                        )
                    }

                    AppScreen.HOME -> {
                        ElnorApp(
                            dark = darkTheme,
                            repository = repository,
                            taskRepository = taskRepository,
                            editorViewModel = editorViewModel,
                            onOpenSettings = { screen = AppScreen.SETTINGS },
                            onOpenArchive = { screen = AppScreen.ARCHIVE },
                            onOpenTrash = { screen = AppScreen.TRASH }
                        )
                    }
                }
                }
                }
            }

            // The lock screen fades away when the app is unlocked. It never fades IN: the notes
            // must not be visible for even a moment when the app locks.
            AnimatedVisibility(
                visible = locked,
                enter = EnterTransition.None,
                exit = Motion.fadeOutShort
            ) {
                LockedScreen(onUnlock = onUnlockClick)
            }
        }
    }
    }
}
