package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ai.configureAppCheck
import com.example.data.PlanTier
import com.example.engine.StencilMath
import com.example.ui.StudioViewModel
import com.example.ui.auth.AuthScreen
import com.example.ui.auth.signOutUser
import com.example.ui.screens.AccountScreen
import com.example.ui.screens.CaptureScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.OnboardingOverlay
import com.example.ui.screens.PrintSheetScreen
import com.example.ui.screens.ProgressScreen
import com.example.ui.screens.ResultScreen
import com.example.ui.screens.RetouchEditorScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.StyleSheetScreen
import com.example.ui.screens.TattooModeScreen
import com.example.ui.screens.WarpScreen
import com.example.ui.theme.InkTraceTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth

private enum class MainTab(val route: String, val labelRes: Int) {
    STUDIO("studio", R.string.nav_studio),
    LIBRARY("library", R.string.nav_library),
    SETTINGS("settings", R.string.nav_settings),
    ACCOUNT("account", R.string.nav_account)
}

private enum class StudioSubScreen {
    NONE,
    CAPTURE,
    STYLE_SHEET,
    PROGRESS,
    RESULT,
    RETOUCH,
    WARP,
    PRINT,
    TATTOO_MODE
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure App Check with launch intent BEFORE setContent, ViewModels, or Firebase ops.
        configureAppCheck(this, intent)

        // STEP 2: Enable edge-to-edge display and mount InkTrace Studio UI.
        enableEdgeToEdge()
        setContent {
            InkTraceTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    InkTraceRootApp()
                }
            }
        }
    }
}

@Composable
private fun InkTraceRootApp() {
    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    if (currentUser == null) {
        AuthScreen(onAuthSuccess = { currentUser = Firebase.auth.currentUser })
    } else {
        val uid = currentUser!!.uid
        val email = currentUser!!.email.orEmpty()
        val displayName = currentUser!!.displayName ?: email.substringBefore("@").ifBlank { "Studio Artist" }
        // Key composition strictly by authenticated UID so account switches dispose old listeners cleanly.
        key(uid) {
            InkTraceStudioShell(
                uid = uid,
                email = email,
                displayName = displayName
            )
        }
    }
}

@Composable
private fun InkTraceStudioShell(
    uid: String,
    email: String,
    displayName: String
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val viewModel: StudioViewModel = viewModel(
        key = uid,
        factory = StudioViewModel.provideFactory(context, uid, displayName)
    )

    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val stencils by viewModel.stencils.collectAsStateWithLifecycle()
    val creditBalance by viewModel.creditBalance.collectAsStateWithLifecycle()
    val creditsUsedTotal by viewModel.creditsUsedTotal.collectAsStateWithLifecycle()
    val creditLedger by viewModel.creditLedger.collectAsStateWithLifecycle()
    val workspace by viewModel.workspace.collectAsStateWithLifecycle()
    val conversionState by viewModel.conversionState.collectAsStateWithLifecycle()
    val pinterestState by viewModel.pinterestState.collectAsStateWithLifecycle()
    val isImportingPin by viewModel.isImportingPin.collectAsStateWithLifecycle()

    var activeTab by remember { mutableStateOf(MainTab.STUDIO) }
    var subScreen by remember { mutableStateOf(StudioSubScreen.NONE) }
    var showOnboarding by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(workspace.snackbarMessage) {
        val msg = workspace.snackbarMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearSnackbar()
        }
    }

    LaunchedEffect(profile?.onboardingDone) {
        if (profile != null && profile?.onboardingDone == false) {
            showOnboarding = true
        }
    }

    val useInches = profile?.units == "in"
    val calFactor = profile?.calibrationFactor ?: 1.0
    val calStale = StencilMath.isCalibrationStale(profile?.lastCalibratedAtMs ?: 0L)
    val allows4k = PlanTier.fromWire(profile?.planTier).allows4kExport

    // Full-screen secondary flows bypass bottom nav / rail
    when (subScreen) {
        StudioSubScreen.CAPTURE -> CaptureScreen(
            workspace = workspace,
            onBack = { subScreen = StudioSubScreen.NONE },
            onLoadUri = { uri, label -> viewModel.loadSourceFromUri(uri, label) },
            onLoadSample = { sample -> viewModel.loadSourceFromDrawable(sample.resId, sample.label) },
            onContinueToStyle = { subScreen = StudioSubScreen.STYLE_SHEET }
        )

        StudioSubScreen.STYLE_SHEET -> StyleSheetScreen(
            workspace = workspace,
            creditBalance = creditBalance,
            useInches = useInches,
            allows4k = allows4k,
            onBack = { subScreen = StudioSubScreen.CAPTURE },
            onSelectStyle = { viewModel.selectStyle(it) },
            onUpdateParams = { lt, ss, hd, e4k, wMm -> viewModel.updateStyleParams(lt, ss, hd, e4k, wMm) },
            onGenerate = {
                viewModel.startConversion(
                    onNavigateToProgress = { subScreen = StudioSubScreen.PROGRESS },
                    onNavigateToResult = { subScreen = StudioSubScreen.RESULT }
                )
            }
        )

        StudioSubScreen.PROGRESS -> ProgressScreen(
            state = conversionState,
            onCancelAndRefund = {
                viewModel.cancelActiveConversion()
                subScreen = StudioSubScreen.STYLE_SHEET
            },
            onSubmitAppeal = { label, reason -> viewModel.submitAppeal(label, reason) },
            onBack = { subScreen = StudioSubScreen.STYLE_SHEET }
        )

        StudioSubScreen.RESULT -> ResultScreen(
            workspace = workspace,
            useInches = useInches,
            onBack = { subScreen = StudioSubScreen.NONE },
            onTogglePurple = { viewModel.togglePurpleTint() },
            onToggleInvert = { viewModel.toggleInvertPreview() },
            onRetouch = { subScreen = StudioSubScreen.RETOUCH },
            onWarp = { subScreen = StudioSubScreen.WARP },
            onPrint = { subScreen = StudioSubScreen.PRINT },
            onTattooMode = { subScreen = StudioSubScreen.TATTOO_MODE },
            onTryAnotherStyle = { subScreen = StudioSubScreen.STYLE_SHEET }
        )

        StudioSubScreen.RETOUCH -> RetouchEditorScreen(
            baseBitmap = workspace.activeStencilBitmap,
            defaultSmoothing = profile?.stylusSmoothing ?: 45,
            onBack = { subScreen = StudioSubScreen.RESULT },
            onSaveMerged = { merged ->
                viewModel.saveRetouchedBitmap(merged) {
                    subScreen = StudioSubScreen.RESULT
                }
            }
        )

        StudioSubScreen.WARP -> WarpScreen(
            workspace = workspace,
            onBack = { subScreen = StudioSubScreen.RESULT },
            onSetGridSize = { viewModel.setWarpGridSize(it) },
            onSelectPreset = { viewModel.selectWarpPreset(it) },
            onBendChange = { viewModel.updateWarpBend(it) },
            onMovePoint = { idx, pt -> viewModel.moveWarpControlPoint(idx, pt) },
            onReset = { viewModel.resetWarp() },
            onApplyAndSave = {
                viewModel.applyAndSaveWarp {
                    subScreen = StudioSubScreen.RESULT
                }
            }
        )

        StudioSubScreen.PRINT -> PrintSheetScreen(
            workspace = workspace,
            calibrationFactor = calFactor,
            calibrationStale = calStale,
            useInches = useInches,
            onBack = { subScreen = StudioSubScreen.RESULT },
            onPrint = { mode, wMm, hMm, dpi, inv, exportOnly ->
                viewModel.printStencil(context, mode, wMm, hMm, dpi, inv, exportOnly)
            },
            onExportPng = { e4k -> viewModel.exportStencilPng(context, e4k) },
            onOpenCalibration = {
                subScreen = StudioSubScreen.NONE
                activeTab = MainTab.SETTINGS
            }
        )

        StudioSubScreen.TATTOO_MODE -> TattooModeScreen(
            stencilBitmap = workspace.activeStencilBitmap,
            onExit = { subScreen = StudioSubScreen.RESULT }
        )

        StudioSubScreen.NONE -> {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val useNavRail = maxWidth >= 600.dp

                val tabContent: @Composable (Modifier) -> Unit = { mod ->
                    Box(modifier = mod) {
                        when (activeTab) {
                            MainTab.STUDIO -> HomeScreen(
                                creditBalance = creditBalance,
                                recentStencils = stencils,
                                useInches = useInches,
                                calibrationStale = calStale,
                                pinterestState = pinterestState,
                                isImportingPin = isImportingPin,
                                onSearchPinterest = { viewModel.searchPinterest(it) },
                                onClearPinterest = { viewModel.clearPinterestSearch() },
                                onImportPinterestPin = { pin ->
                                    viewModel.importPinterestPin(pin) {
                                        subScreen = StudioSubScreen.STYLE_SHEET
                                    }
                                },
                                onNewStencil = { subScreen = StudioSubScreen.CAPTURE },
                                onPickSample = { sample ->
                                    viewModel.loadSourceFromDrawable(sample.resId, sample.label) {
                                        subScreen = StudioSubScreen.STYLE_SHEET
                                    }
                                },
                                onOpenStencil = { record ->
                                    viewModel.openSavedStencil(record) {
                                        subScreen = StudioSubScreen.RESULT
                                    }
                                },
                                onOpenAccount = { activeTab = MainTab.ACCOUNT },
                                onOpenCalibration = { activeTab = MainTab.SETTINGS }
                            )

                            MainTab.LIBRARY -> LibraryScreen(
                                stencils = stencils,
                                useInches = useInches,
                                onOpenStencil = { record ->
                                    viewModel.openSavedStencil(record) {
                                        subScreen = StudioSubScreen.RESULT
                                    }
                                },
                                onDeleteStencil = { viewModel.deleteStencil(it) },
                                onRenameStencil = { rec, title, tags -> viewModel.renameStencil(rec, title, tags) }
                            )

                            MainTab.SETTINGS -> SettingsScreen(
                                profile = profile,
                                onPrintCalibrationBar = { viewModel.printCalibrationSheet(context) },
                                onSaveCalibrationMm = { viewModel.saveCalibrationMeasurement(it) },
                                onUpdateUnits = { viewModel.updateSettings(units = it) },
                                onUpdateSmoothing = { viewModel.updateSettings(stylusSmoothing = it) },
                                onUpdateRetention = { viewModel.updateSettings(retentionDays = it) },
                                onExportGdpr = { viewModel.exportGdprData(context) },
                                onDeleteEverything = {
                                    viewModel.deleteAccountData {
                                        signOutUser(credentialManager, scope)
                                    }
                                }
                            )

                            MainTab.ACCOUNT -> AccountScreen(
                                email = email,
                                profile = profile,
                                creditBalance = creditBalance,
                                creditsUsedTotal = creditsUsedTotal,
                                ledger = creditLedger,
                                onSelectPlan = { tier, yearly -> viewModel.activatePlan(tier, yearly) },
                                onRequestMoneyBack = { viewModel.requestMoneyBack(it) },
                                onSignOut = { signOutUser(credentialManager, scope) }
                            )
                        }
                    }
                }

                if (useNavRail) {
                    Scaffold(
                        snackbarHost = { SnackbarHost(snackbarHostState) },
                        contentWindowInsets = WindowInsets.safeDrawing
                    ) { innerPadding ->
                        Row(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                            NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                                MainTab.entries.forEach { tab ->
                                    NavigationRailItem(
                                        selected = activeTab == tab,
                                        onClick = { activeTab = tab },
                                        icon = { Icon(tabIcon(tab), contentDescription = stringResource(tab.labelRes)) },
                                        label = { Text(stringResource(tab.labelRes)) },
                                        modifier = Modifier.testTag("nav_${tab.route}")
                                    )
                                }
                            }
                            tabContent(Modifier.weight(1f).fillMaxSize())
                        }
                    }
                } else {
                    Scaffold(
                        snackbarHost = { SnackbarHost(snackbarHostState) },
                        contentWindowInsets = WindowInsets.safeDrawing,
                        bottomBar = {
                            NavigationBar(
                                containerColor = MaterialTheme.colorScheme.surface,
                                windowInsets = WindowInsets.navigationBars
                            ) {
                                MainTab.entries.forEach { tab ->
                                    NavigationBarItem(
                                        selected = activeTab == tab,
                                        onClick = { activeTab = tab },
                                        icon = { Icon(tabIcon(tab), contentDescription = stringResource(tab.labelRes)) },
                                        label = { Text(stringResource(tab.labelRes)) },
                                        modifier = Modifier.testTag("nav_${tab.route}")
                                    )
                                }
                            }
                        }
                    ) { innerPadding ->
                        tabContent(Modifier.fillMaxSize().padding(innerPadding))
                    }
                }
            }

            if (showOnboarding) {
                OnboardingOverlay(onFinish = {
                    showOnboarding = false
                    viewModel.updateSettings(onboardingDone = true)
                })
            }
        }
    }
}

private fun tabIcon(tab: MainTab) = when (tab) {
    MainTab.STUDIO -> Icons.Rounded.AutoAwesome
    MainTab.LIBRARY -> Icons.Rounded.Collections
    MainTab.SETTINGS -> Icons.Rounded.Settings
    MainTab.ACCOUNT -> Icons.Rounded.Person
}
