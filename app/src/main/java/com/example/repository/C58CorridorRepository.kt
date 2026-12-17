package com.example.repository

import android.content.Context
import com.example.engine.NativeEngineBridge
import com.example.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

class C58CorridorRepository(
    private val context: Context,
    val dataset: CorridorDatasetId = CorridorDatasetId.C58_MAGADI
) {

    @Volatile
    private var cachedCenterlineLatLon: List<Pair<Double, Double>> = defaultCenterlineLatLon(dataset)

    @Volatile
    private var cachedRibbon: List<C58RibbonVertex> = buildRibbonFromCenterline(cachedCenterlineLatLon)

    @Volatile
    private var cachedSummary: C58CorridorSummary = computeSummary(cachedCenterlineLatLon, cachedRibbon)

    fun getCorridorSummary(): C58CorridorSummary {
        if (NativeEngineBridge.isLoaded()) {
            val raw = NativeEngineBridge.nativeGetC58Summary(dataset.corridorId)
            if (raw.size >= 11) {
                return C58CorridorSummary(
                    totalLengthM = raw[0],
                    halfWidthM = raw[1].toFloat(),
                    centerlinePoints = raw[2].toInt(),
                    minUtmEast = raw[3],
                    maxUtmEast = raw[4],
                    minUtmNorth = raw[5],
                    maxUtmNorth = raw[6],
                    minLat = raw[7],
                    maxLat = raw[8],
                    minLon = raw[9],
                    maxLon = raw[10]
                )
            }
        }
        return cachedSummary
    }

    fun getCorridorRibbon(): List<C58RibbonVertex> {
        if (NativeEngineBridge.isLoaded()) {
            val raw = NativeEngineBridge.nativeGetC58CorridorRibbonUtm(dataset.corridorId)
            val count = raw.size / 7
            if (count >= 2) {
                return List(count) { i ->
                    val b = i * 7
                    C58RibbonVertex(
                        centerE = raw[b + 0],
                        centerN = raw[b + 1],
                        leftE = raw[b + 2],
                        leftN = raw[b + 3],
                        rightE = raw[b + 4],
                        rightN = raw[b + 5],
                        chainageM = raw[b + 6]
                    )
                }
            }
        }
        return cachedRibbon
    }

    fun buildSectorSpecs(summary: C58CorridorSummary): List<C58SectorSpec> {
        return buildSectorSpecsFromLength(summary.totalLengthM, dataset)
    }

    fun utmToLatLon(utmE: Double, utmN: Double): Pair<Double, Double> {
        if (NativeEngineBridge.isLoaded()) {
            val raw = NativeEngineBridge.nativeC58UtmToLatLon(dataset.corridorId, utmE, utmN)
            if (raw.size >= 2) return raw[0] to raw[1]
        }
        return utm37SToLatLon(utmE, utmN)
    }

    fun projectLatLon(lat: Double, lon: Double): C58Coord {
        if (NativeEngineBridge.isLoaded()) {
            val raw = NativeEngineBridge.nativeProjectLatLonToC58(dataset.corridorId, lat, lon)
            if (raw.size >= 5) {
                return C58Coord(
                    lat = lat,
                    lon = lon,
                    utmEast = raw[0],
                    utmNorth = raw[1],
                    chainageM = raw[2],
                    lateralOffsetM = raw[3].toFloat(),
                    insideCorridor = raw[4] > 0.5
                )
            }
        }
        val (utmE, utmN) = latLonToUtm37S(lat, lon)
        val (ch, off, inside) = projectUtm(utmE, utmN, cachedRibbon, cachedSummary)
        return C58Coord(
            lat = lat,
            lon = lon,
            utmEast = utmE,
            utmNorth = utmN,
            chainageM = ch,
            lateralOffsetM = off,
            insideCorridor = inside
        )
    }

    fun inspectAtUtm(utmE: Double, utmN: Double): C58InspectedCell {
        if (NativeEngineBridge.isLoaded()) {
            val raw = NativeEngineBridge.nativeGetC58TelemetryAtUtm(dataset.corridorId, utmE, utmN)
            if (raw.size >= 11) {
                return C58InspectedCell(
                    lat = raw[0],
                    lon = raw[1],
                    utmEast = raw[2],
                    utmNorth = raw[3],
                    chainageM = raw[4],
                    lateralOffsetM = raw[5].toFloat(),
                    insideCorridor = raw[6] > 0.5,
                    elevM = raw[7].toFloat(),
                    slopeDeg = raw[8].toFloat(),
                    waterDepthM = raw[9].toFloat(),
                    isWater = raw[10] > 0.5
                )
            }
        }
        val (lat, lon) = utm37SToLatLon(utmE, utmN)
        val (ch, off, inside) = projectUtm(utmE, utmN, cachedRibbon, cachedSummary)
        val elev = baselineProfileElev(ch, off, dataset)
        val isBasinWater = dataset == CorridorDatasetId.C58_MAGADI && elev <= 602.5f
        return C58InspectedCell(
            lat = lat,
            lon = lon,
            utmEast = utmE,
            utmNorth = utmN,
            chainageM = ch,
            lateralOffsetM = off,
            insideCorridor = inside,
            elevM = elev,
            slopeDeg = 2.5f,
            waterDepthM = if (isBasinWater) (602.5f - elev).coerceAtLeast(0.1f) else 0f,
            isWater = isBasinWater
        )
    }

    fun syncLakeLevelToCpp(lakeLevelAslM: Float, waterPolygons: List<C58WaterPolygon>) {
        if (!NativeEngineBridge.isLoaded()) return
        val metaList = ArrayList<Int>(waterPolygons.size * 2)
        val coordList = ArrayList<Double>()
        for (poly in waterPolygons) {
            if (poly.polygon.size < 3) continue
            metaList.add(poly.polygon.size)
            metaList.add(if (poly.waterType.contains("salt", ignoreCase = true)) 1 else 0)
            for (pt in poly.polygon) {
                coordList.add(pt.utmEast)
                coordList.add(pt.utmNorth)
            }
        }
        NativeEngineBridge.nativeSetC58LakeAndWater(
            corridorId = dataset.corridorId,
            lakeLevelAslM = lakeLevelAslM,
            polyMetaPacked = metaList.toIntArray(),
            coordsEN = coordList.toDoubleArray()
        )
    }

    fun buildBaselineBundle(): C58CorridorBundle {
        val summary = getCorridorSummary()
        val ribbon = getCorridorRibbon()
        val sectors = buildSectorSpecs(summary)
        val centerline = if (NativeEngineBridge.isLoaded()) {
            val raw = NativeEngineBridge.nativeGetC58DefaultCenterlineLatLon(dataset.corridorId)
            val n = raw.size / 2
            if (n >= 2) List(n) { i -> raw[i * 2] to raw[i * 2 + 1] } else cachedCenterlineLatLon
        } else {
            cachedCenterlineLatLon
        }
        val minEl = when (dataset) {
            CorridorDatasetId.LANGATA_NAIROBI -> 1645f
            CorridorDatasetId.A8_MOMBASA_MALABA -> 0f
            CorridorDatasetId.C58_MAGADI -> 596f
        }
        val maxEl = when (dataset) {
            CorridorDatasetId.LANGATA_NAIROBI -> 1905f
            CorridorDatasetId.A8_MOMBASA_MALABA -> 2780f
            CorridorDatasetId.C58_MAGADI -> 1820f
        }
        val meanEl = when (dataset) {
            CorridorDatasetId.LANGATA_NAIROBI -> 1770f
            CorridorDatasetId.A8_MOMBASA_MALABA -> 1150f
            CorridorDatasetId.C58_MAGADI -> 1240f
        }
        return C58CorridorBundle(
            summary = summary,
            metadata = C58CorridorMetadata(
                routeName = dataset.routeName,
                lakeLevelAslM = dataset.defaultLakeLevelAslM,
                elevMinM = minEl,
                elevMaxM = maxEl,
                elevMeanM = meanEl,
                isBinaryServed = false
            ),
            centerlineLatLon = centerline,
            ribbon = ribbon,
            sectors = sectors,
            demGrid = null,
            roads = emptyList(),
            houses = emptyList(),
            pois = emptyList(),
            waterPolygons = emptyList()
        )
    }

    private val a8SegmentLru = object : LinkedHashMap<Int, C58CorridorBundle>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, C58CorridorBundle>?): Boolean = size > 3
    }
    private val a8LruLock = Any()

    private fun openAssetTextWithFallback(assetPath: String): String? {
        val paths = listOf(assetPath, "terrain_grid/" + assetPath.substringAfterLast('/'), assetPath.substringAfterLast('/'))
        for (p in paths) {
            try {
                return context.assets.open(p).bufferedReader().use { it.readText() }
            } catch (_: Throwable) {}
        }
        return null
    }

    private fun readSegmentBytes(assetPath: String): ByteArray? {
        val pathsToTry = listOf(
            assetPath,
            "terrain_grid/" + assetPath.substringAfterLast('/'),
            assetPath.substringAfterLast('/')
        )
        for (p in pathsToTry) {
            try {
                context.assets.open(p).use { return it.readBytes() }
            } catch (_: Throwable) {}
        }
        android.util.Log.w("C58Repo", "A8 segment asset not found: $assetPath")
        return null
    }

    suspend fun loadA8Skeleton(): A8CorridorSkeleton? = withContext(Dispatchers.IO) {
        val manifestText = openAssetTextWithFallback(dataset.binaryAssetPath)
            ?: throw IllegalStateException("Missing manifest: assets/${dataset.binaryAssetPath}")
        val manifest = parseA8ManifestJson(manifestText)
        if (manifest.segments.isEmpty()) {
            throw IllegalStateException("Manifest has 0 segments: ${dataset.binaryAssetPath}")
        }
        val skeleton = buildA8SkeletonFromStream(
            manifest = manifest,
            readSegment = { seg -> readSegmentBytes(seg.assetPath) },
            dataset = dataset
        ) ?: throw IllegalStateException("No readable A8 binary segment files found in assets/terrain_grid")

        cachedCenterlineLatLon = skeleton.baseBundle.centerlineLatLon
        cachedRibbon = skeleton.baseBundle.ribbon
        cachedSummary = skeleton.baseBundle.summary
        syncBundleToCpp(skeleton.baseBundle, ByteArray(0))
        skeleton
    }

    suspend fun loadA8WindowBundle(
        skeleton: A8CorridorSkeleton,
        viewMinE: Double,
        viewMaxE: Double,
        viewMinN: Double,
        viewMaxN: Double,
        viewCenterE: Double,
        viewCenterN: Double,
        selectedSector: Int,
        maxSegments: Int = 3
    ): A8WindowLoadResult = withContext(Dispatchers.IO) {
        val desiredIndices = selectA8SegmentsForViewport(
            skeleton = skeleton,
            viewMinE = viewMinE,
            viewMaxE = viewMaxE,
            viewMinN = viewMinN,
            viewMaxN = viewMaxN,
            viewCenterE = viewCenterE,
            viewCenterN = viewCenterN,
            selectedSector = selectedSector,
            maxSegments = maxSegments
        )

        val segBundles = ArrayList<C58CorridorBundle>(desiredIndices.size)
        for (segIdx in desiredIndices) {
            val meta = skeleton.segments.firstOrNull { it.entry.index == segIdx } ?: continue
            val cached = synchronized(a8LruLock) { a8SegmentLru[segIdx] }
            val parsed = if (cached != null) {
                cached
            } else {
                val bytes = readSegmentBytes(meta.entry.assetPath) ?: continue
                parseBinaryBytes(bytes, dataset, chainageOffsetM = meta.chainageOffsetM).also { b ->
                    synchronized(a8LruLock) { a8SegmentLru[segIdx] = b }
                }
            }
            segBundles.add(parsed)
        }

        val composed = composeA8WindowBundle(skeleton, segBundles)
        syncBundleFootprintsOnlyToCpp(composed)
        A8WindowLoadResult(
            bundle = composed,
            activeSegmentIndices = desiredIndices
        )
    }

    suspend fun loadBinaryAssetBundle(): C58CorridorBundle? = withContext(Dispatchers.IO) {
        if (dataset.binaryAssetPath.endsWith(".json")) {
            val manifestText = openAssetTextWithFallback(dataset.binaryAssetPath)
                ?: return@withContext null
            val manifest = parseA8ManifestJson(manifestText)
            if (manifest.segments.isEmpty()) return@withContext null

            if (dataset == CorridorDatasetId.A8_MOMBASA_MALABA || manifest.segments.size > 6) {
                val skeleton = loadA8Skeleton() ?: return@withContext null
                val sec1 = skeleton.baseBundle.sectors.firstOrNull()
                val maxM = sec1?.endChainageM ?: 35_000.0
                val firstSegs = skeleton.segments.filter { it.chainageOffsetM <= maxM }.take(2)
                val viewE = firstSegs.firstOrNull()?.centerUtmE ?: skeleton.baseBundle.summary.minUtmEast
                val viewN = firstSegs.firstOrNull()?.centerUtmN ?: skeleton.baseBundle.summary.minUtmNorth
                return@withContext loadA8WindowBundle(
                    skeleton = skeleton,
                    viewMinE = viewE - 20_000.0,
                    viewMaxE = viewE + 20_000.0,
                    viewMinN = viewN - 20_000.0,
                    viewMaxN = viewN + 20_000.0,
                    viewCenterE = viewE,
                    viewCenterN = viewN,
                    selectedSector = 1,
                    maxSegments = 2
                ).bundle
            }

            val merged = mergeC58SegmentStreamUnified(
                segmentSequence = manifest.segments.asSequence().mapNotNull { seg ->
                    readSegmentBytes(seg.assetPath)
                },
                dataset = dataset,
                manifestSections = manifest.sections,
                combinedRouteName = dataset.routeName
            ) ?: return@withContext null
            cachedCenterlineLatLon = merged.centerlineLatLon
            cachedRibbon = merged.ribbon
            cachedSummary = merged.summary
            syncBundleToCpp(merged, ByteArray(0))
            return@withContext merged
        }

        val bytes = try {
            context.assets.open(dataset.binaryAssetPath).use { it.readBytes() }
        } catch (_: Throwable) {
            null
        } ?: return@withContext null

        val bundle = parseBinaryBytes(bytes, dataset)
        cachedCenterlineLatLon = bundle.centerlineLatLon
        cachedRibbon = bundle.ribbon
        cachedSummary = bundle.summary
        syncBundleToCpp(bundle, bytes)
        bundle
    }

    fun parseBinaryStream(input: InputStream): C58CorridorBundle {
        val bundle = parseBinaryBytes(input.readBytes(), dataset)
        cachedCenterlineLatLon = bundle.centerlineLatLon
        cachedRibbon = bundle.ribbon
        cachedSummary = bundle.summary
        return bundle
    }

    private fun syncBundleFootprintsOnlyToCpp(bundle: C58CorridorBundle) {
        if (!NativeEngineBridge.isLoaded()) return
        var totalRoadSegDoubles = 0
        for (road in bundle.roads) {
            if (road.nodes.size >= 2) totalRoadSegDoubles += (road.nodes.size - 1) * 5
        }
        val roadSegs = DoubleArray(totalRoadSegDoubles)
        var rIdx = 0
        for (road in bundle.roads) {
            val hw = max(road.widthM.toDouble() * 0.5, 1.5)
            for (i in 0 until road.nodes.size - 1) {
                val p0 = road.nodes[i]
                val p1 = road.nodes[i + 1]
                roadSegs[rIdx++] = p0.utmEast
                roadSegs[rIdx++] = p0.utmNorth
                roadSegs[rIdx++] = p1.utmEast
                roadSegs[rIdx++] = p1.utmNorth
                roadSegs[rIdx++] = hw
            }
        }
        var houseRectCount = 0
        for (h in bundle.houses) {
            if (h.polygon.size >= 3 && !(h.footprintAreaM2 > 18_000f && h.levels <= 1)) {
                houseRectCount++
            }
        }
        val houseRects = DoubleArray(houseRectCount * 4)
        var hIdx = 0
        for (h in bundle.houses) {
            if (h.polygon.size < 3 || (h.footprintAreaM2 > 18_000f && h.levels <= 1)) continue
            var minE = Double.MAX_VALUE
            var maxE = -Double.MAX_VALUE
            var minN = Double.MAX_VALUE
            var maxN = -Double.MAX_VALUE
            for (pt in h.polygon) {
                if (pt.utmEast < minE) minE = pt.utmEast
                if (pt.utmEast > maxE) maxE = pt.utmEast
                if (pt.utmNorth < minN) minN = pt.utmNorth
                if (pt.utmNorth > maxN) maxN = pt.utmNorth
            }
            houseRects[hIdx++] = minE
            houseRects[hIdx++] = minN
            houseRects[hIdx++] = maxE
            houseRects[hIdx++] = maxN
        }
        NativeEngineBridge.nativeSetC58Footprints(dataset.corridorId, roadSegs, houseRects)
        syncLakeLevelToCpp(bundle.metadata.lakeLevelAslM, bundle.waterPolygons)
    }

    private fun syncBundleToCpp(bundle: C58CorridorBundle, rawBytes: ByteArray) {
        if (!NativeEngineBridge.isLoaded()) return
        if (bundle.centerlineLatLon.size >= 2) {
            val packedCl = DoubleArray(bundle.centerlineLatLon.size * 2)
            for (i in bundle.centerlineLatLon.indices) {
                packedCl[i * 2] = bundle.centerlineLatLon[i].first
                packedCl[i * 2 + 1] = bundle.centerlineLatLon[i].second
            }
            NativeEngineBridge.nativeSetC58Centerline(dataset.corridorId, packedCl)
        }
        bundle.demGrid?.let { dem ->
            NativeEngineBridge.nativeSetC58DemGrid(dataset.corridorId, dem.uCols, dem.vRows, dem.elevationsM)
        }
        syncBundleFootprintsOnlyToCpp(bundle)
        if (rawBytes.isNotEmpty()) {
            NativeEngineBridge.nativeParseBuildingsFromBinary(rawBytes, true)
        }
    }

    fun exportGeoJson(bundle: C58CorridorBundle): JSONObject {
        val root = JSONObject()
        root.put("type", "FeatureCollection")

        val meta = JSONObject().apply {
            put("route_name", bundle.metadata.routeName)
            put("geometry_mode", "NON_BOX_CURVED_CORRIDOR_RIBBON")
            put("crs_wgs84", bundle.metadata.crsWgs84)
            put("crs_projected", bundle.metadata.crsProjected)
            put("half_width_left_m", bundle.metadata.halfWidthLeftM.toDouble())
            put("half_width_right_m", bundle.metadata.halfWidthRightM.toDouble())
            put("corridor_length_km", bundle.summary.totalLengthKm.toDouble())
            put("extracted_sectors", JSONArray(bundle.metadata.extractedSectors))
            put("road_count", bundle.roads.size)
            put("house_count", bundle.houses.size)
            put("poi_count", bundle.pois.size)
            put("waterway_count", bundle.waterways.size)
            put("binary_served", bundle.metadata.isBinaryServed)
        }
        root.put("metadata", meta)

        val features = JSONArray()

        // Feature 0: Corridor Centerline
        val clCoords = JSONArray()
        for ((lat, lon) in bundle.centerlineLatLon) {
            clCoords.put(JSONArray().put(lon).put(lat))
        }
        features.put(
            JSONObject().apply {
                put("type", "Feature")
                put(
                    "properties",
                    JSONObject().apply {
                        put("feature_class", "corridor_centerline")
                        put("name", bundle.metadata.routeName)
                        put("length_km", bundle.summary.totalLengthKm.toDouble())
                    }
                )
                put(
                    "geometry",
                    JSONObject().apply {
                        put("type", "LineString")
                        put("coordinates", clCoords)
                    }
                )
            }
        )

        // Feature 1: Non-box Corridor Swath Boundary Polygon
        val swathRing = JSONArray()
        if (bundle.ribbon.isNotEmpty()) {
            var firstPair: Pair<Double, Double>? = null
            for (v in bundle.ribbon) {
                val ll = utm37SToLatLon(v.leftE, v.leftN)
                if (firstPair == null) firstPair = ll
                swathRing.put(JSONArray().put(ll.second).put(ll.first))
            }
            for (i in bundle.ribbon.indices.reversed()) {
                val v = bundle.ribbon[i]
                val ll = utm37SToLatLon(v.rightE, v.rightN)
                swathRing.put(JSONArray().put(ll.second).put(ll.first))
            }
            if (firstPair != null) {
                swathRing.put(JSONArray().put(firstPair.second).put(firstPair.first))
            }
        }
        features.put(
            JSONObject().apply {
                put("type", "Feature")
                put(
                    "properties",
                    JSONObject().apply {
                        put("feature_class", "corridor_boundary")
                        put("name", "${bundle.metadata.routeName} Swath")
                        put("width_km", bundle.summary.fullWidthKm.toDouble())
                    }
                )
                put(
                    "geometry",
                    JSONObject().apply {
                        put("type", "Polygon")
                        put("coordinates", JSONArray().put(swathRing))
                    }
                )
            }
        )

        // Roads
        for (road in bundle.roads) {
            if (road.nodes.size < 2) continue
            val coords = JSONArray()
            for (n in road.nodes) {
                coords.put(JSONArray().put(n.lon).put(n.lat))
            }
            val props = JSONObject().apply {
                put("feature_class", "road")
                put("osm_id", road.osmId)
                put("name", road.name)
                put("ref", road.ref)
                put("highway", road.highwayType)
                put("surface", road.surface)
                put("lanes", road.lanes)
                put("width_m", road.widthM.toDouble())
                put("length_m", road.lengthM.toDouble())
                put("sector", road.sectorIndex)
                put("one_way", road.oneWay)
                put("is_bridge", road.isBridge)
                put("is_roundabout", road.isRoundabout)
            }
            features.put(
                JSONObject().apply {
                    put("type", "Feature")
                    put("properties", props)
                    put(
                        "geometry",
                        JSONObject().apply {
                            put("type", "LineString")
                            put("coordinates", coords)
                        }
                    )
                }
            )
        }

        // Houses / Buildings
        for (h in bundle.houses) {
            if (h.polygon.size < 3) continue
            val ring = JSONArray()
            for (pt in h.polygon) {
                ring.put(JSONArray().put(pt.lon).put(pt.lat))
            }
            val first = h.polygon.first()
            val last = h.polygon.last()
            if (abs(first.utmEast - last.utmEast) > 0.01 || abs(first.utmNorth - last.utmNorth) > 0.01) {
                ring.put(JSONArray().put(first.lon).put(first.lat))
            }
            val props = JSONObject().apply {
                put("feature_class", "house")
                put("osm_id", h.osmId)
                put("name", h.name)
                put("building_type", h.buildingType)
                put("amenity", h.amenity)
                put("levels", h.levels)
                put("height_m", h.heightM.toDouble())
                put("elev_m", h.elevM.toDouble())
                put("area_m2", h.footprintAreaM2.toDouble())
                put("sector", h.sectorIndex)
                put("chainage_km", h.centroid.chainageKm.toDouble())
                put("lateral_offset_m", h.centroid.lateralOffsetM.toDouble())
                put("shape_type", h.shapeType)
                put("roof_type", h.roofType)
                put("roof_material", h.roofMaterial)
                put("wall_type", h.wallType)
                put("window_type", h.windowType)
                put("parent_compound_id", h.parentCompoundId)
                put("parent_compound_name", h.parentCompoundName)
                put("has_fence", h.hasFence)
                put("fence_type", h.fenceType)
                put("has_gate", h.hasGate)
                put("gate_type", h.gateType)
                put("grid_1m_easting_col", h.centroid.cellCol1m)
                put("grid_1m_northing_row", h.centroid.cellRow1m)
            }
            features.put(
                JSONObject().apply {
                    put("type", "Feature")
                    put("properties", props)
                    put(
                        "geometry",
                        JSONObject().apply {
                            put("type", "Polygon")
                            put("coordinates", JSONArray().put(ring))
                        }
                    )
                }
            )
        }

        // POIs
        for (poi in bundle.pois) {
            val props = JSONObject().apply {
                put("feature_class", "poi")
                put("osm_id", poi.osmId)
                put("name", poi.name)
                put("category", poi.category)
                put("sector", poi.sectorIndex)
                put("elev_m", poi.elevM.toDouble())
            }
            features.put(
                JSONObject().apply {
                    put("type", "Feature")
                    put("properties", props)
                    put(
                        "geometry",
                        JSONObject().apply {
                            put("type", "Point")
                            put("coordinates", JSONArray().put(poi.coord.lon).put(poi.coord.lat))
                        }
                    )
                }
            )
        }

        // Waterways (Rivers & Streams)
        for (ww in bundle.waterways) {
            if (ww.nodes.size < 2) continue
            val coords = JSONArray()
            for (n in ww.nodes) {
                coords.put(JSONArray().put(n.lon).put(n.lat))
            }
            val props = JSONObject().apply {
                put("feature_class", "waterway")
                put("osm_id", ww.osmId)
                put("name", ww.name)
                put("waterway_type", ww.waterwayType)
                put("sector", ww.sectorIndex)
                put("width_m", ww.widthM.toDouble())
                put("length_m", ww.lengthM.toDouble())
                put("intermittent", ww.isIntermittent)
                put("tunnel", ww.isTunnel)
            }
            features.put(
                JSONObject().apply {
                    put("type", "Feature")
                    put("properties", props)
                    put(
                        "geometry",
                        JSONObject().apply {
                            put("type", "LineString")
                            put("coordinates", coords)
                        }
                    )
                }
            )
        }

        root.put("features", features)
        return root
    }

    data class A8SegmentEntry(
        val index: Int,
        val label: String,
        val title: String,
        val assetPath: String,
        val byteSize: Long,
        val startKm: Double,
        val endKm: Double,
        val lengthKm: Double,
        val sectorIds: List<Int> = emptyList(),
        val roadCount: Int = 0,
        val houseCount: Int = 0,
        val waterCount: Int = 0,
        val waterwayCount: Int = 0,
        val poiCount: Int = 0
    )

    data class A8CorridorManifest(
        val corridorName: String,
        val totalLengthKm: Double,
        val sections: List<C58SectorSpec>,
        val segments: List<A8SegmentEntry>
    )

    data class A8SegmentIndexEntry(
        val entry: A8SegmentEntry,
        val chainageOffsetM: Double,
        val endChainageOffsetM: Double,
        val minUtmE: Double,
        val maxUtmE: Double,
        val minUtmN: Double,
        val maxUtmN: Double,
        val centerUtmE: Double,
        val centerUtmN: Double
    )

    data class A8CorridorSkeleton(
        val manifest: A8CorridorManifest,
        val segments: List<A8SegmentIndexEntry>,
        val baseBundle: C58CorridorBundle,
        val totalManifestRoads: Int,
        val totalManifestHouses: Int,
        val totalManifestPois: Int,
        val totalManifestWaters: Int,
        val totalManifestWaterways: Int
    )

    data class A8WindowLoadResult(
        val bundle: C58CorridorBundle,
        val activeSegmentIndices: List<Int>
    )

    companion object {
        const val BINARY_ASSET_PATH = "terrain_grid/c58_corridor_3km.bin"
        const val LANGATA_BINARY_ASSET_PATH = "terrain_grid/langata_road_manifest.json"
        private const val HALF_WIDTH_M = 1500.0

        private const val WGS84_A = 6378137.0
        private const val WGS84_F = 1.0 / 298.257223563
        private const val WGS84_E2 = WGS84_F * (2.0 - WGS84_F)
        private const val WGS84_EP2 = WGS84_E2 / (1.0 - WGS84_E2)
        private const val UTM_K0 = 0.9996
        private val UTM_LON0_RAD = Math.toRadians(39.0)
        private val UTM_E1 = (1.0 - sqrt(1.0 - WGS84_E2)) / (1.0 + sqrt(1.0 - WGS84_E2))

        private val DEFAULT_ANCHORS = arrayOf(
            -1.9012 to 36.2870,
            -1.8620 to 36.3060,
            -1.7890 to 36.3420,
            -1.7180 to 36.3780,
            -1.6480 to 36.4125,
            -1.5785 to 36.4472,
            -1.5250 to 36.4950,
            -1.4820 to 36.5480,
            -1.4480 to 36.6050,
            -1.4295 to 36.6820,
            -1.4110 to 36.7160,
            -1.3945 to 36.7438,
            -1.3640 to 36.7565,
            -1.3340 to 36.7660
        )

        private val DEFAULT_LANGATA_ANCHORS = arrayOf(
            -1.32273 to 36.70758,
            -1.33020 to 36.73250,
            -1.33590 to 36.76410,
            -1.33420 to 36.77450,
            -1.33090 to 36.78380,
            -1.32640 to 36.79450,
            -1.32040 to 36.80580,
            -1.31450 to 36.81480,
            -1.30920 to 36.82120,
            -1.30483 to 36.82625
        )

        private val DEFAULT_A8_ANCHORS = arrayOf(
            -4.0585 to 39.6726,
            -3.9970 to 39.5600,
            -3.8610 to 39.4740,
            -3.6630 to 39.0600,
            -3.3960 to 38.5560,
            -2.6890 to 38.1670,
            -2.4160 to 37.9670,
            -2.0780 to 37.4690,
            -1.4720 to 36.9930,
            -1.3450 to 36.8980,
            -1.2880 to 36.8200,
            -1.2460 to 36.7350,
            -1.1130 to 36.6470,
            -0.7160 to 36.4320,
            -0.4950 to 36.3180,
            -0.2830 to 36.0710,
            0.0560 to 35.6750,
            0.5140 to 35.2690,
            0.6140 to 34.7720,
            0.5690 to 34.5580,
            0.6360 to 34.2706
        )

        private val SECTOR_TITLES = arrayOf(
            "Magadi Town -> Magadi North",
            "Magadi North -> Ol Keju Nero",
            "Ol Keju Nero -> Kwenia Base",
            "Kwenia Volcanic Step",
            "Olorgesailie Basin",
            "Tinga Trading Center",
            "Kamukuru Rift Climb",
            "Corner Baridi Pass",
            "Kiserian -> Nkoroi",
            "Ongata Rongai -> Bomas"
        )

        private val LANGATA_SECTOR_TITLES = arrayOf(
            "Karen Roundabout -> Miotoni",
            "Mukoma -> Tangaza",
            "Galleria -> Bomas of Kenya",
            "KWS Gate -> Hardy Estate",
            "Uhuru Gardens -> S. Bypass",
            "Carnivore -> Nairobi Dam",
            "Wilson Airport -> Aerodrome",
            "T-Mall -> Mai Mahiu Rd",
            "Madaraka -> Strathmore",
            "Nyayo -> Lusaka Roundabout"
        )

        private val A8_SECTION_TITLES = arrayOf(
            "Mombasa Island -> Miritini & Mariakani",
            "Mariakani -> Samburu & Mackinnon Rd",
            "Voi -> Tsavo River Corridor",
            "Mtito Andei -> Kibwezi",
            "Emali -> Athi River & Mlolongo",
            "JKIA -> Nairobi Expressway (A8/E)",
            "Waiyaki Way -> Limuru Escarpment",
            "Naivasha -> Gilgil & Nakuru",
            "Timboroa -> Eldoret Bypass (A8 North)",
            "Webuye -> Bungoma & Malaba Border"
        )

        private fun catmullRom(p0: Double, p1: Double, p2: Double, p3: Double, t: Double): Double {
            val t2 = t * t
            val t3 = t2 * t
            return 0.5 * (
                (2.0 * p1) +
                    (-p0 + p2) * t +
                    (2.0 * p0 - 5.0 * p1 + 4.0 * p2 - p3) * t2 +
                    (-p0 + 3.0 * p1 - 3.0 * p2 + p3) * t3
                )
        }

        fun defaultCenterlineLatLon(dataset: CorridorDatasetId = CorridorDatasetId.C58_MAGADI): List<Pair<Double, Double>> {
            val anchors = when (dataset) {
                CorridorDatasetId.LANGATA_NAIROBI -> DEFAULT_LANGATA_ANCHORS
                CorridorDatasetId.A8_MOMBASA_MALABA -> DEFAULT_A8_ANCHORS
                CorridorDatasetId.C58_MAGADI -> DEFAULT_ANCHORS
            }
            val n = anchors.size
            val out = ArrayList<Pair<Double, Double>>((n - 1) * 5 + 1)
            for (i in 0 until n - 1) {
                val p0 = anchors[max(0, i - 1)]
                val p1 = anchors[i]
                val p2 = anchors[i + 1]
                val p3 = anchors[min(n - 1, i + 2)]
                for (s in 0 until 5) {
                    val t = s / 5.0
                    val lat = catmullRom(p0.first, p1.first, p2.first, p3.first, t)
                    val lon = catmullRom(p0.second, p1.second, p2.second, p3.second, t)
                    out.add(lat to lon)
                }
            }
            out.add(anchors.last())
            return out
        }

        fun latLonToUtm37S(lat: Double, lon: Double): Pair<Double, Double> {
            val phi = Math.toRadians(lat)
            val lam = Math.toRadians(lon)
            val sinP = sin(phi)
            val cosP = cos(phi)
            val tanP = tan(phi)
            val nVal = WGS84_A / sqrt(1.0 - WGS84_E2 * sinP * sinP)
            val tVal = tanP * tanP
            val cVal = WGS84_EP2 * cosP * cosP
            val aVal = cosP * (lam - UTM_LON0_RAD)

            val e2 = WGS84_E2
            val e4 = e2 * e2
            val e6 = e4 * e2
            val mVal = WGS84_A * (
                (1.0 - e2 / 4.0 - 3.0 * e4 / 64.0 - 5.0 * e6 / 256.0) * phi -
                    (3.0 * e2 / 8.0 + 3.0 * e4 / 32.0 + 45.0 * e6 / 1024.0) * sin(2.0 * phi) +
                    (15.0 * e4 / 256.0 + 45.0 * e6 / 1024.0) * sin(4.0 * phi) -
                    (35.0 * e6 / 3072.0) * sin(6.0 * phi)
                )
            val a2 = aVal * aVal
            val a3 = a2 * aVal
            val a4 = a2 * a2
            val a5 = a4 * aVal
            val a6 = a4 * a2

            val easting = 500000.0 + UTM_K0 * nVal * (
                aVal +
                    (1.0 - tVal + cVal) * a3 / 6.0 +
                    (5.0 - 18.0 * tVal + tVal * tVal + 72.0 * cVal - 58.0 * WGS84_EP2) * a5 / 120.0
                )
            val northingRaw = UTM_K0 * (
                mVal + nVal * tanP * (
                    a2 / 2.0 +
                        (5.0 - tVal + 9.0 * cVal + 4.0 * cVal * cVal) * a4 / 24.0 +
                        (61.0 - 58.0 * tVal + tVal * tVal + 600.0 * cVal - 330.0 * WGS84_EP2) * a6 / 720.0
                    )
                )
            val northing = 10000000.0 + northingRaw
            return easting to northing
        }

        fun utm37SToLatLon(easting: Double, northing: Double): Pair<Double, Double> {
            val e2 = WGS84_E2
            val e4 = e2 * e2
            val e6 = e4 * e2
            val x = easting - 500000.0
            val y = northing - 10000000.0
            val mVal = y / UTM_K0
            val mu = mVal / (WGS84_A * (1.0 - e2 / 4.0 - 3.0 * e4 / 64.0 - 5.0 * e6 / 256.0))
            val e12 = UTM_E1 * UTM_E1
            val e13 = e12 * UTM_E1
            val e14 = e12 * e12

            val phi1 = mu +
                (3.0 * UTM_E1 / 2.0 - 27.0 * e13 / 32.0) * sin(2.0 * mu) +
                (21.0 * e12 / 16.0 - 55.0 * e14 / 32.0) * sin(4.0 * mu) +
                (151.0 * e13 / 96.0) * sin(6.0 * mu) +
                (1097.0 * e14 / 512.0) * sin(8.0 * mu)

            val sinP1 = sin(phi1)
            val cosP1 = cos(phi1)
            val tanP1 = tan(phi1)
            val n1 = WGS84_A / sqrt(1.0 - e2 * sinP1 * sinP1)
            val t1 = tanP1 * tanP1
            val c1 = WGS84_EP2 * cosP1 * cosP1
            val denomR = 1.0 - e2 * sinP1 * sinP1
            val r1 = WGS84_A * (1.0 - e2) / (denomR * sqrt(denomR))
            val d = x / (n1 * UTM_K0)
            val d2 = d * d
            val d3 = d2 * d
            val d4 = d2 * d2
            val d5 = d4 * d
            val d6 = d4 * d2

            val latRad = phi1 - (n1 * tanP1 / r1) * (
                d2 / 2.0 -
                    (5.0 + 3.0 * t1 + 10.0 * c1 - 4.0 * c1 * c1 - 9.0 * WGS84_EP2) * d4 / 24.0 +
                    (61.0 + 90.0 * t1 + 298.0 * c1 + 45.0 * t1 * t1 - 252.0 * WGS84_EP2 - 3.0 * c1 * c1) * d6 / 720.0
                )
            val lonRad = UTM_LON0_RAD + (
                d -
                    (1.0 + 2.0 * t1 + c1) * d3 / 6.0 +
                    (5.0 - 2.0 * c1 + 28.0 * t1 - 3.0 * c1 * c1 + 8.0 * WGS84_EP2 + 24.0 * t1 * t1) * d5 / 120.0
                ) / cosP1

            return Math.toDegrees(latRad) to Math.toDegrees(lonRad)
        }

        fun buildRibbonFromCenterline(centerline: List<Pair<Double, Double>>): List<C58RibbonVertex> {
            if (centerline.isEmpty()) return emptyList()
            val utmPts = centerline.map { (lat, lon) -> latLonToUtm37S(lat, lon) }
            val out = ArrayList<C58RibbonVertex>(utmPts.size)
            var cumS = 0.0
            for (i in utmPts.indices) {
                if (i > 0) {
                    cumS += hypot(utmPts[i].first - utmPts[i - 1].first, utmPts[i].second - utmPts[i - 1].second)
                }
                val prev = utmPts[max(0, i - 1)]
                val next = utmPts[min(utmPts.lastIndex, i + 1)]
                var te = next.first - prev.first
                var tn = next.second - prev.second
                val tLen = hypot(te, tn).coerceAtLeast(1e-6)
                te /= tLen
                tn /= tLen
                val rE = tn
                val rN = -te
                val (ce, cn) = utmPts[i]
                out.add(
                    C58RibbonVertex(
                        centerE = ce,
                        centerN = cn,
                        leftE = ce - rE * HALF_WIDTH_M,
                        leftN = cn - rN * HALF_WIDTH_M,
                        rightE = ce + rE * HALF_WIDTH_M,
                        rightN = cn + rN * HALF_WIDTH_M,
                        chainageM = cumS
                    )
                )
            }
            return out
        }

        fun computeSummary(
            centerline: List<Pair<Double, Double>>,
            ribbon: List<C58RibbonVertex>
        ): C58CorridorSummary {
            if (ribbon.isEmpty() || centerline.isEmpty()) return C58CorridorSummary()
            var minE = Double.MAX_VALUE
            var maxE = -Double.MAX_VALUE
            var minN = Double.MAX_VALUE
            var maxN = -Double.MAX_VALUE
            for (v in ribbon) {
                minE = min(minE, min(v.centerE, min(v.leftE, v.rightE)))
                maxE = max(maxE, max(v.centerE, max(v.leftE, v.rightE)))
                minN = min(minN, min(v.centerN, min(v.leftN, v.rightN)))
                maxN = max(maxN, max(v.centerN, max(v.leftN, v.rightN)))
            }
            val minLatRaw = centerline.minOf { it.first }
            val maxLatRaw = centerline.maxOf { it.first }
            val minLonRaw = centerline.minOf { it.second }
            val maxLonRaw = centerline.maxOf { it.second }
            val midLat = centerline[centerline.size / 2].first
            val padLat = (HALF_WIDTH_M + 100.0) / 110574.0
            val padLon = (HALF_WIDTH_M + 100.0) / (111320.0 * cos(Math.toRadians(midLat)))
            return C58CorridorSummary(
                totalLengthM = ribbon.last().chainageM,
                halfWidthM = HALF_WIDTH_M.toFloat(),
                centerlinePoints = centerline.size,
                minUtmEast = minE,
                maxUtmEast = maxE,
                minUtmNorth = minN,
                maxUtmNorth = maxN,
                minLat = minLatRaw - padLat,
                maxLat = maxLatRaw + padLat,
                minLon = minLonRaw - padLon,
                maxLon = maxLonRaw + padLon
            )
        }

        private fun projectUtm(
            utmE: Double,
            utmN: Double,
            ribbon: List<C58RibbonVertex>,
            summary: C58CorridorSummary
        ): Triple<Double, Float, Boolean> {
            val n = ribbon.size
            if (n < 2) return Triple(0.0, 9999f, false)
            if (utmE < summary.minUtmEast - 500.0 || utmE > summary.maxUtmEast + 500.0 ||
                utmN < summary.minUtmNorth - 500.0 || utmN > summary.maxUtmNorth + 500.0
            ) {
                return Triple(0.0, 9999f, false)
            }
            var bestDistSq = Double.MAX_VALUE
            var bestChainage = 0.0
            var bestSignedOffset = 0.0
            var bestAtInterior = false

            for (i in 0 until n - 1) {
                val a = ribbon[i]
                val b = ribbon[i + 1]
                val dx = b.centerE - a.centerE
                val dy = b.centerN - a.centerN
                val segLenSq = dx * dx + dy * dy
                val segLen = sqrt(segLenSq)
                if (segLen < 1e-6) continue

                val tRaw = ((utmE - a.centerE) * dx + (utmN - a.centerN) * dy) / segLenSq
                val tClamped = tRaw.coerceIn(0.0, 1.0)
                val errE = utmE - (a.centerE + tClamped * dx)
                val errN = utmN - (a.centerN + tClamped * dy)
                val distSq = errE * errE + errN * errN
                if (distSq < bestDistSq) {
                    bestDistSq = distSq
                    bestChainage = a.chainageM + tClamped * segLen
                    val rE = dy / segLen
                    val rN = -dx / segLen
                    val mag = sqrt(distSq)
                    val sign = if (errE * rE + errN * rN >= 0.0) 1.0 else -1.0
                    bestSignedOffset = sign * mag
                    val clippedBefore = (i == 0 && tRaw < -HALF_WIDTH_M / segLen)
                    val clippedAfter = (i == n - 2 && tRaw > 1.0 + HALF_WIDTH_M / segLen)
                    bestAtInterior = !(clippedBefore || clippedAfter)
                }
            }
            val inside = bestAtInterior && abs(bestSignedOffset) <= HALF_WIDTH_M + 0.5
            return Triple(bestChainage, bestSignedOffset.toFloat(), inside)
        }

        private fun baselineProfileElev(
            chainageM: Double,
            offsetM: Float,
            dataset: CorridorDatasetId = CorridorDatasetId.C58_MAGADI
        ): Float {
            if (dataset == CorridorDatasetId.LANGATA_NAIROBI) {
                val km = (chainageM / 1000.0).coerceIn(0.0, 18.0)
                val roadElev = 1835.0 - km * 10.2
                val offFactor = (offsetM / 1500.0) * -22.0
                return (roadElev + offFactor).toFloat()
            }
            if (dataset == CorridorDatasetId.A8_MOMBASA_MALABA) {
                val km = (chainageM / 1000.0).coerceIn(0.0, 960.0)
                val roadElev = when {
                    km < 55.0 -> 8.0 + (km / 55.0) * 195.0
                    km < 165.0 -> 203.0 + ((km - 55.0) / 110.0) * 395.0
                    km < 340.0 -> 598.0 + ((km - 165.0) / 175.0) * 320.0
                    km < 475.0 -> 918.0 + ((km - 340.0) / 135.0) * 740.0
                    km < 535.0 -> 1658.0 + ((km - 475.0) / 60.0) * 620.0
                    km < 660.0 -> 2278.0 - ((km - 535.0) / 125.0) * 510.0
                    km < 755.0 -> 1768.0 + ((km - 660.0) / 95.0) * 950.0
                    km < 810.0 -> 2718.0 - ((km - 755.0) / 55.0) * 630.0
                    else -> 2088.0 - ((km - 810.0) / 150.0) * 920.0
                }
                return (roadElev + (abs(offsetM) / 1500.0) * 12.0).toFloat()
            }
            val km = (chainageM / 1000.0).coerceIn(0.0, 105.0)
            val roadElev = when {
                km < 22.0 -> 602.0 + km * 6.5
                km < 42.0 -> 745.0 + ((km - 22.0) / 20.0) * 235.0
                km < 68.0 -> {
                    val t = (km - 42.0) / 26.0
                    val smoothT = t * t * (3.0 - 2.0 * t)
                    980.0 + smoothT * 800.0
                }
                km < 88.0 -> {
                    val t = (km - 68.0) / 20.0
                    1780.0 - sin(t * PI) * 115.0 - t * 60.0
                }
                else -> {
                    val t = ((km - 88.0) / 14.0).coerceIn(0.0, 1.0)
                    1720.0 + t * 48.0
                }
            }
            val offFactor = (abs(offsetM) / 1500.0).coerceIn(0.0, 1.0)
            return (roadElev + offFactor * 14.0).toFloat()
        }

        fun buildSectorSpecsFromLength(
            totalLengthM: Double,
            dataset: CorridorDatasetId = CorridorDatasetId.C58_MAGADI
        ): List<C58SectorSpec> {
            val safeTotal = totalLengthM.coerceAtLeast(10_000.0)
            val titles = when (dataset) {
                CorridorDatasetId.LANGATA_NAIROBI -> LANGATA_SECTOR_TITLES
                CorridorDatasetId.A8_MOMBASA_MALABA -> A8_SECTION_TITLES
                CorridorDatasetId.C58_MAGADI -> SECTOR_TITLES
            }
            return List(10) { i ->
                val startM = (i * safeTotal) / 10.0
                val endM = ((i + 1) * safeTotal) / 10.0
                val sKm = (startM / 1000.0).roundToInt()
                val eKm = (endM / 1000.0).roundToInt()
                val shortLbl = if (dataset == CorridorDatasetId.A8_MOMBASA_MALABA && i == 5) {
                    "S6 A8/E ($sKm-${eKm}km)"
                } else if (dataset == CorridorDatasetId.A8_MOMBASA_MALABA && i == 8) {
                    "S9 A8N ($sKm-${eKm}km)"
                } else {
                    "S${i + 1} ($sKm-${eKm}km)"
                }
                C58SectorSpec(
                    index = i + 1,
                    shortLabel = shortLbl,
                    title = titles.getOrElse(i) { "Sector ${i + 1}" },
                    startChainageM = startM,
                    endChainageM = endM
                )
            }
        }

        private fun readString(buf: ByteBuffer): String {
            val len = buf.short.toInt() and 0xFFFF
            if (len == 0) return ""
            val bytes = ByteArray(len)
            buf.get(bytes)
            return String(bytes, Charsets.UTF_8)
        }

        private fun skipString(buf: ByteBuffer) {
            val len = buf.short.toInt() and 0xFFFF
            if (len > 0) buf.position(buf.position() + len)
        }

        private fun readPooledString(buf: ByteBuffer, pool: HashMap<String, String>): String {
            val s = readString(buf)
            if (s.isEmpty() || s.length > 48) return s
            return pool.getOrPut(s) { s }
        }

        fun parseBinaryBytes(
            bytes: ByteArray,
            dataset: CorridorDatasetId = CorridorDatasetId.C58_MAGADI,
            chainageOffsetM: Double = 0.0
        ): C58CorridorBundle {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4)
            buf.get(magic)
            require(magic.contentEquals("C58B".toByteArray(Charsets.US_ASCII))) {
                "Invalid C58B binary header: ${String(magic, Charsets.US_ASCII)}"
            }

            val version = buf.short.toInt() and 0xFFFF
            val liveClFlag = buf.short.toInt() and 0xFFFF
            val refE = buf.double
            val refN = buf.double

            val routeName = readString(buf)
            val extractedAtIso = readString(buf)
            val osmSourceUrl = readString(buf)
            val demSourceUrl = readString(buf)

            val demResolutionM = buf.float
            val lakeLevelAslM = buf.float
            val elevMinM = buf.float
            val elevMaxM = buf.float
            val elevMeanM = buf.float

            val secCount = buf.get().toInt() and 0xFF
            val extractedSectors = List(secCount) { buf.get().toInt() and 0xFF }

            val clCount = buf.int
            val centerline = List(clCount) { buf.double to buf.double }
            val ribbon = buildRibbonFromCenterline(centerline)
            val summary = computeSummary(centerline, ribbon)
            val effectiveDataset = when {
                routeName.contains("A8", ignoreCase = true) ||
                    routeName.contains("Expressway", ignoreCase = true) ||
                    (routeName.contains("Mombasa", ignoreCase = true) && routeName.contains("Malaba", ignoreCase = true)) ->
                    CorridorDatasetId.A8_MOMBASA_MALABA
                routeName.contains("Lang", ignoreCase = true) ->
                    CorridorDatasetId.LANGATA_NAIROBI
                else -> dataset
            }
            val fallbackSectors = buildSectorSpecsFromLength(summary.totalLengthM, effectiveDataset)

            val demSrcName = readString(buf)
            val uCols = buf.int
            val vRows = buf.int
            val demGridRes = buf.float
            val dMin = buf.float
            val dMax = buf.float
            val dMean = buf.float
            val demElevs = FloatArray(uCols * vRows)
            for (i in demElevs.indices) {
                demElevs[i] = buf.float
            }
            val demGrid = C58DemGrid(
                source = demSrcName,
                nativeResolutionM = demGridRes,
                uCols = uCols,
                vRows = vRows,
                elevationsM = demElevs,
                minElevM = dMin,
                maxElevM = dMax,
                meanElevM = dMean
            )

            val strPool = HashMap<String, String>(128)

            fun readPt4(addChainageOffset: Boolean = false): C58Coord {
                val dE = buf.float
                val dN = buf.float
                val ch = buf.float
                val off = buf.float
                val ue = refE + dE.toDouble()
                val un = refN + dN.toDouble()
                val (lat, lon) = utm37SToLatLon(ue, un)
                return C58Coord(
                    lat = lat,
                    lon = lon,
                    utmEast = ue,
                    utmNorth = un,
                    chainageM = if (addChainageOffset) ch.toDouble() + chainageOffsetM else ch.toDouble(),
                    lateralOffsetM = off,
                    insideCorridor = abs(off) <= 1505.0f
                )
            }

            // Roads
            val roadCount = buf.int
            val roads = ArrayList<C58ExtractedRoad>(roadCount)
            var totalRoadLengthM = 0.0
            for (i in 0 until roadCount) {
                val wid = buf.long
                val rawRname = readString(buf)
                val ref = readPooledString(buf, strPool)
                val htype = readPooledString(buf, strPool)
                val surface = readPooledString(buf, strPool)
                val rname = if (ref.isBlank() && (rawRname.startsWith("C58 ") || rawRname.startsWith("Langata Road ")) && rawRname.contains('#')) {
                    "Unnamed road #" + rawRname.substringAfter('#')
                } else {
                    rawRname
                }
                val lanes = buf.get().toInt() and 0xFF
                val rflags = buf.get().toInt() and 0xFF
                val secIdx = buf.get().toInt() and 0xFF
                val widthR = buf.float
                val lengthM = buf.float
                val midCoord = readPt4(addChainageOffset = true)
                val ptCount = buf.short.toInt() and 0xFFFF
                val nodes = if (ptCount == 0) emptyList() else List(ptCount) { readPt4() }
                totalRoadLengthM += lengthM
                roads.add(
                    C58ExtractedRoad(
                        osmId = wid,
                        name = rname,
                        highwayType = htype,
                        surface = surface,
                        lanes = lanes,
                        widthM = widthR,
                        lengthM = lengthM,
                        sectorIndex = secIdx,
                        midCoord = midCoord,
                        nodes = nodes,
                        ref = ref,
                        oneWay = (rflags and 1) != 0,
                        isBridge = (rflags and 2) != 0,
                        isRoundabout = (rflags and 4) != 0
                    )
                )
            }

            // Houses / Buildings
            val houseCount = buf.int
            val houses = ArrayList<C58ExtractedHouse>(houseCount)
            var leftCount = 0
            var rightCount = 0
            var totalHouseArea = 0.0
            for (i in 0 until houseCount) {
                val hid = buf.long
                val hname = readString(buf)
                val btype = readPooledString(buf, strPool)
                val amenity = readPooledString(buf, strPool)
                val levels = (buf.get().toInt() and 0xFF).coerceAtLeast(1)
                val secIdx = buf.get().toInt() and 0xFF
                val heightM = buf.float
                val elevM = buf.float
                val areaM2 = buf.float
                val perimM = buf.float
                @Suppress("UNUSED_VARIABLE")
                val latOffHdr = buf.float
                val centroid = readPt4(addChainageOffset = true)
                val ptCount = buf.short.toInt() and 0xFFFF
                val poly = if (ptCount == 0) emptyList() else List(ptCount) { readPt4() }

                var floorH = if (levels > 0) heightM / levels else heightM
                var shapeType = "RECTANGULAR"
                var roofType = "GABLED"
                var roofPitchDeg = 20f
                var roofMat = "CORRUGATED_IRON_MABATI"
                var wallType = "CONCRETE_BLOCK_PLASTER"
                var windowType = "SLIDING_ALUMINUM"
                var wwr = 0.20f
                var parentId = 0L
                var parentName = ""
                var hasFence = false
                var fenceType = "NONE"
                var fenceHeightM = 0f
                var fencePoly: List<C58Coord> = emptyList()
                var hasGate = false
                var gateType = "NONE"
                var gateWidthM = 0f
                var gateAngleRad = 0f
                var gateCoord: C58Coord? = null

                if (version >= 2) {
                    val shapeId = buf.get().toInt() and 0xFF
                    val roofId = buf.get().toInt() and 0xFF
                    val roofMatId = buf.get().toInt() and 0xFF
                    val wallId = buf.get().toInt() and 0xFF
                    val winId = buf.get().toInt() and 0xFF
                    val pflags = buf.get().toInt() and 0xFF
                    val fenceId = buf.get().toInt() and 0xFF
                    val gateId = buf.get().toInt() and 0xFF

                    floorH = buf.float
                    roofPitchDeg = buf.float
                    wwr = buf.float
                    parentId = buf.long
                    parentName = readPooledString(buf, strPool)
                    fenceHeightM = buf.float
                    val fencePtCount = buf.short.toInt() and 0xFFFF
                    val fPts = if (fencePtCount == 0) emptyList() else List(fencePtCount) { readPt4() }
                    gateWidthM = buf.float
                    gateAngleRad = buf.float
                    val gx = buf.float
                    val gy = buf.float
                    val gCh = buf.float
                    val gOff = buf.float

                    shapeType = BuildingV2Catalog.shapeAt(shapeId)
                    roofType = BuildingV2Catalog.roofAt(roofId)
                    roofMat = BuildingV2Catalog.roofMatAt(roofMatId)
                    wallType = BuildingV2Catalog.wallAt(wallId)
                    windowType = BuildingV2Catalog.windowAt(winId)
                    hasFence = (pflags and 1) != 0
                    hasGate = (pflags and 2) != 0
                    fenceType = if (hasFence) BuildingV2Catalog.fenceAt(fenceId) else "NONE"
                    gateType = if (hasGate) BuildingV2Catalog.gateAt(gateId) else "NONE"
                    fencePoly = fPts
                    gateCoord = if (hasGate) {
                        val gue = refE + gx.toDouble()
                        val gun = refN + gy.toDouble()
                        val (glat, glon) = utm37SToLatLon(gue, gun)
                        C58Coord(
                            lat = glat,
                            lon = glon,
                            utmEast = gue,
                            utmNorth = gun,
                            chainageM = gCh.toDouble() + chainageOffsetM,
                            lateralOffsetM = gOff,
                            insideCorridor = abs(gOff) <= 1505.0f
                        )
                    } else {
                        null
                    }
                }

                if (centroid.lateralOffsetM < 0f) leftCount++ else rightCount++
                totalHouseArea += areaM2
                houses.add(
                    C58ExtractedHouse(
                        osmId = hid,
                        name = hname,
                        buildingType = btype,
                        amenity = amenity,
                        levels = levels,
                        heightM = heightM,
                        centroid = centroid,
                        elevM = elevM,
                        footprintAreaM2 = areaM2,
                        perimeterM = perimM,
                        sectorIndex = secIdx,
                        polygon = poly,
                        floorHeightM = floorH,
                        shapeType = shapeType,
                        roofType = roofType,
                        roofPitchDeg = roofPitchDeg,
                        roofMaterial = roofMat,
                        wallType = wallType,
                        windowType = windowType,
                        windowToWallRatio = wwr,
                        parentCompoundId = parentId,
                        parentCompoundName = parentName,
                        hasFence = hasFence,
                        fenceType = fenceType,
                        fenceHeightM = fenceHeightM,
                        fencePolygon = fencePoly,
                        hasGate = hasGate,
                        gateType = gateType,
                        gateWidthM = gateWidthM,
                        gateAngleRad = gateAngleRad,
                        gateCoord = gateCoord
                    )
                )
            }

            // Waters
            val waterCount = buf.int
            val waters = ArrayList<C58WaterPolygon>(waterCount)
            for (i in 0 until waterCount) {
                val wid = buf.long
                val wname = readString(buf)
                val wtype = readPooledString(buf, strPool)
                val meanElev = buf.float
                val ptCount = buf.short.toInt() and 0xFFFF
                val pts = if (ptCount == 0) emptyList() else List(ptCount) { readPt4() }
                waters.add(
                    C58WaterPolygon(
                        osmId = wid,
                        name = wname,
                        waterType = wtype,
                        polygon = pts,
                        meanElevM = meanElev
                    )
                )
            }

            // POIs
            val poiCount = buf.int
            val pois = ArrayList<C58ExtractedPoi>(poiCount)
            for (i in 0 until poiCount) {
                val nid = buf.long
                val pname = readString(buf)
                val cat = readPooledString(buf, strPool)
                val secIdx = buf.get().toInt() and 0xFF
                val elevM = buf.float
                val coord = readPt4(addChainageOffset = true)
                pois.add(
                    C58ExtractedPoi(
                        osmId = nid,
                        name = pname,
                        category = cat,
                        coord = coord,
                        elevM = elevM,
                        sectorIndex = secIdx
                    )
                )
            }

            // Waterways (Rivers & Streams, binary v3)
            val waterways = if (version >= 3 && buf.remaining() >= 4) {
                val wwCount = buf.int
                val list = ArrayList<C58ExtractedWaterway>(wwCount)
                for (i in 0 until wwCount) {
                    val wid = buf.long
                    val wname = readString(buf)
                    val wtype = readPooledString(buf, strPool)
                    val wflags = buf.get().toInt() and 0xFF
                    val secIdx = buf.get().toInt() and 0xFF
                    val wwidth = buf.float
                    val wlen = buf.float
                    val midCoord = readPt4(addChainageOffset = true)
                    val ptCount = buf.short.toInt() and 0xFFFF
                    val wnodes = if (ptCount == 0) emptyList() else List(ptCount) { readPt4() }
                    list.add(
                        C58ExtractedWaterway(
                            osmId = wid,
                            name = wname,
                            waterwayType = wtype,
                            widthM = wwidth,
                            lengthM = wlen,
                            sectorIndex = secIdx,
                            isIntermittent = (wflags and 1) != 0,
                            isTunnel = (wflags and 2) != 0,
                            midCoord = midCoord,
                            nodes = wnodes
                        )
                    )
                }
                list
            } else {
                emptyList()
            }

            // Named Route Sections table (binary v4, e.g. Route A8 Nairobi Expressway A8/E & Eldoret Bypass)
            val v4Sectors = if (version >= 4 && buf.remaining() >= 4) {
                val secSpecCount = buf.int
                val list = ArrayList<C58SectorSpec>(secSpecCount)
                for (i in 0 until secSpecCount) {
                    val sIdx = buf.short.toInt() and 0xFFFF
                    val shortLbl = readString(buf)
                    val title = readString(buf)
                    val roadClass = readString(buf)
                    val startCh = buf.double
                    val endCh = buf.double
                    list.add(
                        C58SectorSpec(
                            index = sIdx,
                            shortLabel = shortLbl,
                            title = title,
                            startChainageM = startCh,
                            endChainageM = endCh,
                            roadClass = roadClass
                        )
                    )
                }
                list
            } else {
                emptyList()
            }

            val metadata = C58CorridorMetadata(
                routeName = routeName,
                isLiveOsmCenterline = liveClFlag != 0,
                extractedSectors = extractedSectors,
                extractedAtIso = extractedAtIso,
                osmSourceUrl = osmSourceUrl,
                demSourceUrl = demSourceUrl,
                demResolutionM = demResolutionM,
                lakeLevelAslM = lakeLevelAslM,
                roadCount = roads.size,
                totalRoadLengthKm = (totalRoadLengthM / 1000.0).toFloat(),
                houseCount = houses.size,
                leftSideHouseCount = leftCount,
                rightSideHouseCount = rightCount,
                totalHouseAreaM2 = totalHouseArea.toFloat(),
                waterCount = waters.size,
                waterwayCount = waterways.size,
                poiCount = pois.size,
                elevMinM = elevMinM,
                elevMaxM = elevMaxM,
                elevMeanM = elevMeanM,
                isBinaryServed = true
            )

            return C58CorridorBundle(
                summary = summary,
                metadata = metadata,
                centerlineLatLon = centerline,
                ribbon = ribbon,
                sectors = v4Sectors.ifEmpty { fallbackSectors },
                demGrid = demGrid,
                roads = roads,
                houses = houses,
                pois = pois,
                waterPolygons = waters,
                waterways = waterways
            )
        }

        private val OVERVIEW_HIGHWAY_TYPES = setOf(
            "motorway", "motorway_link",
            "trunk", "trunk_link",
            "primary", "primary_link",
            "secondary", "secondary_link"
        )

        private val OVERVIEW_POI_CATEGORIES = setOf(
            "city", "town", "suburb", "village", "hamlet", "quarter"
        )

        fun parseBinaryOverviewSegment(
            bytes: ByteArray,
            dataset: CorridorDatasetId = CorridorDatasetId.A8_MOMBASA_MALABA,
            chainageOffsetM: Double = 0.0
        ): C58CorridorBundle {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4)
            buf.get(magic)
            require(magic.contentEquals("C58B".toByteArray(Charsets.US_ASCII))) {
                "Invalid C58B binary header: ${String(magic, Charsets.US_ASCII)}"
            }

            val version = buf.short.toInt() and 0xFFFF
            val liveClFlag = buf.short.toInt() and 0xFFFF
            val refE = buf.double
            val refN = buf.double

            val routeName = readString(buf)
            val extractedAtIso = readString(buf)
            val osmSourceUrl = readString(buf)
            val demSourceUrl = readString(buf)

            val demResolutionM = buf.float
            val lakeLevelAslM = buf.float
            val elevMinM = buf.float
            val elevMaxM = buf.float
            val elevMeanM = buf.float

            val secCount = buf.get().toInt() and 0xFF
            val extractedSectors = List(secCount) { buf.get().toInt() and 0xFF }

            val clCount = buf.int
            val centerline = List(clCount) { buf.double to buf.double }
            val ribbon = buildRibbonFromCenterline(centerline)
            val summary = computeSummary(centerline, ribbon)
            val fallbackSectors = buildSectorSpecsFromLength(summary.totalLengthM, dataset)

            val demSrcName = readString(buf)
            val uCols = buf.int
            val vRows = buf.int
            val demGridRes = buf.float
            val dMin = buf.float
            val dMax = buf.float
            val dMean = buf.float
            val demElevs = FloatArray(uCols * vRows)
            for (i in demElevs.indices) demElevs[i] = buf.float
            val demGrid = C58DemGrid(
                source = demSrcName,
                nativeResolutionM = demGridRes,
                uCols = uCols,
                vRows = vRows,
                elevationsM = demElevs,
                minElevM = dMin,
                maxElevM = dMax,
                meanElevM = dMean
            )

            val strPool = HashMap<String, String>(64)

            fun readPt4(addChainageOffset: Boolean = false): C58Coord {
                val dE = buf.float
                val dN = buf.float
                val ch = buf.float
                val off = buf.float
                val ue = refE + dE.toDouble()
                val un = refN + dN.toDouble()
                val (lat, lon) = utm37SToLatLon(ue, un)
                return C58Coord(
                    lat = lat,
                    lon = lon,
                    utmEast = ue,
                    utmNorth = un,
                    chainageM = if (addChainageOffset) ch.toDouble() + chainageOffsetM else ch.toDouble(),
                    lateralOffsetM = off,
                    insideCorridor = abs(off) <= 1505.0f
                )
            }

            // Roads: keep only major arterial highways + bridges for 900km overview
            val roadCount = buf.int
            val roads = ArrayList<C58ExtractedRoad>(roadCount / 8 + 16)
            var totalRoadLengthM = 0.0
            for (i in 0 until roadCount) {
                val wid = buf.long
                val rawRname = readString(buf)
                val ref = readPooledString(buf, strPool)
                val htype = readPooledString(buf, strPool)
                val surface = readPooledString(buf, strPool)
                val lanes = buf.get().toInt() and 0xFF
                val rflags = buf.get().toInt() and 0xFF
                val secIdx = buf.get().toInt() and 0xFF
                val widthR = buf.float
                val lengthM = buf.float
                totalRoadLengthM += lengthM
                val isBridge = (rflags and 2) != 0
                val keepRoad = htype in OVERVIEW_HIGHWAY_TYPES || ref.startsWith("A8", ignoreCase = true) || isBridge
                if (keepRoad) {
                    val midCoord = readPt4(addChainageOffset = true)
                    val ptCount = buf.short.toInt() and 0xFFFF
                    val nodes = if (ptCount == 0) emptyList() else List(ptCount) { readPt4() }
                    roads.add(
                        C58ExtractedRoad(
                            osmId = wid,
                            name = rawRname,
                            highwayType = htype,
                            surface = surface,
                            lanes = lanes,
                            widthM = widthR,
                            lengthM = lengthM,
                            sectorIndex = secIdx,
                            midCoord = midCoord,
                            nodes = nodes,
                            ref = ref,
                            oneWay = (rflags and 1) != 0,
                            isBridge = isBridge,
                            isRoundabout = (rflags and 4) != 0
                        )
                    )
                } else {
                    buf.position(buf.position() + 16)
                    val ptCount = buf.short.toInt() and 0xFFFF
                    if (ptCount > 0) buf.position(buf.position() + ptCount * 16)
                }
            }

            // Houses: seek past without allocating 4.3M vertices during 25-segment overview scan
            val houseCount = buf.int
            for (i in 0 until houseCount) {
                buf.position(buf.position() + 8)
                skipString(buf)
                skipString(buf)
                skipString(buf)
                buf.position(buf.position() + 22 + 16)
                val ptCount = buf.short.toInt() and 0xFFFF
                if (ptCount > 0) buf.position(buf.position() + ptCount * 16)
                if (version >= 2) {
                    buf.position(buf.position() + 28)
                    skipString(buf)
                    buf.position(buf.position() + 4)
                    val fencePtCount = buf.short.toInt() and 0xFFFF
                    if (fencePtCount > 0) buf.position(buf.position() + fencePtCount * 16)
                    buf.position(buf.position() + 24)
                }
            }

            // Waters
            val waterCount = buf.int
            val waters = ArrayList<C58WaterPolygon>(waterCount)
            for (i in 0 until waterCount) {
                val wid = buf.long
                val wname = readString(buf)
                val wtype = readPooledString(buf, strPool)
                val meanElev = buf.float
                val ptCount = buf.short.toInt() and 0xFFFF
                val pts = if (ptCount == 0) emptyList() else List(ptCount) { readPt4() }
                waters.add(C58WaterPolygon(wid, wname, wtype, pts, meanElev))
            }

            // POIs: keep city/town/village/suburb settlement markers for 900km overview
            val poiCount = buf.int
            val pois = ArrayList<C58ExtractedPoi>(poiCount / 8 + 8)
            for (i in 0 until poiCount) {
                val nid = buf.long
                val pname = readString(buf)
                val cat = readPooledString(buf, strPool)
                val secIdx = buf.get().toInt() and 0xFF
                val elevM = buf.float
                if (cat in OVERVIEW_POI_CATEGORIES && pname.isNotBlank()) {
                    val coord = readPt4(addChainageOffset = true)
                    pois.add(C58ExtractedPoi(nid, pname, cat, coord, elevM, secIdx))
                } else {
                    buf.position(buf.position() + 16)
                }
            }

            val metadata = C58CorridorMetadata(
                routeName = routeName,
                isLiveOsmCenterline = liveClFlag != 0,
                extractedSectors = extractedSectors,
                extractedAtIso = extractedAtIso,
                osmSourceUrl = osmSourceUrl,
                demSourceUrl = demSourceUrl,
                demResolutionM = demResolutionM,
                lakeLevelAslM = lakeLevelAslM,
                roadCount = roadCount,
                totalRoadLengthKm = (totalRoadLengthM / 1000.0).toFloat(),
                houseCount = houseCount,
                waterCount = waters.size,
                poiCount = poiCount,
                elevMinM = elevMinM,
                elevMaxM = elevMaxM,
                elevMeanM = elevMeanM,
                isBinaryServed = true
            )

            return C58CorridorBundle(
                summary = summary,
                metadata = metadata,
                centerlineLatLon = centerline,
                ribbon = ribbon,
                sectors = fallbackSectors,
                demGrid = demGrid,
                roads = roads,
                houses = emptyList(),
                pois = pois,
                waterPolygons = waters,
                waterways = emptyList()
            )
        }

        fun buildA8SkeletonFromStream(
            manifest: A8CorridorManifest,
            readSegment: (A8SegmentEntry) -> ByteArray?,
            dataset: CorridorDatasetId = CorridorDatasetId.A8_MOMBASA_MALABA
        ): A8CorridorSkeleton? {
            val segMetas = ArrayList<A8SegmentIndexEntry>(manifest.segments.size)
            val mergedCl = ArrayList<Pair<Double, Double>>(1024)
            val roadIds = HashSet<Long>(4096)
            val poiIds = HashSet<Long>(1024)
            val waterIds = HashSet<Long>(512)
            val overviewRoads = ArrayList<C58ExtractedRoad>(2400)
            val overviewPois = ArrayList<C58ExtractedPoi>(640)
            val overviewWaters = ArrayList<C58WaterPolygon>(260)
            val extractedSecSet = HashSet<Int>()
            val demGrids = ArrayList<Pair<Double, C58DemGrid>>(manifest.segments.size)

            var firstMeta: C58CorridorMetadata? = null
            var offsetM = 0.0
            var totalRoadLengthM = 0.0
            var minElev = Float.MAX_VALUE
            var maxElev = -Float.MAX_VALUE
            var weightedElevSum = 0.0
            var totalRowsForMean = 0

            for (entry in manifest.segments) {
                val raw = readSegment(entry) ?: continue
                val seg = parseBinaryOverviewSegment(raw, dataset, chainageOffsetM = offsetM)
                if (firstMeta == null) firstMeta = seg.metadata

                val segLen = seg.summary.totalLengthM
                segMetas.add(
                    A8SegmentIndexEntry(
                        entry = entry,
                        chainageOffsetM = offsetM,
                        endChainageOffsetM = offsetM + segLen,
                        minUtmE = seg.summary.minUtmEast,
                        maxUtmE = seg.summary.maxUtmEast,
                        minUtmN = seg.summary.minUtmNorth,
                        maxUtmN = seg.summary.maxUtmNorth,
                        centerUtmE = (seg.summary.minUtmEast + seg.summary.maxUtmEast) * 0.5,
                        centerUtmN = (seg.summary.minUtmNorth + seg.summary.maxUtmNorth) * 0.5
                    )
                )

                for (pt in seg.centerlineLatLon) {
                    val last = mergedCl.lastOrNull()
                    if (last == null || abs(last.first - pt.first) > 1e-5 || abs(last.second - pt.second) > 1e-5) {
                        mergedCl.add(pt)
                    }
                }
                extractedSecSet.addAll(seg.metadata.extractedSectors)
                minElev = min(minElev, seg.metadata.elevMinM)
                maxElev = max(maxElev, seg.metadata.elevMaxM)
                val wRows = seg.demGrid?.vRows ?: 100
                weightedElevSum += seg.metadata.elevMeanM * wRows
                totalRowsForMean += wRows
                seg.demGrid?.let { demGrids.add(segLen.coerceAtLeast(1000.0) to it) }
                totalRoadLengthM += seg.metadata.totalRoadLengthKm * 1000.0

                for (r in seg.roads) if (roadIds.add(r.osmId)) overviewRoads.add(r)
                for (p in seg.pois) if (poiIds.add(p.osmId)) overviewPois.add(p)
                for (w in seg.waterPolygons) if (waterIds.add(w.osmId)) overviewWaters.add(w)

                offsetM += segLen
            }

            val baseMeta = firstMeta ?: return null
            val ribbon = buildRibbonFromCenterline(mergedCl)
            val summary = computeSummary(mergedCl, ribbon)
            val unifiedDem = buildUnifiedDemGrid(demGrids, baseMeta.demResolutionM)
            val finalSectors = if (manifest.sections.isNotEmpty()) {
                manifest.sections.sortedBy { it.index }
            } else {
                buildSectorSpecsFromLength(summary.totalLengthM, dataset)
            }

            val totalMftRoads = manifest.segments.sumOf { it.roadCount }.takeIf { it > 0 } ?: overviewRoads.size
            val totalMftHouses = manifest.segments.sumOf { it.houseCount }
            val totalMftPois = manifest.segments.sumOf { it.poiCount }.takeIf { it > 0 } ?: overviewPois.size
            val totalMftWaters = manifest.segments.sumOf { it.waterCount }.takeIf { it > 0 } ?: overviewWaters.size
            val totalMftWw = manifest.segments.sumOf { it.waterwayCount }

            val mergedMeta = baseMeta.copy(
                routeName = dataset.routeName,
                extractedSectors = extractedSecSet.sorted(),
                roadCount = overviewRoads.size,
                totalRoadLengthKm = (totalRoadLengthM / 1000.0).toFloat(),
                houseCount = 0,
                waterCount = overviewWaters.size,
                waterwayCount = 0,
                poiCount = overviewPois.size,
                elevMinM = if (minElev <= maxElev) minElev else 0f,
                elevMaxM = if (minElev <= maxElev) maxElev else 2780f,
                elevMeanM = if (totalRowsForMean > 0) (weightedElevSum / totalRowsForMean).toFloat() else 1150f,
                isBinaryServed = true
            )

            val baseBundle = C58CorridorBundle(
                summary = summary,
                metadata = mergedMeta,
                centerlineLatLon = mergedCl,
                ribbon = ribbon,
                sectors = finalSectors,
                demGrid = unifiedDem,
                roads = overviewRoads,
                houses = emptyList(),
                pois = overviewPois,
                waterPolygons = overviewWaters,
                waterways = emptyList()
            )

            return A8CorridorSkeleton(
                manifest = manifest,
                segments = segMetas,
                baseBundle = baseBundle,
                totalManifestRoads = totalMftRoads,
                totalManifestHouses = totalMftHouses,
                totalManifestPois = totalMftPois,
                totalManifestWaters = totalMftWaters,
                totalManifestWaterways = totalMftWw
            )
        }

        fun selectA8SegmentsForViewport(
            skeleton: A8CorridorSkeleton,
            viewMinE: Double,
            viewMaxE: Double,
            viewMinN: Double,
            viewMaxN: Double,
            viewCenterE: Double,
            viewCenterN: Double,
            selectedSector: Int,
            maxSegments: Int = 3
        ): List<Int> {
            val metas = skeleton.segments
            if (metas.isEmpty()) return emptyList()
            val pad = 3500.0
            val secSpec = if (selectedSector > 0) skeleton.baseBundle.sectors.firstOrNull { it.index == selectedSector } else null

            val bboxMatches = metas.filter { m ->
                m.maxUtmE + pad >= viewMinE && m.minUtmE - pad <= viewMaxE &&
                    m.maxUtmN + pad >= viewMinN && m.minUtmN - pad <= viewMaxN
            }

            val candidates = when {
                bboxMatches.isNotEmpty() && secSpec != null -> {
                    val both = bboxMatches.filter { m ->
                        selectedSector in m.entry.sectorIds ||
                            (m.endChainageOffsetM >= secSpec.startChainageM - 500.0 && m.chainageOffsetM <= secSpec.endChainageM + 500.0)
                    }
                    both.ifEmpty { bboxMatches }
                }
                bboxMatches.isNotEmpty() -> bboxMatches
                secSpec != null -> metas.filter { m ->
                    selectedSector in m.entry.sectorIds ||
                        (m.endChainageOffsetM >= secSpec.startChainageM - 500.0 && m.chainageOffsetM <= secSpec.endChainageM + 500.0)
                }.ifEmpty { metas }
                else -> metas
            }

            val viewSpanE = viewMaxE - viewMinE
            val limit = if (selectedSector == 0 && viewSpanE > 150_000.0) {
                min(maxSegments, 1)
            } else {
                maxSegments.coerceIn(1, 3)
            }

            return candidates
                .sortedBy { m ->
                    val de = (m.centerUtmE - viewCenterE)
                    val dn = (m.centerUtmN - viewCenterN)
                    de * de + dn * dn
                }
                .take(limit)
                .map { it.entry.index }
                .sorted()
        }

        fun composeA8WindowBundle(
            skeleton: A8CorridorSkeleton,
            activeSegments: List<C58CorridorBundle>
        ): C58CorridorBundle {
            val base = skeleton.baseBundle
            if (activeSegments.isEmpty()) return base

            val roadIds = HashSet<Long>(activeSegments.sumOf { it.roads.size } + base.roads.size + 16)
            val houseIds = HashSet<Long>(activeSegments.sumOf { it.houses.size } + 16)
            val poiIds = HashSet<Long>(activeSegments.sumOf { it.pois.size } + base.pois.size + 16)
            val waterIds = HashSet<Long>(base.waterPolygons.size + 32)
            val wwIds = HashSet<Long>(activeSegments.sumOf { it.waterways.size } + 16)

            val mergedRoads = ArrayList<C58ExtractedRoad>(activeSegments.sumOf { it.roads.size } + base.roads.size)
            val mergedHouses = ArrayList<C58ExtractedHouse>(activeSegments.sumOf { it.houses.size })
            val mergedPois = ArrayList<C58ExtractedPoi>(activeSegments.sumOf { it.pois.size } + base.pois.size)
            val mergedWaters = ArrayList<C58WaterPolygon>(base.waterPolygons.size + 16)
            val mergedWaterways = ArrayList<C58ExtractedWaterway>(activeSegments.sumOf { it.waterways.size })

            var leftHouses = 0
            var rightHouses = 0
            var totalHouseArea = 0.0

            // Include local detailed roads first, then corridor-wide major arterial roads
            for (seg in activeSegments) {
                for (r in seg.roads) if (roadIds.add(r.osmId)) mergedRoads.add(r)
                for (h in seg.houses) {
                    if (houseIds.add(h.osmId)) {
                        if (h.centroid.lateralOffsetM < 0f) leftHouses++ else rightHouses++
                        totalHouseArea += h.footprintAreaM2
                        mergedHouses.add(h)
                    }
                }
                for (p in seg.pois) if (poiIds.add(p.osmId)) mergedPois.add(p)
                for (w in seg.waterPolygons) if (waterIds.add(w.osmId)) mergedWaters.add(w)
                for (ww in seg.waterways) if (wwIds.add(ww.osmId)) mergedWaterways.add(ww)
            }
            for (r in base.roads) if (roadIds.add(r.osmId)) mergedRoads.add(r)
            for (p in base.pois) if (poiIds.add(p.osmId)) mergedPois.add(p)
            for (w in base.waterPolygons) if (waterIds.add(w.osmId)) mergedWaters.add(w)

            val windowMeta = base.metadata.copy(
                roadCount = mergedRoads.size,
                houseCount = mergedHouses.size,
                leftSideHouseCount = leftHouses,
                rightSideHouseCount = rightHouses,
                totalHouseAreaM2 = totalHouseArea.toFloat(),
                waterCount = mergedWaters.size,
                waterwayCount = mergedWaterways.size,
                poiCount = mergedPois.size
            )

            return base.copy(
                metadata = windowMeta,
                roads = mergedRoads,
                houses = mergedHouses,
                pois = mergedPois,
                waterPolygons = mergedWaters,
                waterways = mergedWaterways
            )
        }

        fun parseA8ManifestJson(jsonText: String): A8CorridorManifest {
            val mapType = Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
            val adapter = Moshi.Builder().build().adapter<Map<String, Any>>(mapType)
            val root = adapter.fromJson(jsonText) ?: emptyMap()
            val name = root["corridor"]?.toString()?.ifBlank { null } ?: "Kenya Route A8 (Mombasa - Malaba)"
            val totalKm = (root["total_length_km"] as? Number)?.toDouble() ?: 900.0

            val rawSections = root["sections"] as? List<*> ?: emptyList<Any>()
            val sections = ArrayList<C58SectorSpec>(rawSections.size)
            for (i in rawSections.indices) {
                val obj = rawSections[i] as? Map<*, *> ?: continue
                val index = (obj["index"] as? Number)?.toInt() ?: (i + 1)
                val shortLabel = obj["short_label"]?.toString() ?: ""
                val title = obj["title"]?.toString() ?: ""
                val startKm = (obj["start_km"] as? Number)?.toDouble() ?: 0.0
                val endKm = (obj["end_km"] as? Number)?.toDouble() ?: 0.0
                sections.add(
                    C58SectorSpec(
                        index = index,
                        shortLabel = shortLabel,
                        title = title,
                        startChainageM = startKm * 1000.0,
                        endChainageM = endKm * 1000.0,
                        roadClass = obj["road_class"]?.toString() ?: ""
                    )
                )
            }

            val rawSegments = root["segments"] as? List<*> ?: emptyList<Any>()
            val segments = ArrayList<A8SegmentEntry>(rawSegments.size)
            for (i in rawSegments.indices) {
                val obj = rawSegments[i] as? Map<*, *> ?: continue
                val index = (obj["index"] as? Number)?.toInt() ?: (i + 1)
                val assetPath = obj["asset_path"]?.toString() ?: ""
                if (assetPath.isBlank()) continue
                val rawSecIds = obj["sector_ids"] as? List<*>
                val secIds = rawSecIds?.mapNotNull { (it as? Number)?.toInt() } ?: emptyList()
                segments.add(
                    A8SegmentEntry(
                        index = index,
                        label = obj["label"]?.toString()?.ifBlank { null } ?: "A8 Seg ${i + 1}",
                        title = obj["title"]?.toString() ?: "",
                        assetPath = assetPath,
                        byteSize = (obj["byte_size"] as? Number)?.toLong() ?: 0L,
                        startKm = (obj["start_km"] as? Number)?.toDouble() ?: 0.0,
                        endKm = (obj["end_km"] as? Number)?.toDouble() ?: 0.0,
                        lengthKm = (obj["length_km"] as? Number)?.toDouble() ?: 0.0,
                        sectorIds = secIds,
                        roadCount = (obj["road_count"] as? Number)?.toInt() ?: 0,
                        houseCount = (obj["house_count"] as? Number)?.toInt() ?: 0,
                        waterCount = (obj["water_count"] as? Number)?.toInt() ?: 0,
                        waterwayCount = (obj["waterway_count"] as? Number)?.toInt() ?: 0,
                        poiCount = (obj["poi_count"] as? Number)?.toInt() ?: 0
                    )
                )
            }
            return A8CorridorManifest(name, totalKm, sections, segments)
        }

        fun mergeC58SegmentStreamUnified(
            segmentSequence: Sequence<ByteArray>,
            dataset: CorridorDatasetId = CorridorDatasetId.A8_MOMBASA_MALABA,
            manifestSections: List<C58SectorSpec> = emptyList(),
            combinedRouteName: String = dataset.routeName,
            perSegmentInspector: ((index: Int, byteSize: Int, segBundle: C58CorridorBundle) -> Unit)? = null
        ): C58CorridorBundle? {
            val mergedCl = ArrayList<Pair<Double, Double>>(1024)
            val roadIds = HashSet<Long>(4096)
            val houseIds = HashSet<Long>(4096)
            val poiIds = HashSet<Long>(2048)
            val waterIds = HashSet<Long>(256)
            val wwIds = HashSet<Long>(512)

            val mergedRoads = ArrayList<C58ExtractedRoad>()
            val mergedHouses = ArrayList<C58ExtractedHouse>()
            val mergedPois = ArrayList<C58ExtractedPoi>()
            val mergedWaters = ArrayList<C58WaterPolygon>()
            val mergedWaterways = ArrayList<C58ExtractedWaterway>()
            val extractedSecSet = HashSet<Int>()
            val shiftedV4Sectors = LinkedHashMap<Int, C58SectorSpec>()
            val demGrids = ArrayList<Pair<Double, C58DemGrid>>(32)

            var firstMeta: C58CorridorMetadata? = null
            var offsetM = 0.0
            var totalRoadLengthM = 0.0
            var leftHouses = 0
            var rightHouses = 0
            var totalHouseArea = 0.0
            var minElev = Float.MAX_VALUE
            var maxElev = -Float.MAX_VALUE
            var weightedElevSum = 0.0
            var totalRowsForMean = 0
            var segOrdinal = 0

            for (rawBytes in segmentSequence) {
                val seg = parseBinaryBytes(rawBytes, dataset, chainageOffsetM = offsetM)
                perSegmentInspector?.invoke(segOrdinal, rawBytes.size, seg)
                segOrdinal++
                if (firstMeta == null) firstMeta = seg.metadata

                for (pt in seg.centerlineLatLon) {
                    val last = mergedCl.lastOrNull()
                    if (last == null || abs(last.first - pt.first) > 1e-5 || abs(last.second - pt.second) > 1e-5) {
                        mergedCl.add(pt)
                    }
                }
                extractedSecSet.addAll(seg.metadata.extractedSectors)
                minElev = min(minElev, seg.metadata.elevMinM)
                maxElev = max(maxElev, seg.metadata.elevMaxM)
                val wRows = seg.demGrid?.vRows ?: 100
                weightedElevSum += seg.metadata.elevMeanM * wRows
                totalRowsForMean += wRows
                seg.demGrid?.let { demGrids.add(seg.summary.totalLengthM.coerceAtLeast(1000.0) to it) }

                for (sec in seg.sectors) {
                    val gs0 = sec.startChainageM + offsetM
                    val gs1 = sec.endChainageM + offsetM
                    val prev = shiftedV4Sectors[sec.index]
                    shiftedV4Sectors[sec.index] = if (prev == null) {
                        sec.copy(startChainageM = gs0, endChainageM = gs1)
                    } else {
                        prev.copy(
                            startChainageM = min(prev.startChainageM, gs0),
                            endChainageM = max(prev.endChainageM, gs1)
                        )
                    }
                }

                for (r in seg.roads) {
                    if (roadIds.add(r.osmId)) {
                        totalRoadLengthM += r.lengthM
                        mergedRoads.add(r)
                    }
                }
                for (h in seg.houses) {
                    if (houseIds.add(h.osmId)) {
                        if (h.centroid.lateralOffsetM < 0f) leftHouses++ else rightHouses++
                        totalHouseArea += h.footprintAreaM2
                        mergedHouses.add(h)
                    }
                }
                for (p in seg.pois) {
                    if (poiIds.add(p.osmId)) {
                        mergedPois.add(p)
                    }
                }
                for (w in seg.waterPolygons) {
                    if (waterIds.add(w.osmId)) {
                        mergedWaters.add(w)
                    }
                }
                for (ww in seg.waterways) {
                    if (wwIds.add(ww.osmId)) {
                        mergedWaterways.add(ww)
                    }
                }
                offsetM += seg.summary.totalLengthM
            }

            val baseMeta = firstMeta ?: return null
            val ribbon = buildRibbonFromCenterline(mergedCl)
            val summary = computeSummary(mergedCl, ribbon)

            val unifiedDem = buildUnifiedDemGrid(demGrids, baseMeta.demResolutionM)
            val finalSectors = when {
                manifestSections.isNotEmpty() -> manifestSections.sortedBy { it.index }
                shiftedV4Sectors.isNotEmpty() -> shiftedV4Sectors.values.sortedBy { it.index }
                else -> buildSectorSpecsFromLength(summary.totalLengthM, dataset)
            }
            val mergedMeta = baseMeta.copy(
                routeName = combinedRouteName,
                extractedSectors = extractedSecSet.sorted(),
                roadCount = mergedRoads.size,
                totalRoadLengthKm = (totalRoadLengthM / 1000.0).toFloat(),
                houseCount = mergedHouses.size,
                leftSideHouseCount = leftHouses,
                rightSideHouseCount = rightHouses,
                totalHouseAreaM2 = totalHouseArea.toFloat(),
                waterCount = mergedWaters.size,
                waterwayCount = mergedWaterways.size,
                poiCount = mergedPois.size,
                elevMinM = if (minElev <= maxElev) minElev else 0f,
                elevMaxM = if (minElev <= maxElev) maxElev else 2780f,
                elevMeanM = if (totalRowsForMean > 0) (weightedElevSum / totalRowsForMean).toFloat() else 1150f,
                isBinaryServed = true
            )
            return C58CorridorBundle(
                summary = summary,
                metadata = mergedMeta,
                centerlineLatLon = mergedCl,
                ribbon = ribbon,
                sectors = finalSectors,
                demGrid = unifiedDem,
                roads = mergedRoads,
                houses = mergedHouses,
                pois = mergedPois,
                waterPolygons = mergedWaters,
                waterways = mergedWaterways
            )
        }

        private fun buildUnifiedDemGrid(
            demGrids: List<Pair<Double, C58DemGrid>>,
            demResolutionM: Float
        ): C58DemGrid? {
            if (demGrids.isEmpty()) return null
            val uCols = demGrids.first().second.uCols
            val totalRawRows = demGrids.sumOf { it.second.vRows }
            val targetRows = min(2400, max(120, totalRawRows))
            val mergedElevs = FloatArray(uCols * targetRows)
            val segTotalM = demGrids.sumOf { it.first }.coerceAtLeast(1.0)
            val segStarts = DoubleArray(demGrids.size)
            var acc = 0.0
            for (i in demGrids.indices) {
                segStarts[i] = acc
                acc += demGrids[i].first
            }
            var gMin = Float.MAX_VALUE
            var gMax = -Float.MAX_VALUE
            var gSum = 0.0
            for (rv in 0 until targetRows) {
                val gm = (rv.toDouble() / (targetRows - 1)) * segTotalM
                var si = 0
                while (si < demGrids.size - 1 && segStarts[si + 1] <= gm) si++
                val (sLen, grid) = demGrids[si]
                val localFrac = ((gm - segStarts[si]) / sLen).coerceIn(0.0, 1.0)
                val fr = localFrac * (grid.vRows - 1)
                val r0 = floor(fr).toInt().coerceIn(0, grid.vRows - 1)
                val r1 = min(grid.vRows - 1, r0 + 1)
                val tv = (fr - r0).toFloat()
                for (cu in 0 until uCols) {
                    val cSrc = min(grid.uCols - 1, cu)
                    val v0 = grid.elevationsM[r0 * grid.uCols + cSrc]
                    val v1 = grid.elevationsM[r1 * grid.uCols + cSrc]
                    val valM = v0 + (v1 - v0) * tv
                    mergedElevs[rv * uCols + cu] = valM
                    if (valM < gMin) gMin = valM
                    if (valM > gMax) gMax = valM
                    gSum += valM
                }
            }
            return C58DemGrid(
                source = "Terrarium ~${if (demResolutionM < 12f) "9.5" else "19"}m/px Unified Corridor DEM (${uCols}x$targetRows -> 1m C++ Bicubic)",
                nativeResolutionM = demResolutionM,
                uCols = uCols,
                vRows = targetRows,
                elevationsM = mergedElevs,
                minElevM = gMin,
                maxElevM = gMax,
                meanElevM = (gSum / mergedElevs.size).toFloat()
            )
        }

        fun mergeC58BundlesUnified(
            segments: List<C58CorridorBundle>,
            manifestSections: List<C58SectorSpec> = emptyList(),
            combinedRouteName: String = CorridorDatasetId.A8_MOMBASA_MALABA.routeName
        ): C58CorridorBundle {
            require(segments.isNotEmpty()) { "Cannot merge empty C58 segment list" }
            if (segments.size == 1 && manifestSections.isEmpty()) return segments.first()

            val mergedCl = ArrayList<Pair<Double, Double>>(segments.sumOf { it.centerlineLatLon.size })
            for (seg in segments) {
                for (pt in seg.centerlineLatLon) {
                    val last = mergedCl.lastOrNull()
                    if (last == null || abs(last.first - pt.first) > 1e-5 || abs(last.second - pt.second) > 1e-5) {
                        mergedCl.add(pt)
                    }
                }
            }
            val ribbon = buildRibbonFromCenterline(mergedCl)
            val summary = computeSummary(mergedCl, ribbon)

            fun shiftCoord(c: C58Coord, offsetM: Double): C58Coord =
                if (offsetM == 0.0) c else c.copy(chainageM = c.chainageM + offsetM)

            val roadIds = HashSet<Long>(segments.sumOf { it.roads.size } + 16)
            val houseIds = HashSet<Long>(segments.sumOf { it.houses.size } + 16)
            val poiIds = HashSet<Long>(segments.sumOf { it.pois.size } + 16)
            val waterIds = HashSet<Long>(segments.sumOf { it.waterPolygons.size } + 16)
            val wwIds = HashSet<Long>(segments.sumOf { it.waterways.size } + 16)

            val mergedRoads = ArrayList<C58ExtractedRoad>()
            val mergedHouses = ArrayList<C58ExtractedHouse>()
            val mergedPois = ArrayList<C58ExtractedPoi>()
            val mergedWaters = ArrayList<C58WaterPolygon>()
            val mergedWaterways = ArrayList<C58ExtractedWaterway>()
            val extractedSecSet = HashSet<Int>()
            val shiftedV4Sectors = LinkedHashMap<Int, C58SectorSpec>()

            var offsetM = 0.0
            var totalRoadLengthM = 0.0
            var leftHouses = 0
            var rightHouses = 0
            var totalHouseArea = 0.0
            var minElev = Float.MAX_VALUE
            var maxElev = -Float.MAX_VALUE
            var weightedElevSum = 0.0
            var totalRowsForMean = 0

            val demGrids = ArrayList<Pair<Double, C58DemGrid>>(segments.size)

            for (seg in segments) {
                extractedSecSet.addAll(seg.metadata.extractedSectors)
                minElev = min(minElev, seg.metadata.elevMinM)
                maxElev = max(maxElev, seg.metadata.elevMaxM)
                val wRows = seg.demGrid?.vRows ?: 100
                weightedElevSum += seg.metadata.elevMeanM * wRows
                totalRowsForMean += wRows
                seg.demGrid?.let { demGrids.add(seg.summary.totalLengthM.coerceAtLeast(1000.0) to it) }

                for (sec in seg.sectors) {
                    val gs0 = sec.startChainageM + offsetM
                    val gs1 = sec.endChainageM + offsetM
                    val prev = shiftedV4Sectors[sec.index]
                    shiftedV4Sectors[sec.index] = if (prev == null) {
                        sec.copy(startChainageM = gs0, endChainageM = gs1)
                    } else {
                        prev.copy(
                            startChainageM = min(prev.startChainageM, gs0),
                            endChainageM = max(prev.endChainageM, gs1)
                        )
                    }
                }

                for (r in seg.roads) {
                    if (roadIds.add(r.osmId)) {
                        totalRoadLengthM += r.lengthM
                        mergedRoads.add(if (offsetM == 0.0) r else r.copy(midCoord = shiftCoord(r.midCoord, offsetM)))
                    }
                }
                for (h in seg.houses) {
                    if (houseIds.add(h.osmId)) {
                        if (h.centroid.lateralOffsetM < 0f) leftHouses++ else rightHouses++
                        totalHouseArea += h.footprintAreaM2
                        mergedHouses.add(
                            if (offsetM == 0.0) h else h.copy(
                                centroid = shiftCoord(h.centroid, offsetM),
                                gateCoord = h.gateCoord?.let { shiftCoord(it, offsetM) }
                            )
                        )
                    }
                }
                for (p in seg.pois) {
                    if (poiIds.add(p.osmId)) {
                        mergedPois.add(if (offsetM == 0.0) p else p.copy(coord = shiftCoord(p.coord, offsetM)))
                    }
                }
                for (w in seg.waterPolygons) {
                    if (waterIds.add(w.osmId)) {
                        mergedWaters.add(w)
                    }
                }
                for (ww in seg.waterways) {
                    if (wwIds.add(ww.osmId)) {
                        mergedWaterways.add(if (offsetM == 0.0) ww else ww.copy(midCoord = shiftCoord(ww.midCoord, offsetM)))
                    }
                }
                offsetM += seg.summary.totalLengthM
            }

            val unifiedDem = buildUnifiedDemGrid(demGrids, segments.first().metadata.demResolutionM)

            val finalSectors = when {
                manifestSections.isNotEmpty() -> manifestSections.sortedBy { it.index }
                shiftedV4Sectors.isNotEmpty() -> shiftedV4Sectors.values.sortedBy { it.index }
                else -> buildSectorSpecsFromLength(summary.totalLengthM, CorridorDatasetId.A8_MOMBASA_MALABA)
            }

            val firstMeta = segments.first().metadata
            val mergedMeta = firstMeta.copy(
                routeName = combinedRouteName,
                extractedSectors = extractedSecSet.sorted(),
                roadCount = mergedRoads.size,
                totalRoadLengthKm = (totalRoadLengthM / 1000.0).toFloat(),
                houseCount = mergedHouses.size,
                leftSideHouseCount = leftHouses,
                rightSideHouseCount = rightHouses,
                totalHouseAreaM2 = totalHouseArea.toFloat(),
                waterCount = mergedWaters.size,
                waterwayCount = mergedWaterways.size,
                poiCount = mergedPois.size,
                elevMinM = if (minElev <= maxElev) minElev else 0f,
                elevMaxM = if (minElev <= maxElev) maxElev else 2780f,
                elevMeanM = if (totalRowsForMean > 0) (weightedElevSum / totalRowsForMean).toFloat() else 1150f,
                isBinaryServed = true
            )

            return C58CorridorBundle(
                summary = summary,
                metadata = mergedMeta,
                centerlineLatLon = mergedCl,
                ribbon = ribbon,
                sectors = finalSectors,
                demGrid = unifiedDem,
                roads = mergedRoads,
                houses = mergedHouses,
                pois = mergedPois,
                waterPolygons = mergedWaters,
                waterways = mergedWaterways
            )
        }
    }
}
