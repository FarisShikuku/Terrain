package com.example.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.engine.NativeEngineBridge
import com.example.engine.NativeEngineBridge.toProceduralModelMesh
import com.example.model.CppAssetType
import com.example.model.MainAppView
import com.example.model.ProceduralModelMesh
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class AssetStudioViewModel(application: Application) : AndroidViewModel(application) {

    val mainAppView = MutableStateFlow(MainAppView.MAGADI_TOWN_3X5)

    // --- ROAD PROCEDURAL STUDIO STATE (Bridges, Tolls, Tunnels, Interchanges, Walls, Connected Scene) ---
    val roadSelectedCategory = MutableStateFlow("CONNECTED_SCENE")

    // Bridge state
    val bridgeType = MutableStateFlow("CABLE_STAYED")
    val bridgeSpanLengthM = MutableStateFlow(160.0f)
    val bridgeDeckWidthM = MutableStateFlow(24.0f)
    val bridgePylonHeightM = MutableStateFlow(58.0f)
    val bridgeCurveBendDeg = MutableStateFlow(0.0f)
    val bridgeSuperelevationDeg = MutableStateFlow(3.5f)
    val bridgeCablePairs = MutableStateFlow(12)
    val bridgeHasBarriers = MutableStateFlow(true)

    // Toll Plaza state
    val tollPlazaType = MutableStateFlow("CANOPY_PLAZA")
    val tollLaneCount = MutableStateFlow(6)
    val tollLaneWidthM = MutableStateFlow(3.8f)
    val tollPlazaLengthM = MutableStateFlow(64.0f)
    val tollCanopyClearanceM = MutableStateFlow(5.5f)
    val tollHasVMS = MutableStateFlow(true)

    // Tunnel state
    val tunnelBoreType = MutableStateFlow("MOUNTAIN_HORSESHOE")
    val tunnelInternalRadiusM = MutableStateFlow(5.8f)
    val tunnelLengthM = MutableStateFlow(120.0f)
    val tunnelCurveBendDeg = MutableStateFlow(0.0f)
    val tunnelJetFanSpacingM = MutableStateFlow(35.0f)
    val tunnelHasFlaredPortal = MutableStateFlow(true)
    val tunnelHasJetFans = MutableStateFlow(true)

    // Interchange state
    val interchangeType = MutableStateFlow("CLOVERLEAF_LOOP")
    val interchangeLoopRadiusM = MutableStateFlow(55.0f)
    val interchangeTotalArcDeg = MutableStateFlow(270.0f)
    val interchangeRampWidthM = MutableStateFlow(7.5f)
    val interchangeElevationDeltaM = MutableStateFlow(7.5f)
    val interchangeBankingDeg = MutableStateFlow(6.0f)

    // Retaining Wall state
    val retainingWallType = MutableStateFlow("MSE_MODULAR")
    val retainingWallHeightM = MutableStateFlow(6.5f)
    val retainingWallLengthM = MutableStateFlow(60.0f)
    val retainingWallBatterDeg = MutableStateFlow(4.0f)

    // 3D Viewport State for Road Studio
    val roadYaw = MutableStateFlow(0.78f)
    val roadPitch = MutableStateFlow(0.38f)
    val roadZoom = MutableStateFlow(1.0f)
    val roadPanX = MutableStateFlow(0.0f)
    val roadPanY = MutableStateFlow(0.0f)
    val roadIsAutoRotate = MutableStateFlow(true)
    val roadShadingMode = MutableStateFlow("Lit Shaded")
    val roadActiveTab = MutableStateFlow("3D VIEWPORT")

    private val _roadMesh = MutableStateFlow(
        ProceduralModelMesh(
            assetType = CppAssetType.MODULAR_BRIDGE,
            boxes = emptyList(),
            totalVertices = 0,
            totalTriangles = 0,
            boundingBoxMin = listOf(0f, 0f, 0f),
            boundingBoxMax = listOf(0f, 0f, 0f),
            estimatedVolumeM3 = 0f,
            memoryFootprintBytes = 0
        )
    )
    val roadMesh: StateFlow<ProceduralModelMesh> = _roadMesh.asStateFlow()

    fun setMainAppView(view: MainAppView) {
        mainAppView.value = view
    }

    fun rebuildRoadMesh() {
        when (roadSelectedCategory.value) {
            "BRIDGE" -> {
                _roadMesh.value = NativeEngineBridge.generateModularBridgeMesh(
                    bridgeType = bridgeType.value,
                    spanLengthM = bridgeSpanLengthM.value,
                    deckWidthM = bridgeDeckWidthM.value,
                    pylonHeightM = bridgePylonHeightM.value,
                    curveBendAngleDeg = bridgeCurveBendDeg.value,
                    superelevationDeg = bridgeSuperelevationDeg.value,
                    cablePairsCount = bridgeCablePairs.value,
                    hasBarriers = bridgeHasBarriers.value
                ).toProceduralModelMesh()
            }
            "TOLL_PLAZA" -> {
                _roadMesh.value = NativeEngineBridge.generateModularTollPlazaMesh(
                    tollType = tollPlazaType.value,
                    laneCount = tollLaneCount.value,
                    laneWidthM = tollLaneWidthM.value,
                    plazaLengthM = tollPlazaLengthM.value,
                    canopyClearanceM = tollCanopyClearanceM.value,
                    hasDynamicVMS = tollHasVMS.value
                ).toProceduralModelMesh()
            }
            "TUNNEL" -> {
                _roadMesh.value = NativeEngineBridge.generateModularTunnelMesh(
                    tunnelType = tunnelBoreType.value,
                    internalRadiusM = tunnelInternalRadiusM.value,
                    tunnelLengthM = tunnelLengthM.value,
                    curveBendAngleDeg = tunnelCurveBendDeg.value,
                    jetFanSpacingM = tunnelJetFanSpacingM.value,
                    hasFlaredPortal = tunnelHasFlaredPortal.value,
                    hasJetFans = tunnelHasJetFans.value
                ).toProceduralModelMesh()
            }
            "INTERCHANGE" -> {
                _roadMesh.value = NativeEngineBridge.generateModularInterchangeMesh(
                    interchangeType = interchangeType.value,
                    loopRadiusM = interchangeLoopRadiusM.value,
                    totalArcAngleDeg = interchangeTotalArcDeg.value,
                    rampWidthM = interchangeRampWidthM.value,
                    elevationDeltaM = interchangeElevationDeltaM.value,
                    superelevationBankingDeg = interchangeBankingDeg.value
                ).toProceduralModelMesh()
            }
            "RETAINING_WALL" -> {
                _roadMesh.value = NativeEngineBridge.generateModularRetainingWallMesh(
                    wallType = retainingWallType.value,
                    wallHeightM = retainingWallHeightM.value,
                    wallLengthM = retainingWallLengthM.value,
                    wallBatterAngleDeg = retainingWallBatterDeg.value
                ).toProceduralModelMesh()
            }
            "FOOTBRIDGE" -> {
                _roadMesh.value = NativeEngineBridge.generateModularBridgeMesh(
                    bridgeType = "PEDESTRIAN_FOOTBRIDGE",
                    spanLengthM = 75f,
                    deckWidthM = 4.8f,
                    pylonHeightM = 22f
                ).toProceduralModelMesh()
            }
            "EXPRESSWAY" -> {
                _roadMesh.value = NativeEngineBridge.generateModularExpresswayMesh().toProceduralModelMesh()
            }
            "SIGNPOST" -> {
                _roadMesh.value = NativeEngineBridge.generateModularSignpostMesh().toProceduralModelMesh()
            }
            "BARRIER" -> {
                _roadMesh.value = NativeEngineBridge.generateModularBarrierMesh().toProceduralModelMesh()
            }
            "ROAD_BLOCK" -> {
                _roadMesh.value = NativeEngineBridge.generateModularRoadBlockMesh().toProceduralModelMesh()
            }
            "ROAD_NETWORK" -> {
                _roadMesh.value = NativeEngineBridge.generateModularRoadNetworkMesh().toProceduralModelMesh()
            }
            "SPLINE_GRAPH" -> {
                _roadMesh.value = NativeEngineBridge.generateModularSplineGraphMesh().toProceduralModelMesh()
            }
            "ROAD_TILE" -> {
                _roadMesh.value = NativeEngineBridge.generateModularRoadTileMesh().toProceduralModelMesh()
            }
            else -> {
                _roadMesh.value = NativeEngineBridge.generateConnectedHighwayScene().toProceduralModelMesh()
            }
        }
    }

    fun onRoadRotateDrag(deltaX: Float, deltaY: Float) {
        roadYaw.value = (roadYaw.value + deltaX * 0.008f) % (2f * Math.PI.toFloat())
        roadPitch.value = (roadPitch.value + deltaY * 0.008f).coerceIn(0.05f, 1.50f)
    }

    fun onRoadPanDrag(deltaX: Float, deltaY: Float) {
        roadPanX.value += deltaX * 0.006f
        roadPanY.value -= deltaY * 0.006f
    }

    fun onRoadZoomChange(zoomDelta: Float) {
        roadZoom.value = (roadZoom.value * zoomDelta).coerceIn(0.05f, 50.0f)
    }

    fun resetRoadCamera(preset: String = "Isometric") {
        when (preset) {
            "Front" -> { roadYaw.value = 0.0f; roadPitch.value = 0.20f }
            "Side" -> { roadYaw.value = 1.57f; roadPitch.value = 0.20f }
            "Top" -> { roadYaw.value = 0.0f; roadPitch.value = 1.48f }
            else -> { roadYaw.value = 0.78f; roadPitch.value = 0.38f }
        }
        roadZoom.value = 1.0f
        roadPanX.value = 0f
        roadPanY.value = 0f
    }

    private fun startRoadAutoRotateLoop() {
        viewModelScope.launch {
            while (isActive) {
                if (roadIsAutoRotate.value && mainAppView.value == MainAppView.ROAD_VIEW) {
                    roadYaw.value = (roadYaw.value + 0.008f) % (2f * Math.PI.toFloat())
                }
                delay(30)
            }
        }
    }
}
