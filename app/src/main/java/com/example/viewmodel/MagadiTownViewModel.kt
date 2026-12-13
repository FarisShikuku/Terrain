package com.example.viewmodel

import android.app.Application
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.engine.NativeEngineBridge
import com.example.model.*
import com.example.repository.MagadiTownRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.*

data class MagadiRasterOverlay(
    val minXM: Float,
    val maxXM: Float,
    val minYM: Float,
    val maxYM: Float,
    val cols: Int,
    val rows: Int,
    val data: FloatArray, // interleaved [elevM, hillshade, waterDepthM]
    val minElevM: Float,
    val maxElevM: Float
)

enum class MagadiSubView(val label: String) {
    MAP_2D("2D 1M MAP"),
    SPLIT_VIEW("SPLIT 2D+3D"),
    TERRAIN_3D("3D TERRAIN"),
    DATA_COORDS("DATA & COORDS")
}

open class MagadiTownViewModel(
    application: Application,
    val engineId: Int = 0,
    val initialAssetPath: String = MagadiTownRepository.BINARY_ASSET_PATH,
    val isMombasaMode: Boolean = false
) : AndroidViewModel(application) {

    constructor(application: Application) : this(
        application = application,
        engineId = 0,
        initialAssetPath = MagadiTownRepository.BINARY_ASSET_PATH,
        isMombasaMode = false
    )

    private val repo = MagadiTownRepository(application.applicationContext, engineId)

    private val _bounds = MutableStateFlow(repo.getNativeBounds())
    val bounds: StateFlow<MagadiTownBounds> = _bounds.asStateFlow()

    private var activeAssetPath: String = initialAssetPath

    private val _extractionState = MutableStateFlow<MagadiExtractionUiState>(MagadiExtractionUiState.Idle)
    val extractionState: StateFlow<MagadiExtractionUiState> = _extractionState.asStateFlow()

    private val _activeSubView = MutableStateFlow(MagadiSubView.MAP_2D)
    val activeSubView: StateFlow<MagadiSubView> = _activeSubView.asStateFlow()

    // 2D Map Camera State (center & horizontal span in meters inside dynamic domain)
    private val _viewCenterXM = MutableStateFlow((_bounds.value.widthM * 0.5).toFloat())
    val viewCenterXM: StateFlow<Float> = _viewCenterXM.asStateFlow()

    private val _viewCenterYM = MutableStateFlow((_bounds.value.heightM * 0.5).toFloat())
    val viewCenterYM: StateFlow<Float> = _viewCenterYM.asStateFlow()

    private val _viewWidthM = MutableStateFlow(_bounds.value.widthM.toFloat())
    val viewWidthM: StateFlow<Float> = _viewWidthM.asStateFlow()

    private val _canvasAspect = MutableStateFlow(1.0f) // height / width

    // Map Layer Toggles
    val show1mGrid = MutableStateFlow(true)
    val showElevationRaster = MutableStateFlow(true)
    val showWater = MutableStateFlow(true)
    val showContours = MutableStateFlow(true)
    val showRoads = MutableStateFlow(true)
    val showRoadSymbols = MutableStateFlow(true)
    val showBuildings = MutableStateFlow(true)
    val showPois = MutableStateFlow(true)

    // Lake / Sea Level & Terrain Relief Controls
    private val _lakeLevelAslM = MutableStateFlow(if (isMombasaMode) 0.2f else 602.5f)
    val lakeLevelAslM: StateFlow<Float> = _lakeLevelAslM.asStateFlow()

    private val _verticalExaggeration = MutableStateFlow(2.4f)
    val verticalExaggeration: StateFlow<Float> = _verticalExaggeration.asStateFlow()

    private val _groundDatumAslM = MutableStateFlow(if (isMombasaMode) -8.0f else 400.0f)
    val groundDatumAslM: StateFlow<Float> = _groundDatumAslM.asStateFlow()

    private val _sceneUnitsPerMeter3D = MutableStateFlow(0.12f * 2.4f)
    val sceneUnitsPerMeter3D: StateFlow<Float> = _sceneUnitsPerMeter3D.asStateFlow()

    // Elevation Raster Overlay sampled directly from C++ 1m DEM engine
    private val _rasterOverlay = MutableStateFlow<MagadiRasterOverlay?>(null)
    val rasterOverlay: StateFlow<MagadiRasterOverlay?> = _rasterOverlay.asStateFlow()

    // Inspected 1m Cell + Selected Features
    private val _inspectedCell = MutableStateFlow(
        repo.inspect1mCell((_bounds.value.widthM * 0.5).toFloat(), (_bounds.value.heightM * 0.5).toFloat())
    )
    val inspectedCell: StateFlow<Inspected1mCell> = _inspectedCell.asStateFlow()

    private val _selectedBuilding = MutableStateFlow<ExtractedBuilding?>(null)
    val selectedBuilding: StateFlow<ExtractedBuilding?> = _selectedBuilding.asStateFlow()

    private val _selectedRoad = MutableStateFlow<ExtractedRoadWay?>(null)
    val selectedRoad: StateFlow<ExtractedRoadWay?> = _selectedRoad.asStateFlow()

    // 3D Terrain Mode & Camera State
    private val _terrain3dMode = MutableStateFlow("OVERVIEW_3X5KM") // "OVERVIEW_3X5KM" or "WINDOW_1M"
    val terrain3dMode: StateFlow<String> = _terrain3dMode.asStateFlow()

    val terrainRenderMode = MutableStateFlow(TerrainRenderMode.HYPSOMETRIC_CONTOURS)
    val is3dWireframe = MutableStateFlow(false)
    val show3dContours = MutableStateFlow(true)
    val yaw3d = MutableStateFlow(0.72f)
    val pitch3d = MutableStateFlow(0.62f)
    val zoom3d = MutableStateFlow(1.05f)
    val panX3d = MutableStateFlow(0f)
    val panY3d = MutableStateFlow(0f)
    val lightAngle3d = MutableStateFlow(0.85f)

    private val _terrainMesh3D = MutableStateFlow(
        TerrainMesh3D(2, 2, emptyList(), emptyList(), 0f, 1f, 0f)
    )
    val terrainMesh3D: StateFlow<TerrainMesh3D> = _terrainMesh3D.asStateFlow()

    private val _overlayBuildings3D = MutableStateFlow<List<TerrainBuilding3D>>(emptyList())
    val overlayBuildings3D: StateFlow<List<TerrainBuilding3D>> = _overlayBuildings3D.asStateFlow()

    private val _overlayRoads3D = MutableStateFlow<List<TerrainRoadSeg3D>>(emptyList())
    val overlayRoads3D: StateFlow<List<TerrainRoadSeg3D>> = _overlayRoads3D.asStateFlow()

    private val _overlayRoadSymbols3D = MutableStateFlow<List<TerrainRoadSymbol3D>>(emptyList())
    val overlayRoadSymbols3D: StateFlow<List<TerrainRoadSymbol3D>> = _overlayRoadSymbols3D.asStateFlow()

    private val _overlayBridges3D = MutableStateFlow<List<TerrainBridge3D>>(emptyList())
    val overlayBridges3D: StateFlow<List<TerrainBridge3D>> = _overlayBridges3D.asStateFlow()

    // Data Explorer filter state
    val dataTabIndex = MutableStateFlow(0) // 0=Metadata, 1=Roads, 2=Buildings, 3=POIs
    val searchQuery = MutableStateFlow("")

    private var rasterJob: Job? = null
    private var mesh3dJob: Job? = null

    init {
        initializeData()
    }

    private fun domainWidthF(): Float = _bounds.value.widthM.toFloat().coerceAtLeast(100f)
    private fun domainHeightF(): Float = _bounds.value.heightM.toFloat().coerceAtLeast(100f)
    private fun maxZoomWidthF(): Float = max(domainWidthF(), domainHeightF()) * 1.15f

    private fun initializeData() {
        viewModelScope.launch {
            val packLabel = if (isMombasaMode) "Mombasa County" else activeAssetPath.substringAfterLast('/')
            _extractionState.value = MagadiExtractionUiState.Extracting(
                stage = if (isMombasaMode) {
                    "Loading & merging Mombasa County binary GIS packs..."
                } else {
                    "Loading binary GIS & Terrarium DEM pack ($packLabel)..."
                },
                progress = 0.25f
            )
            val binaryBundle = try {
                if (isMombasaMode) {
                    repo.loadCombinedMombasaBundle()
                } else {
                    repo.loadBinaryAssetBundle(activeAssetPath)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            if (binaryBundle != null) {
                _bounds.value = binaryBundle.bounds
                _lakeLevelAslM.value = binaryBundle.metadata.lakeLevelAslM
                val bw = binaryBundle.bounds.widthM.toFloat().coerceAtLeast(100f)
                val bh = binaryBundle.bounds.heightM.toFloat().coerceAtLeast(100f)
                _viewCenterXM.value = bw * 0.5f
                _viewCenterYM.value = bh * 0.5f
                _viewWidthM.value = max(bw, bh)
                _extractionState.value = MagadiExtractionUiState.Ready(binaryBundle, isFromCache = true)
                _inspectedCell.value = repo.inspect1mCell(_viewCenterXM.value, _viewCenterYM.value)
            } else {
                _extractionState.value = MagadiExtractionUiState.Error(
                    message = if (isMombasaMode) {
                        "Mombasa County binary GIS packs missing"
                    } else {
                        "Binary GIS pack missing (assets/$activeAssetPath)"
                    }
                )
            }
            refreshRasterOverlay()
        }
    }

    fun reloadBinaryPack() {
        initializeData()
    }

    fun setLakeLevel(newLevelM: Float) {
        val isCoastal = isMombasaMode || _lakeLevelAslM.value < 100f
        val clamped = if (isCoastal) newLevelM.coerceIn(-2f, 15f) else newLevelM.coerceIn(590f, 645f)
        _lakeLevelAslM.value = clamped
        val waterPolys = activeBundleOrNull()?.waterPolygons ?: emptyList()
        repo.syncLakeLevelToCpp(clamped, waterPolys)
        _inspectedCell.value = repo.inspect1mCell(_inspectedCell.value.xM, _inspectedCell.value.yM)
        refreshRasterOverlay()
        if (_activeSubView.value == MagadiSubView.TERRAIN_3D || _activeSubView.value == MagadiSubView.SPLIT_VIEW) {
            rebuild3dScene()
        }
    }

    fun setVerticalExaggeration(v: Float) {
        _verticalExaggeration.value = v.coerceIn(0.8f, 5.0f)
        if (_activeSubView.value == MagadiSubView.TERRAIN_3D || _activeSubView.value == MagadiSubView.SPLIT_VIEW) {
            rebuild3dScene()
        }
    }

    fun setSubView(view: MagadiSubView) {
        _activeSubView.value = view
        if (view == MagadiSubView.TERRAIN_3D || view == MagadiSubView.SPLIT_VIEW) {
            rebuild3dScene()
        }
    }

    fun updateCanvasAspect(widthPx: Float, heightPx: Float) {
        if (widthPx > 1f && heightPx > 1f) {
            val asp = (heightPx / widthPx).coerceIn(0.4f, 3.0f)
            if (abs(asp - _canvasAspect.value) > 0.02f) {
                _canvasAspect.value = asp
                refreshRasterOverlay()
            }
        }
    }

    fun pan2D(dxPx: Float, dyPx: Float, canvasWidthPx: Float) {
        if (canvasWidthPx <= 1f) return
        val metersPerPx = _viewWidthM.value / canvasWidthPx
        val newX = (_viewCenterXM.value - dxPx * metersPerPx).coerceIn(0f, domainWidthF())
        // Screen Y grows downward; metric Northing (yM) grows upward
        val newY = (_viewCenterYM.value + dyPx * metersPerPx).coerceIn(0f, domainHeightF())
        _viewCenterXM.value = newX
        _viewCenterYM.value = newY
        refreshRasterOverlay()
    }

    fun zoom2D(factor: Float) {
        if (factor <= 0f) return
        val targetW = (_viewWidthM.value / factor).coerceIn(12f, maxZoomWidthF())
        _viewWidthM.value = targetW
        refreshRasterOverlay()
    }

    fun setZoomPreset(widthMeters: Float) {
        val bw = domainWidthF()
        val bh = domainHeightF()
        val fullFit = max(bw, bh)
        val clamped = widthMeters.coerceIn(12f, maxZoomWidthF())
        _viewWidthM.value = clamped
        if (clamped >= min(bw, bh) * 0.90f || widthMeters >= fullFit * 0.85f) {
            _viewCenterXM.value = bw * 0.5f
            _viewCenterYM.value = bh * 0.5f
        }
        refreshRasterOverlay()
    }

    fun focusOnCoordinate(xM: Float, yM: Float, targetWidthM: Float = 64f, switchToMap: Boolean = true) {
        _viewCenterXM.value = xM.coerceIn(0f, domainWidthF())
        _viewCenterYM.value = yM.coerceIn(0f, domainHeightF())
        _viewWidthM.value = targetWidthM.coerceIn(12f, maxZoomWidthF())
        _inspectedCell.value = repo.inspect1mCell(_viewCenterXM.value, _viewCenterYM.value)
        if (switchToMap && _activeSubView.value == MagadiSubView.DATA_COORDS) {
            _activeSubView.value = MagadiSubView.MAP_2D
        }
        refreshRasterOverlay()
        if (_activeSubView.value == MagadiSubView.TERRAIN_3D || _activeSubView.value == MagadiSubView.SPLIT_VIEW) {
            rebuild3dScene()
        }
    }

    fun inspectPointAtScreen(
        tapX: Float,
        tapY: Float,
        canvasW: Float,
        canvasH: Float
    ) {
        if (canvasW <= 1f || canvasH <= 1f) return
        val wM = _viewWidthM.value
        val hM = wM * (canvasH / canvasW)
        val minX = _viewCenterXM.value - wM * 0.5f
        val maxY = _viewCenterYM.value + hM * 0.5f
        val bw = domainWidthF()
        val bh = domainHeightF()
        val xM = (minX + (tapX / canvasW) * wM).coerceIn(0f, bw)
        val yM = (maxY - (tapY / canvasH) * hM).coerceIn(0f, bh)

        _inspectedCell.value = repo.inspect1mCell(xM, yM)

        val bundle = activeBundleOrNull()
        if (bundle != null) {
            val hitRadiusM = max(4f, wM * 0.025f)
            // Check buildings first, preferring smaller inner buildings inside larger landmark compounds
            val hitBldg = bundle.buildings
                .filter { b ->
                    val minBx = b.polygon.minOfOrNull { it.xM } ?: b.centroid.xM
                    val maxBx = b.polygon.maxOfOrNull { it.xM } ?: b.centroid.xM
                    val minBy = b.polygon.minOfOrNull { it.yM } ?: b.centroid.yM
                    val maxBy = b.polygon.maxOfOrNull { it.yM } ?: b.centroid.yM
                    xM in (minBx - hitRadiusM * 0.4f)..(maxBx + hitRadiusM * 0.4f) &&
                        yM in (minBy - hitRadiusM * 0.4f)..(maxBy + hitRadiusM * 0.4f)
                }
                .minByOrNull { it.footprintAreaM2 }
            if (hitBldg != null) {
                _selectedBuilding.value = hitBldg
                _selectedRoad.value = null
            } else {
                _selectedBuilding.value = null
                val hitRoad = findNearestRoad(bundle.roads, xM, yM, hitRadiusM)
                _selectedRoad.value = hitRoad
            }
        }

        if (_activeSubView.value == MagadiSubView.TERRAIN_3D || _activeSubView.value == MagadiSubView.SPLIT_VIEW) {
            if (_terrain3dMode.value == "WINDOW_1M") {
                rebuild3dScene()
            }
        }
    }

    fun selectBuilding(b: ExtractedBuilding, openIn3d: Boolean = false) {
        _selectedBuilding.value = b
        _selectedRoad.value = null
        focusOnCoordinate(b.centroid.xM, b.centroid.yM, targetWidthM = 48f, switchToMap = !openIn3d)
        if (openIn3d) {
            set3dMode("WINDOW_1M")
            _activeSubView.value = MagadiSubView.TERRAIN_3D
        }
    }

    fun selectRoad(r: ExtractedRoadWay) {
        _selectedRoad.value = r
        _selectedBuilding.value = null
        val mid = r.nodes.getOrNull(r.nodes.size / 2) ?: return
        focusOnCoordinate(mid.xM, mid.yM, targetWidthM = max(140f, min(1400f, r.lengthM * 0.7f)), switchToMap = true)
    }

    fun viewInspectedCellIn3d1m() {
        val cell = _inspectedCell.value
        _terrain3dMode.value = "WINDOW_1M"
        yaw3d.value = 0.65f
        pitch3d.value = 0.52f
        zoom3d.value = 1.15f
        panX3d.value = 0f
        panY3d.value = 0f
        if (_activeSubView.value == MagadiSubView.MAP_2D || _activeSubView.value == MagadiSubView.DATA_COORDS) {
            _activeSubView.value = MagadiSubView.TERRAIN_3D
        }
        rebuild3dScene(cell.xM, cell.yM)
    }

    fun set3dMode(mode: String) {
        _terrain3dMode.value = mode
        if (mode == "OVERVIEW_3X5KM") {
            yaw3d.value = 0.72f
            pitch3d.value = 0.62f
            zoom3d.value = 1.05f
        } else {
            yaw3d.value = 0.65f
            pitch3d.value = 0.52f
            zoom3d.value = 1.15f
        }
        panX3d.value = 0f
        panY3d.value = 0f
        rebuild3dScene()
    }

    fun reset3dCamera() {
        yaw3d.value = if (_terrain3dMode.value == "WINDOW_1M") 0.65f else 0.72f
        pitch3d.value = if (_terrain3dMode.value == "WINDOW_1M") 0.52f else 0.62f
        zoom3d.value = if (_terrain3dMode.value == "WINDOW_1M") 1.15f else 1.05f
        panX3d.value = 0f
        panY3d.value = 0f
    }

    fun activeBundleOrNull(): MagadiTownBundle? = when (val st = _extractionState.value) {
        is MagadiExtractionUiState.Ready -> st.bundle
        is MagadiExtractionUiState.Error -> st.cachedBundle
        else -> null
    }

    private fun findNearestRoad(roads: List<ExtractedRoadWay>, xM: Float, yM: Float, maxDistM: Float): ExtractedRoadWay? {
        var best: ExtractedRoadWay? = null
        var bestDistSq = maxDistM * maxDistM
        for (road in roads) {
            for (i in 0 until road.nodes.size - 1) {
                val p0 = road.nodes[i]
                val p1 = road.nodes[i + 1]
                val dx = p1.xM - p0.xM
                val dy = p1.yM - p0.yM
                val lenSq = dx * dx + dy * dy
                val t = if (lenSq > 1e-4f) (((xM - p0.xM) * dx + (yM - p0.yM) * dy) / lenSq).coerceIn(0f, 1f) else 0f
                val px = p0.xM + t * dx
                val py = p0.yM + t * dy
                val dSq = (xM - px) * (xM - px) + (yM - py) * (yM - py)
                if (dSq < bestDistSq) {
                    bestDistSq = dSq
                    best = road
                }
            }
        }
        return best
    }

    private fun refreshRasterOverlay() {
        rasterJob?.cancel()
        rasterJob = viewModelScope.launch(Dispatchers.Default) {
            if (!NativeEngineBridge.isLoaded()) return@launch
            try {
                val bw = domainWidthF()
                val bh = domainHeightF()
                val wM = _viewWidthM.value
                val hM = wM * _canvasAspect.value
                val minX = (_viewCenterXM.value - wM * 0.5f).coerceIn(0f, max(1f, bw - 1f))
                val maxX = (_viewCenterXM.value + wM * 0.5f).coerceIn(minX + 1f, bw)
                val minY = (_viewCenterYM.value - hM * 0.5f).coerceIn(0f, max(1f, bh - 1f))
                val maxY = (_viewCenterYM.value + hM * 0.5f).coerceIn(minY + 1f, bh)

                val cols = 96
                val rows = (cols * ((maxY - minY) / (maxX - minX))).roundToInt().coerceIn(48, 136)
                val data = NativeEngineBridge.nativeSampleMagadiTownRaster(engineId, minX, maxX, minY, maxY, cols, rows)
                if (data.size >= cols * rows * 3) {
                    var minE = Float.MAX_VALUE
                    var maxE = -Float.MAX_VALUE
                    for (i in 0 until cols * rows) {
                        val e = data[i * 3]
                        if (e.isFinite()) {
                            if (e < minE) minE = e
                            if (e > maxE) maxE = e
                        }
                    }
                    if (minE > maxE) {
                        if (isMombasaMode) {
                            minE = -2f
                            maxE = 60f
                        } else {
                            minE = 595f
                            maxE = 750f
                        }
                    }
                    _rasterOverlay.value = MagadiRasterOverlay(
                        minXM = minX,
                        maxXM = maxX,
                        minYM = minY,
                        maxYM = maxY,
                        cols = cols,
                        rows = rows,
                        data = data,
                        minElevM = minE,
                        maxElevM = maxE
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }
        }
    }

    private fun rebuild3dScene(
        overrideCenterX: Float? = null,
        overrideCenterY: Float? = null
    ) {
        mesh3dJob?.cancel()
        mesh3dJob = viewModelScope.launch(Dispatchers.Default) {
            if (!NativeEngineBridge.isLoaded()) return@launch
            try {
                val bw = domainWidthF()
                val bh = domainHeightF()
                val mode = _terrain3dMode.value
                val cell = _inspectedCell.value
                val cX = (overrideCenterX ?: cell.xM).coerceIn(32f, max(32f, bw - 32f))
                val cY = (overrideCenterY ?: cell.yM).coerceIn(32f, max(32f, bh - 32f))
                val vExag = _verticalExaggeration.value
                val windowExag = (vExag * 0.70f).coerceIn(0.6f, 4.2f)
                val overviewExag = vExag.coerceIn(0.8f, 5.5f)
                val overviewResZ = (61f * (bh / bw)).roundToInt().coerceIn(45, 117)

                val mesh = if (mode == "WINDOW_1M") {
                    NativeEngineBridge.generateMagadiTown1mWindowMesh(
                        centerXM = cX,
                        centerYM = cY,
                        windowCells = 64,
                        contourInterval = 2.0f,
                        stepTerracing = 0f,
                        verticalExaggeration = windowExag,
                        engineId = engineId
                    )
                } else {
                    NativeEngineBridge.generateMagadiTownOverviewMesh(
                        resX = 61,
                        resZ = overviewResZ,
                        contourInterval = if (isMombasaMode) 5.0f else 10.0f,
                        stepTerracing = 0f,
                        verticalExaggeration = overviewExag,
                        engineId = engineId
                    )
                }

                val unitsPerM = (if (mode == "WINDOW_1M") (56.0f / 64.0f) * windowExag else 0.12f * overviewExag)
                    .coerceAtLeast(0.001f)
                val fallbackMin = if (isMombasaMode) -2f else 595f
                val minRawElev = mesh.vertices.minOfOrNull { it.rawElevation }?.takeIf { it.isFinite() } ?: fallbackMin
                val datumAsl = if (mode == "WINDOW_1M" || minRawElev < 100f) {
                    floor(minRawElev - 10f)
                } else {
                    min(420f, floor((minRawElev - 30f) / 10f) * 10f)
                }

                val v0 = mesh.vertices.firstOrNull()
                val overlays = if (v0 != null) {
                    build3dFeatureOverlays(
                        mode = mode,
                        centerXM = cX,
                        centerYM = cY,
                        anchorRawElev = v0.rawElevation,
                        anchorSceneY = v0.y,
                        scaleYPerM = unitsPerM,
                        overviewExag = overviewExag,
                        bundle = activeBundleOrNull(),
                        selectedBldgId = _selectedBuilding.value?.osmId,
                        selectedRoadId = _selectedRoad.value?.osmId
                    )
                } else {
                    FeatureOverlays3D(emptyList(), emptyList(), emptyList(), emptyList())
                }

                _sceneUnitsPerMeter3D.value = unitsPerM
                _groundDatumAslM.value = datumAsl
                _terrainMesh3D.value = mesh
                _overlayBuildings3D.value = overlays.buildings
                _overlayRoads3D.value = overlays.roads
                _overlayRoadSymbols3D.value = overlays.symbols
                _overlayBridges3D.value = overlays.bridges
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }
        }
    }

    private data class FeatureOverlays3D(
        val buildings: List<TerrainBuilding3D>,
        val roads: List<TerrainRoadSeg3D>,
        val symbols: List<TerrainRoadSymbol3D>,
        val bridges: List<TerrainBridge3D>
    )

    private fun build3dFeatureOverlays(
        mode: String,
        centerXM: Float,
        centerYM: Float,
        anchorRawElev: Float,
        anchorSceneY: Float,
        scaleYPerM: Float,
        overviewExag: Float,
        bundle: MagadiTownBundle?,
        selectedBldgId: Long?,
        selectedRoadId: Long?
    ): FeatureOverlays3D {
        if (bundle == null) return FeatureOverlays3D(emptyList(), emptyList(), emptyList(), emptyList())

        val bw = bundle.bounds.widthM.toFloat().coerceAtLeast(100f)
        val bh = bundle.bounds.heightM.toFloat().coerceAtLeast(100f)
        val sceneDepth = (48.0f * (bh / bw)).coerceIn(24.0f, 120.0f)
        val isWindow = mode == "WINDOW_1M"
        val safeScaleY = scaleYPerM.coerceAtLeast(0.001f)
        val scaleXZ = if (isWindow) (56.0f / 64.0f) else (48.0f / bw)
        val baseDatumElev = anchorRawElev - (anchorSceneY / safeScaleY)

        fun toSceneXZ(xM: Float, yM: Float): Pair<Float, Float> {
            return if (isWindow) {
                ((xM - centerXM) / 64.0f) * 56.0f to ((yM - centerYM) / 64.0f) * 56.0f
            } else {
                ((xM - bw * 0.5f) / bw) * 48.0f to ((yM - bh * 0.5f) / bh) * sceneDepth
            }
        }

        fun elevToSceneY(rawElevM: Float): Float = (rawElevM - baseDatumElev) * scaleYPerM

        val roadsOut = ArrayList<TerrainRoadSeg3D>()
        val symbolsOut = ArrayList<TerrainRoadSymbol3D>()
        val bridgesOut = ArrayList<TerrainBridge3D>()
        val halfWin = 33.5f
        for (road in bundle.roads) {
            val isPrimary = road.highwayType in setOf("motorway", "trunk", "primary", "secondary", "tertiary")
            val isSel = road.osmId == selectedRoadId
            if (!isWindow && bw > 8000f && !isSel && !isPrimary && !road.isBridge && road.lengthM < 140f) {
                continue
            }
            if (road.isBridge && road.nodes.size >= 2) {
                val visible = if (isWindow) {
                    road.nodes.any { abs(it.xM - centerXM) <= halfWin && abs(it.yM - centerYM) <= halfWin }
                } else {
                    road.nodes.any { it.xM in -50f..(bw + 50f) && it.yM in -50f..(bh + 50f) }
                }
                if (visible) {
                    val bridgePtsXZ = road.nodes.map { n ->
                        toSceneXZ(n.xM.coerceIn(0f, bw), n.yM.coerceIn(0f, bh))
                    }
                    val groundElevs = road.nodes.map { n ->
                        repo.inspect1mCell(n.xM.coerceIn(0f, bw), n.yM.coerceIn(0f, bh)).elevM
                    }
                    buildScaledTerrainBridge3D(
                        osmId = road.osmId,
                        name = road.name,
                        highwayType = road.highwayType,
                        lanes = road.lanes,
                        widthM = road.widthM,
                        lengthM = road.lengthM,
                        isSelected = isSel,
                        scenePointsXZ = bridgePtsXZ,
                        groundElevationsM = groundElevs,
                        baseDatumElevM = baseDatumElev,
                        scaleXZ = scaleXZ,
                        scaleYPerM = safeScaleY,
                        roadElevationOffsetScene = if (isWindow) 0.14f else 0.18f
                    )?.let { bridgesOut.add(it) }
                }
            }
            var midAdded = false
            for (k in 0 until road.nodes.size - 1) {
                val n0 = road.nodes[k]
                val n1 = road.nodes[k + 1]
                if (isWindow) {
                    val minX = min(n0.xM, n1.xM); val maxX = max(n0.xM, n1.xM)
                    val minY = min(n0.yM, n1.yM); val maxY = max(n0.yM, n1.yM)
                    if (maxX < centerXM - halfWin || minX > centerXM + halfWin ||
                        maxY < centerYM - halfWin || minY > centerYM + halfWin
                    ) continue
                } else {
                    if ((n0.xM < -50f && n1.xM < -50f) || (n0.xM > bw + 50f && n1.xM > bw + 50f) ||
                        (n0.yM < -50f && n1.yM < -50f) || (n0.yM > bh + 50f && n1.yM > bh + 50f)
                    ) continue
                }
                val p0x = n0.xM.coerceIn(0f, bw)
                val p0y = n0.yM.coerceIn(0f, bh)
                val p1x = n1.xM.coerceIn(0f, bw)
                val p1y = n1.yM.coerceIn(0f, bh)
                val e0 = repo.inspect1mCell(p0x, p0y).elevM
                val e1 = repo.inspect1mCell(p1x, p1y).elevM
                val (sx0, sz0) = toSceneXZ(p0x, p0y)
                val (sx1, sz1) = toSceneXZ(p1x, p1y)
                val sy0 = elevToSceneY(e0) + if (isWindow) 0.14f else 0.18f
                val sy1 = elevToSceneY(e1) + if (isWindow) 0.14f else 0.18f
                if (!road.isBridge) {
                    roadsOut.add(
                        TerrainRoadSeg3D(
                            x0 = sx0, y0 = sy0, z0 = sz0,
                            x1 = sx1, y1 = sy1, z1 = sz1,
                            isPrimary = isPrimary,
                            isSelected = isSel
                        )
                    )
                }
                if (!midAdded && k == (road.nodes.size - 1) / 2) {
                    midAdded = true
                    val mx = (sx0 + sx1) * 0.5f
                    val my = (sy0 + sy1) * 0.5f
                    val mz = (sz0 + sz1) * 0.5f
                    val dx = sx1 - sx0
                    val dz = sz1 - sz0
                    val dLen = hypot(dx, dz).coerceAtLeast(0.001f)
                    when {
                        road.isBridge -> symbolsOut.add(
                            TerrainRoadSymbol3D(mx, my + 0.12f, mz, dx / dLen, dz / dLen, "BRG", RoadSymbolType3D.BRIDGE_ABUTMENT)
                        )
                        road.isRoundabout -> symbolsOut.add(
                            TerrainRoadSymbol3D(mx, my + 0.12f, mz, dx / dLen, dz / dLen, "RND", RoadSymbolType3D.ROUNDABOUT_RING)
                        )
                        road.ref.isNotBlank() || isPrimary -> symbolsOut.add(
                            TerrainRoadSymbol3D(
                                mx, my + 0.15f, mz, dx / dLen, dz / dLen,
                                road.ref.ifBlank { road.name.take(10) },
                                RoadSymbolType3D.ROUTE_SHIELD
                            )
                        )
                    }
                    if (road.oneWay) {
                        symbolsOut.add(
                            TerrainRoadSymbol3D(mx, my + 0.10f, mz, dx / dLen, dz / dLen, "1W", RoadSymbolType3D.DIRECTION_ARROW)
                        )
                    }
                }
            }
        }
        for (poi in bundle.pois) {
            if (isWindow) {
                if (abs(poi.coord.xM - centerXM) > 35f || abs(poi.coord.yM - centerYM) > 35f) continue
            }
            val symType = when {
                poi.category in setOf("gate", "bollard", "lift_gate", "toll_booth") -> RoadSymbolType3D.BARRIER_GATE
                poi.category in setOf("crossing", "bus_stop", "traffic_signals", "turning_circle", "mini_roundabout") -> RoadSymbolType3D.CROSSING_SIGNAL
                else -> null
            } ?: continue
            val (sx, sz) = toSceneXZ(poi.coord.xM.coerceIn(0f, bw), poi.coord.yM.coerceIn(0f, bh))
            symbolsOut.add(TerrainRoadSymbol3D(sx, elevToSceneY(poi.elevM) + 0.25f, sz, label = poi.category.take(6).uppercase(), type = symType))
        }

        val bldgOut = ArrayList<TerrainBuilding3D>()
        val extrudableBldgs = bundle.buildings.filterNot { it.footprintAreaM2 > 18_000f && it.levels <= 1 }
        val candidateBldgs = if (isWindow) {
            extrudableBldgs.filter {
                abs(it.centroid.xM - centerXM) <= 36f && abs(it.centroid.yM - centerYM) <= 36f
            }
        } else {
            extrudableBldgs
                .filter { it.centroid.xM in 0f..bw && it.centroid.yM in 0f..bh }
                .sortedWith(
                    compareByDescending<ExtractedBuilding> { it.osmId == selectedBldgId }
                        .thenByDescending { it.amenity.isNotBlank() || (it.buildingType.isNotBlank() && it.buildingType !in setOf("yes", "house", "residential", "hut", "shed", "roof")) }
                        .thenByDescending { it.footprintAreaM2 }
                )
                .take(400)
        }

        for (b in candidateBldgs) {
            val poly = if (b.polygon.size > 3 && b.polygon.first().xM == b.polygon.last().xM && b.polygon.first().yM == b.polygon.last().yM) {
                b.polygon.dropLast(1)
            } else b.polygon
            if (poly.size < 3) continue
            val cornersXZ = poly.map { pt ->
                toSceneXZ(pt.xM.coerceIn(0f, bw), pt.yM.coerceIn(0f, bh))
            }
            val baseY = elevToSceneY(b.elevM)
            val heightUnits = if (isWindow) {
                b.heightM.coerceIn(2.6f, 25f) * scaleYPerM
            } else {
                max(1.05f, b.heightM * 0.20f * min(2.0f, overviewExag * 0.65f))
            }
            val fencePolyRaw = if (b.hasFence && b.fencePolygon.size >= 3) {
                if (b.fencePolygon.size > 3 && b.fencePolygon.first().xM == b.fencePolygon.last().xM && b.fencePolygon.first().yM == b.fencePolygon.last().yM) {
                    b.fencePolygon.dropLast(1)
                } else b.fencePolygon
            } else emptyList()
            val fenceCornersXZ = fencePolyRaw.map { pt ->
                toSceneXZ(pt.xM.coerceIn(0f, bw), pt.yM.coerceIn(0f, bh))
            }
            val fenceHeightSceneY = if (b.hasFence && b.fenceHeightM > 0f) {
                if (isWindow) b.fenceHeightM.coerceIn(0.8f, 4.0f) * scaleYPerM
                else max(0.32f, b.fenceHeightM * 0.16f * min(2.0f, overviewExag * 0.65f))
            } else 0f
            val gatePosXZ = if (b.hasGate && b.gateCoord != null) {
                toSceneXZ(b.gateCoord.xM.coerceIn(0f, bw), b.gateCoord.yM.coerceIn(0f, bh))
            } else null
            val gateWidthScene = if (b.hasGate && b.gateWidthM > 0f) {
                (b.gateWidthM * scaleXZ).coerceAtLeast(if (isWindow) 0.8f else 0.14f)
            } else 0f
            bldgOut.add(
                TerrainBuilding3D(
                    id = b.osmId,
                    label = b.name,
                    baseCornersXZ = cornersXZ,
                    baseY = baseY,
                    roofY = baseY + heightUnits,
                    isSelected = (b.osmId == selectedBldgId),
                    levels = b.levels,
                    shapeType = b.shapeType,
                    roofType = b.roofType,
                    roofPitchDeg = b.roofPitchDeg,
                    roofMaterial = b.roofMaterial,
                    wallType = b.wallType,
                    windowType = b.windowType,
                    windowToWallRatio = b.windowToWallRatio,
                    parentCompoundName = b.parentCompoundName,
                    hasFence = b.hasFence && fenceCornersXZ.size >= 3,
                    fenceType = b.fenceType,
                    fenceHeightSceneY = fenceHeightSceneY,
                    fenceCornersXZ = fenceCornersXZ,
                    hasGate = b.hasGate && gatePosXZ != null,
                    gateType = b.gateType,
                    gatePosXZ = gatePosXZ,
                    gateWidthScene = gateWidthScene,
                    gateAngleRad = b.gateAngleRad
                )
            )
        }

        return FeatureOverlays3D(bldgOut, roadsOut, symbolsOut, bridgesOut)
    }

    fun exportAndShareGeoJson(context: Context) {
        val bundle = activeBundleOrNull() ?: run {
            Toast.makeText(context, "Load binary GIS data before exporting", Toast.LENGTH_SHORT).show()
            return
        }
        val slug = if (isMombasaMode) "mombasa_county" else "magadi_town_3x5km_1m"
        val title = bundle.metadata.placeName
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                val out = File(context.cacheDir, "${slug}.geojson")
                out.writeText(repo.exportGeoJson(bundle).toString(2))
                out
            }
            shareFile(context, file, "application/geo+json", "$title GeoJSON")
        }
    }

    fun exportAndShareBuildingsCsv(context: Context) {
        val bundle = activeBundleOrNull() ?: run {
            Toast.makeText(context, "Load binary GIS data before exporting", Toast.LENGTH_SHORT).show()
            return
        }
        val slug = if (isMombasaMode) "mombasa_county" else "magadi_town"
        val title = bundle.metadata.placeName
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                val out = File(context.cacheDir, "${slug}_buildings_coords.csv")
                val sb = StringBuilder()
                sb.appendLine("osm_id,name,building_type,amenity,levels,floor_height_m,height_m,shape_type,roof_type,roof_pitch_deg,roof_material,wall_type,window_type,window_wall_ratio,parent_compound,fence_type,fence_height_m,gate_type,gate_width_m,gate_lat,gate_lon,area_m2,elev_asl_m,lat,lon,utm37s_easting,utm37s_northing,grid_1m_col,grid_1m_row")
                for (b in bundle.buildings) {
                    val safeName = b.name.replace("\"", "\"\"")
                    val safeParent = b.parentCompoundName.replace("\"", "\"\"")
                    val gLat = b.gateCoord?.lat?.let { "%.7f".format(it) } ?: ""
                    val gLon = b.gateCoord?.lon?.let { "%.7f".format(it) } ?: ""
                    sb.appendLine(
                        "${b.osmId},\"$safeName\",${b.buildingType},${b.amenity},${b.levels},${"%.2f".format(b.floorHeightM)},${"%.1f".format(b.heightM)},${b.shapeType},${b.roofType},${"%.1f".format(b.roofPitchDeg)},${b.roofMaterial},${b.wallType},${b.windowType},${"%.2f".format(b.windowToWallRatio)},\"$safeParent\",${b.fenceType},${"%.2f".format(b.fenceHeightM)},${b.gateType},${"%.2f".format(b.gateWidthM)},$gLat,$gLon,${"%.1f".format(b.footprintAreaM2)},${"%.2f".format(b.elevM)},${"%.7f".format(b.centroid.lat)},${"%.7f".format(b.centroid.lon)},${"%.2f".format(b.centroid.utmEast)},${"%.2f".format(b.centroid.utmNorth)},${b.centroid.cellCol},${b.centroid.cellRow}"
                    )
                }
                out.writeText(sb.toString())
                out
            }
            shareFile(context, file, "text/csv", "$title Building Coordinates CSV")
        }
    }

    private fun shareFile(context: Context, file: File, mime: String, title: String) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, title))
    }
}

class MombasaBlocksViewModel(application: Application) : MagadiTownViewModel(
    application = application,
    engineId = 1,
    initialAssetPath = "terrain_grid/mombasa_block_a.bin",
    isMombasaMode = true
)
