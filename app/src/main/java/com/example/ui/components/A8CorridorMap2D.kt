package com.example.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.example.model.C58CorridorBundle
import com.example.model.C58ExtractedHouse
import com.example.model.C58ExtractedRoad
import com.example.model.C58InspectedCell
import com.example.viewmodel.C58RasterOverlay

@Composable
fun A8CorridorMap2D(
    bundle: C58CorridorBundle,
    raster: C58RasterOverlay?,
    viewCenterUtmE: Double,
    viewCenterUtmN: Double,
    viewWidthM: Float,
    inspectedCell: C58InspectedCell,
    selectedHouse: C58ExtractedHouse?,
    selectedRoad: C58ExtractedRoad?,
    show1mGrid: Boolean,
    showElevationRaster: Boolean,
    showWater: Boolean,
    showCorridorBounds: Boolean,
    showContours: Boolean,
    showRoads: Boolean,
    showRoadSymbols: Boolean = true,
    showHouses: Boolean,
    showPois: Boolean,
    lakeLevelAslM: Float,
    demSourceLabel: String,
    onPan: (dxPx: Float, dyPx: Float, canvasW: Float) -> Unit,
    onZoom: (factor: Float) -> Unit,
    onTapInspect: (tapX: Float, tapY: Float, canvasW: Float, canvasH: Float) -> Unit,
    onResetView: () -> Unit,
    onSizeChanged: (Float, Float) -> Unit,
    modifier: Modifier = Modifier,
    hideAllText: Boolean = false,
    onToggleHideAllText: (() -> Unit)? = null
) {
    C58CorridorMap2D(
        bundle = bundle,
        raster = raster,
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
        routeCode = "A8",
        testTagPrefix = "a8",
        onPan = onPan,
        onZoom = onZoom,
        onTapInspect = onTapInspect,
        onResetView = onResetView,
        onSizeChanged = onSizeChanged,
        modifier = modifier,
        hideAllText = hideAllText,
        onToggleHideAllText = onToggleHideAllText
    )
}
