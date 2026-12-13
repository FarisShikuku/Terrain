package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.model.MainAppView
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.viewmodel.A8CorridorViewModel
import com.example.viewmodel.AssetStudioViewModel
import com.example.viewmodel.LangataRoadViewModel
import com.example.viewmodel.MombasaBlocksViewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssetStudioScreen(
    viewModel: AssetStudioViewModel,
    modifier: Modifier = Modifier
) {
    val mainAppView by viewModel.mainAppView.collectAsStateWithLifecycle()

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val coroutineScope = rememberCoroutineScope()
    var isFullScreenMap by remember { mutableStateOf(false) }

    LaunchedEffect(mainAppView) {
        isFullScreenMap = false
    }

    val isMapCapableView = mainAppView == MainAppView.MAGADI_TOWN_3X5 ||
        mainAppView == MainAppView.C58_CORRIDOR_3KM ||
        mainAppView == MainAppView.LANGATA_CORRIDOR_3KM ||
        mainAppView == MainAppView.MOMBASA_BLOCKS ||
        mainAppView == MainAppView.A8_CORRIDOR_3KM ||
        mainAppView == MainAppView.KENYA_GRID_VIEW ||
        mainAppView == MainAppView.TERRAIN_VIEW
    val effectiveFullScreen = isFullScreenMap && isMapCapableView

    BackHandler(enabled = drawerState.isOpen || effectiveFullScreen || mainAppView != MainAppView.MAGADI_TOWN_3X5) {
        when {
            drawerState.isOpen -> coroutineScope.launch { drawerState.close() }
            effectiveFullScreen -> isFullScreenMap = false
            else -> viewModel.setMainAppView(MainAppView.MAGADI_TOWN_3X5)
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = !effectiveFullScreen,
        drawerContent = {
            ApexDrawerContent(
                currentView = mainAppView,
                onSelectView = { selected ->
                    coroutineScope.launch { drawerState.close() }
                    viewModel.setMainAppView(selected)
                }
            )
        }
    ) {
        Scaffold(
            contentWindowInsets = if (effectiveFullScreen) WindowInsets(0, 0, 0, 0) else ScaffoldDefaults.contentWindowInsets,
            topBar = {
                if (!effectiveFullScreen) {
                    TopAppBar(
                        navigationIcon = {
                            IconButton(
                                onClick = {
                                    coroutineScope.launch {
                                        if (drawerState.isClosed) drawerState.open() else drawerState.close()
                                    }
                                },
                                modifier = Modifier.testTag("top_bar_hamburger_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Menu,
                                    contentDescription = "Open Navigation Menu",
                                    tint = CyberCyan,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        },
                        title = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = CyberCyan.copy(alpha = 0.15f),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, GlowingCyanBorder),
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(mainAppView.emoji, fontSize = 16.sp)
                                    }
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = mainAppView.label.uppercase(),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontWeight = FontWeight.Black,
                                            letterSpacing = 0.6.sp,
                                            color = TextPrimary
                                        )
                                    )
                                    Text(
                                        text = mainAppView.subtitle.ifEmpty { "Binary GIS & Terrain Suite" },
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontFamily = FontFamily.Monospace,
                                        color = when (mainAppView) {
                                            MainAppView.MAGADI_TOWN_3X5 -> NeonLime
                                            MainAppView.C58_CORRIDOR_3KM -> CyberCyan
                                            MainAppView.LANGATA_CORRIDOR_3KM -> NeonLime
                                            MainAppView.MOMBASA_BLOCKS -> CyberCyan
                                            MainAppView.A8_CORRIDOR_3KM -> LaserOrange
                                            MainAppView.KENYA_GRID_VIEW -> CyberCyan
                                            MainAppView.TERRAIN_VIEW -> CyberCyan
                                            MainAppView.ROAD_VIEW -> NeonLime
                                        }
                                    )
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = DarkBackground,
                            titleContentColor = TextPrimary
                        ),
                        actions = {
                            if (isMapCapableView) {
                                IconButton(
                                    onClick = { isFullScreenMap = true },
                                    modifier = Modifier.testTag("top_bar_fullscreen_map_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.VisibilityOff,
                                        contentDescription = "Hide All Text for Fullscreen Map",
                                        tint = NeonLime
                                    )
                                }
                            }

                            IconButton(
                                onClick = {
                                    val mapViews = listOf(
                                        MainAppView.MAGADI_TOWN_3X5,
                                        MainAppView.C58_CORRIDOR_3KM,
                                        MainAppView.LANGATA_CORRIDOR_3KM,
                                        MainAppView.MOMBASA_BLOCKS,
                                        MainAppView.A8_CORRIDOR_3KM,
                                        MainAppView.KENYA_GRID_VIEW
                                    )
                                    val curIdx = mapViews.indexOf(mainAppView)
                                    val nextView = mapViews[(if (curIdx >= 0) curIdx + 1 else 0) % mapViews.size]
                                    viewModel.setMainAppView(nextView)
                                },
                                modifier = Modifier.testTag("top_bar_switch_view_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Layers,
                                    contentDescription = "Cycle Binary Map Dataset",
                                    tint = CyberCyan
                                )
                            }

                            if (!isMapCapableView) {
                                IconButton(
                                    onClick = { viewModel.resetRoadCamera("Isometric") },
                                    modifier = Modifier.testTag("app_bar_reset_camera")
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = "Reset Camera", tint = TextSecondary)
                                }
                            }
                        }
                    )
                }
            },
            containerColor = DarkBackground,
            modifier = modifier.fillMaxSize()
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when (mainAppView) {
                    MainAppView.MAGADI_TOWN_3X5 -> {
                        MagadiTownScreen(
                            modifier = Modifier.fillMaxSize(),
                            isFullScreenMap = effectiveFullScreen,
                            onToggleFullScreenMap = { isFullScreenMap = it }
                        )
                    }
                    MainAppView.C58_CORRIDOR_3KM -> {
                        C58CorridorScreen(
                            modifier = Modifier.fillMaxSize(),
                            isFullScreenMap = effectiveFullScreen,
                            onToggleFullScreenMap = { isFullScreenMap = it }
                        )
                    }
                    MainAppView.LANGATA_CORRIDOR_3KM -> {
                        C58CorridorScreen(
                            c58ViewModel = viewModel<LangataRoadViewModel>(),
                            modifier = Modifier.fillMaxSize(),
                            isFullScreenMap = effectiveFullScreen,
                            onToggleFullScreenMap = { isFullScreenMap = it }
                        )
                    }
                    MainAppView.MOMBASA_BLOCKS -> {
                        MagadiTownScreen(
                            magadiViewModel = viewModel<MombasaBlocksViewModel>(),
                            modifier = Modifier.fillMaxSize(),
                            isFullScreenMap = effectiveFullScreen,
                            onToggleFullScreenMap = { isFullScreenMap = it }
                        )
                    }
                    MainAppView.A8_CORRIDOR_3KM -> {
                        A8CorridorScreen(
                            a8ViewModel = viewModel<A8CorridorViewModel>(),
                            modifier = Modifier.fillMaxSize(),
                            isFullScreenMap = effectiveFullScreen,
                            onToggleFullScreenMap = { isFullScreenMap = it }
                        )
                    }
                    MainAppView.KENYA_GRID_VIEW -> {
                        KenyaTerrainGridScreen(
                            modifier = Modifier.fillMaxSize(),
                            isFullScreenMap = effectiveFullScreen,
                            onToggleFullScreenMap = { isFullScreenMap = it }
                        )
                    }
                    MainAppView.TERRAIN_VIEW -> {
                        TerrainProceduralScreen(
                            modifier = Modifier.fillMaxSize(),
                            isFullScreenMap = effectiveFullScreen,
                            onToggleFullScreenMap = { isFullScreenMap = it }
                        )
                    }
                    MainAppView.ROAD_VIEW -> {
                        RoadProceduralScreen(
                            viewModel = viewModel,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
    }
}
