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
import com.example.repository.C58CorridorRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.*

enum class A8SubView(val label: String) {
    MAP_2D("2D A8 MAP"),
    DATA_COORDS("HOUSES & ROADS")
}

data class A8ManifestTotals(
    val segmentCount: Int = 25,
    val roadCount: Int = 0,
    val houseCount: Int = 0,
    val poiCount: Int = 0,
    val waterCount: Int = 0,
    val waterwayCount: Int = 0
)

class A8CorridorViewModel(application: Application) : AndroidViewModel(application) {
    private val dataset = CorridorDatasetId.A8_MOMBASA_MALABA
    private val repo = C58CorridorRepository(application.applicationContext, dataset)

    private var a8Skeleton: C58CorridorRepository.A8CorridorSkeleton? = null
    private var loadedSegmentIndices: List<Int> = emptyList()

    private val _corridorBundle = MutableStateFlow(repo.buildBaselineBundle())
    val corridorBundle: StateFlow<C58CorridorBundle> = _corridorBundle.asStateFlow()

    private val _extractionState = MutableStateFlow<C58ExtractionUiState>(C58ExtractionUiState.Idle)
    val extractionState: StateFlow<C58ExtractionUiState> = _extractionState.asStateFlow()

    private val _activeSegmentIndices = MutableStateFlow<List<Int>>(emptyList())
    val activeSegmentIndices: StateFlow<List<Int>> = _activeSegmentIndices.asStateFlow()

    private val _manifestTotals = MutableStateFlow(A8ManifestTotals())
    val manifestTotals: StateFlow<A8ManifestTotals> = _manifestTotals.asStateFlow()

    private val _isStreamingWindow = MutableStateFlow(false)
    val isStreamingWindow: StateFlow<Boolean> = _isStreamingWindow.asStateFlow()

    // 0 = ALL (full 900 km overview), 1..10 = specific Route A8 named section
    private val _selectedSector = MutableStateFlow(1)
    val selectedSector: StateFlow<Int> = _selectedSector.asStateFlow()

    private val _activeSubView = MutableStateFlow(A8SubView.MAP_2D)
    val activeSubView: StateFlow<A8SubView> = _activeSubView.asStateFlow()

    // 2D UTM Zone 37S Map Camera
    private val _viewCenterUtmE = MutableStateFlow(574_700.0)
    val viewCenterUtmE: StateFlow<Double> = _viewCenterUtmE.asStateFlow()

    private val _viewCenterUtmN = MutableStateFlow(9_551_500.0)
    val viewCenterUtmN: StateFlow<Double> = _viewCenterUtmN.asStateFlow()

    private val _viewWidthM = MutableStateFlow(12_000f)
    val viewWidthM: StateFlow<Float> = _viewWidthM.asStateFlow()

    private val _canvasAspect = MutableStateFlow(1.0f)

    // Layer Toggles
    val show1mGrid = MutableStateFlow(true)
    val showElevationRaster = MutableStateFlow(true)
    val showWater = MutableStateFlow(true)
    val showCorridorBounds = MutableStateFlow(true)
    val showContours = MutableStateFlow(true)
    val showRoads = MutableStateFlow(true)
    val showRoadSymbols = MutableStateFlow(true)
    val showHouses = MutableStateFlow(true)
    val showPois = MutableStateFlow(true)

    private val _lakeLevelAslM = MutableStateFlow(dataset.defaultLakeLevelAslM)
    val lakeLevelAslM: StateFlow<Float> = _lakeLevelAslM.asStateFlow()

    private val _rasterOverlay = MutableStateFlow<C58RasterOverlay?>(null)
    val rasterOverlay: StateFlow<C58RasterOverlay?> = _rasterOverlay.asStateFlow()

    private val _inspectedCell = MutableStateFlow(repo.inspectAtUtm(574_700.0, 9_551_500.0))
    val inspectedCell: StateFlow<C58InspectedCell> = _inspectedCell.asStateFlow()

    private val _selectedHouse = MutableStateFlow<C58ExtractedHouse?>(null)
    val selectedHouse: StateFlow<C58ExtractedHouse?> = _selectedHouse.asStateFlow()

    private val _selectedRoad = MutableStateFlow<C58ExtractedRoad?>(null)
    val selectedRoad: StateFlow<C58ExtractedRoad?> = _selectedRoad.asStateFlow()

    val dataTabIndex = MutableStateFlow(0)
    val searchQuery = MutableStateFlow("")
    val sideFilter = MutableStateFlow("ALL")

    private var pinnedFitSector: Int? = 1
    private var rasterJob: Job? = null
    private var windowJob: Job? = null

    init {
        fitSectorCamera(1, _corridorBundle.value)
        initializeData()
    }

    private fun initializeData() {
        windowJob?.cancel()
        viewModelScope.launch {
            _extractionState.value = C58ExtractionUiState.Extracting(
                stage = "Indexing Route A8 Mombasa-Malaba 25 binary packs...",
                progress = 0.25f
            )
            var failureMessage: String? = null
            val skeleton = try {
                repo.loadA8Skeleton()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                failureMessage = "${t.javaClass.simpleName}: ${t.message ?: "Unable to read A8 binary corridor"}"
                null
            }

            if (skeleton != null) {
                a8Skeleton = skeleton
                loadedSegmentIndices = emptyList()
                _manifestTotals.value = A8ManifestTotals(
                    segmentCount = skeleton.segments.size,
                    roadCount = skeleton.totalManifestRoads,
                    houseCount = skeleton.totalManifestHouses,
                    poiCount = skeleton.totalManifestPois,
                    waterCount = skeleton.totalManifestWaters,
                    waterwayCount = skeleton.totalManifestWaterways
                )
                _corridorBundle.value = skeleton.baseBundle
                _lakeLevelAslM.value = skeleton.baseBundle.metadata.lakeLevelAslM
                val defaultSec = skeleton.baseBundle.sectors.firstOrNull()?.index ?: 1
                _selectedSector.value = defaultSec
                fitSectorCamera(defaultSec, skeleton.baseBundle)

                _extractionState.value = C58ExtractionUiState.Extracting(
                    stage = "Streaming Sector S$defaultSec buildings & local roads...",
                    progress = 0.72f
                )
                val initialWindow = try {
                    streamWindowForCurrentViewport(skeleton, force = true)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                val finalBundle = initialWindow ?: skeleton.baseBundle
                _corridorBundle.value = finalBundle
                _extractionState.value = C58ExtractionUiState.Ready(finalBundle, isFromCache = true)
                _inspectedCell.value = repo.inspectAtUtm(_viewCenterUtmE.value, _viewCenterUtmN.value)
            } else {
                _extractionState.value = C58ExtractionUiState.Error(
                    message = failureMessage ?: "Route A8 binary pack could not be loaded (assets/${dataset.binaryAssetPath})",
                    cachedBundle = _corridorBundle.value
                )
            }
            refreshRasterOverlay()
        }
    }

    private suspend fun streamWindowForCurrentViewport(
        skeleton: C58CorridorRepository.A8CorridorSkeleton,
        force: Boolean = false
    ): C58CorridorBundle? {
        val wM = _viewWidthM.value.toDouble()
        val hM = wM * _canvasAspect.value.coerceAtLeast(0.4f)
        val cE = _viewCenterUtmE.value
        val cN = _viewCenterUtmN.value
        val minE = cE - wM * 0.5
        val maxE = cE + wM * 0.5
        val minN = cN - hM * 0.5
        val maxN = cN + hM * 0.5
        val sector = _selectedSector.value

        val desired = C58CorridorRepository.selectA8SegmentsForViewport(
            skeleton = skeleton,
            viewMinE = minE,
            viewMaxE = maxE,
            viewMinN = minN,
            viewMaxN = maxN,
            viewCenterE = cE,
            viewCenterN = cN,
            selectedSector = sector,
            maxSegments = 3
        )
        if (!force && desired == loadedSegmentIndices) {
            return null
        }

        _isStreamingWindow.value = true
        return try {
            val res = repo.loadA8WindowBundle(
                skeleton = skeleton,
                viewMinE = minE,
                viewMaxE = maxE,
                viewMinN = minN,
                viewMaxN = maxN,
                viewCenterE = cE,
                viewCenterN = cN,
                selectedSector = sector,
                maxSegments = 3
            )
            loadedSegmentIndices = res.activeSegmentIndices
            _activeSegmentIndices.value = res.activeSegmentIndices
            repo.syncLakeLevelToCpp(_lakeLevelAslM.value, res.bundle.waterPolygons)
            res.bundle
        } finally {
            _isStreamingWindow.value = false
        }
    }

    private fun scheduleWindowLoad(immediate: Boolean = false) {
        val skeleton = a8Skeleton ?: return
        windowJob?.cancel()
        windowJob = viewModelScope.launch {
            if (!immediate) delay(90L)
            try {
                val updated = streamWindowForCurrentViewport(skeleton, force = false)
                if (updated != null) {
                    _corridorBundle.value = updated
                    _extractionState.value = C58ExtractionUiState.Ready(updated, isFromCache = true)
                    _inspectedCell.value = repo.inspectAtUtm(_viewCenterUtmE.value, _viewCenterUtmN.value)
                    refreshRasterOverlay()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }
        }
    }

    fun reloadBinaryPack() {
        initializeData()
    }

    fun setSubView(view: A8SubView) {
        _activeSubView.value = view
    }

    fun selectSector(sectorIndex: Int) {
        val bundle = _corridorBundle.value
        val maxSec = bundle.sectors.size.coerceAtLeast(10)
        _selectedSector.value = sectorIndex.coerceIn(0, maxSec)
        fitSectorCamera(_selectedSector.value, bundle)
        _inspectedCell.value = repo.inspectAtUtm(_viewCenterUtmE.value, _viewCenterUtmN.value)
        refreshRasterOverlay()
        scheduleWindowLoad(immediate = true)
    }

    fun fitSectorCamera(sectorIndex: Int = _selectedSector.value, bundle: C58CorridorBundle = _corridorBundle.value) {
        val ribbon = bundle.ribbon
        if (ribbon.isEmpty()) return
        pinnedFitSector = sectorIndex
        val aspect = _canvasAspect.value.coerceAtLeast(0.4f)
        if (sectorIndex == 0) {
            val minE = ribbon.minOf { min(it.leftE, it.rightE) }
            val maxE = ribbon.maxOf { max(it.leftE, it.rightE) }
            val minN = ribbon.minOf { min(it.leftN, it.rightN) }
            val maxN = ribbon.maxOf { max(it.leftN, it.rightN) }
            _viewCenterUtmE.value = (minE + maxE) * 0.5
            _viewCenterUtmN.value = (minN + maxN) * 0.5
            val spanNeeded = max(maxE - minE, (maxN - minN) / aspect) * 1.08
            _viewWidthM.value = spanNeeded.toFloat().coerceIn(5000f, 1_250_000f)
        } else {
            val sec = bundle.sectors.getOrNull(sectorIndex - 1) ?: return
            val s0 = sec.startChainageM
            val s1 = sec.endChainageM

            fun interpRibbon(targetCh: Double): C58RibbonVertex {
                if (ribbon.size == 1 || targetCh <= ribbon.first().chainageM) return ribbon.first()
                for (i in 0 until ribbon.size - 1) {
                    val a = ribbon[i]
                    val b = ribbon[i + 1]
                    if (targetCh <= b.chainageM || i == ribbon.size - 2) {
                        val span = (b.chainageM - a.chainageM).coerceAtLeast(1e-3)
                        val t = ((targetCh - a.chainageM) / span).coerceIn(0.0, 1.0)
                        return C58RibbonVertex(
                            centerE = a.centerE + (b.centerE - a.centerE) * t,
                            centerN = a.centerN + (b.centerN - a.centerN) * t,
                            leftE = a.leftE + (b.leftE - a.leftE) * t,
                            leftN = a.leftN + (b.leftN - a.leftN) * t,
                            rightE = a.rightE + (b.rightE - a.rightE) * t,
                            rightN = a.rightN + (b.rightN - a.rightN) * t,
                            chainageM = targetCh
                        )
                    }
                }
                return ribbon.last()
            }

            val interior = ribbon.filter { it.chainageM in s0..s1 }
            val verts = ArrayList<C58RibbonVertex>(interior.size + 2).apply {
                add(interpRibbon(s0))
                addAll(interior)
                add(interpRibbon(s1))
            }
            val minE = verts.minOf { min(it.leftE, it.rightE) }
            val maxE = verts.maxOf { max(it.leftE, it.rightE) }
            val minN = verts.minOf { min(it.leftN, it.rightN) }
            val maxN = verts.maxOf { max(it.leftN, it.rightN) }
            _viewCenterUtmE.value = (minE + maxE) * 0.5
            _viewCenterUtmN.value = (minN + maxN) * 0.5
            val spanNeeded = max(maxE - minE, (maxN - minN) / aspect) * 1.10
            _viewWidthM.value = spanNeeded.toFloat().coerceIn(3200f, 360_000f)
        }
    }

    fun setLakeLevel(newLevelM: Float) {
        val clamped = newLevelM.coerceIn(-2f, 15f)
        _lakeLevelAslM.value = clamped
        repo.syncLakeLevelToCpp(clamped, _corridorBundle.value.waterPolygons)
        _inspectedCell.value = repo.inspectAtUtm(_inspectedCell.value.utmEast, _inspectedCell.value.utmNorth)
        refreshRasterOverlay()
    }

    fun updateCanvasAspect(widthPx: Float, heightPx: Float) {
        if (widthPx > 1f && heightPx > 1f) {
            val asp = (heightPx / widthPx).coerceIn(0.4f, 3.0f)
            if (abs(asp - _canvasAspect.value) > 0.02f) {
                _canvasAspect.value = asp
                pinnedFitSector?.let { fitSectorCamera(it) }
                refreshRasterOverlay()
                scheduleWindowLoad(immediate = false)
            }
        }
    }

    fun pan2D(dxPx: Float, dyPx: Float, canvasWidthPx: Float) {
        if (canvasWidthPx <= 1f) return
        pinnedFitSector = null
        val sum = _corridorBundle.value.summary
        val metersPerPx = _viewWidthM.value / canvasWidthPx
        _viewCenterUtmE.value = (_viewCenterUtmE.value - dxPx * metersPerPx).coerceIn(sum.minUtmEast - 3000.0, sum.maxUtmEast + 3000.0)
        _viewCenterUtmN.value = (_viewCenterUtmN.value + dyPx * metersPerPx).coerceIn(sum.minUtmNorth - 3000.0, sum.maxUtmNorth + 3000.0)
        refreshRasterOverlay()
        scheduleWindowLoad(immediate = false)
    }

    fun zoom2D(factor: Float) {
        if (factor <= 0f) return
        pinnedFitSector = null
        _viewWidthM.value = (_viewWidthM.value / factor).coerceIn(12f, 1_250_000f)
        refreshRasterOverlay()
        scheduleWindowLoad(immediate = false)
    }

    fun setZoomPreset(widthMeters: Float, fitFull: Boolean = false) {
        if (fitFull || widthMeters >= 55_000f) {
            selectSector(0)
        } else {
            pinnedFitSector = null
            _viewWidthM.value = widthMeters.coerceIn(12f, 1_250_000f)
            refreshRasterOverlay()
            scheduleWindowLoad(immediate = true)
        }
    }

    fun focusOnUtm(utmE: Double, utmN: Double, targetWidthM: Float = 80f, switchToMap: Boolean = true) {
        pinnedFitSector = null
        _viewCenterUtmE.value = utmE
        _viewCenterUtmN.value = utmN
        _viewWidthM.value = targetWidthM.coerceIn(12f, 1_250_000f)
        _inspectedCell.value = repo.inspectAtUtm(utmE, utmN)
        if (switchToMap && _activeSubView.value == A8SubView.DATA_COORDS) {
            _activeSubView.value = A8SubView.MAP_2D
        }
        refreshRasterOverlay()
        scheduleWindowLoad(immediate = true)
    }

    fun selectHouse(h: C58ExtractedHouse) {
        _selectedHouse.value = h
        _selectedRoad.value = null
        focusOnUtm(h.centroid.utmEast, h.centroid.utmNorth, targetWidthM = 56f, switchToMap = true)
    }

    fun selectRoad(r: C58ExtractedRoad) {
        _selectedRoad.value = r
        _selectedHouse.value = null
        focusOnUtm(
            r.midCoord.utmEast,
            r.midCoord.utmNorth,
            targetWidthM = max(180f, min(2800f, r.lengthM * 0.85f)),
            switchToMap = true
        )
    }

    fun inspectUtmAtScreen(tapX: Float, tapY: Float, canvasW: Float, canvasH: Float) {
        if (canvasW <= 1f || canvasH <= 1f) return
        val wM = _viewWidthM.value.toDouble()
        val hM = wM * (canvasH / canvasW)
        val minE = _viewCenterUtmE.value - wM * 0.5
        val maxN = _viewCenterUtmN.value + hM * 0.5
        val utmE = minE + (tapX / canvasW) * wM
        val utmN = maxN - (tapY / canvasH) * hM

        _inspectedCell.value = repo.inspectAtUtm(utmE, utmN)
        val bundle = _corridorBundle.value
        val hitRadiusM = max(6.0, wM * 0.025)
        val hitHouse = bundle.houses.filter { h ->
            val prePad = max(120.0, hitRadiusM + h.perimeterM * 0.5)
            if (abs(h.centroid.utmEast - utmE) > prePad || abs(h.centroid.utmNorth - utmN) > prePad) {
                false
            } else {
                val minHe = h.polygon.minOfOrNull { it.utmEast } ?: h.centroid.utmEast
                val maxHe = h.polygon.maxOfOrNull { it.utmEast } ?: h.centroid.utmEast
                val minHn = h.polygon.minOfOrNull { it.utmNorth } ?: h.centroid.utmNorth
                val maxHn = h.polygon.maxOfOrNull { it.utmNorth } ?: h.centroid.utmNorth
                utmE in (minHe - hitRadiusM * 0.4)..(maxHe + hitRadiusM * 0.4) &&
                    utmN in (minHn - hitRadiusM * 0.4)..(maxHn + hitRadiusM * 0.4)
            }
        }.minByOrNull { it.footprintAreaM2 }

        if (hitHouse != null) {
            _selectedHouse.value = hitHouse
            _selectedRoad.value = null
        } else {
            _selectedHouse.value = null
            _selectedRoad.value = findNearestRoad(bundle.roads, utmE, utmN, hitRadiusM)
        }
    }

    private fun findNearestRoad(roads: List<C58ExtractedRoad>, utmE: Double, utmN: Double, maxDistM: Double): C58ExtractedRoad? {
        var best: C58ExtractedRoad? = null
        var bestDistSq = maxDistM * maxDistM
        for (road in roads) {
            for (i in 0 until road.nodes.size - 1) {
                val p0 = road.nodes[i]
                val p1 = road.nodes[i + 1]
                val dx = p1.utmEast - p0.utmEast
                val dy = p1.utmNorth - p0.utmNorth
                val lenSq = dx * dx + dy * dy
                val t = if (lenSq > 1e-4) (((utmE - p0.utmEast) * dx + (utmN - p0.utmNorth) * dy) / lenSq).coerceIn(0.0, 1.0) else 0.0
                val px = p0.utmEast + t * dx
                val py = p0.utmNorth + t * dy
                val distSq = (utmE - px) * (utmE - px) + (utmN - py) * (utmN - py)
                if (distSq < bestDistSq) {
                    bestDistSq = distSq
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
                val wM = _viewWidthM.value.toDouble()
                val hM = wM * _canvasAspect.value
                val minE = _viewCenterUtmE.value - wM * 0.5
                val maxE = _viewCenterUtmE.value + wM * 0.5
                val minN = _viewCenterUtmN.value - hM * 0.5
                val maxN = _viewCenterUtmN.value + hM * 0.5

                val cols = 156
                val rows = (cols * _canvasAspect.value).roundToInt().coerceIn(56, 158)
                val data = NativeEngineBridge.nativeSampleC58UtmRaster(dataset.corridorId, minE, maxE, minN, maxN, cols, rows)
                if (data.size >= cols * rows * 4) {
                    var minEl = Float.MAX_VALUE
                    var maxEl = -Float.MAX_VALUE
                    var hasInside = false
                    for (i in 0 until cols * rows) {
                        val base = i * 4
                        val mask = data[base + 3]
                        if (mask > 0.5f) {
                            val e = data[base]
                            if (e.isFinite()) {
                                if (e < minEl) minEl = e
                                if (e > maxEl) maxEl = e
                                hasInside = true
                            }
                        }
                    }
                    if (!hasInside || minEl > maxEl) {
                        val meta = _corridorBundle.value.metadata
                        minEl = meta.elevMinM
                        maxEl = meta.elevMaxM
                    }
                    _rasterOverlay.value = C58RasterOverlay(
                        minUtmE = minE, maxUtmE = maxE,
                        minUtmN = minN, maxUtmN = maxN,
                        cols = cols, rows = rows,
                        data = data,
                        minElevM = minEl,
                        maxElevM = maxEl
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }
        }
    }

    fun exportAndShareGeoJson(context: Context) {
        val state = _extractionState.value
        val bundle = when (state) {
            is C58ExtractionUiState.Ready -> state.bundle
            is C58ExtractionUiState.Error -> state.cachedBundle
            else -> null
        } ?: run {
            Toast.makeText(context, "Load ${dataset.routeCode} corridor data first", Toast.LENGTH_SHORT).show()
            return
        }
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                val out = File(context.cacheDir, "${dataset.exportPrefix}_3km_corridor.geojson")
                out.writeText(repo.exportGeoJson(bundle).toString(2))
                out
            }
            shareFile(context, file, "application/geo+json", "${bundle.metadata.routeName} GeoJSON")
        }
    }

    fun exportAndShareHousesCsv(context: Context) {
        val state = _extractionState.value
        val bundle = when (state) {
            is C58ExtractionUiState.Ready -> state.bundle
            is C58ExtractionUiState.Error -> state.cachedBundle
            else -> null
        } ?: run {
            Toast.makeText(context, "Load ${dataset.routeCode} corridor data first", Toast.LENGTH_SHORT).show()
            return
        }
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                val out = File(context.cacheDir, "${dataset.exportPrefix}_houses_coords.csv")
                val sb = StringBuilder()
                sb.appendLine("osm_id,name,building_type,amenity,levels,floor_height_m,height_m,shape_type,roof_type,roof_pitch_deg,roof_material,wall_type,window_type,window_wall_ratio,parent_compound,fence_type,fence_height_m,gate_type,gate_width_m,gate_lat,gate_lon,area_m2,elev_asl_m,sector,chainage_km,lateral_offset_m,corridor_side,lat,lon,utm37s_east,utm37s_north,grid_1m_easting_col,grid_1m_northing_row")
                for (h in bundle.houses) {
                    val safeName = h.name.replace("\"", "\"\"")
                    val safeParent = h.parentCompoundName.replace("\"", "\"\"")
                    val gLat = h.gateCoord?.lat?.let { "%.7f".format(it) } ?: ""
                    val gLon = h.gateCoord?.lon?.let { "%.7f".format(it) } ?: ""
                    val c = h.centroid
                    sb.appendLine(
                        "${h.osmId},\"$safeName\",${h.buildingType},${h.amenity},${h.levels},${"%.2f".format(h.floorHeightM)},${"%.1f".format(h.heightM)},${h.shapeType},${h.roofType},${"%.1f".format(h.roofPitchDeg)},${h.roofMaterial},${h.wallType},${h.windowType},${"%.2f".format(h.windowToWallRatio)},\"$safeParent\",${h.fenceType},${"%.2f".format(h.fenceHeightM)},${h.gateType},${"%.2f".format(h.gateWidthM)},$gLat,$gLon,${"%.1f".format(h.footprintAreaM2)},${"%.2f".format(h.elevM)},S${h.sectorIndex},${"%.3f".format(c.chainageKm)},${"%.1f".format(c.lateralOffsetM)},\"${c.corridorSide}\",${"%.7f".format(c.lat)},${"%.7f".format(c.lon)},${"%.2f".format(c.utmEast)},${"%.2f".format(c.utmNorth)},${c.cellCol1m},${c.cellRow1m}"
                    )
                }
                out.writeText(sb.toString())
                out
            }
            shareFile(context, file, "text/csv", "${bundle.metadata.routeName} House Coordinates CSV")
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
