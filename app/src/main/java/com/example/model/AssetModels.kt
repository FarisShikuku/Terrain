package com.example.model

enum class MainAppView(
    val label: String,
    val iconTag: String,
    val emoji: String = "🗺️",
    val subtitle: String = "",
    val category: String = "Binary GIS & Terrain"
) {
    MAGADI_TOWN_3X5("Magadi Town 3×5km (1m)", "magadi_town", "🏙️", "Binary OSM Roads, Buildings & 1m DEM", "Magadi, C58, Lang'ata, Mombasa & A8"),
    C58_CORRIDOR_3KM("Route C58 ±1.5km Map", "c58_corridor", "🛣️", "Non-Box 3km Ribbon • Buildings & Roads", "Magadi, C58, Lang'ata, Mombasa & A8"),
    LANGATA_CORRIDOR_3KM("Lang'ata Road ±1.5km", "langata_corridor", "🛣️", "Nairobi Non-Box 3km Ribbon • OSM & DEM", "Magadi, C58, Lang'ata, Mombasa & A8"),
    MOMBASA_BLOCKS("Mombasa County (1m)", "mombasa_county", "🏝️", "Combined Coastal County • OSM & 1m DEM", "Magadi, C58, Lang'ata, Mombasa & A8"),
    A8_CORRIDOR_3KM("Route A8 Mombasa–Malaba", "a8_corridor", "🛣️", "Combined ~950km Ribbon • A8/E & A8N", "Magadi, C58, Lang'ata, Mombasa & A8"),
    KENYA_GRID_VIEW("Magadi & C58 Binary Data", "map", "🗺️", "Corridor Ribbon, 25 Terrain Chunks & .bin", "Magadi, C58, Lang'ata, Mombasa & A8"),
    TERRAIN_VIEW("Procedural Terrain", "terrain", "⛰️", "Magadi C58 50km Terrain, Contours & CDLOD", "Magadi Terrain Engine"),
    ROAD_VIEW("Road Network System", "road", "🛣️", "C++ Bridges, Splines, Lanes & Shaders", "C58 Road Engineering")
}
