package com.recordcollection.app.ui.navigation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Box
import com.recordcollection.app.ui.settings.AudioDiagnosticsScreen
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarHost
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.recordcollection.app.data.datastore.ServerConfigStore
import com.recordcollection.app.ui.albumdetail.AlbumDetailScreen
import com.recordcollection.app.ui.albumdetail.AlbumDetailViewModel
import com.recordcollection.app.ui.albumdetail.AlbumDetailViewModelFactory
import com.recordcollection.app.ui.albums.AlbumGridScreen
import com.recordcollection.app.ui.albums.AlbumGridViewModel
import com.recordcollection.app.ui.albums.AlbumGridViewModelFactory
import com.recordcollection.app.ui.curate.CurateScreen
import com.recordcollection.app.ui.curate.CurateViewModel
import com.recordcollection.app.ui.curate.CurateViewModelFactory
import com.recordcollection.app.ui.random.RandomScreen
import com.recordcollection.app.ui.random.RandomViewModel
import com.recordcollection.app.ui.random.RandomViewModelFactory
import com.recordcollection.app.ui.artistdetail.ArtistDetailScreen
import com.recordcollection.app.ui.artistdetail.ArtistDetailViewModel
import com.recordcollection.app.ui.artistdetail.ArtistDetailViewModelFactory
import com.recordcollection.app.ui.artists.ArtistFlipScreen
import com.recordcollection.app.ui.artists.ArtistFlipViewModel
import com.recordcollection.app.ui.artists.ArtistFlipViewModelFactory
import com.recordcollection.app.ui.common.DarkBackground
import com.recordcollection.app.ui.common.MiniPlayer
import com.recordcollection.app.ui.nowplaying.NowPlayingScreen
import com.recordcollection.app.ui.playback.PlaybackViewModel
import com.recordcollection.app.ui.playback.PlaybackViewModelFactory
import com.recordcollection.app.ui.settings.ServerConfigScreen
import com.recordcollection.app.ui.settings.SettingsScreen
import com.recordcollection.app.ui.settings.SettingsViewModel
import com.recordcollection.app.ui.settings.SettingsViewModelFactory
import kotlinx.coroutines.flow.first

// Routes for which the bottom navigation bar is visible
private val tabRoutes = setOf(Screen.Albums.route, Screen.Artists.route, Screen.Pull.route, Screen.Curate.route)

@Composable
fun AppNavigation() {
    val context = LocalContext.current
    val navController = rememberNavController()
    val serverConfigStore = ServerConfigStore(context)

    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = currentBackStackEntry?.destination?.route
    val showBottomBar = currentRoute in tabRoutes
    val onNowPlaying = currentRoute == Screen.NowPlaying.route

    // Callback updated by the Pull composable; invoked when the tab is re-tapped
    var randomReselectCallback by remember { mutableStateOf<(() -> Unit)?>(null) }

    // One-time offer to switch exclusive mode on when a DAC is plugged in.
    val snackbarHostState = remember { SnackbarHostState() }
    DacConnectedPrompt(snackbarHostState)

    // Single PlaybackViewModel shared across the whole nav graph
    val playbackViewModel: PlaybackViewModel = viewModel(
        factory = PlaybackViewModelFactory(context),
    )
    val playbackState by playbackViewModel.state.collectAsStateWithLifecycle()
    val isOnline by playbackViewModel.isOnline.collectAsStateWithLifecycle()

    Scaffold(
        containerColor = DarkBackground,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            // With no nav bar below it (album, artist, settings screens) the mini-player is the bottom
            // edge, so give it the same surface under the gesture area instead of letting the gesture
            // bar overlap it.
            Column(
                modifier = if (!showBottomBar && playbackState.isActive && !onNowPlaying) {
                    Modifier.background(Color(0xFF111111)).navigationBarsPadding()
                } else Modifier,
            ) {
                // The full player already shows the title and the buttons, so no mini-player under it.
                if (!onNowPlaying) MiniPlayer(
                    state = playbackState,
                    isOnline = isOnline,
                    onPlayPause = playbackViewModel::playPause,
                    onTap = { navController.navigate(Screen.NowPlaying.route) },
                )
                if (showBottomBar) {
                    AppBottomBar(
                        currentRoute = currentRoute,
                        navController = navController,
                        onRandomReselect = { randomReselectCallback?.invoke() },
                    )
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = Screen.Settings.route,
            // Only apply bottom padding here; each screen's Scaffold handles its own top (status bar) insets.
            // Applying the full innerPadding causes double status-bar padding on all screens.
            modifier = Modifier.padding(bottom = innerPadding.calculateBottomPadding()),
        ) {
            composable(Screen.Settings.route) { settingsEntry ->
                val vm: SettingsViewModel = viewModel(settingsEntry, factory = SettingsViewModelFactory(context))
                val isFirstLaunch = navController.previousBackStackEntry == null

                if (isFirstLaunch) {
                    LaunchedEffect(Unit) {
                        if (serverConfigStore.serverConfig.first().isConfigured) {
                            navController.navigate(Screen.Albums.route) {
                                popUpTo(Screen.Settings.route) { inclusive = true }
                            }
                        }
                    }
                }

                SettingsScreen(
                    viewModel = vm,
                    onNavigateUp = if (isFirstLaunch) null else ({ navController.navigateUp() }),
                    onOpenDiagnostics = { navController.navigate(Screen.AudioDiagnostics.route) },
                    onOpenDownloads = { navController.navigate(Screen.Downloads.route) },
                    onNavigateToServerConfig = {
                        navController.navigate(Screen.ServerConfig.createRoute(isFirstLaunch))
                    },
                )
            }

            composable(
                route = Screen.ServerConfig.route,
                arguments = listOf(navArgument("firstLaunch") {
                    type = NavType.BoolType
                    defaultValue = false
                }),
            ) { backStackEntry ->
                val isFirstLaunch = backStackEntry.arguments?.getBoolean("firstLaunch") ?: false
                // Remember the Settings entry once — calling getBackStackEntry during the exit
                // animation (after Settings is popped) throws IllegalArgumentException.
                val settingsEntry = remember(navController) {
                    navController.getBackStackEntry(Screen.Settings.route)
                }
                val vm: SettingsViewModel = viewModel(settingsEntry, factory = SettingsViewModelFactory(context))

                // Collect navigateToGrid here (not inside ServerConfigScreen) so the navigation
                // call is issued from the NavHost composable scope, which is safer.
                LaunchedEffect(vm) {
                    vm.navigateToGrid.collect {
                        val popped = navController.popBackStack(Screen.Albums.route, inclusive = false)
                        if (!popped) {
                            navController.navigate(Screen.Albums.route) {
                                popUpTo(Screen.Settings.route) { inclusive = true }
                            }
                        }
                    }
                }

                ServerConfigScreen(
                    viewModel = vm,
                    isFirstLaunch = isFirstLaunch,
                    onNavigateUp = { navController.navigateUp() },
                )
            }

            composable(Screen.Albums.route) {
                val vm: AlbumGridViewModel = viewModel(
                    factory = AlbumGridViewModelFactory(context),
                )
                AlbumGridScreen(
                    viewModel = vm,
                    onOpenSettings = { navController.navigate(Screen.Settings.route) },
                    onAlbumClick = { albumId, _ ->
                        navController.navigate(Screen.AlbumDetail.createRoute(albumId))
                    },
                )
            }

            composable(Screen.Pull.route) {
                val vm: RandomViewModel = viewModel(factory = RandomViewModelFactory(context))
                LaunchedEffect(vm) { randomReselectCallback = vm::pull }
                RandomScreen(
                    viewModel = vm,
                    onAlbumClick = { albumId, _ ->
                        navController.navigate(Screen.AlbumDetail.createRoute(albumId))
                    },
                )
            }

            composable(Screen.Artists.route) {
                val vm: ArtistFlipViewModel = viewModel(factory = ArtistFlipViewModelFactory(context))
                ArtistFlipScreen(
                    viewModel = vm,
                    onArtistClick = { artistId ->
                        navController.navigate(Screen.ArtistDetail.createRoute(artistId))
                    },
                )
            }

            composable(Screen.Curate.route) {
                val vm: CurateViewModel = viewModel(factory = CurateViewModelFactory(context))
                CurateScreen(
                    viewModel = vm,
                    isOnline = isOnline,
                    onAlbumClick = { albumId, _ ->
                        navController.navigate(Screen.AlbumDetail.createRoute(albumId))
                    },
                )
            }

            composable(
                route = Screen.AlbumDetail.route,
                arguments = listOf(navArgument("albumId") { type = NavType.StringType }),
            ) { backStackEntry ->
                val albumId = backStackEntry.arguments?.getString("albumId").orEmpty()
                val vm: AlbumDetailViewModel = viewModel(factory = AlbumDetailViewModelFactory(context, albumId))
                AlbumDetailScreen(
                    viewModel = vm,
                    playbackViewModel = playbackViewModel,
                    onNavigateUp = { navController.navigateUp() },
                    onNavigateToArtist = { artistId ->
                        navController.navigate(Screen.ArtistDetail.createRoute(artistId))
                    },
                )
            }

            composable(
                route = Screen.ArtistDetail.route,
                arguments = listOf(navArgument("artistId") { type = NavType.StringType }),
            ) { backStackEntry ->
                val artistId = backStackEntry.arguments?.getString("artistId").orEmpty()
                val vm: ArtistDetailViewModel = viewModel(factory = ArtistDetailViewModelFactory(context, artistId))
                ArtistDetailScreen(
                    viewModel = vm,
                    onAlbumClick = { albumId, _ ->
                        navController.navigate(Screen.AlbumDetail.createRoute(albumId))
                    },
                    onNavigateUp = { navController.navigateUp() },
                )
            }

            composable(Screen.Downloads.route) {
                val vm: com.recordcollection.app.ui.downloads.DownloadsViewModel = viewModel(
                    factory = com.recordcollection.app.ui.downloads.DownloadsViewModelFactory(context),
                )
                com.recordcollection.app.ui.downloads.DownloadsScreen(
                    viewModel = vm,
                    onNavigateUp = { navController.navigateUp() },
                    onAlbumClick = { albumId, _ -> navController.navigate(Screen.AlbumDetail.createRoute(albumId)) },
                )
            }
            composable(Screen.AudioDiagnostics.route) {
                AudioDiagnosticsScreen(onNavigateUp = { navController.navigateUp() })
            }
            composable(Screen.NowPlaying.route) {
                NowPlayingScreen(
                    playbackViewModel = playbackViewModel,
                    isOnline = isOnline,
                    onNavigateUp = { navController.navigateUp() },
                    onNavigateToArtist = { artistId ->
                        navController.navigate(Screen.ArtistDetail.createRoute(artistId))
                    },
                    onNavigateToAlbum = { albumId ->
                        // Pop NowPlaying first, then navigate to album detail
                        navController.popBackStack()
                        navController.navigate(Screen.AlbumDetail.createRoute(albumId))
                    },
                    onNavigateToSettings = { navController.navigate(Screen.Settings.route) },
                )
            }
        }
    }
}

// ─── Bottom navigation bar ────────────────────────────────────────────────────

@Composable
private fun AppBottomBar(
    currentRoute: String?,
    navController: NavController,
    onRandomReselect: () -> Unit,
) {
    NavigationBar(
        // Same surface as the mini-player above it, so the two read as one dock.
        containerColor = Color(0xFF111111),
        modifier = Modifier.drawBehind {
            // Hairline between the content (or the mini-player) and the bar.
            drawLine(Color.White.copy(alpha = 0.08f), Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx())
        },
    ) {
        NavigationBarItem(
            selected = currentRoute == Screen.Albums.route,
            onClick = {
                navController.navigate(Screen.Albums.route) {
                    popUpTo(Screen.Albums.route) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            },
            icon = { NavIcon(Icons.Filled.Album, "Records", currentRoute == Screen.Albums.route) },
            label = { Text("Records") },
            colors = NavigationBarItemDefaults.colors(
                selectedIconColor = Color.White,
                selectedTextColor = Color.White,
                unselectedIconColor = Color(0xFF8C8C8C),
                unselectedTextColor = Color(0xFF8C8C8C),
                indicatorColor = Color.Transparent,
            ),
        )
        NavigationBarItem(
            selected = currentRoute == Screen.Artists.route,
            onClick = {
                navController.navigate(Screen.Artists.route) {
                    popUpTo(Screen.Albums.route) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            },
            icon = { NavIcon(Icons.Filled.Person, "Artists", currentRoute == Screen.Artists.route) },
            label = { Text("Artists") },
            colors = NavigationBarItemDefaults.colors(
                selectedIconColor = Color.White,
                selectedTextColor = Color.White,
                unselectedIconColor = Color(0xFF8C8C8C),
                unselectedTextColor = Color(0xFF8C8C8C),
                indicatorColor = Color.Transparent,
            ),
        )
        NavigationBarItem(
            selected = currentRoute == Screen.Pull.route,
            onClick = {
                if (currentRoute == Screen.Pull.route) {
                    onRandomReselect()
                } else {
                    navController.navigate(Screen.Pull.route) {
                        popUpTo(Screen.Albums.route) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
            },
            icon = { NavIcon(Icons.Filled.Unarchive, "Pull", currentRoute == Screen.Pull.route) },
            label = { Text("Pull") },
            colors = NavigationBarItemDefaults.colors(
                selectedIconColor = Color.White,
                selectedTextColor = Color.White,
                unselectedIconColor = Color(0xFF8C8C8C),
                unselectedTextColor = Color(0xFF8C8C8C),
                indicatorColor = Color.Transparent,
            ),
        )
        NavigationBarItem(
            selected = currentRoute == Screen.Curate.route,
            onClick = {
                navController.navigate(Screen.Curate.route) {
                    popUpTo(Screen.Albums.route) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            },
            icon = { NavIcon(Icons.Filled.Headphones, "Curate", currentRoute == Screen.Curate.route) },
            label = { Text("Curate") },
            colors = NavigationBarItemDefaults.colors(
                selectedIconColor = Color.White,
                selectedTextColor = Color.White,
                unselectedIconColor = Color(0xFF8C8C8C),
                unselectedTextColor = Color(0xFF8C8C8C),
                indicatorColor = Color.Transparent,
            ),
        )
    }
}

// ─── DAC connected prompt ─────────────────────────────────────────────────────

/**
 * When a USB DAC appears while exclusive mode is off, offers to turn it on. Asked once per
 * connection; "Not now" is remembered until the DAC is unplugged.
 */
@Composable
private fun DacConnectedPrompt(snackbarHostState: SnackbarHostState) {
    val context = LocalContext.current
    val app = context.applicationContext as com.recordcollection.app.RecordCollectionApp
    val info by com.recordcollection.app.service.AudioPathMonitor.info.collectAsStateWithLifecycle()
    val dacName = info.usbDac?.name
    var askedFor by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(dacName, info.exclusiveRequested) {
        if (dacName == null) { askedFor = null; return@LaunchedEffect }
        if (info.exclusiveRequested || askedFor == dacName) return@LaunchedEffect
        askedFor = dacName
        val result = snackbarHostState.showSnackbar(
            message = "$dacName connected. Use exclusive mode for bit-perfect playback?",
            actionLabel = "Turn on",
            duration = androidx.compose.material3.SnackbarDuration.Long,
        )
        if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
            com.recordcollection.app.usb.UsbDacProbe.requestPermissionOnly(context)
            app.playbackConfigStore.setExclusiveUsbEnabled(true)
        }
    }
}

/** Nav icon with a short white marker above it when selected (no pill). */
@Composable
private fun NavIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, selected: Boolean) {
    Box(contentAlignment = Alignment.TopCenter) {
        Icon(icon, contentDescription = description)
        if (selected) {
            Box(
                modifier = Modifier
                    .offset(y = (-8).dp)
                    .width(18.dp)
                    .height(2.dp)
                    .background(Color.White, RoundedCornerShape(1.dp)),
            )
        }
    }
}
