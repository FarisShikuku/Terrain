package com.example.repository

import android.content.Context
import com.example.engine.NativeEngineBridge
import com.example.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

class MagadiTownRepository(private val context: Context) {

    fun getNativeBounds(): MagadiTownBounds {
        if (NativeEngineBridge.isLoaded()) {
            val raw = NativeEngineBridge.nativeGetMagadiTownBounds()
            if (raw.size >= 12) {
                val widthM = raw[2]
                val heightM = raw[3]
                return MagadiTownBounds(
                    centerLat = raw[0],
                    centerLon = raw[1],
                    widthM = widthM,
                    heightM = heightM,
                    areaKm2 = (widthM * heightM) / 1_000_000.0,
                    gridResolutionM = 1.0,
                    gridCols = widthM.roundToInt(),
                    gridRows = heightM.roundToInt(),
                    totalGridCells = widthM.roundToLong() * heightM.roundToLong(),
                    minLat = raw[4],
                    maxLat = raw[5],
                    minLon = raw[6],
                    maxLon = raw[7],
                    originUtmEast = raw[10],
                    originUtmNorth = raw[11]
                )
            }
        }
        return defaultBounds()
    }

    fun inspect1mCell(xM: Float, yM: Float): Inspected1mCell {
        if (NativeEngineBridge.isLoaded()) {
            val raw = NativeEngineBridge.nativeGetMagadiTownTelemetryAt(xM, yM)
            if (raw.size >= 12) {
                return Inspected1mCell(
                    xM = raw[0].toFloat(),
                    yM = raw[1].toFloat(),
                    cellCol = raw[2].toInt().coerceIn(0, 2999),
                    cellRow = raw[3].toInt().coerceIn(0, 4999),
                    lat = raw[4],
                    lon = raw[5],
                    utmEast = raw[6],
                    utmNorth = raw[7],
                    elevM = raw[8].toFloat(),
                    slopeDeg = raw[9].toFloat(),
                    waterDepthM = raw[10].toFloat(),
                    isWater = raw[11] > 0.5
                )
            }
        }
        val b = getNativeBounds()
        val cx = xM.coerceIn(0f, b.widthM.toFloat())
        val cy = yM.coerceIn(0f, b.heightM.toFloat())
        val col = cx.toInt().coerceIn(0, (b.gridCols - 1).coerceAtLeast(0))
        val row = cy.toInt().coerceIn(0, (b.gridRows - 1).coerceAtLeast(0))
        val lat = b.minLat + (cy / b.heightM) * (b.maxLat - b.minLat)
        val lon = b.minLon + (cx / b.widthM) * (b.maxLon - b.minLon)
        val (utmE, utmN) = latLonToUtm37S(lat, lon)
        val elev = NativeEngineBridge.getMagadiElevation(cx, cy, 10f, 0f)
        val waterDepth = if (elev <= 602.5f) (602.5f - elev).coerceAtLeast(0.1f) else 0f
        return Inspected1mCell(
            xM = cx,
            yM = cy,
            cellCol = col,
            cellRow = row,
            lat = lat,
            lon = lon,
            utmEast = utmE,
            utmNorth = utmN,
            elevM = elev,
            slopeDeg = 3.5f,
            waterDepthM = waterDepth,
            isWater = elev <= 602.5f
        )
    }

    fun convertLatLonToCoord(lat: Double, lon: Double, bounds: MagadiTownBounds): MagadiGeoCoord {
        if (NativeEngineBridge.isLoaded()) {
            val raw = NativeEngineBridge.nativeMagadiTownLatLonToLocalAndUtm(lat, lon)
            if (raw.size >= 4) {
                val xM = raw[0].toFloat()
                val yM = raw[1].toFloat()
                return MagadiGeoCoord(
                    lat = lat,
                    lon = lon,
                    xM = xM,
                    yM = yM,
                    utmEast = raw[2],
                    utmNorth = raw[3],
                    cellCol = xM.toInt().coerceIn(0, 2999),
                    cellRow = yM.toInt().coerceIn(0, 4999)
                )
            }
        }
        val mPerLat = 110574.0
        val mPerLon = 111320.0 * cos(Math.toRadians(bounds.centerLat))
        val xM = ((lon - bounds.minLon) * mPerLon).toFloat()
        val yM = ((lat - bounds.minLat) * mPerLat).toFloat()
        val (utmE, utmN) = latLonToUtm37S(lat, lon)
        return MagadiGeoCoord(
            lat = lat,
            lon = lon,
            xM = xM,
            yM = yM,
            utmEast = utmE,
            utmNorth = utmN,
            cellCol = xM.toInt().coerceIn(0, 2999),
            cellRow = yM.toInt().coerceIn(0, 4999)
        )
    }

    fun syncLakeLevelToCpp(lakeLevelAslM: Float, waterPolygons: List<ExtractedWaterPolygon>) {
        if (!NativeEngineBridge.isLoaded()) return
        val metaList = ArrayList<Int>(waterPolygons.size * 2)
        val coordList = ArrayList<Float>()
        for (poly in waterPolygons) {
            if (poly.polygon.size < 3) continue
            metaList.add(poly.polygon.size)
            metaList.add(if (poly.waterType.contains("salt", ignoreCase = true)) 1 else 0)
            for (pt in poly.polygon) {
                coordList.add(pt.xM)
                coordList.add(pt.yM)
            }
        }
        NativeEngineBridge.nativeSetMagadiTownLakeAndWater(
            lakeLevelAslM = lakeLevelAslM,
            polyMetaPacked = metaList.toIntArray(),
            coordsXY = coordList.toFloatArray()
        )
    }

    suspend fun loadBinaryAssetBundle(): MagadiTownBundle? = withContext(Dispatchers.IO) {
        val bytes = try {
            context.assets.open(BINARY_ASSET_PATH).use { it.readBytes() }
        } catch (_: Throwable) {
            null
        } ?: return@withContext null

        val bundle = parseBinaryBytes(bytes)
        syncBundleToCpp(bundle, bytes)
        bundle
    }

    fun parseBinaryStream(input: InputStream): MagadiTownBundle = parseBinaryBytes(input.readBytes())

    private fun syncBundleToCpp(bundle: MagadiTownBundle, rawBytes: ByteArray) {
        if (!NativeEngineBridge.isLoaded()) return
        bundle.demGrid?.let { dem ->
            NativeEngineBridge.nativeSetMagadiTownDemGrid(dem.cols, dem.rows, dem.elevationsM)
        }
        val roadSegs = ArrayList<Float>(bundle.roads.size * 10)
        for (road in bundle.roads) {
            val hw = max(road.widthM * 0.5f, 1.5f)
            for (i in 0 until road.nodes.size - 1) {
                val p0 = road.nodes[i]
                val p1 = road.nodes[i + 1]
                roadSegs.add(p0.xM)
                roadSegs.add(p0.yM)
                roadSegs.add(p1.xM)
                roadSegs.add(p1.yM)
                roadSegs.add(hw)
            }
        }
        val bldgRects = ArrayList<Float>(bundle.buildings.size * 4)
        for (b in bundle.buildings) {
            if (b.polygon.size < 3 || (b.footprintAreaM2 > 18_000f && b.levels <= 1)) continue
            var minX = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            for (pt in b.polygon) {
                if (pt.xM < minX) minX = pt.xM
                if (pt.xM > maxX) maxX = pt.xM
                if (pt.yM < minY) minY = pt.yM
                if (pt.yM > maxY) maxY = pt.yM
            }
            bldgRects.add(minX)
            bldgRects.add(minY)
            bldgRects.add(maxX)
            bldgRects.add(maxY)
        }
        NativeEngineBridge.nativeSetMagadiTownFootprints(roadSegs.toFloatArray(), bldgRects.toFloatArray())
        syncLakeLevelToCpp(bundle.metadata.lakeLevelAslM, bundle.waterPolygons)
        NativeEngineBridge.nativeParseBuildingsFromBinary(rawBytes, false)
    }

    fun exportGeoJson(bundle: MagadiTownBundle): JSONObject {
        val root = JSONObject()
        root.put("type", "FeatureCollection")

        val meta = JSONObject().apply {
            put("place_name", bundle.metadata.placeName)
            put("crs_wgs84", bundle.metadata.crsWgs84)
            put("crs_projected", bundle.metadata.crsProjected)
            put("extracted_at_iso", bundle.metadata.extractedAtIso)
            put("dem_resolution_m", bundle.metadata.demResolutionM.toDouble())
            put("lake_level_asl_m", bundle.metadata.lakeLevelAslM.toDouble())
            put("road_count", bundle.roads.size)
            put("building_count", bundle.buildings.size)
            put("poi_count", bundle.pois.size)
            put("water_bodies", bundle.waterPolygons.size)
            put("waterway_count", bundle.waterways.size)
            put("binary_served", bundle.metadata.isBinaryServed)
        }
        root.put("metadata", meta)

        val features = JSONArray()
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
                put("one_way", road.oneWay)
                put("is_bridge", road.isBridge)
                put("is_roundabout", road.isRoundabout)
            }
            val geom = JSONObject().apply {
                put("type", "LineString")
                put("coordinates", coords)
            }
            features.put(
                JSONObject().apply {
                    put("type", "Feature")
                    put("properties", props)
                    put("geometry", geom)
                }
            )
        }

        for (b in bundle.buildings) {
            if (b.polygon.size < 3) continue
            val ring = JSONArray()
            for (pt in b.polygon) {
                ring.put(JSONArray().put(pt.lon).put(pt.lat))
            }
            val first = b.polygon.first()
            val last = b.polygon.last()
            if (abs(first.xM - last.xM) > 1e-3f || abs(first.yM - last.yM) > 1e-3f) {
                ring.put(JSONArray().put(first.lon).put(first.lat))
            }
            val props = JSONObject().apply {
                put("feature_class", "building")
                put("osm_id", b.osmId)
                put("name", b.name)
                put("building_type", b.buildingType)
                put("amenity", b.amenity)
                put("levels", b.levels)
                put("height_m", b.heightM.toDouble())
                put("elev_m", b.elevM.toDouble())
                put("area_m2", b.footprintAreaM2.toDouble())
                put("shape_type", b.shapeType)
                put("roof_type", b.roofType)
                put("roof_material", b.roofMaterial)
                put("wall_type", b.wallType)
                put("window_type", b.windowType)
                put("parent_compound_id", b.parentCompoundId)
                put("parent_compound_name", b.parentCompoundName)
                put("has_fence", b.hasFence)
                put("fence_type", b.fenceType)
                put("has_gate", b.hasGate)
                put("gate_type", b.gateType)
                put("grid_1m_col", b.centroid.cellCol)
                put("grid_1m_row", b.centroid.cellRow)
            }
            val geom = JSONObject().apply {
                put("type", "Polygon")
                put("coordinates", JSONArray().put(ring))
            }
            features.put(
                JSONObject().apply {
                    put("type", "Feature")
                    put("properties", props)
                    put("geometry", geom)
                }
            )
        }

        for (poi in bundle.pois) {
            val props = JSONObject().apply {
                put("feature_class", "poi")
                put("osm_id", poi.osmId)
                put("name", poi.name)
                put("category", poi.category)
                put("elev_m", poi.elevM.toDouble())
                put("grid_1m_col", poi.coord.cellCol)
                put("grid_1m_row", poi.coord.cellRow)
            }
            val geom = JSONObject().apply {
                put("type", "Point")
                put("coordinates", JSONArray().put(poi.coord.lon).put(poi.coord.lat))
            }
            features.put(
                JSONObject().apply {
                    put("type", "Feature")
                    put("properties", props)
                    put("geometry", geom)
                }
            )
        }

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
                put("width_m", ww.widthM.toDouble())
                put("length_m", ww.lengthM.toDouble())
                put("intermittent", ww.isIntermittent)
                put("tunnel", ww.isTunnel)
            }
            val geom = JSONObject().apply {
                put("type", "LineString")
                put("coordinates", coords)
            }
            features.put(
                JSONObject().apply {
                    put("type", "Feature")
                    put("properties", props)
                    put("geometry", geom)
                }
            )
        }

        root.put("features", features)
        return root
    }

    companion object {
        const val BINARY_ASSET_PATH = "terrain_grid/magadi_town_3x5km.bin"

        private const val WGS84_A = 6378137.0
        private const val WGS84_F = 1.0 / 298.257223563
        private const val WGS84_E2 = WGS84_F * (2.0 - WGS84_F)
        private const val WGS84_EP2 = WGS84_E2 / (1.0 - WGS84_E2)
        private const val UTM_K0 = 0.9996
        private val UTM_LON0_RAD = Math.toRadians(39.0)

        fun defaultBounds(): MagadiTownBounds {
            val centerLat = -1.9012
            val centerLon = 36.2870
            val widthM = 3000.0
            val heightM = 5000.0
            val mPerDegLat = 110574.0
            val mPerDegLon = 111320.0 * cos(Math.toRadians(centerLat))
            val halfLat = (heightM * 0.5) / mPerDegLat
            val halfLon = (widthM * 0.5) / mPerDegLon
            val minLat = centerLat - halfLat
            val maxLat = centerLat + halfLat
            val minLon = centerLon - halfLon
            val maxLon = centerLon + halfLon
            val (origE, origN) = latLonToUtm37S(minLat, minLon)
            return MagadiTownBounds(
                centerLat = centerLat,
                centerLon = centerLon,
                widthM = widthM,
                heightM = heightM,
                areaKm2 = 15.0,
                gridResolutionM = 1.0,
                gridCols = 3000,
                gridRows = 5000,
                totalGridCells = 15_000_000L,
                minLat = minLat,
                maxLat = maxLat,
                minLon = minLon,
                maxLon = maxLon,
                originUtmEast = origE,
                originUtmNorth = origN
            )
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
            val northing = if (lat < 0.0) 10000000.0 + northingRaw else northingRaw
            return easting to northing
        }

        private fun readString(buf: ByteBuffer): String {
            val len = buf.short.toInt() and 0xFFFF
            if (len == 0) return ""
            val bytes = ByteArray(len)
            buf.get(bytes)
            return String(bytes, Charsets.UTF_8)
        }

        fun parseBinaryBytes(bytes: ByteArray): MagadiTownBundle {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4)
            buf.get(magic)
            require(magic.contentEquals("MAGT".toByteArray(Charsets.US_ASCII))) {
                "Invalid MAGT binary header: ${String(magic, Charsets.US_ASCII)}"
            }

            val version = buf.short.toInt() and 0xFFFF
            @Suppress("UNUSED_VARIABLE")
            val headerFlags = buf.short.toInt() and 0xFFFF

            val centerLat = buf.double
            val centerLon = buf.double
            val widthM = buf.double
            val heightM = buf.double
            val minLat = buf.double
            val maxLat = buf.double
            val minLon = buf.double
            val maxLon = buf.double
            val originUtmE = buf.double
            val originUtmN = buf.double

            val bounds = MagadiTownBounds(
                centerLat = centerLat,
                centerLon = centerLon,
                widthM = widthM,
                heightM = heightM,
                areaKm2 = (widthM * heightM) / 1_000_000.0,
                gridResolutionM = 1.0,
                gridCols = widthM.roundToInt(),
                gridRows = heightM.roundToInt(),
                totalGridCells = widthM.roundToLong() * heightM.roundToLong(),
                minLat = minLat,
                maxLat = maxLat,
                minLon = minLon,
                maxLon = maxLon,
                originUtmEast = originUtmE,
                originUtmNorth = originUtmN
            )

            val placeName = readString(buf)
            val extractedAtIso = readString(buf)
            val osmSourceUrl = readString(buf)
            val demSourceUrl = readString(buf)

            val demResolutionM = buf.float
            val lakeLevelAslM = buf.float
            val demMin = buf.float
            val demMax = buf.float
            val demMean = buf.float

            val demSrcName = readString(buf)
            val demCols = buf.int
            val demRows = buf.int
            val demGridRes = buf.float
            val gridMin = buf.float
            val gridMax = buf.float
            val gridMean = buf.float
            val demElevs = FloatArray(demCols * demRows)
            for (i in demElevs.indices) {
                demElevs[i] = buf.float
            }
            val demGrid = DemControlGrid(
                source = demSrcName,
                nativeResolutionM = demGridRes,
                cols = demCols,
                rows = demRows,
                elevationsM = demElevs,
                minElevM = gridMin,
                maxElevM = gridMax,
                meanElevM = gridMean
            )

            val latSpan = maxLat - minLat
            val lonSpan = maxLon - minLon
            fun coordFromLocal(xM: Float, yM: Float): MagadiGeoCoord {
                val lat = minLat + (yM / heightM) * latSpan
                val lon = minLon + (xM / widthM) * lonSpan
                val (ue, un) = latLonToUtm37S(lat, lon)
                return MagadiGeoCoord(
                    lat = lat,
                    lon = lon,
                    xM = xM,
                    yM = yM,
                    utmEast = ue,
                    utmNorth = un,
                    cellCol = xM.toInt().coerceIn(0, 2999),
                    cellRow = yM.toInt().coerceIn(0, 4999)
                )
            }

            val roadCount = buf.int
            val roads = ArrayList<ExtractedRoadWay>(roadCount)
            var totalRoadLengthM = 0.0
            for (i in 0 until roadCount) {
                val wid = buf.long
                val rname = readString(buf)
                val ref = readString(buf)
                val htype = readString(buf)
                val surface = readString(buf)
                val lanes = buf.get().toInt() and 0xFF
                val rflags = buf.get().toInt() and 0xFF
                val widthR = buf.float
                val lengthM = buf.float
                val ptCount = buf.int
                val nodes = ArrayList<MagadiGeoCoord>(ptCount)
                for (k in 0 until ptCount) {
                    val xm = buf.float
                    val ym = buf.float
                    nodes.add(coordFromLocal(xm, ym))
                }
                totalRoadLengthM += lengthM
                roads.add(
                    ExtractedRoadWay(
                        osmId = wid,
                        name = rname,
                        highwayType = htype,
                        surface = surface,
                        lanes = lanes,
                        oneWay = (rflags and 1) != 0,
                        widthM = widthR,
                        lengthM = lengthM,
                        nodes = nodes,
                        ref = ref,
                        isBridge = (rflags and 2) != 0,
                        isRoundabout = (rflags and 4) != 0
                    )
                )
            }

            val bldgCount = buf.int
            val buildings = ArrayList<ExtractedBuilding>(bldgCount)
            var totalBuildingArea = 0.0
            for (i in 0 until bldgCount) {
                val bid = buf.long
                val bname = readString(buf)
                val btype = readString(buf)
                val amenity = readString(buf)
                val levels = (buf.get().toInt() and 0xFF).coerceAtLeast(1)
                val heightM = buf.float
                val elevM = buf.float
                val areaM2 = buf.float
                val perimM = buf.float
                val cx = buf.float
                val cy = buf.float
                val ptCount = buf.int
                val poly = ArrayList<MagadiGeoCoord>(ptCount)
                for (k in 0 until ptCount) {
                    val xm = buf.float
                    val ym = buf.float
                    poly.add(coordFromLocal(xm, ym))
                }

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
                var fencePoly: List<MagadiGeoCoord> = emptyList()
                var hasGate = false
                var gateType = "NONE"
                var gateWidthM = 0f
                var gateAngleRad = 0f
                var gateCoord: MagadiGeoCoord? = null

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
                    parentName = readString(buf)
                    fenceHeightM = buf.float
                    val fencePtCount = buf.short.toInt() and 0xFFFF
                    val fPts = ArrayList<MagadiGeoCoord>(fencePtCount)
                    for (k in 0 until fencePtCount) {
                        val fx = buf.float
                        val fy = buf.float
                        fPts.add(coordFromLocal(fx, fy))
                    }
                    gateWidthM = buf.float
                    gateAngleRad = buf.float
                    val gx = buf.float
                    val gy = buf.float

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
                    gateCoord = if (hasGate) coordFromLocal(gx, gy) else null
                }

                totalBuildingArea += areaM2
                buildings.add(
                    ExtractedBuilding(
                        osmId = bid,
                        name = bname,
                        buildingType = btype,
                        amenity = amenity,
                        levels = levels,
                        heightM = heightM,
                        centroid = coordFromLocal(cx, cy),
                        elevM = elevM,
                        footprintAreaM2 = areaM2,
                        perimeterM = perimM,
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

            val waterCount = buf.int
            val waters = ArrayList<ExtractedWaterPolygon>(waterCount)
            for (i in 0 until waterCount) {
                val wid = buf.long
                val wname = readString(buf)
                val wtype = readString(buf)
                val meanElev = buf.float
                val ptCount = buf.int
                val pts = ArrayList<MagadiGeoCoord>(ptCount)
                for (k in 0 until ptCount) {
                    pts.add(coordFromLocal(buf.float, buf.float))
                }
                waters.add(
                    ExtractedWaterPolygon(
                        osmId = wid,
                        name = wname,
                        waterType = wtype,
                        polygon = pts,
                        meanElevM = meanElev
                    )
                )
            }

            val poiCount = buf.int
            val pois = ArrayList<ExtractedPoiMetadata>(poiCount)
            for (i in 0 until poiCount) {
                val nid = buf.long
                val pname = readString(buf)
                val cat = readString(buf)
                val xm = buf.float
                val ym = buf.float
                val elev = buf.float
                pois.add(
                    ExtractedPoiMetadata(
                        osmId = nid,
                        name = pname,
                        category = cat,
                        coord = coordFromLocal(xm, ym),
                        elevM = elev
                    )
                )
            }

            val waterways = if (version >= 3 && buf.remaining() >= 4) {
                val wwCount = buf.int
                val list = ArrayList<ExtractedWaterway>(wwCount)
                for (i in 0 until wwCount) {
                    val wid = buf.long
                    val wname = readString(buf)
                    val wtype = readString(buf)
                    val wflags = buf.get().toInt() and 0xFF
                    val wwidth = buf.float
                    val wlen = buf.float
                    val ptCount = buf.int
                    val wnodes = ArrayList<MagadiGeoCoord>(ptCount)
                    for (k in 0 until ptCount) {
                        wnodes.add(coordFromLocal(buf.float, buf.float))
                    }
                    list.add(
                        ExtractedWaterway(
                            osmId = wid,
                            name = wname,
                            waterwayType = wtype,
                            widthM = wwidth,
                            lengthM = wlen,
                            isIntermittent = (wflags and 1) != 0,
                            isTunnel = (wflags and 2) != 0,
                            nodes = wnodes
                        )
                    )
                }
                list
            } else {
                emptyList()
            }

            val metadata = MagadiTownMetadata(
                placeName = placeName,
                extractedAtIso = extractedAtIso,
                osmSourceUrl = osmSourceUrl,
                demSourceUrl = demSourceUrl,
                demResolutionM = demResolutionM,
                lakeLevelAslM = lakeLevelAslM,
                isLiveExtracted = false,
                roadCount = roads.size,
                totalRoadLengthKm = (totalRoadLengthM / 1000.0).toFloat(),
                buildingCount = buildings.size,
                totalBuildingFootprintM2 = totalBuildingArea.toFloat(),
                waterCount = waters.size,
                waterwayCount = waterways.size,
                poiCount = pois.size,
                elevMinM = demMin,
                elevMaxM = demMax,
                elevMeanM = demMean,
                isBinaryServed = true
            )

            return MagadiTownBundle(
                bounds = bounds,
                metadata = metadata,
                demGrid = demGrid,
                roads = roads,
                buildings = buildings,
                pois = pois,
                waterPolygons = waters,
                waterways = waterways
            )
        }
    }
}
