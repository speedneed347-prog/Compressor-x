package com.example

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.ui.CompressXViewModel
import com.example.ui.components.CxHairlineDivider
import com.example.ui.components.SasApprovalDialog
import com.example.ui.screens.CompressScreen
import com.example.ui.screens.FilesScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.TransferScreen
import com.example.ui.theme.CompressXTheme
import com.example.ui.theme.CxBackground
import com.example.ui.theme.CxSurface
import java.io.File

private enum class CxDestination(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    HOME("home", "Home", Icons.Filled.Home, Icons.Outlined.Home),
    COMPRESS("compress", "Compress", Icons.Filled.Compress, Icons.Outlined.Compress),
    TRANSFER("transfer", "Transfer", Icons.Filled.SwapHoriz, Icons.Outlined.SwapHoriz),
    FILES("files", "Files", Icons.Filled.Folder, Icons.Outlined.Folder)
}

private const val ROUTE_SETTINGS = "settings"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val appContainer = (application as CompressXApplication).container
        setContent {
            CompressXTheme {
                val vm: CompressXViewModel = viewModel(factory = CompressXViewModel.Factory(appContainer))
                CompressXRoot(vm)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompressXRoot(vm: CompressXViewModel) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route ?: CxDestination.HOME.route
    val isSettings = currentRoute == ROUTE_SETTINGS

    val settings by vm.settings.collectAsStateWithLifecycle()
    val archives by vm.archives.collectAsStateWithLifecycle()
    val transfers by vm.transferSessions.collectAsStateWithLifecycle()
    val networkStatus by vm.networkStatus.collectAsStateWithLifecycle()
    val hardwareCodecs by vm.hardwareCodecs.collectAsStateWithLifecycle()
    val compressState by vm.compressState.collectAsStateWithLifecycle()
    val filesFeedback by vm.filesFeedback.collectAsStateWithLifecycle()
    val discoveredPeers by vm.discoveredPeers.collectAsStateWithLifecycle()
    val pendingApproval by vm.pendingApproval.collectAsStateWithLifecycle()
    val activeTransfer by vm.activeTransfer.collectAsStateWithLifecycle()
    val lanListeningPort by vm.lanListeningPort.collectAsStateWithLifecycle()
    val wifiDirectState by vm.wifiDirectState.collectAsStateWithLifecycle()
    val browserPortalState by vm.browserPortalState.collectAsStateWithLifecycle()
    val mqttState by vm.mqttState.collectAsStateWithLifecycle()
    val natProbeResult by vm.natProbeResult.collectAsStateWithLifecycle()
    val isProbingNat by vm.isProbingNat.collectAsStateWithLifecycle()
    val remotePin by vm.remotePin.collectAsStateWithLifecycle()
    val localManualSdp by vm.localManualSdp.collectAsStateWithLifecycle()
    val transferStatus by vm.transferStatusMessage.collectAsStateWithLifecycle()

    var transferTierIndex by remember { mutableIntStateOf(0) }

    val wifiPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { vm.startWifiDirectDiscovery() }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    pendingApproval?.let { approval ->
        SasApprovalDialog(
            approval = approval,
            onApprove = { vm.respondToPendingApproval(true) },
            onDecline = { vm.respondToPendingApproval(false) }
        )
    }

    val shareFile: (File) -> Unit = { file ->
        runCatching {
            val uri = vm.getFileProviderUri(file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "*/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Share ${file.name}"))
        }
    }

    val navigateTab: (CxDestination) -> Unit = { dest ->
        navController.navigate(dest.route) {
            popUpTo(CxDestination.HOME.route) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 840.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = CxBackground,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = CxSurface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    navigationIcon = {
                        if (isSettings) {
                            IconButton(
                                onClick = { navController.popBackStack() },
                                modifier = Modifier.testTag("settings_back_button")
                            ) {
                                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                            }
                        }
                    },
                    title = {
                        Text(
                            text = if (isSettings) "Settings" else "CompressX",
                            style = MaterialTheme.typography.titleLarge
                        )
                    },
                    actions = {
                        if (!isSettings) {
                            IconButton(
                                onClick = { navController.navigate(ROUTE_SETTINGS) },
                                modifier = Modifier.testTag("open_settings_button")
                            ) {
                                Icon(Icons.Outlined.Settings, contentDescription = "Settings")
                            }
                        }
                    }
                )
            },
            bottomBar = {
                if (!useRail && !isSettings) {
                    NavigationBar(containerColor = CxSurface, tonalElevation = 0.dp) {
                        CxDestination.entries.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTab(dest) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = dest.label
                                    )
                                },
                                label = { Text(dest.label, maxLines = 1) },
                                modifier = Modifier.testTag("nav_${dest.route}")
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
                if (useRail && !isSettings) {
                    NavigationRail(containerColor = CxSurface) {
                        CxDestination.entries.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTab(dest) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = dest.label
                                    )
                                },
                                label = { Text(dest.label) }
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    NavHost(
                        navController = navController,
                        startDestination = CxDestination.HOME.route
                    ) {
                        composable(CxDestination.HOME.route) {
                            HomeScreen(
                                archives = archives,
                                transfers = transfers,
                                networkStatus = networkStatus,
                                hardwareCodecs = hardwareCodecs,
                                deviceName = settings.deviceName,
                                onNavigateCompress = { navigateTab(CxDestination.COMPRESS) },
                                onNavigateTransfer = { tier ->
                                    transferTierIndex = tier
                                    navigateTab(CxDestination.TRANSFER)
                                },
                                onNavigateFiles = { navigateTab(CxDestination.FILES) }
                            )
                        }

                        composable(CxDestination.COMPRESS.route) {
                            CompressScreen(
                                state = compressState,
                                hardwareCodecs = hardwareCodecs,
                                warnOnHighEntropy = settings.warnOnHighEntropy,
                                onPickFile = { uri ->
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                    vm.selectFileForCompression(uri)
                                },
                                onSelectMode = vm::setCompressMode,
                                onSelectCodec = vm::setCompressCodec,
                                onToggleDedup = vm::setEnableDedup,
                                onToggleEncrypt = vm::setEncryptArchive,
                                onPasswordChange = vm::setPasswordInput,
                                onSelectMediaPreset = vm::setMediaPreset,
                                onSelectVideoMime = vm::setVideoMime,
                                onToggleSignedPdf = vm::setAllowSignedPdfEdit,
                                onRunCompression = vm::runCompression
                            )
                        }

                        composable(CxDestination.TRANSFER.route) {
                            TransferScreen(
                                selectedTier = transferTierIndex,
                                onSelectTier = { transferTierIndex = it },
                                localIp = networkStatus.localIp,
                                lanListeningPort = lanListeningPort,
                                discoveredPeers = discoveredPeers,
                                activeTransfer = activeTransfer,
                                wifiDirectState = wifiDirectState,
                                browserPortalState = browserPortalState,
                                mqttState = mqttState,
                                natProbeResult = natProbeResult,
                                isProbingNat = isProbingNat,
                                remotePin = remotePin,
                                localManualSdp = localManualSdp,
                                statusMessage = transferStatus,
                                onStartLan = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                    vm.startLanReceiverAndDiscovery()
                                },
                                onStopLan = vm::stopLanReceiverAndDiscovery,
                                onSendUriToPeer = vm::sendUriOverLan,
                                onRequestWifiDirectPermissionsAndStart = {
                                    val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
                                    } else {
                                        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
                                    }
                                    wifiPermissionLauncher.launch(perms)
                                },
                                onCreateWifiDirectGroup = vm::createWifiDirectGroup,
                                onStopWifiDirect = vm::stopWifiDirect,
                                onStartBrowserPortal = vm::startBrowserPortalForUri,
                                onStopBrowserPortal = vm::stopBrowserPortal,
                                onRegeneratePin = vm::regenerateRemotePin,
                                onPinChange = vm::setRemotePin,
                                onConnectMqtt = vm::connectRemoteSignaling,
                                onDisconnectMqtt = vm::disconnectRemoteSignaling,
                                onGenerateManualSdp = vm::generateLocalOfferBundle,
                                onPublishOffer = vm::publishEncryptedOffer,
                                onProbeNat = vm::runStunNatProbe
                            )
                        }

                        composable(CxDestination.FILES.route) {
                            val received = remember(archives, filesFeedback) { vm.listReceivedFiles() }
                            FilesScreen(
                                archives = archives,
                                receivedFiles = received,
                                feedback = filesFeedback,
                                onVerifyArchive = vm::verifyArchive,
                                onExtractArchive = vm::extractArchive,
                                onDeleteArchive = vm::deleteArchive,
                                onShareFile = shareFile,
                                onOpenCompress = { navigateTab(CxDestination.COMPRESS) },
                                onDismissFeedback = vm::clearFilesFeedback
                            )
                        }

                        composable(ROUTE_SETTINGS) {
                            SettingsScreen(
                                settings = settings,
                                onBack = { navController.popBackStack() },
                                onUpdateDeviceName = vm::updateDeviceName,
                                onUpdateDefaultCodec = vm::updateDefaultCodec,
                                onUpdateMqttBroker = vm::updateMqttBrokerUrl,
                                onUpdatePortalPort = vm::updatePortalPort,
                                onUpdateWarnEntropy = vm::updateWarnHighEntropy,
                                onUpdateVerifySha256 = vm::updateVerifySha256,
                                onUpdateEnableDedup = vm::updateEnableDedup
                            )
                        }
                    }
                }
            }
        }
    }
}
