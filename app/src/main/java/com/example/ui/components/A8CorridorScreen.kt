package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FilterCenterFocus
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.model.*
import com.example.ui.theme.*
import com.example.viewmodel.A8CorridorViewModel
import com.example.viewmodel.A8ManifestTotals
import com.example.viewmodel.A8SubView
import kotlin.math.roundToInt

@Composable
fun A8CorridorScreen(
    modifier: Modifier = Modifier,
    a8ViewModel: A8CorridorViewModel = viewModel(),
    isFullScreenMap: Boolean = false,
    onToggleFullScreenMap: ((Boolean) -> Unit)? = null
) {
    val context = LocalContext.current
    val bundle by a8ViewModel.corridorBundle.collectAsStateWithLifecycle()
    val extractionState by a8ViewModel.extractionState.collectAsStateWithLifecycle()
    val activeSegments by a8ViewModel.activeSegmentIndices.collectAsStateWithLifecycle()
    val manifestTotals by a8ViewModel.manifestTotals.collectAsStateWithLifecycle()
    val isStreamingWindow by a8ViewModel.isStreamingWindow.collectAsStateWithLifecycle()

    val selectedSector by a8ViewModel.selectedSector.collectAsStateWithLifecycle()
    val activeSubView by a8ViewModel.activeSubView.collectAsStateWithLifecycle()

    val viewCenterUtmE by a8ViewModel.viewCenterUtmE.collectAsStateWithLifecycle()
    val viewCenterUtmN by a8ViewModel.viewCenterUtmN.collectAsStateWithLifecycle()
    val viewWidthM by a8ViewModel.viewWidthM.collectAsStateWithLifecycle()
    val rasterOverlay by a8ViewModel.rasterOverlay.collectAsStateWithLifecycle()
    val inspectedCell by a8ViewModel.inspectedCell.collectAsStateWithLifecycle()
    val selectedHouse by a8ViewModel.selectedHouse.collectAsStateWithLifecycle()
    val selectedRoad by a8ViewModel.selectedRoad.collectAsStateWithLifecycle()

    val show1mGrid by a8ViewModel.show1mGrid.collectAsStateWithLifecycle()
    val showElevationRaster by a8ViewModel.showElevationRaster.collectAsStateWithLifecycle()
    val showWater by a8ViewModel.showWater.collectAsStateWithLifecycle()
    val showCorridorBounds by a8ViewModel.showCorridorBounds.collectAsStateWithLifecycle()
    val showContours by a8ViewModel.showContours.collectAsStateWithLifecycle()
    val showRoads by a8ViewModel.showRoads.collectAsStateWithLifecycle()
    val showRoadSymbols by a8ViewModel.showRoadSymbols.collectAsStateWithLifecycle()
    val showHouses by a8ViewModel.showHouses.collectAsStateWithLifecycle()
    val showPois by a8ViewModel.showPois.collectAsStateWithLifecycle()
    val lakeLevelAslM by a8ViewModel.lakeLevelAslM.collectAsStateWithLifecycle()

    val dataTabIndex by a8ViewModel.dataTabIndex.collectAsStateWithLifecycle()
    val searchQuery by a8ViewModel.searchQuery.collectAsStateWithLifecycle()
    val sideFilter by a8ViewModel.sideFilter.collectAsStateWithLifecycle()

    var localFullScreen by remember { mutableStateOf(false) }
    val fullScreen = if (onToggleFullScreenMap != null) isFullScreenMap else localFullScreen
    val setFullScreen: (Boolean) -> Unit = { v ->
        if (onToggleFullScreenMap != null) onToggleFullScreenMap(v) else localFullScreen = v
    }
    val effectiveFullScreen = fullScreen && activeSubView != A8SubView.DATA_COORDS
    var showEnvSliders by remember { mutableStateOf(false) }

    BackHandler(enabled = effectiveFullScreen) {
        setFullScreen(false)
    }

    val demResM = bundle.metadata.demResolutionM
    val demSourceLabel = when {
        demResM <= 12f -> "Terrarium ~9.5m A8 DEM"
        demResM <= 24f -> "Terrarium ~19m A8 DEM"
        demResM <= 40f -> "SRTM 30m A8 DEM"
        else -> "A8 DEM ${demResM.roundToInt()}m"
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(DarkBackground)
    ) {
        AnimatedVisibility(visible = !effectiveFullScreen) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // 1. Compact Status Header (Streamed Window + Full Route Totals)
                A8StatusHeader(
                    extractionState = extractionState,
                    isStreamingWindow = isStreamingWindow,
                    selectedSector = selectedSector,
                    activeSegments = activeSegments,
                    manifestTotals = manifestTotals,
                    bundle = bundle,
                    showEnvSliders = showEnvSliders,
                    canHideText = activeSubView != A8SubView.DATA_COORDS,
                    onFitSector = { a8ViewModel.fitSectorCamera() },
                    onReloadBinary = { a8ViewModel.reloadBinaryPack() },
                    onToggleEnvSliders = { showEnvSliders = !showEnvSliders },
                    onEnterFullScreen = { setFullScreen(true) }
                )

                // 2. Sector Selector Strip (ALL ~900km or S1..S10)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 1.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val syncedSectors = bundle.metadata.extractedSectors.toSet()
                    val allSynced = bundle.sectors.isNotEmpty() && bundle.sectors.all { it.index in syncedSectors }
                    A8SectorChip(
                        label = "ALL (${bundle.summary.totalLengthKm.roundToInt()}km)",
                        selected = selectedSector == 0,
                        isSynced = allSynced,
                        activeColor = CyberCyan,
                        testTag = "a8_sector_all",
                        onClick = { a8ViewModel.selectSector(0) }
                    )
                    bundle.sectors.forEach { sec ->
                        val isSel = selectedSector == sec.index
                        val isSynced = sec.index in syncedSectors
                        A8SectorChip(
                            label = "S${sec.index}: ${sec.shortLabel}${if (isSynced) " ✓" else ""}",
                            selected = isSel,
                            isSynced = isSynced,
                            activeColor = if (isSynced) NeonLime else LaserOrange,
                            testTag = "a8_sector_${sec.index}",
                            onClick = { a8ViewModel.selectSector(sec.index) }
                        )
                    }
                }

                // 3. Sub-View Tabs (2D Map & Data Explorer only — no 3D views)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    A8SubView.entries.forEach { sub ->
                        val isSel = activeSubView == sub
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isSel) CyberCyan.copy(alpha = 0.22f) else DarkSurface,
                            border = BorderStroke(1.dp, if (isSel) CyberCyan else DarkSurfaceHighlight),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .clickable { a8ViewModel.setSubView(sub) }
                                .testTag("a8_subview_${sub.name.lowercase()}")
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                                Text(
                                    text = sub.label,
                                    fontSize = 10.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSel) CyberCyan else TextSecondary
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Main Content Area
        when (activeSubView) {
            A8SubView.MAP_2D -> {
                AnimatedVisibility(visible = !effectiveFullScreen) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        A8MapToolbar(
                            bundleLengthKm = bundle.summary.totalLengthKm,
                            viewWidthM = viewWidthM,
                            show1mGrid = show1mGrid,
                            showElevationRaster = showElevationRaster,
                            showWater = showWater,
                            showCorridorBounds = showCorridorBounds,
                            showContours = showContours,
                            showRoads = showRoads,
                            showRoadSymbols = showRoadSymbols,
                            showHouses = showHouses,
                            showPois = showPois,
                            showEnvSliders = showEnvSliders,
                            onZoomPreset = { w, fitFull -> a8ViewModel.setZoomPreset(w, fitFull) },
                            onToggleGrid = { a8ViewModel.show1mGrid.value = !show1mGrid },
                            onToggleRaster = { a8ViewModel.showElevationRaster.value = !showElevationRaster },
                            onToggleWater = { a8ViewModel.showWater.value = !showWater },
                            onToggleBounds = { a8ViewModel.showCorridorBounds.value = !showCorridorBounds },
                            onToggleContours = { a8ViewModel.showContours.value = !showContours },
                            onToggleRoads = { a8ViewModel.showRoads.value = !showRoads },
                            onToggleRoadSymbols = { a8ViewModel.showRoadSymbols.value = !showRoadSymbols },
                            onToggleHouses = { a8ViewModel.showHouses.value = !showHouses },
                            onTogglePois = { a8ViewModel.showPois.value = !showPois },
                            onToggleEnvSliders = { showEnvSliders = !showEnvSliders }
                        )

                        AnimatedVisibility(visible = showEnvSliders) {
                            A8SeaLevelSliderBar(
                                lakeLevelAslM = lakeLevelAslM,
                                onLakeLevelChange = { a8ViewModel.setLakeLevel(it) }
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(
                            horizontal = if (effectiveFullScreen) 0.dp else 6.dp,
                            vertical = if (effectiveFullScreen) 0.dp else 2.dp
                        )
                ) {
                    A8CorridorMap2D(
                        bundle = bundle,
                        raster = rasterOverlay,
                        viewCenterUtmE = viewCenterUtmE,
                        viewCenterUtmN = viewCenterUtmN,
                        viewWidthM = viewWidthM,
                        inspectedCell = inspectedCell,
                        selectedHouse = selectedHouse,
                        selectedRoad = selectedRoad,
                        show1mGrid = show1mGrid,
                        showElevationRaster = showElevationRaster,
                        showWater = showWater,
                        showCorridorBounds = showCorridorBounds,
                        showContours = showContours,
                        showRoads = showRoads,
                        showRoadSymbols = showRoadSymbols,
                        showHouses = showHouses,
                        showPois = showPois,
                        lakeLevelAslM = lakeLevelAslM,
                        demSourceLabel = demSourceLabel,
                        hideAllText = effectiveFullScreen,
                        onToggleHideAllText = { setFullScreen(!fullScreen) },
                        onPan = { dx, dy, w -> a8ViewModel.pan2D(dx, dy, w) },
                        onZoom = { f -> a8ViewModel.zoom2D(f) },
                        onTapInspect = { x, y, w, h -> a8ViewModel.inspectUtmAtScreen(x, y, w, h) },
                        onResetView = { a8ViewModel.fitSectorCamera() },
                        onSizeChanged = { w, h -> a8ViewModel.updateCanvasAspect(w, h) }
                    )
                }

                AnimatedVisibility(visible = !effectiveFullScreen) {
                    A8CellTelemetryCard(
                        inspectedCell = inspectedCell,
                        lakeLevelAslM = lakeLevelAslM,
                        selectedHouse = selectedHouse,
                        selectedRoad = selectedRoad
                    )
                }
            }

            A8SubView.DATA_COORDS -> {
                val segLabel = if (activeSegments.isEmpty()) "Skeleton overview" else activeSegments.joinToString(", ") { "Seg $it" }
                val a8SummaryLines = listOf(
                    "Streamed Window" to "$segLabel of ${manifestTotals.segmentCount} .bin files",
                    "Full A8 Roads" to "${manifestTotals.roadCount} roads (${bundle.roads.size} active in window)",
                    "Full A8 Buildings" to "${manifestTotals.houseCount} buildings (${bundle.houses.size} active in window)",
                    "Full A8 POIs & Water" to "${manifestTotals.poiCount} POIs • ${manifestTotals.waterCount} basins • ${manifestTotals.waterwayCount} waterways"
                )
                C58CorridorDataPanel(
                    bundle = bundle,
                    selectedSector = selectedSector,
                    activeTab = dataTabIndex,
                    searchQuery = searchQuery,
                    sideFilter = sideFilter,
                    onSelectTab = { a8ViewModel.dataTabIndex.value = it },
                    onSearchChange = { a8ViewModel.searchQuery.value = it },
                    onSideFilterChange = { a8ViewModel.sideFilter.value = it },
                    onSelectRoad = { a8ViewModel.selectRoad(it) },
                    onSelectHouseMap = { a8ViewModel.selectHouse(it) },
                    onSelectHouse3d = { a8ViewModel.selectHouse(it) },
                    onSelectPoi = { poi -> a8ViewModel.focusOnUtm(poi.coord.utmEast, poi.coord.utmNorth, targetWidthM = 140f) },
                    onExportGeoJson = { a8ViewModel.exportAndShareGeoJson(context) },
                    onExportCsv = { a8ViewModel.exportAndShareHousesCsv(context) },
                    testTagPrefix = "a8",
                    routeCode = "A8",
                    totalsSummaryLines = a8SummaryLines,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun A8StatusHeader(
    extractionState: C58ExtractionUiState,
    isStreamingWindow: Boolean,
    selectedSector: Int,
    activeSegments: List<Int>,
    manifestTotals: A8ManifestTotals,
    bundle: C58CorridorBundle,
    showEnvSliders: Boolean,
    canHideText: Boolean,
    onFitSector: () -> Unit,
    onReloadBinary: () -> Unit,
    onToggleEnvSliders: () -> Unit,
    onEnterFullScreen: () -> Unit
) {
    Surface(
        color = DarkSurface,
        border = BorderStroke(1.dp, GlowingCyanBorder),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                val segTxt = if (activeSegments.isEmpty()) "Overview" else activeSegments.joinToString("+") { "Seg$it" }
                val statusLine = when (extractionState) {
                    is C58ExtractionUiState.Extracting -> extractionState.stage
                    is C58ExtractionUiState.Ready -> {
                        val streamMark = if (isStreamingWindow) " [Streaming...]" else ""
                        "A8 $segTxt • R:${bundle.roads.size} • B:${bundle.houses.size} (Total ${manifestTotals.houseCount / 1000}k)$streamMark"
                    }
                    is C58ExtractionUiState.Error -> "ERROR: ${extractionState.message}"
                    C58ExtractionUiState.Idle -> "Loading Route A8 25 binary packs..."
                }
                Text(
                    text = statusLine,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    color = if (extractionState is C58ExtractionUiState.Error) LaserOrange else TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 6.dp)
                )

                Button(
                    onClick = onFitSector,
                    colors = ButtonDefaults.buttonColors(containerColor = CyberCyan.copy(alpha = 0.20f)),
                    border = BorderStroke(1.dp, CyberCyan),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("a8_fit_sector_btn")
                ) {
                    Icon(Icons.Default.FilterCenterFocus, contentDescription = "Fit Active A8 Sector", tint = CyberCyan, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(if (selectedSector == 0) "FIT" else "S$selectedSector", fontSize = 9.5.sp, fontWeight = FontWeight.Bold, color = CyberCyan)
                }

                IconButton(
                    onClick = onReloadBinary,
                    enabled = extractionState !is C58ExtractionUiState.Extracting,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("a8_reload_pack_btn")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Reload Route A8 Binary Pack", tint = NeonLime)
                }

                IconButton(
                    onClick = onToggleEnvSliders,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("a8_toggle_sliders_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = "Toggle Sea Level Slider",
                        tint = if (showEnvSliders) CyberCyan else TextSecondary
                    )
                }

                if (canHideText) {
                    IconButton(
                        onClick = onEnterFullScreen,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("a8_header_hide_text_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.VisibilityOff,
                            contentDescription = "Hide All Text for Fullscreen Map",
                            tint = NeonLime
                        )
                    }
                }
            }

            if (extractionState is C58ExtractionUiState.Extracting || isStreamingWindow) {
                val prog = (extractionState as? C58ExtractionUiState.Extracting)?.progress
                if (prog != null) {
                    LinearProgressIndicator(
                        progress = { prog },
                        color = CyberCyan,
                        trackColor = DarkSurfaceElevated,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 4.dp)
                    )
                } else {
                    LinearProgressIndicator(
                        color = CyberCyan,
                        trackColor = DarkSurfaceElevated,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun A8SectorChip(
    label: String,
    selected: Boolean,
    isSynced: Boolean,
    activeColor: Color,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (selected) activeColor.copy(alpha = 0.24f) else DarkSurface,
        border = BorderStroke(
            1.dp,
            when {
                selected -> activeColor
                isSynced -> NeonLime.copy(alpha = 0.45f)
                else -> DarkSurfaceHighlight
            }
        ),
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(
                text = label,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) activeColor else if (isSynced) NeonLime else TextSecondary
            )
        }
    }
}

@Composable
private fun A8SeaLevelSliderBar(
    lakeLevelAslM: Float,
    onLakeLevelChange: (Float) -> Unit
) {
    Surface(
        color = DarkSurface,
        border = BorderStroke(1.dp, DarkSurfaceHighlight),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 2.dp)
        ) {
            Text(
                text = "SEA LEVEL: ${"%.1f".format(lakeLevelAslM)}m ASL",
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = CyberCyan
            )
            Slider(
                value = lakeLevelAslM.coerceIn(-2f, 15f),
                onValueChange = onLakeLevelChange,
                valueRange = -2f..15f,
                colors = SliderDefaults.colors(
                    thumbColor = CyberCyan,
                    activeTrackColor = CyberCyan,
                    inactiveTrackColor = DarkSurfaceElevated
                ),
                modifier = Modifier
                    .height(32.dp)
                    .testTag("a8_sea_level_slider")
            )
        }
    }
}

@Composable
private fun A8MapToolbar(
    bundleLengthKm: Float,
    viewWidthM: Float,
    show1mGrid: Boolean,
    showElevationRaster: Boolean,
    showWater: Boolean,
    showCorridorBounds: Boolean,
    showContours: Boolean,
    showRoads: Boolean,
    showRoadSymbols: Boolean,
    showHouses: Boolean,
    showPois: Boolean,
    showEnvSliders: Boolean,
    onZoomPreset: (Float, Boolean) -> Unit,
    onToggleGrid: () -> Unit,
    onToggleRaster: () -> Unit,
    onToggleWater: () -> Unit,
    onToggleBounds: () -> Unit,
    onToggleContours: () -> Unit,
    onToggleRoads: () -> Unit,
    onToggleRoadSymbols: () -> Unit,
    onToggleHouses: () -> Unit,
    onTogglePois: () -> Unit,
    onToggleEnvSliders: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val fullPresetW = kotlin.math.max(14_000f, bundleLengthKm * 680f)
        val presets = listOf(
            fullPresetW to "Full ${bundleLengthKm.roundToInt()}km",
            10_000f to "10km",
            3_200f to "3km Width",
            400f to "400m",
            40f to "1m GRID"
        )
        presets.forEachIndexed { idx, (wM, lbl) ->
            val active = kotlin.math.abs(viewWidthM - wM) < wM * 0.28f
            A8TogglePill(lbl, active, NeonLime, "a8_zoom_${lbl.lowercase().replace(" ", "_")}") {
                onZoomPreset(wM, idx == 0)
            }
        }
        A8TogglePill("Sea Level", showEnvSliders, CyberCyan, "a8_layer_env_sliders", onToggleEnvSliders)
        A8TogglePill("±1.5km Ribbon", showCorridorBounds, CyberCyan, "a8_layer_ribbon", onToggleBounds)
        A8TogglePill("Buildings", showHouses, LaserOrange, "a8_layer_houses", onToggleHouses)
        A8TogglePill("Roads", showRoads, LaserOrange, "a8_layer_roads", onToggleRoads)
        A8TogglePill("Symbols", showRoadSymbols, Color(0xFFFFD54F), "a8_layer_symbols", onToggleRoadSymbols)
        A8TogglePill("DEM", showElevationRaster, CyberCyan, "a8_layer_dem", onToggleRaster)
        A8TogglePill("Water", showWater, CyberCyan, "a8_layer_water", onToggleWater)
        A8TogglePill("1m Grid", show1mGrid, CyberCyan, "a8_layer_grid", onToggleGrid)
        A8TogglePill("Contours", showContours, CyberCyan, "a8_layer_contours", onToggleContours)
        A8TogglePill("POIs", showPois, NeonLime, "a8_layer_pois", onTogglePois)
    }
}

@Composable
private fun A8CellTelemetryCard(
    inspectedCell: C58InspectedCell,
    lakeLevelAslM: Float,
    selectedHouse: C58ExtractedHouse?,
    selectedRoad: C58ExtractedRoad?
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = DarkSurface,
        border = BorderStroke(
            1.dp,
            when {
                !inspectedCell.insideCorridor -> LaserOrange
                inspectedCell.isWater -> CyberCyan
                else -> GlowingCyanBorder
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .testTag("a8_cell_telemetry_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = "KM ${"%.2f".format(inspectedCell.chainageKm)} • ${inspectedCell.sideLabel} • ${"%.1f".format(inspectedCell.elevM)}m (${"%.1f".format(inspectedCell.slopeDeg)}°)",
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = if (inspectedCell.insideCorridor) NeonLime else LaserOrange,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val secondLine = when {
                selectedHouse != null -> {
                    val h = selectedHouse
                    val comp = if (h.parentCompoundName.isNotBlank()) " [${h.parentCompoundName.take(18)}]" else ""
                    "${h.name}$comp • ${h.shapeType} • ${h.levels}F (${"%.1f".format(h.heightM)}m) • ${h.roofType}/${h.wallType}"
                }
                selectedRoad != null -> "ROAD: ${selectedRoad.name} (${selectedRoad.highwayType})"
                inspectedCell.isWater -> "WATER • Depth -${"%.2f".format(inspectedCell.waterDepthM)}m (Sea ${"%.1f".format(lakeLevelAslM)}m)"
                else -> "${inspectedCell.utmEast.roundToInt()}E, ${inspectedCell.utmNorth.roundToInt()}N • ${"%.4f".format(inspectedCell.lat)}, ${"%.4f".format(inspectedCell.lon)}"
            }
            Text(
                text = secondLine,
                fontSize = 9.5.sp,
                fontFamily = FontFamily.Monospace,
                color = if (selectedHouse != null || selectedRoad != null) LaserOrange else CyberCyan,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (selectedHouse != null && (selectedHouse.hasFence || selectedHouse.hasGate)) {
                val gc = selectedHouse.gateCoord
                val gTxt = if (gc != null) " @ ${"%.5f".format(gc.lat)}, ${"%.5f".format(gc.lon)}" else ""
                Text(
                    text = "FENCE: ${selectedHouse.fenceType} (${"%.1f".format(selectedHouse.fenceHeightM)}m) • GATE: ${selectedHouse.gateType}$gTxt",
                    fontSize = 8.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = CyberCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun A8TogglePill(
    label: String,
    selected: Boolean,
    activeColor: Color,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) activeColor.copy(alpha = 0.22f) else DarkSurface,
        border = BorderStroke(1.dp, if (selected) activeColor else DarkSurfaceHighlight),
        modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(
                text = label,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                color = if (selected) activeColor else TextSecondary
            )
        }
    }
}
