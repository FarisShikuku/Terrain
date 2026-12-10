package com.example.model

enum class MainAppView(
    val label: String,
    val iconTag: String,
    val emoji: String = "🗺️",
    val subtitle: String = "",
    val category: String = "Binary GIS & Terrain"
) {
    MAGADI_TOWN_3X5("Magadi Town 3×5km (1m)", "magadi_town", "🏙️", "Binary OSM Roads, Buildings & 1m DEM", "Magadi & C58 Binary Datasets"),
    C58_CORRIDOR_3KM("Route C58 ±1.5km Map", "c58_corridor", "🛣️", "Non-Box 3km Ribbon • Buildings & Roads", "Magadi & C58 Binary Datasets"),
    KENYA_GRID_VIEW("Magadi & C58 Binary Data", "map", "🗺️", "Corridor Ribbon, 25 Terrain Chunks & .bin", "Magadi & C58 Binary Datasets"),
    TERRAIN_VIEW("Procedural Terrain", "terrain", "⛰️", "Magadi C58 50km Terrain, Contours & CDLOD", "Magadi Terrain Engine"),
    ROAD_VIEW("Road Network System", "road", "🛣️", "C++ Bridges, Splines, Lanes & Shaders", "C58 Road Engineering")
}
