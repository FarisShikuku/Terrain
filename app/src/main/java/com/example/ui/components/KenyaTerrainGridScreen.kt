package com.example.ui.components

import android.annotation.SuppressLint
import android.content.Intent
import android.widget.Toast
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.lifecycle.viewmodel.compose.viewModel
import org.json.JSONArray
import org.json.JSONObject
import com.example.ui.theme.*
import com.example.viewmodel.A8CorridorViewModel
import com.example.viewmodel.LangataRoadViewModel
import com.example.viewmodel.MombasaBlocksViewModel

data class RoadCorridorPoint(
    val distM: Float,
    val chainageKm: Float,
    val lat: Float,
    val lon: Float,
    val roadElevM: Float,
    val terrainElevM: Float,
    val deltaElevM: Float,
    val gradePct: Float,
    val bearingDeg: Float,
    val leftLat: Float,
    val leftLon: Float,
    val rightLat: Float,
    val rightLon: Float
) {
    val elevM: Float get() = roadElevM
}

data class TerrainContourCurve(
    val elevM: Int,
    val isIndex: Boolean,
    val points: List<Pair<Float, Float>>,
    val labelLon: Float,
    val labelLat: Float
)

data class RoadSegmentUiModel(
    val id: String,
    val num: Int,
    val name: String,
    val desc: String,
    val chainageStart: Float,
    val chainageEnd: Float,
    val elevStart: Float,
    val elevEnd: Float,
    val maxGradePct: Float,
    val maxCutM: Float = 0f,
    val maxFillM: Float = 0f,
    val avgRoadElev: Float = 0f,
    val avgTerrainElev: Float = 0f,
    val points: List<RoadCorridorPoint>,
    val landmarks: List<String>,
    val contours: List<TerrainContourCurve> = emptyList(),
    val corridorHull: List<Pair<Float, Float>> = emptyList()
)

data class TerrainChunkUiModel(
    val id: String,
    val col: Int,
    val row: Int,
    val elevMin: Float,
    val elevMax: Float,
    val hasRoad: Boolean,
    val roadSegments: Int,
    val latMin: Float,
    val latMax: Float,
    val lonMin: Float,
    val lonMax: Float,
    val surfaces: String
)

enum class KenyaGridTab(val label: String, val icon: String) {
    MAGADI_TOWN_3X5("🏙️ Magadi Town 3×5km (1m)", "magadi_town"),
    C58_CORRIDOR_3KM("🛣️ Route C58 ±1.5km Map", "c58_corridor"),
    LANGATA_CORRIDOR_3KM("🛣️ Lang'ata ±1.5km Map", "langata_corridor"),
    MOMBASA_BLOCKS("🏝️ Mombasa County (1m)", "mombasa_county"),
    A8_CORRIDOR_3KM("🛣️ Route A8 Mombasa–Malaba", "a8_corridor"),
    ROAD_CORRIDOR("🛣️ Road & Chunks Visualizer", "corridor"),
    ELEVATION_2D_PROFILE("📈 2D Elevation Profile", "profile"),
    TERRAIN_CHUNKS_5X5("🧩 25 Terrain Chunks", "chunks"),
    BINARY_INSPECTOR("⚡ Direct Binary Formats", "binary")
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun KenyaTerrainGridScreen(
    modifier: Modifier = Modifier,
    isFullScreenMap: Boolean = false,
    onToggleFullScreenMap: ((Boolean) -> Unit)? = null
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    var activeTab by remember { mutableStateOf(KenyaGridTab.ROAD_CORRIDOR) }
    var copyNotice by remember { mutableStateOf<String?>(null) }
    var selectedChunkId by remember { mutableStateOf("chunk_00_00") }
    var scrubbedProfileKm by remember { mutableFloatStateOf(32.5f) }

    val terrainChunks = remember {
        listOf(
            TerrainChunkUiModel("chunk_00_00", 0, 0, 590.0f, 746.7f, true, 187, -1.90f, -1.81f, 36.25f, 36.34f, "trona_soda_crust, alkaline_mud, savannah_scrub"),
            TerrainChunkUiModel("chunk_01_00", 1, 0, 605.8f, 840.0f, true, 77, -1.90f, -1.81f, 36.34f, 36.43f, "savannah_scrub, basalt_rock"),
            TerrainChunkUiModel("chunk_02_00", 2, 0, 694.8f, 1008.3f, false, 0, -1.90f, -1.81f, 36.43f, 36.52f, "acacia_bush, rift_scarp"),
            TerrainChunkUiModel("chunk_03_00", 3, 0, 820.6f, 1023.0f, false, 0, -1.90f, -1.81f, 36.52f, 36.61f, "rift_valley_floor, sand_wash"),
            TerrainChunkUiModel("chunk_04_00", 4, 0, 900.6f, 1236.9f, false, 0, -1.90f, -1.81f, 36.61f, 36.70f, "eastern_escarpment_foot"),

            TerrainChunkUiModel("chunk_00_01", 0, 1, 639.3f, 938.3f, false, 0, -1.81f, -1.72f, 36.25f, 36.34f, "alkaline_flats, volcanic_crust"),
            TerrainChunkUiModel("chunk_01_01", 1, 1, 713.3f, 1433.1f, true, 192, -1.81f, -1.72f, 36.34f, 36.43f, "savannah_scrub, olorgesailie_sediments"),
            TerrainChunkUiModel("chunk_02_01", 2, 1, 840.0f, 1499.2f, true, 62, -1.81f, -1.72f, 36.43f, 36.52f, "tinga_savannah, gravel_shoulders"),
            TerrainChunkUiModel("chunk_03_01", 3, 1, 981.3f, 1309.5f, false, 0, -1.81f, -1.72f, 36.52f, 36.61f, "cinder_cones, pastoral_plain"),
            TerrainChunkUiModel("chunk_04_01", 4, 1, 1023.0f, 1448.5f, false, 0, -1.81f, -1.72f, 36.61f, 36.70f, "fault_scarp_ridge"),

            TerrainChunkUiModel("chunk_00_02", 0, 2, 757.8f, 1056.6f, false, 0, -1.72f, -1.63f, 36.25f, 36.34f, "western_fault_trough"),
            TerrainChunkUiModel("chunk_01_02", 1, 2, 938.3f, 1560.9f, false, 0, -1.72f, -1.63f, 36.34f, 36.43f, "volcanic_plateau"),
            TerrainChunkUiModel("chunk_02_02", 2, 2, 974.0f, 1627.2f, true, 177, -1.72f, -1.63f, 36.43f, 36.52f, "oltepesi_plain, acacia_woodland"),
            TerrainChunkUiModel("chunk_03_02", 3, 2, 1146.2f, 1409.3f, true, 49, -1.72f, -1.63f, 36.52f, 36.61f, "kisamis_valley_floor"),
            TerrainChunkUiModel("chunk_04_02", 4, 2, 1227.2f, 1590.0f, false, 0, -1.72f, -1.63f, 36.61f, 36.70f, "escarpment_shelf"),

            TerrainChunkUiModel("chunk_00_03", 0, 3, 902.8f, 1168.4f, false, 0, -1.63f, -1.54f, 36.25f, 36.34f, "rift_depression_slopes"),
            TerrainChunkUiModel("chunk_01_03", 1, 3, 1046.6f, 1346.6f, false, 0, -1.63f, -1.54f, 36.34f, 36.43f, "lava_flows_basalt"),
            TerrainChunkUiModel("chunk_02_03", 2, 3, 1215.5f, 1475.8f, false, 0, -1.63f, -1.54f, 36.43f, 36.52f, "olepolos_valleys"),
            TerrainChunkUiModel("chunk_03_03", 3, 3, 1242.7f, 1557.3f, true, 194, -1.63f, -1.54f, 36.52f, 36.61f, "corner_baridi_hairpins, rally_stages"),
            TerrainChunkUiModel("chunk_04_03", 4, 3, 1360.9f, 1808.2f, false, 0, -1.63f, -1.54f, 36.61f, 36.70f, "ngong_southern_crest"),

            TerrainChunkUiModel("chunk_00_04", 0, 4, 1028.2f, 1362.5f, false, 0, -1.54f, -1.45f, 36.25f, 36.34f, "remote_rift_hills"),
            TerrainChunkUiModel("chunk_01_04", 1, 4, 1168.4f, 1457.4f, false, 0, -1.54f, -1.45f, 36.34f, 36.43f, "high_ridge_escarpment"),
            TerrainChunkUiModel("chunk_02_04", 2, 4, 1272.9f, 1665.6f, false, 0, -1.54f, -1.45f, 36.43f, 36.52f, "kiserian_foothills"),
            TerrainChunkUiModel("chunk_03_04", 3, 4, 1472.9f, 1737.8f, true, 5, -1.54f, -1.45f, 36.52f, 36.61f, "kiserian_corner_baridi_transit"),
            TerrainChunkUiModel("chunk_04_04", 4, 4, 1557.3f, 1980.0f, true, 267, -1.54f, -1.45f, 36.61f, 36.70f, "corner_baridi_summit_1605m, nairobi_approach")
        )
    }

    var corridorSubView by remember { mutableStateOf("MAP") } // "MAP", "PROFILE", "CHUNKS", "WEBVIEW"
    var selectedSegmentIndex by remember { mutableIntStateOf(-1) } // -1 = whole road
    var activeScrubKm by remember { mutableFloatStateOf(29.6f) }

    val roadSegments = remember {
        try {
            val jsonStr = context.assets.open("terrain_grid/magadi_10km_corridor_segments.json").bufferedReader().use { it.readText() }
            val array = JSONArray(jsonStr)
            (0 until array.length()).map { i ->
                val obj = array.getJSONObject(i)
                val sampleArr = obj.getJSONArray("centerline_sample")
                val pts = (0 until sampleArr.length()).map { j ->
                    val p = sampleArr.getJSONObject(j)
                    val left = p.optJSONObject("left_5km")
                    val right = p.optJSONObject("right_5km")
                    val rElev = p.optDouble("road_elev_m", p.optDouble("elev_m", 1500.0)).toFloat()
                    val tElev = p.optDouble("terrain_elev_m", rElev.toDouble()).toFloat()
                    val dElev = p.optDouble("delta_elev_m", (rElev - tElev).toDouble()).toFloat()
                    RoadCorridorPoint(
                        distM = p.optDouble("dist_m", (p.getDouble("chainage_km") * 1000.0)).toFloat(),
                        chainageKm = p.getDouble("chainage_km").toFloat(),
                        lat = p.getDouble("lat").toFloat(),
                        lon = p.getDouble("lon").toFloat(),
                        roadElevM = rElev,
                        terrainElevM = tElev,
                        deltaElevM = dElev,
                        gradePct = p.optDouble("grade_pct", 0.0).toFloat(),
                        bearingDeg = p.optDouble("bearing_deg", 0.0).toFloat(),
                        leftLat = left?.optDouble("lat", p.getDouble("lat"))?.toFloat() ?: p.getDouble("lat").toFloat(),
                        leftLon = left?.optDouble("lon", p.getDouble("lon"))?.toFloat() ?: p.getDouble("lon").toFloat(),
                        rightLat = right?.optDouble("lat", p.getDouble("lat"))?.toFloat() ?: p.getDouble("lat").toFloat(),
                        rightLon = right?.optDouble("lon", p.getDouble("lon"))?.toFloat() ?: p.getDouble("lon").toFloat()
                    )
                }
                val lmArr = obj.optJSONArray("landmarks")
                val lmList = if (lmArr != null) (0 until lmArr.length()).map { lmArr.getString(it) } else emptyList()
                val cntArr = obj.optJSONArray("contours")
                val cntList = if (cntArr != null) {
                    (0 until cntArr.length()).map { ci ->
                        val cObj = cntArr.getJSONObject(ci)
                        val elevM = cObj.getInt("elevation_m")
                        val isIndex = cObj.optBoolean("is_index", cObj.optBoolean("is_index_contour", false))
                        val ptsArr = cObj.optJSONArray("points")
                        val curvePts = if (ptsArr != null) {
                            (0 until ptsArr.length()).map { pi ->
                                val ptArr = ptsArr.getJSONArray(pi)
                                Pair(ptArr.getDouble(0).toFloat(), ptArr.getDouble(1).toFloat())
                            }
                        } else emptyList()
                        val lPosArr = cObj.optJSONArray("label_pos")
                        val lLon = if (lPosArr != null && lPosArr.length() >= 2) lPosArr.getDouble(0).toFloat() else cObj.optDouble("label_lon", curvePts.firstOrNull()?.first?.toDouble() ?: 36.5).toFloat()
                        val lLat = if (lPosArr != null && lPosArr.length() >= 2) lPosArr.getDouble(1).toFloat() else cObj.optDouble("label_lat", curvePts.firstOrNull()?.second?.toDouble() ?: -1.5).toFloat()
                        TerrainContourCurve(
                            elevM = elevM,
                            isIndex = isIndex,
                            points = curvePts,
                            labelLon = lLon,
                            labelLat = lLat
                        )
                    }
                } else emptyList()
                val hullArr = obj.optJSONArray("corridor_hull")
                val hullPts = if (hullArr != null) {
                    (0 until hullArr.length()).map { hi ->
                        val pt = hullArr.getJSONArray(hi)
                        Pair(pt.getDouble(0).toFloat(), pt.getDouble(1).toFloat())
                    }
                } else emptyList()
                RoadSegmentUiModel(
                    id = obj.getString("segment_id"),
                    num = obj.getInt("segment_num"),
                    name = obj.getString("name"),
                    desc = obj.getString("description"),
                    chainageStart = obj.getDouble("chainage_start_km").toFloat(),
                    chainageEnd = obj.getDouble("chainage_end_km").toFloat(),
                    elevStart = obj.getDouble("elev_start").toFloat(),
                    elevEnd = obj.getDouble("elev_end").toFloat(),
                    maxGradePct = obj.getDouble("max_grade_pct").toFloat(),
                    maxCutM = obj.optDouble("max_cut_m", 0.0).toFloat(),
                    maxFillM = obj.optDouble("max_fill_m", 0.0).toFloat(),
                    avgRoadElev = obj.optDouble("avg_road_elev", obj.getDouble("elev_start")).toFloat(),
                    avgTerrainElev = obj.optDouble("avg_terrain_elev", obj.getDouble("elev_start")).toFloat(),
                    points = pts,
                    landmarks = lmList,
                    contours = cntList,
                    corridorHull = hullPts
                )
            }
        } catch (e: Exception) {
            emptyList<RoadSegmentUiModel>()
        }
    }

    val allRoadPoints = remember(roadSegments) {
        roadSegments.flatMap { it.points }
    }

    val keyLandmarks = remember {
        listOf(
            Triple(36.7568f, -1.3492f, "Galleria (2013m)"),
            Triple(36.6927f, -1.3748f, "Rongai (1898m)"),
            Triple(36.6773f, -1.4397f, "Kiserian (1727m)"),
            Triple(36.6298f, -1.4723f, "Baridi Crest (1605m)"),
            Triple(36.5850f, -1.5347f, "Olepolos (1408m)"),
            Triple(36.4670f, -1.5850f, "Kisamis (1409m)"),
            Triple(36.3788f, -1.6373f, "Tinga (1370m)"),
            Triple(36.3705f, -1.7241f, "Olorgesailie (1030m)"),
            Triple(36.3120f, -1.8200f, "Kamukuru (885m)"),
            Triple(36.2846f, -1.9119f, "Magadi (613m)")
        )
    }

    fun exportRoadCorridorHtml() {
        try {
            val cacheFile = File(context.cacheDir, "kenya_road_corridor_10km.html")
            context.assets.open("terrain_grid/kenya_road_corridor_10km.html").use { input ->
                FileOutputStream(cacheFile).use { output ->
                    input.copyTo(output)
                }
            }
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                cacheFile
            )
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/html"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Kenya Magadi Road (B19/C58) 10km Corridor & Contours HTML")
                putExtra(Intent.EXTRA_TEXT, "Real Surveyed Magadi Road: 105,274 1m survey points, 10x 10km segments, 10km width corridor (±5km buffer), and real COP30 DEM contours for driving simulation.")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, "Download / Save 10km Road Corridor HTML")
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
            copyNotice = "✅ 10km Road Corridor HTML (434 KB) — Share / Save sheet launched!"
        } catch (e: Exception) {
            Toast.makeText(context, "Export error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    fun exportRoadCorridorJson() {
        try {
            val cacheFile = File(context.cacheDir, "magadi_10km_corridor_segments.json")
            context.assets.open("terrain_grid/magadi_10km_corridor_segments.json").use { input ->
                FileOutputStream(cacheFile).use { output ->
                    input.copyTo(output)
                }
            }
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                cacheFile
            )
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Kenya Magadi 10km Corridor Segments JSON (Driving Game Engine)")
                putExtra(Intent.EXTRA_TEXT, "10 sequential 10km road segments, real surveyed centerline, ±5km corridor boundaries, and 50m/100m terrain contours.")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, "Export 10km Segments JSON")
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
            copyNotice = "✅ 10km Segments JSON exported (665 KB) — Save/Share sheet launched!"
        } catch (e: Exception) {
            Toast.makeText(context, "Export error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    fun exportRoadRibbonBin() {
        try {
            val cacheFile = File(context.cacheDir, "magadi_road_ribbon.bin")
            context.assets.open("terrain_grid/magadi_road_ribbon.bin").use { input ->
                FileOutputStream(cacheFile).use { output ->
                    input.copyTo(output)
                }
            }
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                cacheFile
            )
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Magadi Road Centerline Ribbon Binary (34 KB)")
                putExtra(Intent.EXTRA_TEXT, "Direct memory-mapped binary: 1,054 centerline points [dist, lon, lat, road_elev, terrain_elev, delta_elev, grade, bearing]. Zero database overhead, instant 0.2ms load time.")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, "Export Road Ribbon Binary (.bin)")
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
            copyNotice = "⚡ Road Ribbon Binary exported (34 KB) — Share / Save launched!"
        } catch (e: Exception) {
            Toast.makeText(context, "Export error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    fun exportTerrainContoursBin() {
        try {
            val cacheFile = File(context.cacheDir, "magadi_terrain_contours_30m.bin")
            context.assets.open("terrain_grid/magadi_terrain_contours_30m.bin").use { input ->
                FileOutputStream(cacheFile).use { output ->
                    input.copyTo(output)
                }
            }
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                cacheFile
            )
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Magadi 10km Terrain 30m Contours Binary (27 KB)")
                putExtra(Intent.EXTRA_TEXT, "Direct binary: 99 continuous curved 2D contour paths [elev, is_index, pt_count, label_lon, label_lat, points...] across 10km lateral corridor. Zero SQLite database overhead.")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, "Export Terrain Contours Binary (.bin)")
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
            copyNotice = "⚡ Terrain Contours Binary exported (27 KB) — Share / Save launched!"
        } catch (e: Exception) {
            Toast.makeText(context, "Export error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    fun exportChunksJson() {
        try {
            val cacheFile = File(context.cacheDir, "magadi_25_terrain_chunks.json")
            context.assets.open("terrain_grid/magadi_25_terrain_chunks.json").use { input ->
                FileOutputStream(cacheFile).use { output ->
                    input.copyTo(output)
                }
            }
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                cacheFile
            )
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Kenya Magadi 25 Terrain Chunks JSON (5×5 Grid)")
                putExtra(Intent.EXTRA_TEXT, "25 Game Terrain Chunks (50km × 50km, 10km × 10km each) with Copernicus DEM elevation bounds, road segment counts, and 11x11 height matrices.")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, "Export 25 Chunks JSON")
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
            copyNotice = "✅ 25 Chunks JSON exported (67 KB) — Save/Share sheet launched!"
        } catch (e: Exception) {
            Toast.makeText(context, "Export error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(DarkBackground)
    ) {
        // Navigation Tabs directly at top (hidden during fullscreen map inspection)
        AnimatedVisibility(visible = !isFullScreenMap) {
            ScrollableTabRow(
                selectedTabIndex = activeTab.ordinal,
                containerColor = DarkSurface,
                contentColor = CyberCyan,
                edgePadding = 6.dp,
                divider = { Divider(color = DarkSurfaceHighlight) }
            ) {
                KenyaGridTab.values().forEach { tab ->
                    Tab(
                        selected = activeTab == tab,
                        onClick = { activeTab = tab },
                        text = {
                            Text(
                                text = tab.label,
                                fontSize = 11.sp,
                                fontWeight = if (activeTab == tab) FontWeight.Bold else FontWeight.Normal,
                                color = if (activeTab == tab) CyberCyan else TextSecondary
                            )
                        }
                    )
                }
            }
        }

        // Active Tab Viewport
        Box(modifier = Modifier.fillMaxSize()) {
            when (activeTab) {
                KenyaGridTab.MAGADI_TOWN_3X5 -> {
                    MagadiTownScreen(
                        modifier = Modifier.fillMaxSize(),
                        isFullScreenMap = isFullScreenMap,
                        onToggleFullScreenMap = onToggleFullScreenMap
                    )
                }
                KenyaGridTab.C58_CORRIDOR_3KM -> {
                    C58CorridorScreen(
                        modifier = Modifier.fillMaxSize(),
                        isFullScreenMap = isFullScreenMap,
                        onToggleFullScreenMap = onToggleFullScreenMap
                    )
                }
                KenyaGridTab.LANGATA_CORRIDOR_3KM -> {
                    C58CorridorScreen(
                        c58ViewModel = viewModel<LangataRoadViewModel>(),
                        modifier = Modifier.fillMaxSize(),
                        isFullScreenMap = isFullScreenMap,
                        onToggleFullScreenMap = onToggleFullScreenMap
                    )
                }
                KenyaGridTab.MOMBASA_BLOCKS -> {
                    MagadiTownScreen(
                        magadiViewModel = viewModel<MombasaBlocksViewModel>(),
                        modifier = Modifier.fillMaxSize(),
                        isFullScreenMap = isFullScreenMap,
                        onToggleFullScreenMap = onToggleFullScreenMap
                    )
                }
                KenyaGridTab.A8_CORRIDOR_3KM -> {
                    A8CorridorScreen(
                        a8ViewModel = viewModel<A8CorridorViewModel>(),
                        modifier = Modifier.fillMaxSize(),
                        isFullScreenMap = isFullScreenMap,
                        onToggleFullScreenMap = onToggleFullScreenMap
                    )
                }
                KenyaGridTab.ROAD_CORRIDOR -> {
                    // TAB: Real Surveyed Road Corridor, 2D Elevation Graph & 25 Terrain Chunks
                    val currentScrubPoint = remember(activeScrubKm, allRoadPoints) {
                        allRoadPoints.minByOrNull { kotlin.math.abs(it.chainageKm - activeScrubKm) } ?: allRoadPoints.firstOrNull()
                    }
                    val activeSegment = remember(selectedSegmentIndex, roadSegments) {
                        if (selectedSegmentIndex in roadSegments.indices) roadSegments[selectedSegmentIndex] else null
                    }
                    val textPaintGrid = remember {
                        Paint().apply {
                            color = android.graphics.Color.argb(120, 255, 255, 255)
                            textSize = 20f
                            typeface = Typeface.MONOSPACE
                        }
                    }
                    val textPaintChunk = remember {
                        Paint().apply {
                            color = android.graphics.Color.argb(180, 179, 136, 255)
                            textSize = 22f
                            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                        }
                    }
                    val textPaintMilestone = remember {
                        Paint().apply {
                            color = android.graphics.Color.argb(240, 0, 229, 255)
                            textSize = 22f
                            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                        }
                    }
                    val textPaintLandmark = remember {
                        Paint().apply {
                            color = android.graphics.Color.argb(250, 255, 255, 255)
                            textSize = 22f
                            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                        }
                    }
                    val textPaintIndexContour = remember {
                        Paint().apply {
                            color = android.graphics.Color.argb(230, 255, 214, 0)
                            textSize = 18f
                            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                        }
                    }
                    val textPaintInterContour = remember {
                        Paint().apply {
                            color = android.graphics.Color.argb(180, 0, 229, 255)
                            textSize = 16f
                            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
                        }
                    }

                    Column(modifier = Modifier.fillMaxSize()) {
                        // Top Command Bar
                        Surface(
                            color = DarkSurface,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
                                // 1. Sub-View Switcher Pills
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val subViews = listOf(
                                        "MAP" to "🛣️ 2D Road & Contours Map",
                                        "GRID_1M" to "🏗️ 1m Grid & Assets",
                                        "PROFILE" to "📈 2D Elevation Graph",
                                        "CHUNKS" to "🧩 25 Terrain Chunks",
                                        "WEBVIEW" to "🌐 2D Road Contours HTML"
                                    )
                                    subViews.forEach { (mode, label) ->
                                        val isSel = (corridorSubView == mode)
                                        Surface(
                                            color = if (isSel) CyberCyan else DarkSurfaceHighlight,
                                            shape = RoundedCornerShape(16.dp),
                                            modifier = Modifier
                                                .height(28.dp)
                                                .clickable { corridorSubView = mode }
                                        ) {
                                            Text(
                                                text = label,
                                                fontSize = 11.sp,
                                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                                                color = if (isSel) Color.Black else TextSecondary,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                            )
                                        }
                                    }
                                }

                                // 2. Segment Filter Chips Row
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp)
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Surface(
                                        color = if (selectedSegmentIndex == -1) CyberCyan else Color(0x2200E5FF),
                                        shape = RoundedCornerShape(4.dp),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, CyberCyan),
                                        modifier = Modifier.clickable { selectedSegmentIndex = -1 }
                                    ) {
                                        Text(
                                            "WHOLE (105KM)",
                                            fontSize = 9.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (selectedSegmentIndex == -1) Color.Black else CyberCyan,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                        )
                                    }
                                    roadSegments.forEachIndexed { idx, seg ->
                                        val isSel = (selectedSegmentIndex == idx)
                                        Surface(
                                            color = if (isSel) NeonLime else DarkSurfaceHighlight,
                                            shape = RoundedCornerShape(4.dp),
                                            border = androidx.compose.foundation.BorderStroke(1.dp, if (isSel) NeonLime else Color(0x33FFFFFF)),
                                            modifier = Modifier.clickable { selectedSegmentIndex = idx }
                                        ) {
                                            Text(
                                                "Seg ${seg.num}: ${seg.name.take(12)}",
                                                fontSize = 9.sp,
                                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                                                color = if (isSel) Color.Black else TextPrimary,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 3.dp)
                                            )
                                        }
                                    }
                                }

                                // 3. Fast Action Exports
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp)
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Button(
                                        onClick = { exportRoadCorridorHtml() },
                                        colors = ButtonDefaults.buttonColors(containerColor = NeonLime),
                                        modifier = Modifier.height(28.dp),
                                        contentPadding = PaddingValues(horizontal = 8.dp)
                                    ) {
                                        Text("🌐 HTML (2.6 MB)", fontSize = 10.sp, color = Color.Black, fontWeight = FontWeight.Black)
                                    }
                                    Button(
                                        onClick = { exportRoadRibbonBin() },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFD600)),
                                        modifier = Modifier.height(28.dp),
                                        contentPadding = PaddingValues(horizontal = 8.dp)
                                    ) {
                                        Text("⚡ Road Ribbon .BIN (33 KB)", fontSize = 10.sp, color = Color.Black, fontWeight = FontWeight.Bold)
                                    }
                                    Button(
                                        onClick = { exportTerrainContoursBin() },
                                        colors = ButtonDefaults.buttonColors(containerColor = CyberCyan),
                                        modifier = Modifier.height(28.dp),
                                        contentPadding = PaddingValues(horizontal = 8.dp)
                                    ) {
                                        Text("⚡ Contours .BIN (69 KB)", fontSize = 10.sp, color = Color.Black, fontWeight = FontWeight.Bold)
                                    }
                                    Button(
                                        onClick = {
                                            try {
                                                val cacheFile = File(context.cacheDir, "magadi_1m_grid_segments.bin")
                                                context.assets.open("terrain_grid/magadi_1m_grid_segments.bin").use { input ->
                                                    FileOutputStream(cacheFile).use { output -> input.copyTo(output) }
                                                }
                                                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", cacheFile)
                                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                                    type = "application/octet-stream"
                                                    putExtra(Intent.EXTRA_STREAM, uri)
                                                    putExtra(Intent.EXTRA_SUBJECT, "Kenya Magadi Road 1-Meter Spatial Grid Binary (3.2 MB)")
                                                    putExtra(Intent.EXTRA_TEXT, "105,274 1m surveyed grid stations across 10 segments with UTM coordinates, local Cartesian offsets, and asset slots. Zero SQLite database.")
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                val chooser = Intent.createChooser(sendIntent, "Export 1m Grid Binary (.bin)")
                                                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                context.startActivity(chooser)
                                                copyNotice = "⚡ 1m Grid Binary exported (3.2 MB) — Save/Share launched!"
                                            } catch (e: Exception) {
                                                Toast.makeText(context, "Export error: ${e.message}", Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = NeonLime),
                                        modifier = Modifier.height(28.dp),
                                        contentPadding = PaddingValues(horizontal = 8.dp)
                                    ) {
                                        Text("⚡ 1m Grid .BIN (3.2 MB)", fontSize = 10.sp, color = Color.Black, fontWeight = FontWeight.Bold)
                                    }
                                    Button(
                                        onClick = { exportRoadCorridorJson() },
                                        colors = ButtonDefaults.buttonColors(containerColor = LaserOrange),
                                        modifier = Modifier.height(28.dp),
                                        contentPadding = PaddingValues(horizontal = 8.dp)
                                    ) {
                                        Text("💾 10km JSON (1.1 MB)", fontSize = 10.sp, color = Color.Black, fontWeight = FontWeight.Bold)
                                    }
                                    Button(
                                        onClick = { exportChunksJson() },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB388FF)),
                                        modifier = Modifier.height(28.dp),
                                        contentPadding = PaddingValues(horizontal = 8.dp)
                                    ) {
                                        Text("🧩 25 Chunks JSON (2.8 MB)", fontSize = 10.sp, color = Color.Black, fontWeight = FontWeight.Bold)
                                    }
                                }

                                if (copyNotice != null) {
                                    Text(
                                        text = copyNotice!!,
                                        fontSize = 10.sp,
                                        color = NeonLime,
                                        fontFamily = FontFamily.Monospace,
                                        modifier = Modifier.padding(top = 2.dp)
                                    )
                                }
                            }
                        }

                        // Main Content Area based on sub-view mode
                        when (corridorSubView) {
                            "MAP" -> {
                                Column(modifier = Modifier.fillMaxSize().background(Color(0xFF06090E))) {
                                    // Interactive Geodetic Canvas
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .weight(1f)
                                            .pointerInput(selectedSegmentIndex, allRoadPoints) {
                                                detectTapGestures { offset ->
                                                    // Map tap to closest road chainage point
                                                    val w = size.width.toFloat()
                                                    val h = size.height.toFloat()
                                                    var minLon = 36.22f; var maxLon = 36.80f; var minLat = -1.95f; var maxLat = -1.32f
                                                    if (selectedSegmentIndex in roadSegments.indices) {
                                                        val segPts = roadSegments[selectedSegmentIndex].points
                                                        if (segPts.isNotEmpty()) {
                                                            val allLon = segPts.flatMap { listOf(it.lon, it.leftLon, it.rightLon) }
                                                            val allLat = segPts.flatMap { listOf(it.lat, it.leftLat, it.rightLat) }
                                                            val bMinLon = allLon.minOrNull() ?: 36.22f
                                                            val bMaxLon = allLon.maxOrNull() ?: 36.80f
                                                            val bMinLat = allLat.minOrNull() ?: -1.95f
                                                            val bMaxLat = allLat.maxOrNull() ?: -1.32f
                                                            val pLon = (bMaxLon - bMinLon).coerceAtLeast(0.02f) * 0.12f
                                                            val pLat = (bMaxLat - bMinLat).coerceAtLeast(0.02f) * 0.12f
                                                            minLon = bMinLon - pLon; maxLon = bMaxLon + pLon
                                                            minLat = bMinLat - pLat; maxLat = bMaxLat + pLat
                                                        }
                                                    }
                                                    val clickedLon = minLon + (offset.x - 20f) / (w - 40f) * (maxLon - minLon)
                                                    val clickedLat = maxLat - (offset.y - 20f) / (h - 40f) * (maxLat - minLat)
                                                    val closest = allRoadPoints.minByOrNull {
                                                        val dLon = it.lon - clickedLon
                                                        val dLat = it.lat - clickedLat
                                                        dLon * dLon + dLat * dLat
                                                    }
                                                    if (closest != null) {
                                                        activeScrubKm = closest.chainageKm
                                                    }
                                                }
                                            }
                                            .pointerInput(selectedSegmentIndex, allRoadPoints) {
                                                detectDragGestures { change, _ ->
                                                    val w = size.width.toFloat()
                                                    val h = size.height.toFloat()
                                                    var minLon = 36.22f; var maxLon = 36.80f; var minLat = -1.95f; var maxLat = -1.32f
                                                    if (selectedSegmentIndex in roadSegments.indices) {
                                                        val segPts = roadSegments[selectedSegmentIndex].points
                                                        if (segPts.isNotEmpty()) {
                                                            val allLon = segPts.flatMap { listOf(it.lon, it.leftLon, it.rightLon) }
                                                            val allLat = segPts.flatMap { listOf(it.lat, it.leftLat, it.rightLat) }
                                                            val bMinLon = allLon.minOrNull() ?: 36.22f
                                                            val bMaxLon = allLon.maxOrNull() ?: 36.80f
                                                            val bMinLat = allLat.minOrNull() ?: -1.95f
                                                            val bMaxLat = allLat.maxOrNull() ?: -1.32f
                                                            val pLon = (bMaxLon - bMinLon).coerceAtLeast(0.02f) * 0.12f
                                                            val pLat = (bMaxLat - bMinLat).coerceAtLeast(0.02f) * 0.12f
                                                            minLon = bMinLon - pLon; maxLon = bMaxLon + pLon
                                                            minLat = bMinLat - pLat; maxLat = bMaxLat + pLat
                                                        }
                                                    }
                                                    val clickedLon = minLon + (change.position.x - 20f) / (w - 40f) * (maxLon - minLon)
                                                    val clickedLat = maxLat - (change.position.y - 20f) / (h - 40f) * (maxLat - minLat)
                                                    val closest = allRoadPoints.minByOrNull {
                                                        val dLon = it.lon - clickedLon
                                                        val dLat = it.lat - clickedLat
                                                        dLon * dLon + dLat * dLat
                                                    }
                                                    if (closest != null) {
                                                        activeScrubKm = closest.chainageKm
                                                    }
                                                }
                                            }
                                    ) {
                                        Canvas(modifier = Modifier.fillMaxSize()) {
                                            val w = size.width
                                            val h = size.height

                                            var minLon = 36.22f; var maxLon = 36.80f; var minLat = -1.95f; var maxLat = -1.32f
                                            if (selectedSegmentIndex in roadSegments.indices) {
                                                val seg = roadSegments[selectedSegmentIndex]
                                                if (seg.points.isNotEmpty()) {
                                                    val allPointsLon = seg.points.flatMap { listOf(it.lon, it.leftLon, it.rightLon) }
                                                    val allPointsLat = seg.points.flatMap { listOf(it.lat, it.leftLat, it.rightLat) }
                                                    val baseMinLon = allPointsLon.minOrNull() ?: 36.22f
                                                    val baseMaxLon = allPointsLon.maxOrNull() ?: 36.80f
                                                    val baseMinLat = allPointsLat.minOrNull() ?: -1.95f
                                                    val baseMaxLat = allPointsLat.maxOrNull() ?: -1.32f
                                                    val padLon = (baseMaxLon - baseMinLon).coerceAtLeast(0.02f) * 0.12f
                                                    val padLat = (baseMaxLat - baseMinLat).coerceAtLeast(0.02f) * 0.12f
                                                    minLon = baseMinLon - padLon
                                                    maxLon = baseMaxLon + padLon
                                                    minLat = baseMinLat - padLat
                                                    maxLat = baseMaxLat + padLat
                                                }
                                            }

                                            val dLon = maxLon - minLon
                                            val dLat = maxLat - minLat
                                            val scale = minOf((w - 40f) / dLon, (h - 40f) / dLat)
                                            val cx = 20f + (w - 40f - dLon * scale) / 2f
                                            val cy = 20f + (h - 40f - dLat * scale) / 2f

                                            fun toScreen(lon: Float, lat: Float): Offset {
                                                val sx = cx + (lon - minLon) * scale
                                                val sy = cy + (maxLat - lat) * scale
                                                return Offset(sx, sy)
                                            }

                                            // 1. Coordinate Grid Lines
                                            var gridLat = -1.90f
                                            while (gridLat <= -1.30f) {
                                                if (gridLat in minLat..maxLat) {
                                                    val y = toScreen(minLon, gridLat).y
                                                    drawLine(Color(0x18FFFFFF), Offset(0f, y), Offset(w, y), 1f)
                                                    drawContext.canvas.nativeCanvas.drawText("%.2f°S".format(gridLat), 8f, y - 4f, textPaintGrid)
                                                }
                                                gridLat += 0.10f
                                            }
                                            var gridLon = 36.30f
                                            while (gridLon <= 36.80f) {
                                                if (gridLon in minLon..maxLon) {
                                                    val x = toScreen(gridLon, minLat).x
                                                    drawLine(Color(0x18FFFFFF), Offset(x, 0f), Offset(x, h), 1f)
                                                    drawContext.canvas.nativeCanvas.drawText("%.2f°E".format(gridLon), x + 4f, h - 8f, textPaintGrid)
                                                }
                                                gridLon += 0.10f
                                            }

                                            // 2. Draw 25 Game Terrain Chunks (5×5 Grid)
                                            terrainChunks.forEach { ch ->
                                                val p1 = toScreen(ch.lonMin, ch.latMax)
                                                val p2 = toScreen(ch.lonMax, ch.latMin)
                                                val rw = p2.x - p1.x
                                                val rh = p2.y - p1.y
                                                val isChunkSel = (ch.id == selectedChunkId)

                                                if (isChunkSel) {
                                                    drawRect(Color(0x28B388FF), p1, androidx.compose.ui.geometry.Size(rw, rh))
                                                    drawRect(Color(0xFFB388FF), p1, androidx.compose.ui.geometry.Size(rw, rh), style = Stroke(2.5f))
                                                } else if (ch.hasRoad) {
                                                    drawRect(Color(0x0E00E5FF), p1, androidx.compose.ui.geometry.Size(rw, rh))
                                                    drawRect(Color(0x4400E5FF), p1, androidx.compose.ui.geometry.Size(rw, rh), style = Stroke(1.2f))
                                                } else {
                                                    drawRect(Color(0x06FFFFFF), p1, androidx.compose.ui.geometry.Size(rw, rh))
                                                    drawRect(Color(0x18FFFFFF), p1, androidx.compose.ui.geometry.Size(rw, rh), style = Stroke(0.8f))
                                                }
                                                // Chunk Label
                                                drawContext.canvas.nativeCanvas.drawText(
                                                    "${ch.col},${ch.row}",
                                                    p1.x + 6f,
                                                    p1.y + 22f,
                                                    textPaintChunk
                                                )
                                            }

                                            // 3. Draw 10km Surface Corridor Ribbon (Smooth continuous envelope, ZERO criss-crossing diagonals)
                                            roadSegments.forEachIndexed { sIdx, seg ->
                                                if (selectedSegmentIndex == -1 || selectedSegmentIndex == sIdx) {
                                                    val isSel = (selectedSegmentIndex == sIdx)
                                                    if (seg.points.size > 1) {
                                                        val ribbonPath = Path()
                                                        val leftPts = seg.points.map { toScreen(it.leftLon, it.leftLat) }
                                                        val rightPts = seg.points.asReversed().map { toScreen(it.rightLon, it.rightLat) }

                                                        ribbonPath.moveTo(leftPts.first().x, leftPts.first().y)
                                                        for (i in 1 until leftPts.size) {
                                                            ribbonPath.lineTo(leftPts[i].x, leftPts[i].y)
                                                        }
                                                        for (p in rightPts) {
                                                            ribbonPath.lineTo(p.x, p.y)
                                                        }
                                                        ribbonPath.close()

                                                        // Shaded 10km corridor natural terrain surface fill
                                                        drawPath(
                                                            ribbonPath,
                                                            color = if (isSel) Color(0x2200E5FF) else Color(0x0C00E5FF)
                                                        )

                                                        // Outer boundary ribbon stroke along ±5km lateral limits (zero internal diagonal lines)
                                                        drawPath(
                                                            ribbonPath,
                                                            color = if (isSel) Color(0xCC00E5FF) else Color(0x4400E5FF),
                                                            style = Stroke(if (isSel) 2.2f else 1.0f)
                                                        )
                                                    }
                                                }
                                            }

                                            // 3b. Draw Authentic 2D Terrain Contours (Curved elevation isohypses with meter labels)
                                            roadSegments.forEachIndexed { sIdx, seg ->
                                                if (selectedSegmentIndex == -1 || selectedSegmentIndex == sIdx) {
                                                    val isSegmentFocused = (selectedSegmentIndex == sIdx)
                                                    seg.contours.forEach { cnt ->
                                                        val isIndex = cnt.isIndex
                                                        val contourColor = when {
                                                            isIndex -> Color(0xFFFFB300) // Golden Amber for 100m index contours
                                                            isSegmentFocused -> Color(0xFF00E5FF).copy(alpha = 0.75f) // Crisp Cyan for 25m intermediate
                                                            else -> Color(0xFF00E5FF).copy(alpha = 0.45f)
                                                        }
                                                        val strokeW = when {
                                                            isIndex && isSegmentFocused -> 2.6f
                                                            isIndex -> 1.9f
                                                            isSegmentFocused -> 1.3f
                                                            else -> 0.85f
                                                        }
                                                        if (cnt.points.size > 1) {
                                                            val cPath = Path()
                                                            cnt.points.forEachIndexed { idx, (lon, lat) ->
                                                                val pt = toScreen(lon, lat)
                                                                if (idx == 0) cPath.moveTo(pt.x, pt.y) else cPath.lineTo(pt.x, pt.y)
                                                            }
                                                            drawPath(cPath, contourColor, style = Stroke(strokeW))

                                                            // Elevation value label on the contour line (e.g. "1900m", "1850m")
                                                            if (isIndex || isSegmentFocused) {
                                                                val cp = toScreen(cnt.labelLon, cnt.labelLat)
                                                                if (cp.x in 25f..(w - 25f) && cp.y in 25f..(h - 25f)) {
                                                                    drawContext.canvas.nativeCanvas.drawText(
                                                                        "${cnt.elevM}m",
                                                                        cp.x + 3f,
                                                                        cp.y - 2f,
                                                                        if (isIndex) textPaintIndexContour else textPaintInterContour
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }

                                            // 4. Draw Centerline Survey Path
                                            if (allRoadPoints.isNotEmpty()) {
                                                for (i in 0 until allRoadPoints.size - 1) {
                                                    val pt1 = allRoadPoints[i]
                                                    val pt2 = allRoadPoints[i + 1]
                                                    val p1 = toScreen(pt1.lon, pt1.lat)
                                                    val p2 = toScreen(pt2.lon, pt2.lat)

                                                    val segColor = when {
                                                        pt1.elevM >= 1800f -> Color(0xFF39FF14) // Highlands
                                                        pt1.elevM >= 1500f -> Color(0xFF00E5FF) // Rift Escarpment
                                                        pt1.elevM >= 1000f -> Color(0xFFFF9100) // Olepolos & Floor
                                                        else -> Color(0xFFB388FF) // Lake Magadi Trough
                                                    }
                                                    drawLine(segColor, p1, p2, strokeWidth = 4.2f)
                                                }
                                            }

                                            // Highlight Active Segment if filtered
                                            if (activeSegment != null && activeSegment.points.size > 1) {
                                                val segPts = activeSegment.points
                                                for (i in 0 until segPts.size - 1) {
                                                    val p1 = toScreen(segPts[i].lon, segPts[i].lat)
                                                    val p2 = toScreen(segPts[i + 1].lon, segPts[i + 1].lat)
                                                    drawLine(Color.White, p1, p2, strokeWidth = 7f)
                                                    drawLine(Color(0xFF39FF14), p1, p2, strokeWidth = 4.5f)
                                                }
                                            }

                                            // 5. Milestone Markers (every 10 km)
                                            var kmMark = 0
                                            while (kmMark <= 100) {
                                                val mPt = allRoadPoints.minByOrNull { kotlin.math.abs(it.chainageKm - kmMark.toFloat()) }
                                                if (mPt != null) {
                                                    val sp = toScreen(mPt.lon, mPt.lat)
                                                    drawCircle(Color.White, radius = 5f, center = sp)
                                                    drawCircle(CyberCyan, radius = 7f, center = sp, style = Stroke(1.8f))
                                                    drawContext.canvas.nativeCanvas.drawText(
                                                        "${kmMark}km",
                                                        sp.x + 8f,
                                                        sp.y - 4f,
                                                        textPaintMilestone
                                                    )
                                                }
                                                kmMark += 10
                                            }

                                            // 6. Landmarks along Magadi Road
                                            keyLandmarks.forEach { lm ->
                                                val lp = toScreen(lm.first, lm.second)
                                                if (lp.x in 0f..w && lp.y in 0f..h) {
                                                    drawCircle(NeonLime, radius = 4f, center = lp)
                                                    drawContext.canvas.nativeCanvas.drawText(
                                                        lm.third,
                                                        lp.x + 8f,
                                                        lp.y + 4f,
                                                        textPaintLandmark
                                                    )
                                                }
                                            }

                                            // 7. Interactive Scrubber / Vehicle Position
                                            if (currentScrubPoint != null) {
                                                val sp = toScreen(currentScrubPoint.lon, currentScrubPoint.lat)
                                                drawCircle(Color(0x4439FF14), radius = 16f, center = sp)
                                                drawCircle(Color.White, radius = 7f, center = sp)
                                                drawCircle(NeonLime, radius = 5f, center = sp)
                                            }
                                        }
                                    }

                                    // Synchronized 2D Longitudinal Elevation Scrubber
                                    Surface(
                                        color = Color(0xFF090E18),
                                        modifier = Modifier.fillMaxWidth().height(72.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .pointerInput(Unit) {
                                                    detectTapGestures { offset ->
                                                        val xNorm = (offset.x / size.width).coerceIn(0f, 1f)
                                                        activeScrubKm = xNorm * 105.3f
                                                    }
                                                }
                                                .pointerInput(Unit) {
                                                    detectDragGestures { change, _ ->
                                                        val xNorm = (change.position.x / size.width).coerceIn(0f, 1f)
                                                        activeScrubKm = xNorm * 105.3f
                                                    }
                                                }
                                        ) {
                                            Canvas(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 6.dp)) {
                                                val w = size.width
                                                val h = size.height
                                                val minE = 500f
                                                val maxE = 2100f
                                                val maxD = 105.3f

                                                if (allRoadPoints.isNotEmpty()) {
                                                    val areaPath = Path()
                                                    allRoadPoints.forEachIndexed { i, pt ->
                                                        val x = (pt.chainageKm / maxD) * w
                                                        val y = h - ((pt.elevM - minE) / (maxE - minE)) * h
                                                        if (i == 0) {
                                                            areaPath.moveTo(x, h)
                                                            areaPath.lineTo(x, y)
                                                        } else {
                                                            areaPath.lineTo(x, y)
                                                        }
                                                    }
                                                    areaPath.lineTo(w, h)
                                                    areaPath.close()

                                                    drawPath(areaPath, Color(0x22FFD600))

                                                    // Curve line
                                                    for (i in 0 until allRoadPoints.size - 1) {
                                                        val pt1 = allRoadPoints[i]
                                                        val pt2 = allRoadPoints[i + 1]
                                                        val x1 = (pt1.chainageKm / maxD) * w
                                                        val y1 = h - ((pt1.elevM - minE) / (maxE - minE)) * h
                                                        val x2 = (pt2.chainageKm / maxD) * w
                                                        val y2 = h - ((pt2.elevM - minE) / (maxE - minE)) * h
                                                        drawLine(Color(0xFFFFD600), Offset(x1, y1), Offset(x2, y2), strokeWidth = 2.2f)
                                                    }
                                                }

                                                // Vertical Scrubber Line
                                                val curX = (activeScrubKm / maxD) * w
                                                drawLine(Color(0xFF39FF14), Offset(curX, 0f), Offset(curX, h), strokeWidth = 2f)
                                                if (currentScrubPoint != null) {
                                                    val curY = h - ((currentScrubPoint.elevM - minE) / (maxE - minE)) * h
                                                    drawCircle(Color.White, radius = 4f, center = Offset(curX, curY))
                                                    drawCircle(Color(0xFF39FF14), radius = 6f, center = Offset(curX, curY), style = Stroke(1.5f))
                                                }
                                            }
                                        }
                                    }

                                    // Live Telemetry & Segment Inspection Card
                                    Surface(
                                        color = DarkSurface,
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)
                                    ) {
                                        val curChunk = terrainChunks.find {
                                            currentScrubPoint != null &&
                                            it.latMin <= currentScrubPoint.lat && currentScrubPoint.lat <= it.latMax &&
                                            it.lonMin <= currentScrubPoint.lon && currentScrubPoint.lon <= it.lonMax
                                        }

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column {
                                                Text(
                                                    "📍 CHAINAGE: KM %.1f / 105.3 KM".format(activeScrubKm),
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = CyberCyan,
                                                    fontFamily = FontFamily.Monospace
                                                )
                                                val rEl = currentScrubPoint?.roadElevM ?: 2013f
                                                val tEl = currentScrubPoint?.terrainElevM ?: 2013f
                                                val dEl = currentScrubPoint?.deltaElevM ?: 0f
                                                Text(
                                                    "ROAD: %.1fm • TERRAIN: %.1fm".format(rEl, tEl),
                                                    fontSize = 10.sp,
                                                    color = Color(0xFFFFD600),
                                                    fontFamily = FontFamily.Monospace
                                                )
                                                val (deltaLabel, deltaCol) = when {
                                                    dEl > 0.05f -> Pair("▲ +%.2fm ABOVE GROUND (EMBANKMENT / FILL)".format(dEl), NeonLime)
                                                    dEl < -0.05f -> Pair("▼ %.2fm BELOW GROUND (CUTTING / TRENCH)".format(dEl), LaserOrange)
                                                    else -> Pair("■ 0.00m AT NATURAL GROUND GRADE", CyberCyan)
                                                }
                                                Text(
                                                    deltaLabel,
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = deltaCol,
                                                    fontFamily = FontFamily.Monospace
                                                )
                                            }

                                            Column(horizontalAlignment = Alignment.End) {
                                                Text(
                                                    "CHUNK: ${curChunk?.id ?: "Approach"}",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color(0xFFB388FF),
                                                    fontFamily = FontFamily.Monospace
                                                )
                                                Text(
                                                    "GRADE: %.2f%% • 10KM SURFACE".format(
                                                        currentScrubPoint?.gradePct ?: (activeSegment?.maxGradePct ?: -5.35f)
                                                    ),
                                                    fontSize = 10.sp,
                                                    color = NeonLime,
                                                    fontFamily = FontFamily.Monospace
                                                )
                                                Text(
                                                    "CORRIDOR: 10km Width (±5km)",
                                                    fontSize = 9.sp,
                                                    color = TextSecondary,
                                                    fontFamily = FontFamily.Monospace
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            "PROFILE" -> {
                                // Full-Screen 2D Elevation Profile View
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(rememberScrollState())
                                        .padding(12.dp)
                                ) {
                                    Surface(
                                        color = DarkSurface,
                                        shape = RoundedCornerShape(8.dp),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, GlowingCyanBorder),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    "📈 2D LONGITUDINAL ROAD PROFILE",
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 12.sp,
                                                    color = CyberCyan,
                                                    fontFamily = FontFamily.Monospace
                                                )
                                                Text(
                                                    "0 → 105.3 KM • -1,400M DROP",
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color(0xFFFFD600)
                                                )
                                            }

                                            Spacer(modifier = Modifier.height(10.dp))

                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(220.dp)
                                                    .background(Color(0xFF070B12), RoundedCornerShape(6.dp))
                                                    .border(1.dp, DarkSurfaceHighlight, RoundedCornerShape(6.dp))
                                                    .pointerInput(Unit) {
                                                        detectDragGestures { change, _ ->
                                                            val xNorm = (change.position.x / size.width).coerceIn(0f, 1f)
                                                            activeScrubKm = xNorm * 105.3f
                                                        }
                                                    }
                                                    .pointerInput(Unit) {
                                                        detectTapGestures { offset ->
                                                            val xNorm = (offset.x / size.width).coerceIn(0f, 1f)
                                                            activeScrubKm = xNorm * 105.3f
                                                        }
                                                    }
                                            ) {
                                                Canvas(modifier = Modifier.fillMaxSize()) {
                                                    val w = size.width
                                                    val h = size.height
                                                    val minE = 500f
                                                    val maxE = 2100f
                                                    val maxD = 105.3f

                                                    for (el in listOf(600f, 900f, 1200f, 1500f, 1800f, 2000f)) {
                                                        val y = h - ((el - minE) / (maxE - minE)) * (h - 24f) - 12f
                                                        drawLine(Color(0x22FFFFFF), Offset(0f, y), Offset(w, y), 1f)
                                                        drawContext.canvas.nativeCanvas.drawText("%.0fm".format(el), 8f, y - 4f, textPaintGrid)
                                                    }

                                                    if (allRoadPoints.isNotEmpty()) {
                                                        val areaPath = Path()
                                                        allRoadPoints.forEachIndexed { i, pt ->
                                                            val x = (pt.chainageKm / maxD) * (w - 60f) + 40f
                                                            val y = h - ((pt.elevM - minE) / (maxE - minE)) * (h - 30f) - 15f
                                                            if (i == 0) {
                                                                areaPath.moveTo(x, h - 15f)
                                                                areaPath.lineTo(x, y)
                                                            } else {
                                                                areaPath.lineTo(x, y)
                                                            }
                                                        }
                                                        areaPath.lineTo(w - 20f, h - 15f)
                                                        areaPath.close()
                                                        drawPath(areaPath, Color(0x33FFD600))

                                                        for (i in 0 until allRoadPoints.size - 1) {
                                                            val pt1 = allRoadPoints[i]
                                                            val pt2 = allRoadPoints[i + 1]
                                                            val x1 = (pt1.chainageKm / maxD) * (w - 60f) + 40f
                                                            val y1 = h - ((pt1.elevM - minE) / (maxE - minE)) * (h - 30f) - 15f
                                                            val x2 = (pt2.chainageKm / maxD) * (w - 60f) + 40f
                                                            val y2 = h - ((pt2.elevM - minE) / (maxE - minE)) * (h - 30f) - 15f
                                                            drawLine(Color(0xFFFFD600), Offset(x1, y1), Offset(x2, y2), strokeWidth = 2.8f)
                                                        }
                                                    }

                                                    // Scrubber cursor
                                                    val curX = (activeScrubKm / maxD) * (w - 60f) + 40f
                                                    drawLine(NeonLime, Offset(curX, 0f), Offset(curX, h), 2f)
                                                    if (currentScrubPoint != null) {
                                                        val curY = h - ((currentScrubPoint.elevM - minE) / (maxE - minE)) * (h - 30f) - 15f
                                                        drawCircle(Color.White, radius = 5f, center = Offset(curX, curY))
                                                        drawCircle(NeonLime, radius = 7f, center = Offset(curX, curY), style = Stroke(2f))
                                                    }
                                                }
                                            }

                                            Spacer(modifier = Modifier.height(12.dp))

                                            Text(
                                                "📍 Milestone Landmarks along Longitudinal Descent:",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White
                                            )
                                            keyLandmarks.forEach { lm ->
                                                Text(
                                                    "• ${lm.third}",
                                                    fontSize = 10.sp,
                                                    color = TextSecondary,
                                                    fontFamily = FontFamily.Monospace,
                                                    modifier = Modifier.padding(vertical = 1.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            "CHUNKS" -> {
                                // 25 Terrain Chunks View
                                val selectedChunk = remember(selectedChunkId, terrainChunks) {
                                    terrainChunks.find { it.id == selectedChunkId } ?: terrainChunks[0]
                                }

                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(rememberScrollState())
                                        .padding(12.dp)
                                ) {
                                    Surface(
                                        color = DarkSurface,
                                        shape = RoundedCornerShape(8.dp),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFB388FF)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp)) {
                                            Text(
                                                "🧩 25 GAME TERRAIN CHUNKS (50×50KM MATRIX)",
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 12.sp,
                                                color = Color(0xFFB388FF),
                                                fontFamily = FontFamily.Monospace
                                            )
                                            Text(
                                                "10km × 10km individual tiles (100 km² each) derived from Copernicus DEM. Click cell to inspect:",
                                                fontSize = 10.5.sp,
                                                color = TextSecondary,
                                                modifier = Modifier.padding(vertical = 4.dp)
                                            )

                                            Spacer(modifier = Modifier.height(6.dp))

                                            for (row in 4 downTo 0) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    for (col in 0..4) {
                                                        val ch = terrainChunks.find { it.row == row && it.col == col }
                                                        if (ch != null) {
                                                            val isSel = (ch.id == selectedChunkId)
                                                            Surface(
                                                                color = when {
                                                                    isSel -> Color(0xFFB388FF)
                                                                    ch.hasRoad -> Color(0x2200E5FF)
                                                                    else -> Color(0xFF0F172A)
                                                                },
                                                                shape = RoundedCornerShape(4.dp),
                                                                border = androidx.compose.foundation.BorderStroke(
                                                                    width = if (isSel) 2.dp else 1.dp,
                                                                    color = when {
                                                                        isSel -> Color.White
                                                                        ch.hasRoad -> CyberCyan
                                                                        else -> DarkSurfaceHighlight
                                                                    }
                                                                ),
                                                                modifier = Modifier
                                                                    .weight(1f)
                                                                    .aspectRatio(1.1f)
                                                                    .clickable { selectedChunkId = ch.id }
                                                            ) {
                                                                Column(
                                                                    modifier = Modifier.fillMaxSize().padding(2.dp),
                                                                    horizontalAlignment = Alignment.CenterHorizontally,
                                                                    verticalArrangement = Arrangement.Center
                                                                ) {
                                                                    Text(
                                                                        "${ch.col},${ch.row}",
                                                                        fontSize = 8.sp,
                                                                        fontWeight = FontWeight.Bold,
                                                                        color = if (isSel) Color.Black else (if (ch.hasRoad) CyberCyan else TextSecondary)
                                                                    )
                                                                    Text(
                                                                        if (ch.hasRoad) "${ch.roadSegments}s" else "%.0fm".format(ch.elevMin),
                                                                        fontSize = 7.5.sp,
                                                                        color = if (isSel) Color.Black else TextSecondary
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }

                                            Spacer(modifier = Modifier.height(10.dp))

                                            // Inspector details
                                            Surface(
                                                color = Color(0xFF0D1424),
                                                shape = RoundedCornerShape(6.dp),
                                                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFB388FF)),
                                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                                            ) {
                                                Column(modifier = Modifier.padding(10.dp)) {
                                                    Text(
                                                        "CHUNK: ${selectedChunk.id.uppercase()}",
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 12.sp,
                                                        color = Color(0xFFB388FF),
                                                        fontFamily = FontFamily.Monospace
                                                    )
                                                    Text(
                                                        "Elevation: %.0fm → %.0fm (Relief: %.0fm)".format(
                                                            selectedChunk.elevMin,
                                                            selectedChunk.elevMax,
                                                            selectedChunk.elevMax - selectedChunk.elevMin
                                                        ),
                                                        fontSize = 11.sp,
                                                        color = NeonLime,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    Text(
                                                        "Road Presence: ${if (selectedChunk.hasRoad) "${selectedChunk.roadSegments} Survey Segments" else "Off-road mountain terrain"}",
                                                        fontSize = 10.sp,
                                                        color = if (selectedChunk.hasRoad) CyberCyan else TextSecondary
                                                    )
                                                    Text(
                                                        "WGS84: Lat %.2f to %.2f, Lon %.2f to %.2f".format(
                                                            selectedChunk.latMin, selectedChunk.latMax,
                                                            selectedChunk.lonMin, selectedChunk.lonMax
                                                        ),
                                                        fontSize = 9.5.sp,
                                                        fontFamily = FontFamily.Monospace,
                                                        color = TextSecondary
                                                    )
                                                    Text(
                                                        "Surfaces: ${selectedChunk.surfaces}",
                                                        fontSize = 9.5.sp,
                                                        color = LaserOrange
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            "GRID_1M" -> {
                                Segment1mGridPlacer(
                                    selectedSegmentIndex = selectedSegmentIndex,
                                    onSelectSegment = { selectedSegmentIndex = it },
                                    modifier = Modifier.fillMaxWidth().weight(1f)
                                )
                            }

                            "WEBVIEW" -> {
                                // Standalone HTML Webview with Proper Viewport Constraints
                                AndroidView(
                                    factory = { ctx ->
                                        WebView(ctx).apply {
                                            webViewClient = WebViewClient()
                                            settings.javaScriptEnabled = true
                                            settings.domStorageEnabled = true
                                            settings.allowFileAccess = true
                                            settings.useWideViewPort = true
                                            settings.loadWithOverviewMode = true
                                            settings.builtInZoomControls = true
                                            settings.displayZoomControls = false
                                            setDownloadListener { _, _, _, _, _ ->
                                                exportRoadCorridorHtml()
                                            }
                                            loadUrl("file:///android_asset/terrain_grid/kenya_road_corridor_10km.html")
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth().weight(1f)
                                )
                            }
                        }
                    }
                }

                KenyaGridTab.ELEVATION_2D_PROFILE -> {
                    // TAB: Native Compose 2D Elevation Profile with Interactive Touch Scrubbing
                    val profilePoints = remember {
                        listOf(
                            Triple(0.0f, 2013f, "Galleria Anchor (2,013m)"),
                            Triple(8.5f, 1898f, "Ongata Rongai Center (1,898m)"),
                            Triple(19.8f, 1727f, "Kiserian Town Junction (1,727m)"),
                            Triple(29.6f, 1605f, "Corner Baridi Crest Viewpoint (1,605m)"),
                            Triple(34.5f, 1408f, "Olepolos Ridge Hairpins (1,408m)"),
                            Triple(42.0f, 1415f, "Kisamis Floor Entrance (1,409m)"),
                            Triple(54.5f, 1370f, "Tinga Maasai Center (1,370m)"),
                            Triple(67.5f, 1240f, "Mount Ol Esakut Flank (1,240m)"),
                            Triple(79.2f, 1030f, "Olorgesailie Prehistoric Museum (1,030m)"),
                            Triple(88.0f, 885f, "Kamukuru Railway Crossing (885m)"),
                            Triple(96.5f, 720f, "Magadi Soda Works Gate (720m)"),
                            Triple(105.3f, 613f, "Lake Magadi Soda Ash Causeway (613m)")
                        )
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp)
                    ) {
                        Surface(
                            color = DarkSurface,
                            shape = RoundedCornerShape(8.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, GlowingCyanBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "📈 2D LONGITUDINAL ROAD ELEVATION PROFILE",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = CyberCyan,
                                        fontFamily = FontFamily.Monospace
                                    )
                                    Surface(
                                        color = Color(0x33FFD600),
                                        shape = RoundedCornerShape(4.dp),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFFFD600))
                                    ) {
                                        Text(
                                            "0 → 105.3 KM • -1,400M DROP",
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color(0xFFFFD600),
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    "Interactive 2D elevation graph derived from Copernicus DEM 1-meter survey. Drag anywhere on the profile to inspect chainage, elevation, and terrain chunks:",
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )

                                Spacer(modifier = Modifier.height(10.dp))

                                // Interactive Profile Canvas
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(200.dp)
                                        .background(Color(0xFF070B12), RoundedCornerShape(6.dp))
                                        .border(1.dp, DarkSurfaceHighlight, RoundedCornerShape(6.dp))
                                        .pointerInput(Unit) {
                                            detectDragGestures { change, _ ->
                                                val xNorm = (change.position.x / size.width).coerceIn(0f, 1f)
                                                scrubbedProfileKm = xNorm * 105.3f
                                            }
                                        }
                                        .pointerInput(Unit) {
                                            detectTapGestures { offset ->
                                                val xNorm = (offset.x / size.width).coerceIn(0f, 1f)
                                                scrubbedProfileKm = xNorm * 105.3f
                                            }
                                        }
                                ) {
                                    Canvas(modifier = Modifier.fillMaxSize()) {
                                        val w = size.width
                                        val h = size.height
                                        val minE = 500f
                                        val maxE = 2100f
                                        val maxD = 105.3f

                                        // Horizontal grid lines
                                        val elevLevels = listOf(600f, 900f, 1200f, 1500f, 1800f, 2000f)
                                        elevLevels.forEach { el ->
                                            val y = h - ((el - minE) / (maxE - minE)) * (h - 24f) - 12f
                                            drawLine(
                                                color = Color(0x22FFFFFF),
                                                start = Offset(0f, y),
                                                end = Offset(w, y),
                                                strokeWidth = 1f
                                            )
                                        }

                                        // Vertical grid lines
                                        for (km in 0..100 step 20) {
                                            val x = (km.toFloat() / maxD) * w
                                            drawLine(
                                                color = Color(0x22FFFFFF),
                                                start = Offset(x, 0f),
                                                end = Offset(x, h),
                                                strokeWidth = 1f
                                            )
                                        }

                                        // 1. Natural Ground Terrain Surface (Cyan fill & dashed ground line)
                                        if (allRoadPoints.isNotEmpty()) {
                                            val terrainFillPath = Path()
                                            allRoadPoints.forEachIndexed { i, pt ->
                                                val x = (pt.chainageKm / maxD) * w
                                                val y = h - ((pt.terrainElevM - minE) / (maxE - minE)) * (h - 24f) - 12f
                                                if (i == 0) {
                                                    terrainFillPath.moveTo(x, h)
                                                    terrainFillPath.lineTo(x, y)
                                                } else {
                                                    terrainFillPath.lineTo(x, y)
                                                }
                                            }
                                            terrainFillPath.lineTo(w, h)
                                            terrainFillPath.close()

                                            drawPath(path = terrainFillPath, color = Color(0x1800E5FF))

                                            // Ground terrain surface line
                                            for (i in 0 until allRoadPoints.size - 1) {
                                                val pt1 = allRoadPoints[i]
                                                val pt2 = allRoadPoints[i + 1]
                                                val x1 = (pt1.chainageKm / maxD) * w
                                                val y1 = h - ((pt1.terrainElevM - minE) / (maxE - minE)) * (h - 24f) - 12f
                                                val x2 = (pt2.chainageKm / maxD) * w
                                                val y2 = h - ((pt2.terrainElevM - minE) / (maxE - minE)) * (h - 24f) - 12f
                                                drawLine(Color(0x6600E5FF), Offset(x1, y1), Offset(x2, y2), strokeWidth = 1.5f)
                                            }

                                            // 2. Engineered Road Pavement Line (Bright Amber on top)
                                            for (i in 0 until allRoadPoints.size - 1) {
                                                val pt1 = allRoadPoints[i]
                                                val pt2 = allRoadPoints[i + 1]
                                                val x1 = (pt1.chainageKm / maxD) * w
                                                val y1 = h - ((pt1.roadElevM - minE) / (maxE - minE)) * (h - 24f) - 12f
                                                val x2 = (pt2.chainageKm / maxD) * w
                                                val y2 = h - ((pt2.roadElevM - minE) / (maxE - minE)) * (h - 24f) - 12f
                                                drawLine(Color(0xFFFFD600), Offset(x1, y1), Offset(x2, y2), strokeWidth = 2.6f)
                                            }
                                        }

                                        // Landmarks points
                                        profilePoints.forEach { pt ->
                                            val x = (pt.first / maxD) * w
                                            val y = h - ((pt.second - minE) / (maxE - minE)) * (h - 24f) - 12f
                                            drawCircle(
                                                color = NeonLime,
                                                radius = 4f,
                                                center = Offset(x, y)
                                            )
                                        }

                                        // Scrubbed cursor line
                                        val cursorX = (scrubbedProfileKm / maxD) * w
                                        drawLine(
                                            color = NeonLime,
                                            start = Offset(cursorX, 0f),
                                            end = Offset(cursorX, h),
                                            strokeWidth = 2.2f
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                // Current Scrubber Inspection HUD with Cut/Fill analysis
                                val nearestPt = profilePoints.minByOrNull { kotlin.math.abs(it.first - scrubbedProfileKm) } ?: profilePoints[0]
                                val nearestRoadPt = allRoadPoints.minByOrNull { kotlin.math.abs(it.chainageKm - scrubbedProfileKm) }
                                val roadEl = nearestRoadPt?.roadElevM ?: (2013f - (scrubbedProfileKm / 105.3f) * 1400f)
                                val terrEl = nearestRoadPt?.terrainElevM ?: roadEl
                                val delta = nearestRoadPt?.deltaElevM ?: 0f

                                Surface(
                                    color = Color(0xFF0F172A),
                                    shape = RoundedCornerShape(6.dp),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFFFD600)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                "📍 CHAINAGE: KM %.1f / 105.3 KM".format(scrubbedProfileKm),
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 11.sp,
                                                color = CyberCyan,
                                                fontFamily = FontFamily.Monospace
                                            )
                                            Text(
                                                "ROAD: %.1fm • TERRAIN: %.1fm".format(roadEl, terrEl),
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 11.sp,
                                                color = Color(0xFFFFD600),
                                                fontFamily = FontFamily.Monospace
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(3.dp))
                                        val (deltaBadge, deltaCol) = when {
                                            delta > 0.05f -> Pair("▲ +%.2fm ABOVE SURFACE (EMBANKMENT / FILL)".format(delta), NeonLime)
                                            delta < -0.05f -> Pair("▼ %.2fm BELOW SURFACE (CUTTING / TRENCH)".format(delta), LaserOrange)
                                            else -> Pair("■ 0.00m AT NATURAL GROUND GRADE", CyberCyan)
                                        }
                                        Text(
                                            deltaBadge,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = deltaCol,
                                            fontFamily = FontFamily.Monospace
                                        )
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Text(
                                            "Nearby Landmark: ${nearestPt.third}",
                                            fontSize = 10.5.sp,
                                            color = TextSecondary
                                        )
                                        Text(
                                            "Segment: Seg ${minOf(10, (scrubbedProfileKm / 10.0f).toInt() + 1)} • ${if (scrubbedProfileKm in 28f..38f) "High Escarpment Plunge (-5.35% Grade)" else "High-Speed Rift Transit"}",
                                            fontSize = 10.sp,
                                            color = if (scrubbedProfileKm in 28f..38f) Color(0xFFFF1744) else CyberCyan
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    "📍 Survey Waypoints (Nairobi 2013m → Lake Magadi 613m):",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                                Spacer(modifier = Modifier.height(6.dp))

                                profilePoints.forEach { pt ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 3.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            "Km %.1f: %s".format(pt.first, pt.third),
                                            fontSize = 10.5.sp,
                                            color = TextSecondary
                                        )
                                        Text(
                                            "%.0f m".format(pt.second),
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = CyberCyan,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                KenyaGridTab.TERRAIN_CHUNKS_5X5 -> {
                    // TAB: Native Compose 25 Game Terrain Chunks (5×5 Grid)
                    val selectedChunk = terrainChunks.firstOrNull { it.id == selectedChunkId } ?: terrainChunks[0]

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp)
                    ) {
                        Surface(
                            color = DarkSurface,
                            shape = RoundedCornerShape(8.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, GlowingCyanBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "🧩 25 GAME TERRAIN CHUNKS (5×5 GRID)",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = Color(0xFFB388FF),
                                        fontFamily = FontFamily.Monospace
                                    )
                                    Surface(
                                        color = Color(0x33B388FF),
                                        shape = RoundedCornerShape(4.dp),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFB388FF))
                                    ) {
                                        Text(
                                            "50×50 KM • 100 KM² / CHUNK",
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color(0xFFB388FF),
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    "25 discrete terrain chunks forming the 50km × 50km Great Rift Valley driving simulation world. Chunks with cyan borders contain the real surveyed road corridor. Tap any chunk to inspect:",
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )

                                Spacer(modifier = Modifier.height(10.dp))

                                // 5x5 Grid UI (Row 4 down to Row 0, Col 0 to Col 4)
                                for (row in 4 downTo 0) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 2.dp),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        for (col in 0..4) {
                                            val ch = terrainChunks.find { it.row == row && it.col == col }
                                            if (ch != null) {
                                                val isSelected = (ch.id == selectedChunkId)
                                                Surface(
                                                    color = when {
                                                        isSelected -> Color(0xFFB388FF)
                                                        ch.hasRoad -> Color(0x2200E5FF)
                                                        else -> Color(0xFF0F172A)
                                                    },
                                                    shape = RoundedCornerShape(4.dp),
                                                    border = androidx.compose.foundation.BorderStroke(
                                                        width = if (isSelected) 2.dp else 1.dp,
                                                        color = when {
                                                            isSelected -> Color.White
                                                            ch.hasRoad -> CyberCyan
                                                            else -> DarkSurfaceHighlight
                                                        }
                                                    ),
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .aspectRatio(1.1f)
                                                        .clickable { selectedChunkId = ch.id }
                                                ) {
                                                    Column(
                                                        modifier = Modifier.fillMaxSize().padding(2.dp),
                                                        horizontalAlignment = Alignment.CenterHorizontally,
                                                        verticalArrangement = Arrangement.Center
                                                    ) {
                                                        Text(
                                                            "${ch.col},${ch.row}",
                                                            fontSize = 8.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            color = if (isSelected) Color.Black else (if (ch.hasRoad) CyberCyan else TextSecondary)
                                                        )
                                                        Text(
                                                            if (ch.hasRoad) "${ch.roadSegments}s" else "%.0fm".format(ch.elevMin),
                                                            fontSize = 7.5.sp,
                                                            color = if (isSelected) Color.Black else TextSecondary
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(12.dp))

                                // Selected Chunk Inspector Card
                                Surface(
                                    color = Color(0xFF0D1424),
                                    shape = RoundedCornerShape(6.dp),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFB388FF)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                "CHUNK: ${selectedChunk.id.uppercase()}",
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 12.sp,
                                                color = Color(0xFFB388FF),
                                                fontFamily = FontFamily.Monospace
                                            )
                                            Surface(
                                                color = if (selectedChunk.hasRoad) Color(0x3300E5FF) else Color(0x33FFFFFF),
                                                shape = RoundedCornerShape(3.dp),
                                                border = androidx.compose.foundation.BorderStroke(1.dp, if (selectedChunk.hasRoad) CyberCyan else DarkSurfaceHighlight)
                                            ) {
                                                Text(
                                                    if (selectedChunk.hasRoad) "🛣️ ROAD CORRIDOR" else "⛰️ OFF-ROAD SCARP",
                                                    fontSize = 8.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (selectedChunk.hasRoad) CyberCyan else TextSecondary,
                                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                                )
                                            }
                                        }

                                        Spacer(modifier = Modifier.height(6.dp))

                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Column {
                                                Text("Grid Position", fontSize = 9.sp, color = TextSecondary)
                                                Text("Col ${selectedChunk.col}, Row ${selectedChunk.row}", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                            }
                                            Column {
                                                Text("Elevation Range", fontSize = 9.sp, color = TextSecondary)
                                                Text("%.1fm → %.1fm".format(selectedChunk.elevMin, selectedChunk.elevMax), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = NeonLime)
                                            }
                                            Column {
                                                Text("Road Segments", fontSize = 9.sp, color = TextSecondary)
                                                Text("${selectedChunk.roadSegments} Segments", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = CyberCyan)
                                            }
                                        }

                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(
                                            "WGS84 Bounds: Lat %.2f to %.2f, Lon %.2f to %.2f".format(selectedChunk.latMin, selectedChunk.latMax, selectedChunk.lonMin, selectedChunk.lonMax),
                                            fontSize = 9.5.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = TextSecondary
                                        )
                                        Text(
                                            "Terrain Surfaces: ${selectedChunk.surfaces}",
                                            fontSize = 9.5.sp,
                                            color = LaserOrange
                                        )

                                        Spacer(modifier = Modifier.height(8.dp))
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(
                                                onClick = { exportChunksJson() },
                                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB388FF)),
                                                modifier = Modifier.height(30.dp),
                                                contentPadding = PaddingValues(horizontal = 8.dp)
                                            ) {
                                                Text("Export 25 Chunks JSON", fontSize = 10.sp, color = Color.Black, fontWeight = FontWeight.Bold)
                                            }
                                            Button(
                                                onClick = { activeTab = KenyaGridTab.ROAD_CORRIDOR },
                                                colors = ButtonDefaults.buttonColors(containerColor = CyberCyan),
                                                modifier = Modifier.height(30.dp),
                                                contentPadding = PaddingValues(horizontal = 8.dp)
                                            ) {
                                                Text("View on Road Map", fontSize = 10.sp, color = Color.Black, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                KenyaGridTab.BINARY_INSPECTOR -> {
                    // TAB: Fast Direct Compact Binary Architecture (Zero Database)
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(14.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = DarkSurface,
                            border = androidx.compose.foundation.BorderStroke(1.dp, NeonLime),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "⚡ ZERO DATABASE: DIRECT BINARY STREAMING",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        color = NeonLime,
                                        fontFamily = FontFamily.Monospace
                                    )
                                    Surface(
                                        color = Color(0x3339FF14),
                                        shape = RoundedCornerShape(4.dp),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, NeonLime)
                                    ) {
                                        Text(
                                            "0.2ms MMAP",
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = NeonLime,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Text(
                                    "Database engines (SQLite/SQL) add query parsing overhead, multi-megabyte footprints, and locking latency. High-performance game engines and physics loops use compact memory-mapped binary buffers (.bin) for instant zero-copy loading directly to CPU/GPU memory.",
                                    fontSize = 11.5.sp,
                                    color = TextSecondary,
                                    lineHeight = 16.sp
                                )
                            }
                        }

                        // Binary Spec 1: Road Centerline Ribbon Binary
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = DarkSurface,
                            border = androidx.compose.foundation.BorderStroke(1.dp, GlowingCyanBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "🛣️ magadi_road_ribbon.bin",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = CyberCyan,
                                        fontFamily = FontFamily.Monospace
                                    )
                                    Button(
                                        onClick = { exportRoadRibbonBin() },
                                        colors = ButtonDefaults.buttonColors(containerColor = CyberCyan),
                                        modifier = Modifier.height(26.dp),
                                        contentPadding = PaddingValues(horizontal = 8.dp)
                                    ) {
                                        Text("Export .BIN (34 KB)", fontSize = 9.sp, color = Color.Black, fontWeight = FontWeight.Bold)
                                    }
                                }
                                Text(
                                    text = """// 16-byte Header:
struct RoadRibbonHeader {
    char     magic[4];       // "ROAD"
    uint32_t version;        // 1
    uint32_t record_count;   // 1,054 surveyed points
    float    step_meters;    // 100.0m
};

// 32-byte Alignment Record (1,054 records = 33,728 bytes):
struct RoadPointRecord {
    float dist_m;            // Longitudinal chainage (0.0 to 105,300.0 m)
    float lon;               // WGS84 Longitude
    float lat;               // WGS84 Latitude
    float road_elev_m;       // Smooth engineered pavement elevation (m)
    float terrain_elev_m;    // Natural COP30 DEM ground surface (m)
    float delta_elev_m;      // Vertical delta: road_elev - terrain_elev
    float grade_pct;         // Longitudinal slope gradient (%)
    float bearing_deg;       // Heading bearing (0° to 360°)
};""",
                                    fontSize = 10.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = CyberCyan,
                                    lineHeight = 14.5.sp
                                )
                            }
                        }

                        // Binary Spec 2: 10km Terrain Contours Binary
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = DarkSurface,
                            border = androidx.compose.foundation.BorderStroke(1.dp, LaserOrange.copy(alpha = 0.6f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "🏔️ magadi_terrain_contours_30m.bin",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = LaserOrange,
                                        fontFamily = FontFamily.Monospace
                                    )
                                    Button(
                                        onClick = { exportTerrainContoursBin() },
                                        colors = ButtonDefaults.buttonColors(containerColor = LaserOrange),
                                        modifier = Modifier.height(26.dp),
                                        contentPadding = PaddingValues(horizontal = 8.dp)
                                    ) {
                                        Text("Export .BIN (27 KB)", fontSize = 9.sp, color = Color.Black, fontWeight = FontWeight.Bold)
                                    }
                                }
                                Text(
                                    text = """// 16-byte Header:
struct TerrainContoursHeader {
    char     magic[4];       // "CNTR"
    uint32_t version;        // 1
    uint32_t contour_count;  // 99 continuous isohypse curves
    float    resolution_m;   // 30.0m (Copernicus DEM)
};

// Continuous Curved Contour Record:
struct ContourCurveRecord {
    int32_t  elevation_m;    // 600m to 2000m (50m/100m intervals)
    int32_t  is_index;       // 1 = 100m Index Contour, 0 = 50m Intermediate
    int32_t  point_count;    // N points in the curve path
    float    label_lon;      // Position for elevation text badge
    float    label_lat;
    Point2D  points[N];      // Sequence of {float lon, float lat}
};""",
                                    fontSize = 10.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = LaserOrange,
                                    lineHeight = 14.5.sp
                                )
                            }
                        }

                        // Kotlin / C++ Zero-Copy Reader
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = DarkSurface,
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFB388FF)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    "⚡ KOTLIN / C++ ZERO-COPY MEMORY-MAPPED LOADER",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                    color = Color(0xFFB388FF),
                                    fontFamily = FontFamily.Monospace
                                )
                                Text(
                                    text = """// Direct 0.2ms zero-copy loader in Kotlin:
val buffer = context.assets.open("terrain_grid/magadi_road_ribbon.bin").use { stream ->
    val bytes = stream.readBytes()
    java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
}
val magic = String(ByteArray(4).apply { buffer.get(this) }) // "ROAD"
val version = buffer.int
val count = buffer.int
val stepM = buffer.float

// Direct array mapping without SQL query overhead:
val roadPoints = (0 until count).map {
    val distM = buffer.float
    val lon = buffer.float
    val lat = buffer.float
    val roadElev = buffer.float
    val terrainElev = buffer.float
    val deltaElev = buffer.float
    val gradePct = buffer.float
    val bearing = buffer.float
    // Apply road onto 10km terrain surface
}""",
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = Color(0xFFB388FF),
                                    lineHeight = 14.sp
                                )
                            }
                        }
                    }
                }
            }

            if (isFullScreenMap &&
                activeTab != KenyaGridTab.MAGADI_TOWN_3X5 &&
                activeTab != KenyaGridTab.C58_CORRIDOR_3KM &&
                activeTab != KenyaGridTab.LANGATA_CORRIDOR_3KM &&
                activeTab != KenyaGridTab.MOMBASA_BLOCKS &&
                activeTab != KenyaGridTab.A8_CORRIDOR_3KM
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = DarkSurface.copy(alpha = 0.88f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, NeonLime),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(10.dp)
                ) {
                    IconButton(
                        onClick = { onToggleFullScreenMap?.invoke(false) },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("kenya_grid_restore_text_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Visibility,
                            contentDescription = "Show Text & Controls",
                            tint = NeonLime
                        )
                    }
                }
            }
        }
    }
}
