package com.example

import com.example.model.CorridorDatasetId
import com.example.repository.C58CorridorRepository
import com.example.repository.MagadiTownRepository
import com.example.ui.components.GisLandmarkKind
import com.example.ui.components.classifyGisLandmark
import com.example.ui.components.splitFenceEdgeAroundGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class BinaryGisEnrichmentV2Test {

    private data class RoadSeg(
        val ax: Double,
        val ay: Double,
        val bx: Double,
        val by: Double,
        val clearanceM: Double
    ) {
        val minX = min(ax, bx) - clearanceM
        val maxX = max(ax, bx) + clearanceM
        val minY = min(ay, by) - clearanceM
        val maxY = max(ay, by) + clearanceM
    }

    private fun resolveAssetFile(filename: String): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val candidates = listOf(
            File(cwd, "native-assets/assets/terrain_grid/$filename"),
            File(cwd.parentFile, "native-assets/assets/terrain_grid/$filename"),
            File(cwd, "app/src/main/assets/terrain_grid/$filename"),
            File(cwd, "src/main/assets/terrain_grid/$filename")
        )
        return candidates.firstOrNull { it.exists() && it.length() > 0L }
            ?: error("Could not locate binary GIS pack $filename from ${cwd.absolutePath}")
    }

    private fun pointToSegmentDistSq(
        px: Double, py: Double,
        ax: Double, ay: Double,
        bx: Double, by: Double
    ): Double {
        val vx = bx - ax
        val vy = by - ay
        val lenSq = vx * vx + vy * vy
        if (lenSq <= 1e-9) {
            val dx = px - ax
            val dy = py - ay
            return dx * dx + dy * dy
        }
        val t = (((px - ax) * vx + (py - ay) * vy) / lenSq).coerceIn(0.0, 1.0)
        val cx = ax + t * vx
        val cy = ay + t * vy
        val dx = px - cx
        val dy = py - cy
        return dx * dx + dy * dy
    }

    private fun orientation(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double): Double {
        return (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)
    }

    private fun onSegment(ax: Double, ay: Double, bx: Double, by: Double, px: Double, py: Double): Boolean {
        return px >= min(ax, bx) - 1e-6 && px <= max(ax, bx) + 1e-6 &&
            py >= min(ay, by) - 1e-6 && py <= max(ay, by) + 1e-6
    }

    private fun segmentsIntersect(
        ax: Double, ay: Double, bx: Double, by: Double,
        cx: Double, cy: Double, dx: Double, dy: Double
    ): Boolean {
        val o1 = orientation(ax, ay, bx, by, cx, cy)
        val o2 = orientation(ax, ay, bx, by, dx, dy)
        val o3 = orientation(cx, cy, dx, dy, ax, ay)
        val o4 = orientation(cx, cy, dx, dy, bx, by)
        if (((o1 > 1e-7 && o2 < -1e-7) || (o1 < -1e-7 && o2 > 1e-7)) &&
            ((o3 > 1e-7 && o4 < -1e-7) || (o3 < -1e-7 && o4 > 1e-7))
        ) {
            return true
        }
        if (kotlin.math.abs(o1) <= 1e-7 && onSegment(ax, ay, bx, by, cx, cy)) return true
        if (kotlin.math.abs(o2) <= 1e-7 && onSegment(ax, ay, bx, by, dx, dy)) return true
        if (kotlin.math.abs(o3) <= 1e-7 && onSegment(cx, cy, dx, dy, ax, ay)) return true
        if (kotlin.math.abs(o4) <= 1e-7 && onSegment(cx, cy, dx, dy, bx, by)) return true
        return false
    }

    private fun segmentToSegmentDistM(
        ax: Double, ay: Double, bx: Double, by: Double,
        cx: Double, cy: Double, dx: Double, dy: Double
    ): Double {
        if (segmentsIntersect(ax, ay, bx, by, cx, cy, dx, dy)) return 0.0
        val d1 = pointToSegmentDistSq(ax, ay, cx, cy, dx, dy)
        val d2 = pointToSegmentDistSq(bx, by, cx, cy, dx, dy)
        val d3 = pointToSegmentDistSq(cx, cy, ax, ay, bx, by)
        val d4 = pointToSegmentDistSq(dx, dy, ax, ay, bx, by)
        return sqrt(min(min(d1, d2), min(d3, d4)))
    }

    private fun buildRoadGrid(
        roadPolylines: List<Pair<Float, List<Pair<Double, Double>>>>,
        cellSizeM: Double = 50.0
    ): Pair<Double, Map<Long, List<RoadSeg>>> {
        val grid = HashMap<Long, MutableList<RoadSeg>>()
        fun packCell(cx: Int, cy: Int): Long = (cx.toLong() shl 32) xor (cy.toLong() and 0xFFFFFFFFL)

        for ((widthM, nodes) in roadPolylines) {
            val clearanceM = max(widthM.toDouble() * 0.5, 2.2) + 1.0
            for (i in 0 until nodes.size - 1) {
                val (ax, ay) = nodes[i]
                val (bx, by) = nodes[i + 1]
                val seg = RoadSeg(ax, ay, bx, by, clearanceM)
                val x0 = floor(seg.minX / cellSizeM).toInt()
                val x1 = ceil(seg.maxX / cellSizeM).toInt()
                val y0 = floor(seg.minY / cellSizeM).toInt()
                val y1 = ceil(seg.maxY / cellSizeM).toInt()
                for (cx in x0..x1) {
                    for (cy in y0..y1) {
                        grid.getOrPut(packCell(cx, cy)) { ArrayList(4) }.add(seg)
                    }
                }
            }
        }
        return cellSizeM to grid
    }

    private fun countRoadCollisionsForFences(
        cellSizeM: Double,
        grid: Map<Long, List<RoadSeg>>,
        fences: List<List<Pair<Double, Double>>>
    ): Int {
        fun packCell(cx: Int, cy: Int): Long = (cx.toLong() shl 32) xor (cy.toLong() and 0xFFFFFFFFL)
        var violations = 0
        val seen = HashSet<RoadSeg>()
        for (poly in fences) {
            if (poly.size < 3) continue
            var hasViolation = false
            for (i in poly.indices) {
                val (fx0, fy0) = poly[i]
                val (fx1, fy1) = poly[(i + 1) % poly.size]
                val x0 = floor(min(fx0, fx1) / cellSizeM).toInt() - 1
                val x1 = ceil(max(fx0, fx1) / cellSizeM).toInt() + 1
                val y0 = floor(min(fy0, fy1) / cellSizeM).toInt() - 1
                val y1 = ceil(max(fy0, fy1) / cellSizeM).toInt() + 1
                seen.clear()
                for (cx in x0..x1) {
                    for (cy in y0..y1) {
                        val bucket = grid[packCell(cx, cy)] ?: continue
                        for (seg in bucket) {
                            if (!seen.add(seg)) continue
                            if (max(fx0, fx1) < seg.minX || min(fx0, fx1) > seg.maxX ||
                                max(fy0, fy1) < seg.minY || min(fy0, fy1) > seg.maxY
                            ) continue
                            val dist = segmentToSegmentDistM(fx0, fy0, fx1, fy1, seg.ax, seg.ay, seg.bx, seg.by)
                            if (dist < seg.clearanceM - 0.15) {
                                hasViolation = true
                                break
                            }
                        }
                        if (hasViolation) break
                    }
                    if (hasViolation) break
                }
                if (hasViolation) break
            }
            if (hasViolation) violations++
        }
        return violations
    }

    @Test
    fun testPerimeterFenceLoopPreservesFlankingWallsAroundGate() {
        val corners = listOf(0f to 0f, 40f to 0f, 40f to 30f, 0f to 30f)
        val gateX = 20f
        val gateY = 0f
        val gateW = 4f
        val emitted = ArrayList<com.example.ui.components.FenceSubSegment2D>()
        for (i in corners.indices) {
            val a = corners[i]
            val b = corners[(i + 1) % corners.size]
            emitted.addAll(splitFenceEdgeAroundGate(a.first, a.second, b.first, b.second, gateX, gateY, gateW))
        }
        // Front edge split into 2 segments + 3 full rear/side edges = 5 segments
        assertEquals(5, emitted.size)
        assertEquals(0f, emitted[0].ax, 0.01f)
        assertEquals(18f, emitted[0].bx, 0.01f)
        assertEquals(22f, emitted[1].ax, 0.01f)
        assertEquals(40f, emitted[1].bx, 0.01f)
    }

    @Test
    fun testCommercialAndIndustrialSymbologyClassification() {
        val fuel = classifyGisLandmark("fuel", "", "TotalEnergies Kiserian")
        assertEquals(GisLandmarkKind.PETROL_STATION, fuel.kind)
        assertEquals("GS", fuel.badge)

        val market = classifyGisLandmark("marketplace", "", "Kiserian Market")
        assertEquals(GisLandmarkKind.MARKET_CENTER, market.kind)
        assertEquals("MK", market.badge)

        val supermarket = classifyGisLandmark("supermarket", "", "Quickmart Ongata Rongai")
        assertEquals(GisLandmarkKind.SUPERMARKET_MALL, supermarket.kind)
        assertEquals("SM", supermarket.badge)

        val warehouse = classifyGisLandmark("warehouse", "", "Bulk Soda Warehouse")
        assertEquals(GisLandmarkKind.WAREHOUSE_DEPOT, warehouse.kind)
        assertEquals("WH", warehouse.badge)

        val industrial = classifyGisLandmark("industrial", "plant", "Factory Substation")
        assertEquals(GisLandmarkKind.INDUSTRIAL_FACILITY, industrial.kind)
        assertEquals("IN", industrial.badge)

        val factory = classifyGisLandmark("factory", "industrial:mine • sodium_carbonate", "Site A")
        assertEquals(GisLandmarkKind.FACTORY_INDUSTRIAL, factory.kind)
        assertEquals("F", factory.badge)
    }

    @Test
    fun testMagadiTownBinaryV2EnrichmentAndZeroRoadCollisions() {
        val binFile = resolveAssetFile("magadi_town_3x5km.bin")
        val bundle = MagadiTownRepository.parseBinaryBytes(binFile.readBytes())
        assertTrue("Expected Magadi metadata binary flag", bundle.metadata.isBinaryServed)
        assertTrue("Expected >= 250 buildings in Magadi Town", bundle.buildings.size >= 250)

        val distinctTypes = bundle.buildings.map { it.buildingType }.toSet()
        val distinctShapes = bundle.buildings.map { it.shapeType }.toSet()
        val distinctRoofs = bundle.buildings.map { it.roofType }.toSet()
        val distinctRoofMats = bundle.buildings.map { it.roofMaterial }.toSet()
        val distinctWalls = bundle.buildings.map { it.wallType }.toSet()
        val distinctWindows = bundle.buildings.map { it.windowType }.toSet()

        assertTrue("Expected diverse building types: $distinctTypes", distinctTypes.size >= 5)
        assertTrue("Expected diverse footprint shapes: $distinctShapes", distinctShapes.size >= 4)
        assertTrue("Expected diverse roof types: $distinctRoofs", distinctRoofs.size >= 4)
        assertTrue("Expected diverse roof materials: $distinctRoofMats", distinctRoofMats.size >= 3)
        assertTrue("Expected diverse wall types: $distinctWalls", distinctWalls.size >= 3)
        assertTrue("Expected diverse window types: $distinctWindows", distinctWindows.size >= 3)
        assertTrue("Expected multi-storey structures", bundle.buildings.any { it.levels > 1 })
        assertTrue(
            "Expected compound-contained structures",
            bundle.buildings.any { it.parentCompoundId != 0L && it.parentCompoundName.isNotBlank() }
        )

        val commercialKinds = (
            bundle.buildings.map { classifyGisLandmark(it.buildingType, it.amenity, it.name).kind } +
                bundle.pois.map { classifyGisLandmark(it.category, "", it.name).kind }
            ).toSet()
        assertTrue("Expected factories/industrial in Magadi: $commercialKinds", GisLandmarkKind.FACTORY_INDUSTRIAL in commercialKinds)

        val fenced = bundle.buildings.filter { it.hasFence }
        assertTrue("Expected fenced properties in Magadi Town", fenced.size >= 200)
        for (b in fenced) {
            assertTrue("Fence height must be > 0 for ${b.osmId}", b.fenceHeightM > 0f)
            assertTrue("Fence polygon >= 3 pts for ${b.osmId}", b.fencePolygon.size >= 3)
            assertTrue("Every fenced building must have a gate (${b.osmId})", b.hasGate)
            assertTrue("Gate width must be > 0 for ${b.osmId}", b.gateWidthM > 0f)
            assertNotNull("Gate coordinate must be populated for ${b.osmId}", b.gateCoord)
            // Verify every fence loop emits flanking segments around gate (never missing an entire wall)
            val totalWallSegs = b.fencePolygon.indices.sumOf { i ->
                val p0 = b.fencePolygon[i]
                val p1 = b.fencePolygon[(i + 1) % b.fencePolygon.size]
                splitFenceEdgeAroundGate(p0.xM, p0.yM, p1.xM, p1.yM, b.gateCoord?.xM, b.gateCoord?.yM, b.gateWidthM).size
            }
            assertTrue("Fence ${b.osmId} should keep closed loop segments", totalWallSegs >= b.fencePolygon.size)
        }

        val sharedCoMembers = bundle.buildings.filter { it.parentCompoundName.startsWith("Shared Compound #") }
        val byId = bundle.buildings.associateBy { it.osmId }
        for (cm in sharedCoMembers) {
            assertTrue("Shared compound co-member ${cm.osmId} must not duplicate fence", !cm.hasFence)
            val rep = byId[cm.parentCompoundId]
            assertNotNull("Shared compound rep ${cm.parentCompoundId} must exist", rep)
            assertTrue("Shared compound rep ${cm.parentCompoundId} must own fence & gate", rep!!.hasFence && rep.hasGate)
        }

        val (cellSizeM, grid) = buildRoadGrid(
            bundle.roads.map { r -> r.widthM to r.nodes.map { it.utmEast to it.utmNorth } }
        )
        val collisions = countRoadCollisionsForFences(
            cellSizeM,
            grid,
            fenced.map { b -> b.fencePolygon.map { it.utmEast to it.utmNorth } }
        )
        assertEquals("Magadi fences must have 0 road overlaps/crossings", 0, collisions)
    }

    @Test
    fun testC58CorridorBinaryV2EnrichmentAndZeroRoadCollisions() {
        val binFile = resolveAssetFile("c58_corridor_3km.bin")
        val bundle = C58CorridorRepository.parseBinaryBytes(binFile.readBytes())
        assertTrue("Expected C58 metadata binary flag", bundle.metadata.isBinaryServed)
        assertTrue("Expected > 30,000 houses in C58 corridor", bundle.houses.size > 30_000)

        val distinctTypes = bundle.houses.map { it.buildingType }.toSet()
        val distinctShapes = bundle.houses.map { it.shapeType }.toSet()
        val distinctRoofs = bundle.houses.map { it.roofType }.toSet()
        val distinctRoofMats = bundle.houses.map { it.roofMaterial }.toSet()
        val distinctWalls = bundle.houses.map { it.wallType }.toSet()
        val distinctWindows = bundle.houses.map { it.windowType }.toSet()

        assertTrue("Expected >= 8 building types in C58: $distinctTypes", distinctTypes.size >= 8)
        assertTrue(
            "Expected canonical footprint shapes (SQUARE, RECTANGULAR, L_SHAPE, T_SHAPE, STAR_CROSS, CIRCULAR_SILO)",
            distinctShapes.containsAll(listOf("SQUARE", "RECTANGULAR", "L_SHAPE", "T_SHAPE", "STAR_CROSS", "CIRCULAR_SILO"))
        )
        assertTrue("Expected >= 5 roof types in C58: $distinctRoofs", distinctRoofs.size >= 5)
        assertTrue("Expected >= 4 roof materials in C58: $distinctRoofMats", distinctRoofMats.size >= 4)
        assertTrue("Expected >= 4 wall types in C58: $distinctWalls", distinctWalls.size >= 4)
        assertTrue("Expected >= 4 window types in C58: $distinctWindows", distinctWindows.size >= 4)
        assertTrue("Expected multi-storey structures in C58", bundle.houses.any { it.levels >= 3 })

        val commercialKinds = (
            bundle.houses.map { classifyGisLandmark(it.buildingType, it.amenity, it.name).kind } +
                bundle.pois.map { classifyGisLandmark(it.category, "", it.name).kind }
            ).toSet()
        assertTrue("Expected petrol stations in C58: $commercialKinds", GisLandmarkKind.PETROL_STATION in commercialKinds)
        assertTrue("Expected supermarkets/malls in C58: $commercialKinds", GisLandmarkKind.SUPERMARKET_MALL in commercialKinds)
        assertTrue("Expected warehouses in C58: $commercialKinds", GisLandmarkKind.WAREHOUSE_DEPOT in commercialKinds)
        assertTrue("Expected markets in C58: $commercialKinds", GisLandmarkKind.MARKET_CENTER in commercialKinds)
        assertTrue("Expected industrial facilities in C58: $commercialKinds", GisLandmarkKind.INDUSTRIAL_FACILITY in commercialKinds)
        assertTrue("Expected factories in C58: $commercialKinds", GisLandmarkKind.FACTORY_INDUSTRIAL in commercialKinds)

        val compoundChildren = bundle.houses.filter { it.parentCompoundId != 0L && it.parentCompoundName.isNotBlank() }
        assertTrue("Expected >= 1,500 compound-contained & shared-compound structures in C58", compoundChildren.size >= 1_500)

        val sharedCoMembers = bundle.houses.filter { it.parentCompoundName.startsWith("Shared Compound #") }
        assertTrue("Expected >= 1,000 shared compound co-members (<=2.25m clustered) in C58", sharedCoMembers.size >= 1_000)
        val byId = bundle.houses.associateBy { it.osmId }
        for (cm in sharedCoMembers) {
            assertTrue("Shared compound co-member ${cm.osmId} must not duplicate fence", !cm.hasFence)
            val rep = byId[cm.parentCompoundId]
            assertNotNull("Shared compound rep ${cm.parentCompoundId} must exist", rep)
            assertTrue("Shared compound rep ${cm.parentCompoundId} must own shared fence & gate", rep!!.hasFence && rep.hasGate)
        }

        val fenced = bundle.houses.filter { it.hasFence }
        assertTrue("Expected >= 6,000 fenced compounds in C58", fenced.size >= 6_000)
        for (h in fenced) {
            assertTrue("Fence height must be > 0 for ${h.osmId}", h.fenceHeightM > 0f)
            assertTrue("Fence polygon >= 3 pts for ${h.osmId}", h.fencePolygon.size >= 3)
            assertTrue("Every fenced structure must have a gate (${h.osmId})", h.hasGate)
            assertTrue("Gate width must be > 0 for ${h.osmId}", h.gateWidthM > 0f)
            assertNotNull("Gate coordinate must be populated for ${h.osmId}", h.gateCoord)
            val totalWallSegs = h.fencePolygon.indices.sumOf { i ->
                val p0 = h.fencePolygon[i]
                val p1 = h.fencePolygon[(i + 1) % h.fencePolygon.size]
                splitFenceEdgeAroundGate(
                    p0.utmEast.toFloat(), p0.utmNorth.toFloat(),
                    p1.utmEast.toFloat(), p1.utmNorth.toFloat(),
                    h.gateCoord?.utmEast?.toFloat(), h.gateCoord?.utmNorth?.toFloat(),
                    h.gateWidthM
                ).size
            }
            assertTrue("C58 fence ${h.osmId} should keep closed loop segments", totalWallSegs >= h.fencePolygon.size)
        }

        val (cellSizeM, grid) = buildRoadGrid(
            bundle.roads.map { r -> r.widthM to r.nodes.map { it.utmEast to it.utmNorth } }
        )
        val collisions = countRoadCollisionsForFences(
            cellSizeM,
            grid,
            fenced.map { h -> h.fencePolygon.map { it.utmEast to it.utmNorth } }
        )
        assertEquals("C58 corridor fences must have 0 road overlaps/crossings", 0, collisions)
    }

    @Test
    fun testLangataRoadCorridorBinaryV3EnrichmentAndZeroRoadCollisions() {
        val manifestFile = resolveAssetFile("langata_road_manifest.json")
        val manifest = C58CorridorRepository.parseA8ManifestJson(manifestFile.readText())
        assertTrue("Expected >= 2 Lang'ata segments, got ${manifest.segments.size}", manifest.segments.size >= 2)
        assertEquals("Expected 10 named sections for Lang'ata corridor", 10, manifest.sections.size)

        val bundle = C58CorridorRepository.mergeC58SegmentStreamUnified(
            segmentSequence = manifest.segments.asSequence().map { seg ->
                val filename = seg.assetPath.substringAfterLast('/')
                val binFile = resolveAssetFile(filename)
                val byteSize = binFile.length()
                assertTrue(
                    "Lang'ata segment ${seg.label} (${filename}) exceeds 5 MB limit: $byteSize bytes",
                    byteSize in 1L..5_000_000L
                )
                assertEquals(
                    "Manifest byte_size mismatch for ${filename}",
                    seg.byteSize,
                    byteSize
                )
                val raw = binFile.readBytes()
                assertEquals("Expected C58B header for ${filename}", "C58B", String(raw, 0, 4, Charsets.US_ASCII))
                raw
            },
            dataset = CorridorDatasetId.LANGATA_NAIROBI,
            manifestSections = manifest.sections,
            combinedRouteName = CorridorDatasetId.LANGATA_NAIROBI.routeName
        ) ?: error("Failed to stream-merge Lang'ata segments")

        assertTrue("Expected Lang'ata metadata binary flag", bundle.metadata.isBinaryServed)
        assertEquals("Expected 10 unified sectors in Lang'ata bundle", 10, bundle.sectors.size)
        assertTrue(
            "Expected Nairobi highland elevMinM in 1550..1720m, got ${bundle.metadata.elevMinM}",
            bundle.metadata.elevMinM in 1550f..1720f
        )
        assertTrue(
            "Expected Nairobi highland elevMaxM in 1820..2050m, got ${bundle.metadata.elevMaxM}",
            bundle.metadata.elevMaxM in 1820f..2050f
        )
        assertTrue(
            "Expected Lang'ata corridor length 12..20km, got ${bundle.summary.totalLengthKm}",
            bundle.summary.totalLengthKm in 12f..20f
        )
        assertTrue("Expected >= 25,000 houses in Lang'ata corridor, got ${bundle.houses.size}", bundle.houses.size >= 25_000)
        assertTrue("Expected >= 4,000 roads in Lang'ata corridor, got ${bundle.roads.size}", bundle.roads.size >= 4_000)
        assertTrue("Expected >= 30 waterways in Lang'ata corridor, got ${bundle.waterways.size}", bundle.waterways.size >= 30)

        val commercialKinds = (
            bundle.houses.map { classifyGisLandmark(it.buildingType, it.amenity, it.name).kind } +
                bundle.pois.map { classifyGisLandmark(it.category, "", it.name).kind }
            ).toSet()
        assertTrue("Expected petrol stations in Lang'ata: $commercialKinds", GisLandmarkKind.PETROL_STATION in commercialKinds)
        assertTrue("Expected supermarkets/malls in Lang'ata: $commercialKinds", GisLandmarkKind.SUPERMARKET_MALL in commercialKinds)
        assertTrue("Expected warehouses in Lang'ata: $commercialKinds", GisLandmarkKind.WAREHOUSE_DEPOT in commercialKinds)
        assertTrue("Expected markets in Lang'ata: $commercialKinds", GisLandmarkKind.MARKET_CENTER in commercialKinds)
        assertTrue("Expected industrial facilities in Lang'ata: $commercialKinds", GisLandmarkKind.INDUSTRIAL_FACILITY in commercialKinds)

        val fenced = bundle.houses.filter { it.hasFence }
        assertTrue("Expected >= 5,000 fenced compounds in Lang'ata, got ${fenced.size}", fenced.size >= 5_000)
        for (h in fenced) {
            assertTrue("Fence height must be > 0 for ${h.osmId}", h.fenceHeightM > 0f)
            assertTrue("Fence polygon >= 3 pts for ${h.osmId}", h.fencePolygon.size >= 3)
            assertTrue("Every fenced structure must have a gate (${h.osmId})", h.hasGate)
            assertTrue("Gate width must be > 0 for ${h.osmId}", h.gateWidthM > 0f)
            assertNotNull("Gate coordinate must be populated for ${h.osmId}", h.gateCoord)
            val totalWallSegs = h.fencePolygon.indices.sumOf { i ->
                val p0 = h.fencePolygon[i]
                val p1 = h.fencePolygon[(i + 1) % h.fencePolygon.size]
                splitFenceEdgeAroundGate(
                    p0.utmEast.toFloat(), p0.utmNorth.toFloat(),
                    p1.utmEast.toFloat(), p1.utmNorth.toFloat(),
                    h.gateCoord?.utmEast?.toFloat(), h.gateCoord?.utmNorth?.toFloat(),
                    h.gateWidthM
                ).size
            }
            assertTrue("Lang'ata fence ${h.osmId} should keep closed loop segments", totalWallSegs >= h.fencePolygon.size)
        }

        val (cellSizeM, grid) = buildRoadGrid(
            bundle.roads.map { r -> r.widthM to r.nodes.map { it.utmEast to it.utmNorth } }
        )
        val collisions = countRoadCollisionsForFences(
            cellSizeM,
            grid,
            fenced.map { h -> h.fencePolygon.map { it.utmEast to it.utmNorth } }
        )
        assertEquals("Lang'ata corridor fences must have 0 road overlaps/crossings", 0, collisions)
    }

    @Test
    fun testMombasaCountyBlocksManifestAndAllBinariesUnder5Mb() {
        val manifestFile = resolveAssetFile("mombasa_blocks_manifest.json")
        val blocks = MagadiTownRepository.parseMombasaManifestJson(manifestFile.readText())
        assertTrue("Expected 2..5 Mombasa blocks, got ${blocks.size}", blocks.size in 2..5)

        val labels = blocks.map { it.label }.toSet()
        assertEquals("Expected unique block labels", blocks.size, labels.size)
        assertTrue("Expected Mombasa A in manifest: $labels", "Mombasa A" in labels)
        assertTrue("Expected Mombasa B in manifest: $labels", "Mombasa B" in labels)

        val parsedBundles = ArrayList<com.example.model.MagadiTownBundle>(blocks.size)
        for (blk in blocks) {
            val filename = blk.assetPath.substringAfterLast('/')
            val binFile = resolveAssetFile(filename)
            val byteSize = binFile.length()
            assertTrue(
                "Block ${blk.label} (${filename}) exceeds 5 MB limit: $byteSize bytes",
                byteSize in 1L..5_000_000L
            )

            val bundle = MagadiTownRepository.parseBinaryBytes(binFile.readBytes())
            assertTrue("Expected binary flag for ${blk.label}", bundle.metadata.isBinaryServed)
            assertTrue(
                "Expected full rectangular bounds > 500m for ${blk.label}, got ${bundle.bounds.widthM}x${bundle.bounds.heightM}",
                bundle.bounds.widthM > 500.0 && bundle.bounds.heightM > 500.0
            )
            assertTrue(
                "Expected realistic coastal min elev in -15..60m for ${blk.label}, got ${bundle.metadata.elevMinM}",
                bundle.metadata.elevMinM in -15f..60f
            )
            assertTrue(
                "Expected realistic coastal max elev in 5..350m for ${blk.label}, got ${bundle.metadata.elevMaxM}",
                bundle.metadata.elevMaxM in 5f..350f
            )
            assertTrue(
                "Expected coastal sea level < 2m for ${blk.label}, got ${bundle.metadata.lakeLevelAslM}",
                bundle.metadata.lakeLevelAslM < 2f
            )
            parsedBundles.add(bundle)
        }

        val combined = MagadiTownRepository.mergeBundlesUnified(parsedBundles, "Mombasa County, Kenya")
        assertTrue("Expected combined Mombasa metadata binary flag", combined.metadata.isBinaryServed)
        assertTrue(
            "Expected combined Mombasa County span > 20km x 22km, got ${combined.bounds.widthM}x${combined.bounds.heightM}",
            combined.bounds.widthM > 20_000.0 && combined.bounds.heightM > 22_000.0
        )
        assertNotNull("Expected unified DEM control grid", combined.demGrid)
        assertTrue(
            "Expected unified DEM grid >= 180x180, got ${combined.demGrid?.cols}x${combined.demGrid?.rows}",
            (combined.demGrid?.cols ?: 0) >= 180 && (combined.demGrid?.rows ?: 0) >= 180
        )
        assertTrue("Expected >= 70,000 combined Mombasa buildings, got ${combined.buildings.size}", combined.buildings.size >= 70_000)
        assertTrue("Expected >= 9,000 combined Mombasa roads, got ${combined.roads.size}", combined.roads.size >= 9_000)
        assertTrue("Expected >= 20 combined Mombasa waterways, got ${combined.waterways.size}", combined.waterways.size >= 20)
        assertTrue("Expected >= 10 combined Mombasa water polygons, got ${combined.waterPolygons.size}", combined.waterPolygons.size >= 10)

        val commercialKinds = HashSet<GisLandmarkKind>()
        for (b in combined.buildings) {
            commercialKinds.add(classifyGisLandmark(b.buildingType, b.amenity, b.name).kind)
        }
        for (p in combined.pois) {
            commercialKinds.add(classifyGisLandmark(p.category, "", p.name).kind)
        }
        assertTrue("Expected petrol stations in Mombasa: $commercialKinds", GisLandmarkKind.PETROL_STATION in commercialKinds)
        assertTrue("Expected supermarkets/malls in Mombasa: $commercialKinds", GisLandmarkKind.SUPERMARKET_MALL in commercialKinds)
        assertTrue("Expected warehouses in Mombasa: $commercialKinds", GisLandmarkKind.WAREHOUSE_DEPOT in commercialKinds)
        assertTrue("Expected markets in Mombasa: $commercialKinds", GisLandmarkKind.MARKET_CENTER in commercialKinds)
        assertTrue("Expected industrial facilities in Mombasa: $commercialKinds", GisLandmarkKind.INDUSTRIAL_FACILITY in commercialKinds)
        assertTrue("Expected factories in Mombasa: $commercialKinds", GisLandmarkKind.FACTORY_INDUSTRIAL in commercialKinds)

        val fenced = combined.buildings.filter { it.hasFence }
        assertTrue("Expected >= 10,000 fenced compounds in combined Mombasa, got ${fenced.size}", fenced.size >= 10_000)
        for (b in fenced) {
            assertTrue("Fence height must be > 0 for Mombasa bldg ${b.osmId}", b.fenceHeightM > 0f)
            assertTrue("Fence polygon >= 3 pts for Mombasa bldg ${b.osmId}", b.fencePolygon.size >= 3)
            assertTrue("Every fenced building must have a gate (Mombasa ${b.osmId})", b.hasGate)
            assertNotNull("Gate coordinate must be populated (Mombasa ${b.osmId})", b.gateCoord)
            val totalWallSegs = b.fencePolygon.indices.sumOf { i ->
                val p0 = b.fencePolygon[i]
                val p1 = b.fencePolygon[(i + 1) % b.fencePolygon.size]
                splitFenceEdgeAroundGate(p0.xM, p0.yM, p1.xM, p1.yM, b.gateCoord?.xM, b.gateCoord?.yM, b.gateWidthM).size
            }
            assertTrue("Mombasa fence ${b.osmId} should keep closed loop segments", totalWallSegs >= b.fencePolygon.size)
        }

        val (cellSizeM, grid) = buildRoadGrid(
            combined.roads.map { r -> r.widthM to r.nodes.map { it.utmEast to it.utmNorth } }
        )
        val collisions = countRoadCollisionsForFences(
            cellSizeM,
            grid,
            fenced.map { b -> b.fencePolygon.map { it.utmEast to it.utmNorth } }
        )
        assertEquals("Combined Mombasa County fences must have 0 road overlaps/crossings", 0, collisions)
    }

    @Test
    fun testA8CorridorManifestAdaptiveSegmentsUnder5MbAndZeroRoadCollisions() {
        val manifestFile = resolveAssetFile("a8_corridor_manifest.json")
        val manifest = C58CorridorRepository.parseA8ManifestJson(manifestFile.readText())
        assertTrue("Expected >= 2 adaptive A8 segments, got ${manifest.segments.size}", manifest.segments.size >= 2)
        assertTrue("Expected 10 named A8 sections in manifest, got ${manifest.sections.size}", manifest.sections.size >= 8)

        val allSectionTitlesInBin = HashSet<String>()
        val allRoadRefsInBin = HashSet<String>()

        if (manifest.segments.size >= 3) {
            val spanBuckets = manifest.segments.map { kotlin.math.round(it.lengthKm / 10.0) }.toSet()
            assertTrue(
                "Expected density-adaptive unequal km spans across A8 segments, got ${manifest.segments.map { it.lengthKm }}",
                spanBuckets.size >= 2
            )
        }

        val combined = C58CorridorRepository.mergeC58SegmentStreamUnified(
            segmentSequence = manifest.segments.asSequence().map { seg ->
                val filename = seg.assetPath.substringAfterLast('/')
                val binFile = resolveAssetFile(filename)
                val byteSize = binFile.length()
                assertTrue(
                    "A8 segment ${seg.label} (${filename}) exceeds 5 MB limit: $byteSize bytes",
                    byteSize in 1L..5_000_000L
                )
                if (manifest.segments.size >= 2) {
                    assertTrue(
                        "A8 segment ${seg.label} (${filename}) is too small/fragmented: $byteSize bytes",
                        byteSize >= 1_500_000L
                    )
                }
                binFile.readBytes()
            },
            dataset = CorridorDatasetId.A8_MOMBASA_MALABA,
            manifestSections = manifest.sections,
            combinedRouteName = CorridorDatasetId.A8_MOMBASA_MALABA.routeName,
            perSegmentInspector = { idx, _, segBundle ->
                val seg = manifest.segments[idx]
                val filename = seg.assetPath.substringAfterLast('/')
                assertTrue("Expected binary flag for ${seg.label}", segBundle.metadata.isBinaryServed)
                assertTrue("Expected v4 named sections inside $filename", segBundle.sectors.isNotEmpty())
                for (s in segBundle.sectors) {
                    allSectionTitlesInBin.add("${s.shortLabel} ${s.title} ${s.roadClass}")
                }
                for (r in segBundle.roads) {
                    if (r.ref.isNotBlank()) allRoadRefsInBin.add(r.ref)
                }
            }
        ) ?: error("Failed to stream-merge A8 segments")

        assertTrue(
            "Expected Nairobi Expressway (A8/E) referenced inside .bin v4 sections: $allSectionTitlesInBin",
            allSectionTitlesInBin.any { it.contains("A8/E") || it.contains("Expressway", ignoreCase = true) }
        )
        assertTrue(
            "Expected Eldoret Bypass (A8 North) referenced inside .bin v4 sections: $allSectionTitlesInBin",
            allSectionTitlesInBin.any { it.contains("A8 North") || it.contains("Eldoret Bypass", ignoreCase = true) }
        )

        assertTrue("Expected combined A8 binary flag", combined.metadata.isBinaryServed)
        assertTrue(
            "Expected full Mombasa-to-Malaba latitude span across Equator, got minLat=${combined.summary.minLat}, maxLat=${combined.summary.maxLat}",
            combined.summary.minLat < -3.9 && combined.summary.maxLat > 0.5
        )
        assertTrue(
            "Expected corridor span > 800 km, got ${combined.summary.totalLengthKm} km",
            combined.summary.totalLengthKm > 800f
        )
        assertTrue(
            "Expected coastal min elevation (-10..40m), got ${combined.metadata.elevMinM}",
            combined.metadata.elevMinM in -10f..40f
        )
        assertTrue(
            "Expected highland crest elevation (2200..2950m), got ${combined.metadata.elevMaxM}",
            combined.metadata.elevMaxM in 2200f..2950f
        )
        assertTrue("Expected >= 50,000 houses in unified A8 corridor, got ${combined.houses.size}", combined.houses.size >= 50_000)
        assertTrue("Expected >= 8,000 roads in unified A8 corridor, got ${combined.roads.size}", combined.roads.size >= 8_000)
        assertTrue("Expected >= 100 waterways in unified A8 corridor, got ${combined.waterways.size}", combined.waterways.size >= 100)

        val commercialKinds = HashSet<GisLandmarkKind>()
        for (h in combined.houses) {
            commercialKinds.add(classifyGisLandmark(h.buildingType, h.amenity, h.name).kind)
        }
        for (p in combined.pois) {
            commercialKinds.add(classifyGisLandmark(p.category, "", p.name).kind)
        }
        assertTrue("Expected petrol stations in A8: $commercialKinds", GisLandmarkKind.PETROL_STATION in commercialKinds)
        assertTrue("Expected supermarkets/malls in A8: $commercialKinds", GisLandmarkKind.SUPERMARKET_MALL in commercialKinds)
        assertTrue("Expected warehouses in A8: $commercialKinds", GisLandmarkKind.WAREHOUSE_DEPOT in commercialKinds)
        assertTrue("Expected markets in A8: $commercialKinds", GisLandmarkKind.MARKET_CENTER in commercialKinds)
        assertTrue("Expected industrial facilities in A8: $commercialKinds", GisLandmarkKind.INDUSTRIAL_FACILITY in commercialKinds)
        assertTrue("Expected factories in A8: $commercialKinds", GisLandmarkKind.FACTORY_INDUSTRIAL in commercialKinds)

        val fenced = combined.houses.filter { it.hasFence }
        assertTrue("Expected >= 5,000 fenced compounds in unified A8 corridor, got ${fenced.size}", fenced.size >= 5_000)
        for (h in fenced) {
            assertTrue("Fence height must be > 0 for A8 ${h.osmId}", h.fenceHeightM > 0f)
            assertTrue("Fence polygon >= 3 pts for A8 ${h.osmId}", h.fencePolygon.size >= 3)
            assertTrue("Every fenced structure must have a gate (A8 ${h.osmId})", h.hasGate)
            assertNotNull("Gate coordinate must be populated (A8 ${h.osmId})", h.gateCoord)
            val totalWallSegs = h.fencePolygon.indices.sumOf { i ->
                val p0 = h.fencePolygon[i]
                val p1 = h.fencePolygon[(i + 1) % h.fencePolygon.size]
                splitFenceEdgeAroundGate(
                    p0.utmEast.toFloat(), p0.utmNorth.toFloat(),
                    p1.utmEast.toFloat(), p1.utmNorth.toFloat(),
                    h.gateCoord?.utmEast?.toFloat(), h.gateCoord?.utmNorth?.toFloat(),
                    h.gateWidthM
                ).size
            }
            assertTrue("A8 fence ${h.osmId} should keep closed loop segments", totalWallSegs >= h.fencePolygon.size)
        }

        val (cellSizeM, grid) = buildRoadGrid(
            combined.roads.map { r -> r.widthM to r.nodes.map { it.utmEast to it.utmNorth } }
        )
        val collisions = countRoadCollisionsForFences(
            cellSizeM,
            grid,
            fenced.map { h -> h.fencePolygon.map { it.utmEast to it.utmNorth } }
        )
        assertEquals("Unified Route A8 fences must have 0 road overlaps/crossings", 0, collisions)
    }

    @Test
    fun testA8CorridorSkeletonAndWindowedSegmentStreaming() {
        val manifestFile = resolveAssetFile("a8_corridor_manifest.json")
        val manifest = C58CorridorRepository.parseA8ManifestJson(manifestFile.readText())
        assertEquals("Expected 25 A8 binary segments", 25, manifest.segments.size)

        val bytesByIndex = HashMap<Int, ByteArray>(25)
        for (seg in manifest.segments) {
            val filename = seg.assetPath.substringAfterLast('/')
            val binFile = resolveAssetFile(filename)
            assertTrue("Expected ${filename} < 5MB", binFile.length() in 1L..5_000_000L)
            val raw = binFile.readBytes()
            assertEquals("Expected C58B magic header for ${filename}", "C58B", String(raw, 0, 4, Charsets.US_ASCII))
            bytesByIndex[seg.index] = raw
        }

        val skeleton = C58CorridorRepository.buildA8SkeletonFromStream(
            manifest = manifest,
            readSegment = { seg -> bytesByIndex[seg.index] },
            dataset = CorridorDatasetId.A8_MOMBASA_MALABA
        ) ?: error("Skeleton build failed")

        assertEquals(25, skeleton.segments.size)
        assertEquals(0, skeleton.baseBundle.houses.size)
        assertTrue("Expected >= 1500 overview arterial roads, got ${skeleton.baseBundle.roads.size}", skeleton.baseBundle.roads.size >= 1500)
        assertTrue("Expected >= 200 overview water polygons, got ${skeleton.baseBundle.waterPolygons.size}", skeleton.baseBundle.waterPolygons.size >= 200)
        assertTrue("Expected >= 400 overview towns/settlements, got ${skeleton.baseBundle.pois.size}", skeleton.baseBundle.pois.size >= 400)
        assertTrue("Expected totalManifestHouses >= 300000, got ${skeleton.totalManifestHouses}", skeleton.totalManifestHouses >= 300_000)
        assertTrue("Expected totalManifestRoads >= 35000, got ${skeleton.totalManifestRoads}", skeleton.totalManifestRoads >= 35_000)
        assertNotNull("Expected unified DEM grid on skeleton", skeleton.baseBundle.demGrid)

        // Sector 1 (Mombasa) should pick <= 3 segments near coastal start and load full local buildings & roads
        val s1SegMeta = skeleton.segments.first()
        val s1Indices = C58CorridorRepository.selectA8SegmentsForViewport(
            skeleton = skeleton,
            viewMinE = s1SegMeta.minUtmE,
            viewMaxE = s1SegMeta.maxUtmE,
            viewMinN = s1SegMeta.minUtmN,
            viewMaxN = s1SegMeta.maxUtmN,
            viewCenterE = s1SegMeta.centerUtmE,
            viewCenterN = s1SegMeta.centerUtmN,
            selectedSector = 1,
            maxSegments = 3
        )
        assertTrue("Expected 1..3 segments for S1, got $s1Indices", s1Indices.size in 1..3)
        assertTrue("Expected segment 1 selected for Mombasa, got $s1Indices", 1 in s1Indices)

        val s1Window = C58CorridorRepository.composeA8WindowBundle(
            skeleton = skeleton,
            activeSegments = s1Indices.mapNotNull { idx ->
                val meta = skeleton.segments.firstOrNull { it.entry.index == idx } ?: return@mapNotNull null
                val raw = bytesByIndex[idx] ?: return@mapNotNull null
                C58CorridorRepository.parseBinaryBytes(raw, CorridorDatasetId.A8_MOMBASA_MALABA, chainageOffsetM = meta.chainageOffsetM)
            }
        )
        assertTrue("Expected >= 5,000 houses streamed for Mombasa window, got ${s1Window.houses.size}", s1Window.houses.size >= 5_000)
        assertTrue("Expected >= 2,000 roads streamed for Mombasa window, got ${s1Window.roads.size}", s1Window.roads.size >= 2_000)
        assertTrue("Expected fenced properties inside Mombasa window", s1Window.houses.any { it.hasFence && it.hasGate })

        // Sector 6 (Nairobi Expressway) should pick central segments containing dense buildings
        val s6Spec = skeleton.baseBundle.sectors.firstOrNull { it.index == 6 } ?: error("Missing S6 spec")
        val s6Meta = skeleton.segments.firstOrNull { 6 in it.entry.sectorIds || it.chainageOffsetM >= s6Spec.startChainageM }
            ?: error("Missing S6 segment")
        val s6Indices = C58CorridorRepository.selectA8SegmentsForViewport(
            skeleton = skeleton,
            viewMinE = s6Meta.centerUtmE - 5000.0,
            viewMaxE = s6Meta.centerUtmE + 5000.0,
            viewMinN = s6Meta.centerUtmN - 5000.0,
            viewMaxN = s6Meta.centerUtmN + 5000.0,
            viewCenterE = s6Meta.centerUtmE,
            viewCenterN = s6Meta.centerUtmN,
            selectedSector = 6,
            maxSegments = 3
        )
        assertTrue("Expected 1..3 segments for S6 Nairobi, got $s6Indices", s6Indices.size in 1..3)
        val s6Window = C58CorridorRepository.composeA8WindowBundle(
            skeleton = skeleton,
            activeSegments = s6Indices.mapNotNull { idx ->
                val meta = skeleton.segments.firstOrNull { it.entry.index == idx } ?: return@mapNotNull null
                val raw = bytesByIndex[idx] ?: return@mapNotNull null
                C58CorridorRepository.parseBinaryBytes(raw, CorridorDatasetId.A8_MOMBASA_MALABA, chainageOffsetM = meta.chainageOffsetM)
            }
        )
        assertTrue("Expected >= 5,000 houses streamed for S6 window, got ${s6Window.houses.size}", s6Window.houses.size >= 5_000)
        assertTrue("Expected >= 1,500 roads streamed for S6 window, got ${s6Window.roads.size}", s6Window.roads.size >= 1_500)
    }
}
