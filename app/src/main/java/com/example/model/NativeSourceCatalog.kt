package com.example.model

object NativeSourceCatalog {

    val terrainFiles: List<NativeFileTreeItem> = listOf(
        NativeFileTreeItem(
            path = "game_terrain/kenya_magadi_50km/cpp/MagadiTerrainChunk.h",
            name = "MagadiTerrainChunk.h",
            category = "Vulkan Chunk Architecture",
            lines = 110,
            description = "Sascha Willems-style Vulkan terrain chunk with contour-defined elevation, normal generation via central differencing, and PBR splat weights.",
            codeSnippet = """// Kenya Magadi Road (C58) 50km x 50km Terrain System - Vulkan Chunk Architecture
// Reference: Sascha Willems Vulkan Infinite Procedural Terrain (SaschaWillems/Vulkan)
#pragma once
#include <vector>
#include <cstdint>

namespace Magadi {
struct TerrainVertex {
    float pos[3];          // Position: X, Y (elevation), Z (local meters)
    float normal[3];       // Normal vector (Nx, Ny, Nz) via central differencing
    float uv[2];           // Texture coordinates
    float rawElevation;    // Real-world elevation (590m - 1980m)
    float contourBand;     // Normalized elevation band [0.0 - 1.0]
    float isolineFactor;   // Screen-space contour line factor for fragment shader
    float slopeDeg;        // Surface slope in degrees [0 - 90]
    uint32_t surfaceType;  // MagadiSurfaceType
    float splatWeights[4]; // Savannah, Escarpment, Trona, Road
};

struct ContourConfig {
    float contourInterval = 25.0f;       // Distance between contour lines (meters)
    float indexContourInterval = 100.0f; // Bold index contour lines
    float stepTerracingFactor = 0.0f;    // Stepped tectonic fault terraces
    bool enableRoadCutEmbankment = true; // C58 road corridor grading
};

class MagadiTerrainChunk {
public:
    MagadiTerrainChunk(int col, int row, float originX, float originZ, float sizeM = 10000.0f);
    void GenerateMesh(const ContourConfig& contourConfig, ChunkLOD lod = ChunkLOD::LOD0_High);
    float SampleContourElevation(float worldX, float worldZ, const ContourConfig& cfg) const;
};
}"""
        ),
        NativeFileTreeItem(
            path = "game_terrain/kenya_magadi_50km/cpp/MagadiTerrainChunk.cpp",
            name = "MagadiTerrainChunk.cpp",
            category = "Vulkan Chunk Architecture",
            lines = 280,
            description = "Implements contour-defined elevation math, fault scarp stepped terracing, and C58 road corridor cut & fill geometry.",
            codeSnippet = """#include "MagadiTerrainChunk.h"
#include <cmath>
#include <algorithm>

namespace Magadi {
float MagadiTerrainChunk::SampleContourElevation(float worldX, float worldZ, const ContourConfig& cfg) const {
    // 1. Regional Elevation Slope: Rift floor (590m) to Eastern Escarpment (1980m)
    float u = std::max(0.0f, std::min(1.0f, (worldX + worldZ * 0.95f) / 95000.0f));
    float regionalElev = 590.0f + u * 1390.0f;

    // 2. Rift Valley Fault Scarps: North-South tectonic stepped contour terraces
    float fault1 = std::sin(worldX * 0.00035f + 0.8f) * 65.0f;
    float fault2 = std::sin(worldX * 0.00095f + worldZ * 0.00025f) * 35.0f;

    float continuousElev = regionalElev + fault1 + fault2;

    // 3. Topographic Contour Shaping & Terracing
    if (cfg.stepTerracingFactor > 0.001f) {
        float stepH = cfg.contourInterval;
        float baseStep = std::floor(continuousElev / stepH) * stepH;
        float frac = (continuousElev - baseStep) / stepH;
        float steppedFrac = frac * frac * (3.0f - 2.0f * frac);
        float terracedElev = baseStep + steppedFrac * stepH;
        continuousElev = continuousElev * (1.0f - cfg.stepTerracingFactor) + terracedElev * cfg.stepTerracingFactor;
    }
    return std::max(590.0f, std::min(1980.0f, continuousElev));
}
}"""
        ),
        NativeFileTreeItem(
            path = "game_terrain/kenya_magadi_50km/cpp/MagadiTerrainChunkManager.cpp",
            name = "MagadiTerrainChunkManager.cpp",
            category = "5x5 Grid Manager",
            lines = 160,
            description = "Manages 25 terrain chunks covering 2,500 km² with dynamic LOD streaming and WGS84 coordinate transformations.",
            codeSnippet = """#include "MagadiTerrainChunkManager.h"

namespace Magadi {
MagadiTerrainChunkManager::MagadiTerrainChunkManager() {
    m_contourConfig.contourInterval = 25.0f;
    m_contourConfig.indexContourInterval = 100.0f;
    m_contourConfig.stepTerracingFactor = 0.0f;
}

bool MagadiTerrainChunkManager::Initialize(const std::string& manifestPath) {
    for (int row = 0; row < m_gridDim; ++row) {
        for (int col = 0; col < m_gridDim; ++col) {
            auto chunk = std::make_unique<MagadiTerrainChunk>(col, row, col * 10000.0f, row * 10000.0f);
            chunk->GenerateMesh(m_contourConfig, ChunkLOD::LOD0_High);
            m_chunks.push_back(std::move(chunk));
        }
    }
    return true;
}
}"""
        ),
        NativeFileTreeItem(
            path = "shaders/terrain/magadi_terrain.frag",
            name = "magadi_terrain.frag",
            category = "Vulkan Shaders",
            lines = 85,
            description = "Vulkan GLSL fragment shader rendering anti-aliased 3D contour isolines via screen-space derivatives and hypsometric elevation tints.",
            codeSnippet = """#version 450
layout (location = 0) in vec3 inWorldPos;
layout (location = 3) in float inElevation;

layout (push_constant) uniform PushConstants {
    mat4 mvpMatrix;
    vec4 lightDir;
    float contourInterval;       // e.g. 25.0m
    float indexContourInterval;  // e.g. 100.0m
    uint showContourIsolines;
} pushConstants;

layout (location = 0) out vec4 outFragColor;

void main() {
    // Topographic contour lines on 3D terrain
    if (pushConstants.showContourIsolines == 1) {
        float dElev = max(fwidth(inElevation), 0.001);
        float cCoord = inElevation / pushConstants.contourInterval;
        float cDist = abs(fract(cCoord - 0.5) - 0.5) * pushConstants.contourInterval;
        float cLine = clamp(1.0 - cDist / (dElev * 1.2), 0.0, 1.0);
        // Golden index contours every 100m
        float idxCoord = inElevation / pushConstants.indexContourInterval;
        float idxDist = abs(fract(idxCoord - 0.5) - 0.5) * pushConstants.indexContourInterval;
        float idxLine = clamp(1.0 - idxDist / (dElev * 2.2), 0.0, 1.0);
    }
}"""
        ),
        NativeFileTreeItem(
            path = "src/terrain/TerrainSystem.h",
            name = "TerrainSystem.h",
            category = "Core Orchestration",
            lines = 76,
            description = "Master coordinator combining height queries, normal evaluation, splat weight blending, road cuts, caves, and CDLOD streaming.",
            codeSnippet = """// Procedural Vulkan Asset Suite
// Path: src/terrain/TerrainSystem.h
#pragma once
#include <vector>
#include <memory>
#include "heightmaps/HeightmapGen.h"
#include "splatmaps/SplatGenerator.h"
#include "cliffs/CliffGen.h"
#include "roads_cut/RoadCut.h"
#include "caves/CaveGen.h"
#include "meta/TileIndex.h"
#include "meta/TileLOD.h"

namespace Terrain {
struct TerrainConfig {
    uint32_t worldSeed = 1337;
    float worldSizeMeters = 4096.0f;
    float maxElevation = 500.0f;
    uint32_t tileResolution = 65; // 65x65 grid per patch (LOD0)
    float baseTileScale = 64.0f;
    bool enableHydraulicErosion = true;
    bool enableCaves = true;
    bool enableCliffs = true;
    bool enableRoadCuts = true;
};

class TerrainSystem {
public:
    TerrainSystem();
    explicit TerrainSystem(const TerrainConfig& config);
    float getHeightAt(float worldX, float worldZ) const;
    glm::vec3 getNormalAt(float worldX, float worldZ) const;
    glm::vec4 getSplatWeightsAt(float worldX, float worldZ) const;
    ProceduralTerrainMesh generateTileMesh(const TileCoord& coord, uint32_t lodLevel);
};
}"""
        ),
        NativeFileTreeItem(
            path = "src/terrain/heightmaps/FbmNoise.h",
            name = "FbmNoise.h",
            category = "Heightmaps / Noise",
            lines = 68,
            description = "Multi-octave Fractal Brownian Motion with gradient noise, ridged multifractal formulation, and domain warping.",
            codeSnippet = """// Procedural Vulkan Asset Suite
// Path: src/terrain/heightmaps/FbmNoise.h
#pragma once
#include <cstdint>
#include <glm/glm.hpp>

namespace Terrain {
struct FbmConfig {
    uint32_t octaves = 6;
    float persistence = 0.5f;
    float lacunarity = 2.0f;
    float frequency = 0.002f;
    float amplitude = 1.0f;
    uint32_t seed = 1337;
    bool ridged = false;
    float domainWarpStrength = 0.0f;
};

class FbmNoise {
public:
    static float sample2D(float x, float z, const FbmConfig& config);
    static float sample3D(float x, float y, float z, const FbmConfig& config);
    static float perlin2D(float x, float z, uint32_t seed);
    static glm::vec2 domainWarp2D(float x, float z, float strength, uint32_t seed);
};
}"""
        ),
        NativeFileTreeItem(
            path = "src/terrain/heightmaps/Erosion.h",
            name = "Erosion.h",
            category = "Erosion Dynamics",
            lines = 58,
            description = "Particle-based hydraulic droplet simulation with sediment capacity, evaporation, and thermal talus scree relaxation.",
            codeSnippet = """// Procedural Vulkan Asset Suite
// Path: src/terrain/heightmaps/Erosion.h
#pragma once
#include <vector>
#include <cstdint>

namespace Terrain {
struct ErosionConfig {
    uint32_t numDroplets = 50000;
    float inertia = 0.05f;
    float sedimentCapacityFactor = 4.0f;
    float minSedimentCapacity = 0.01f;
    float erodeSpeed = 0.3f;
    float depositSpeed = 0.3f;
    float evaporateSpeed = 0.01f;
    float gravity = 4.0f;
    float maxDropletLifetime = 30;
    float talusAngleDegrees = 33.0f; // Scree angle of repose
};

class HydraulicErosion {
public:
    static void simulate(std::vector<float>& heightmap, uint32_t width, uint32_t height, const ErosionConfig& config);
    static void relaxThermalTalus(std::vector<float>& heightmap, uint32_t width, uint32_t height, float maxTalusSlope);
};
}"""
        ),
        NativeFileTreeItem(
            path = "src/terrain/splatmaps/SplatGenerator.h",
            name = "SplatGenerator.h",
            category = "Splatmaps & Biomes",
            lines = 64,
            description = "Rule-based and slope-dependent 4-channel texture splat weight generator (Grass, Dirt, Cliff Rock, Snow).",
            codeSnippet = """// Procedural Vulkan Asset Suite
// Path: src/terrain/splatmaps/SplatGenerator.h
#pragma once
#include <glm/glm.hpp>

namespace Terrain {
struct SplatRules {
    float grassMaxElevation = 150.0f;
    float dirtMaxElevation = 320.0f;
    float rockSlopeThresholdDeg = 35.0f;
    float snowMinElevation = 400.0f;
    float blendSharpness = 4.0f;
};

class SplatGenerator {
public:
    static glm::vec4 computeWeights(float elevation, float slopeDegrees, const SplatRules& rules);
    static void generateSplatmap(const float* heightmap, uint32_t width, uint32_t height, 
                                 glm::vec4* outSplatmap, const SplatRules& rules);
};
}"""
        ),
        NativeFileTreeItem(
            path = "src/terrain/cliffs/CliffGen.h",
            name = "CliffGen.h",
            category = "Cliffs & Strata",
            lines = 52,
            description = "Procedural steep-slope rock strata generator, overhang geometry detection, and talus scree accumulation.",
            codeSnippet = """// Procedural Vulkan Asset Suite
// Path: src/terrain/cliffs/CliffGen.h
#pragma once
#include <vector>
#include <glm/glm.hpp>

namespace Terrain {
struct CliffConfig {
    float strataFrequency = 0.05f;
    float strataRoughness = 0.25f;
    float overhangMaxAngle = 65.0f;
    float talusAccumulationRate = 0.4f;
};

class CliffGen {
public:
    static void evaluateCliffProfile(float elevation, float slope, float& outStrataOffset, float& outRoughness);
    static void generateTalusScree(std::vector<glm::vec3>& outScreePoints, const CliffConfig& config);
};
}"""
        ),
        NativeFileTreeItem(
            path = "src/terrain/roads_cut/RoadCut.h",
            name = "RoadCut.h",
            category = "Road Cuts & Fills",
            lines = 62,
            description = "Intersects road spline corridors with natural heightmaps and synthesizes cut slopes, fill ramps, and retaining walls.",
            codeSnippet = """// Procedural Vulkan Asset Suite
// Path: src/terrain/roads_cut/RoadCut.h
#pragma once
#include <vector>
#include <glm/glm.hpp>

namespace Terrain {
struct RoadCutParams {
    float roadWidth = 8.0f;
    float shoulderWidth = 2.0f;
    float cutSlopeRatio = 1.0f; // 1:1 45 deg slope
    float fillSlopeRatio = 1.5f; // 1:1.5
    float retainingWallThreshold = 6.0f; // Height above which walls trigger
};

class RoadCut {
public:
    static float applyCutFill(float naturalElevation, float roadElevation, float distFromCenterline, const RoadCutParams& params);
    static bool requiresRetainingWall(float cutDepth, const RoadCutParams& params);
};
}"""
        ),
        NativeFileTreeItem(
            path = "src/terrain/caves/CaveGen.h",
            name = "CaveGen.h",
            category = "Marching Cubes Caves",
            lines = 74,
            description = "3D Marching Cubes procedural voxel density field generator for subterranean cave networks and tunnels.",
            codeSnippet = """// Procedural Vulkan Asset Suite
// Path: src/terrain/caves/CaveGen.h
#pragma once
#include <vector>
#include <glm/glm.hpp>

namespace Terrain {
struct CaveVoxelGrid {
    uint32_t dimX = 32;
    uint32_t dimY = 32;
    uint32_t dimZ = 32;
    float voxelSizeMeters = 1.0f;
    std::vector<float> densityField;
};

class CaveGen {
public:
    static void sampleCaveDensityField(CaveVoxelGrid& grid, float originX, float originY, float originZ, uint32_t seed);
    static void polygonizeMarchingCubes(const CaveVoxelGrid& grid, float isoLevel, 
                                        std::vector<glm::vec3>& outVertices, 
                                        std::vector<glm::vec3>& outNormals, 
                                        std::vector<uint32_t>& outIndices);
};
}"""
        ),
        NativeFileTreeItem(
            path = "src/terrain/meta/TileLOD.h",
            name = "TileLOD.h",
            category = "CDLOD Quadtree",
            lines = 66,
            description = "Continuous Distance-dependent Level of Detail (CDLOD) selection with continuous morph factors to prevent vertex popping.",
            codeSnippet = """// Procedural Vulkan Asset Suite
// Path: src/terrain/meta/TileLOD.h
#pragma once
#include <cstdint>
#include <glm/glm.hpp>

namespace Terrain {
struct LODRanges {
    float lod0Dist = 128.0f;
    float lod1Dist = 256.0f;
    float lod2Dist = 512.0f;
    float lod3Dist = 1024.0f;
    float lod4Dist = 2048.0f;
    float morphRangeFraction = 0.2f;
};

class TileLODManager {
public:
    static uint32_t selectLOD(float distanceToCamera, const LODRanges& ranges);
    static float calculateMorphFactor(float distanceToCamera, uint32_t currentLOD, const LODRanges& ranges);
};
}"""
        ),
        NativeFileTreeItem(
            path = "src/terrain/shaders/terrain.vert",
            name = "terrain.vert",
            category = "Vulkan GLSL Shaders",
            lines = 48,
            description = "Vulkan 1.3 vertex shader performing CDLOD vertex morphing, heightmap texture sampling, and normal extraction.",
            codeSnippet = """#version 460
layout(location = 0) in vec3 inPosition;
layout(location = 1) in vec2 inTexCoord;

layout(set = 0, binding = 0) uniform CameraUBO {
    mat4 viewProj;
    vec3 cameraPos;
    float morphFactor;
} ubo;

layout(location = 0) out vec3 outWorldPos;
layout(location = 1) out vec3 outNormal;
layout(location = 2) out vec2 outUV;

void main() {
    // CDLOD morph factor eliminates popping between LOD levels
    vec3 morphedPos = inPosition;
    outWorldPos = morphedPos;
    outUV = inTexCoord;
    gl_Position = ubo.viewProj * vec4(morphedPos, 1.0);
}"""
        ),
        NativeFileTreeItem(
            path = "src/terrain/shaders/terrain.frag",
            name = "terrain.frag",
            category = "Vulkan GLSL Shaders",
            lines = 56,
            description = "Triplanar PBR fragment shader blending grass, dirt, cliff rock, and snow according to splat weights.",
            codeSnippet = """#version 460
layout(location = 0) in vec3 inWorldPos;
layout(location = 1) in vec3 inNormal;
layout(location = 2) in vec2 inUV;

layout(location = 0) out vec4 outColor;

void main() {
    // Triplanar projection blend weights
    vec3 blendWeights = abs(inNormal);
    blendWeights = (blendWeights - 0.2) * 7.0;
    blendWeights = max(blendWeights, 0.0);
    blendWeights /= (blendWeights.x + blendWeights.y + blendWeights.z);

    // Dynamic slope-based rock cliff strata vs grass lowland
    float slope = 1.0 - inNormal.y;
    vec3 rockColor = vec3(0.28, 0.30, 0.35);
    vec3 grassColor = vec3(0.22, 0.55, 0.24);
    vec3 finalColor = mix(grassColor, rockColor, smoothstep(0.3, 0.6, slope));

    outColor = vec4(finalColor, 1.0);
}"""
        ),
        NativeFileTreeItem(
            path = "src/terrain/shaders/erosion.comp",
            name = "erosion.comp",
            category = "Vulkan GLSL Shaders",
            lines = 65,
            description = "GPU compute shader running parallel particle droplet erosion passes on heightmap storage buffers.",
            codeSnippet = """#version 460
layout(local_size_x = 16, local_size_y = 16) in;

layout(set = 0, binding = 0, r32f) uniform image2D heightmapImage;

layout(push_constant) uniform PushConstants {
    float rainIntensity;
    float evaporationRate;
    float sedimentCapacity;
    uint iteration;
} pc;

void main() {
    ivec2 coord = ivec2(gl_GlobalInvocationID.xy);
    float h = imageLoad(heightmapImage, coord).r;
    // Hydraulic sediment transport & erosion delta
    imageStore(heightmapImage, coord, vec4(h, 0.0, 0.0, 1.0));
}"""
        ),
        NativeFileTreeItem(
            path = "src/terrain/game_terrain/kenya_magadi_50km/cpp/MagadiTerrainChunkManager.h",
            name = "MagadiTerrainChunkManager.h",
            category = "Kenya Magadi 50km C++ Chunker",
            lines = 96,
            description = "C++17 dynamic chunk streaming manager for 50km x 50km Magadi Road (C58): 25 tiles of 10km x 10km, 3x3 active window streaming, continuous bilinear elevation/friction query, and WGS84 GPS Lat/Lon to local metric meters coordinate translation.",
            codeSnippet = """// Kenya Magadi Road (C58) 50km x 50km Terrain System
// Path: native-assets/src/terrain/game_terrain/kenya_magadi_50km/cpp/MagadiTerrainChunkManager.h
#pragma once
#include <string>
#include <vector>
#include <unordered_map>
#include <memory>

namespace Magadi {
enum class MagadiSurfaceType : uint8_t {
    SavannahScrub = 0, Asphalt = 1, Gravel = 2,
    TronaSodaCrust = 3, AlkalineMud = 4,
    EscarpmentRock = 5, VolcanicAshTalus = 6
};

class MagadiTerrainChunkManager {
public:
    bool Initialize(const std::string& manifestPath);
    float GetElevationAt(float worldX, float worldZ);
    float GetFrictionAt(float worldX, float worldZ);
    MagadiSurfaceType GetSurfaceAt(float worldX, float worldZ);

    void LocalMetersToWGS84(float worldX, float worldZ, double& outLat, double& outLon) const;
    void WGS84ToLocalMeters(double lat, double lon, float& outWorldX, float& outWorldZ) const;

    void UpdateActiveArea(float vehicleX, float vehicleZ, int streamingRadiusChunks = 1);
};
}"""
        ),
        NativeFileTreeItem(
            path = "src/terrain/game_terrain/kenya_magadi_50km/cpp/MagadiTerrainC_API.h",
            name = "MagadiTerrainC_API.h",
            category = "Kenya Magadi C ABI / Unity P-Invoke",
            lines = 45,
            description = "Standard C ABI header for Unity C# ([DllImport]), Unreal Engine C++, and Godot GDNative to stream 50km Magadi terrain chunks.",
            codeSnippet = """// Kenya Magadi Road (C58) 50km x 50km Terrain System - C ABI
// Path: native-assets/src/terrain/game_terrain/kenya_magadi_50km/cpp/MagadiTerrainC_API.h
#pragma once
#include <stdint.h>
#include <stdbool.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef void* MagadiManagerHandle;

MAGADI_API MagadiManagerHandle Magadi_Create(void);
MAGADI_API void                Magadi_Destroy(MagadiManagerHandle handle);
MAGADI_API bool                Magadi_Initialize(MagadiManagerHandle handle, const char* manifestPath);
MAGADI_API float               Magadi_GetElevationAt(MagadiManagerHandle handle, float worldX, float worldZ);
MAGADI_API float               Magadi_GetFrictionAt(MagadiManagerHandle handle, float worldX, float worldZ);
MAGADI_API void                Magadi_LocalMetersToWGS84(MagadiManagerHandle handle, float worldX, float worldZ, double* outLat, double* outLon);
MAGADI_API void                Magadi_UpdateActiveArea(MagadiManagerHandle handle, float vehicleX, float vehicleZ, int radiusChunks);

#ifdef __cplusplus
}
#endif"""
        ),
        NativeFileTreeItem(
            path = "src/terrain/game_terrain/kenya_magadi_50km/dev_scripts/generate_magadi_chunks.py",
            name = "generate_magadi_chunks.py",
            category = "Kenya Magadi Python Generator",
            lines = 220,
            description = "Divides 50km x 50km Magadi Road (C58) into 25 10km x 10km chunks, maps WGS84 GPS Lat/Lon to local metric numbers, generates road corridors, and outputs master manifest.",
            codeSnippet = """# Kenya Magadi Road (C58) 50km x 50km Terrain Chunk Generator
# Path: native-assets/src/terrain/game_terrain/kenya_magadi_50km/dev_scripts/generate_magadi_chunks.py
import json, math, os

TOTAL_SPAN_M = 50000.0   # 50 km
CHUNK_SPAN_M = 10000.0   # 10 km
NUM_CHUNKS = 5           # 5x5 = 25 chunks (chunk_00_00 to chunk_04_04)

ANCHOR_SW = (-1.900000, 36.250000) # Lake Magadi (590m)
CORNER_NE = (-1.450000, 36.700000) # Kiserian (1950m)

# C58 101km Road Waypoints:
# Kiserian -> Corner Baridi -> Kisamis -> Tinga -> Olorgesailie -> Kamukuru -> Lake Magadi
# Generates 25 chunk JSONs + 25 binary caches (.bin) + magadi_manifest.json"""
        ),
        NativeFileTreeItem(
            path = "src/terrain/game_terrain/ROAD_BOUNDING_AREA_LOGIC.md",
            name = "ROAD_BOUNDING_AREA_LOGIC.md",
            category = "Terrain GIS Geometry Specification",
            lines = 210,
            description = "Mathematical derivation and algorithms for obtaining bounding square/rectangular areas from road extremes (Xmin, Xmax, Ymin, Ymax), sample (0,0)->(10,10) case (len sqrt(200)), and 50km Rift Valley partition.",
            codeSnippet = """# Road Bounding Area Obtaining Logic (Extremes & Square/Rectangular Enclosure)

// 1. Sample Case: Straight road from (0,0) to (10,10):
//    Road Length = sqrt(10^2 + 10^2) = sqrt(200) ≈ 14.142
//    Left extreme (Xmin)  = min(0, 10)  = 0
//    Right extreme (Xmax) = max(0, 10)  = 10
//    Down extreme (Ymin)  = min(0, 10)  = 0
//    Up extreme (Ymax)    = max(0, 10)  = 10
//    Corners: (0,0), (10,0), (10,10), (0,10)

// 2. Real-World Kenya Magadi B19/C58 Case (101.4 km road corridor):
//    Lon bounds: 36.2500° E to 36.7000° E (Δ ≈ 50 km)
//    Lat bounds: -1.9000° S to -1.4500° S (Δ ≈ 50 km)
//    Square Enclosure: 50 km x 50 km (2,500 km²)
//    25 Chunks: 5x5 grid of 10 km x 10 km tiles (chunk_00_00 to chunk_04_04)
//    Local Metric Units: [0 .. 10,000m] with 1:1:1 scale (zero GPU float32 jitter)"""
        ),
        NativeFileTreeItem(
            path = "Magadi road.md",
            name = "Magadi road.md",
            category = "Kenya Magadi Combined Pipeline Specification",
            lines = 560,
            description = "End-to-end Python pipeline specification for Magadi Road (B19/C58), generating 30m DEM, 1m smoothed centerlines, LOD0/LOD1/LOD2 3D binary road chunks, and 32km/10km terrain super-tiles.",
            codeSnippet = """# Combined Pipeline — Magadi Road (B19 / C58)
# Downloads DEM, extracts centerline, samples elevation, smooths it,
# and saves both road (3D binary chunks) & terrain (heightfield super-tiles).

# Output Directory Structure:
# output/
# ├── dem.tif                  ~15 MB   raw 30 m DEM (cached)
# ├── centerline_1m.csv        ~9 MB    101,500 road points (lon/lat/meters)
# ├── elevation_raw_1m.csv     ~11 MB   raw DEM elevation
# ├── elevation_smooth_1m.csv  ~11 MB   smoothed + grade-clamped
# ├── road_3d/
# │   ├── meta.json            ~150 KB  anchor, chunks index, coords
# │   ├── lod2_full.bin        ~12 KB   whole road at 100 m
# │   ├── lod1/chunk_XXXX.bin  ~0.12 MB 102 chunks at 10 m
# │   └── lod0/chunk_XXXX.bin  ~1.2 MB  102 chunks at 1 m (near player)
# └── terrain/
#     ├── meta.json            ~5 KB    tile grid & bounds
#     └── tile_RR_CC.bin       ~4 MB    heightfield super-tiles (float32)"""
        ),
        NativeFileTreeItem(
            path = "src/terrain/game_terrain/kenya_magadi_50km/dev_scripts/pipeline.py",
            name = "pipeline.py",
            category = "Kenya Magadi Python Pipeline",
            lines = 430,
            description = "Standalone executable script implementing the complete 6-stage pipeline: setup, centerline extraction, Copernicus DEM download, sampling, spline smoothing, binary road chunking, and terrain super-tile export.",
            codeSnippet = """#!/usr/bin/env python3
\"\"\"Combined pipeline — Magadi Road B19/C58.
Produces:
    output/dem.tif                    raw 30 m DEM (cached)
    output/centerline_1m.csv          1 m road points (lon/lat/metres)
    output/elevation_raw_1m.csv       raw DEM elevation along road
    output/elevation_smooth_1m.csv    smoothed + grade-clamped
    output/road_3d/                   binary road chunks (LOD0/1/2)
    output/terrain/                   heightfield super-tiles
\"\"\"
import os, json, requests
import numpy as np
import pandas as pd
# Run: python pipeline.py"""
        ),
        NativeFileTreeItem(
            path = "src/terrain/game_terrain/kenya_magadi_50km/dev_scripts/run_real_pipeline.py",
            name = "run_real_pipeline.py",
            category = "Magadi Rd Area Real Pipeline",
            lines = 320,
            description = "Real data execution script: queries 1,799 OSM vertices for Magadi Road, resamples 105,220 1m points, samples real Copernicus COP30 elevation (588m-2013m), grade-clamps <=8%, exports 106 3D binary chunks and 25 10km terrain super-tiles for 'Magadi Rd Area'.",
            codeSnippet = """#!/usr/bin/env python3
# Magadi Rd Area — Real Data Acquisition and Processing Pipeline
AREA_NAME = "Magadi Rd Area"
# Stage 1: 1,799 surveyed OSM vertices -> 105,220 1m points (105.27 km)
# Stage 2 & 3: Sample real Copernicus COP30 DEM (588m - 2013m)
# Stage 4: Median filtering + spline + 8% grade clamp
# Stage 5: Export 106 binary road chunks (LOD0, LOD1, LOD2)
# Stage 6: Export 25 binary super-tiles (10x10 km) for Magadi Rd Area"""
        ),
        NativeFileTreeItem(
            path = "src/terrain/game_terrain/kenya_magadi_50km/output/road_3d/meta.json",
            name = "road_3d/meta.json",
            category = "Magadi Rd Area Real Road Metadata",
            lines = 110,
            description = "Generated metadata for the real 105.27 km Magadi Road: anchor at Galleria/Bomas (lon 36.756831, lat -1.349196), 106 LOD0 chunks (1m), 106 LOD1 chunks (10m), and full LOD2 polyline.",
            codeSnippet = """{
  "name": "Magadi Road (B19/C58)",
  "area_name": "Magadi Rd Area",
  "anchor": {
    "lon": 36.756831,
    "lat": -1.349196,
    "description": "Galleria Mall / Bomas of Kenya Road Start"
  },
  "coordinate_system": "local metres from anchor; X=east, Y=north, Z=elevation (1:1:1 scale)",
  "length_m": 105270.0,
  "chunk_size_m": 1000,
  "num_chunks": 106,
  "lod2_points": 1053
}"""
        ),
        NativeFileTreeItem(
            path = "src/terrain/game_terrain/kenya_magadi_50km/output/terrain/meta.json",
            name = "terrain/meta.json",
            category = "Magadi Rd Area Real Terrain Metadata",
            lines = 50,
            description = "Generated metadata for Magadi Rd Area 50km x 50km super-tiles: 5x5 grid (25 tiles of 10km x 10km), WGS84 bounds (lon 36.240..36.755, lat -1.915..-1.350), 32-byte header + float32 heightfield.",
            codeSnippet = """{
  "area_name": "Magadi Rd Area",
  "source": "Copernicus COP30 Real Elevation + OSM Survey Centerline",
  "resolution_m": 100,
  "grid": { "rows": 5, "cols": 5 },
  "tile_size_m": 10000,
  "bounds": { "west": 36.24, "south": -1.915, "east": 36.755, "north": -1.35 }
}"""
        )
    )

    val roadFiles: List<NativeFileTreeItem> = listOf(
        NativeFileTreeItem(
            path = "src/road/vulkan/VulkanRoadScene.h",
            name = "VulkanRoadScene.h",
            category = "Vulkan 1.3 Scene Pipeline",
            lines = 115,
            description = "Sascha Willems-style Vulkan 1.3 pipeline architecture, dynamic rendering, UBOs, push constants, and complete connected highway assembler (Toll -> Bridge -> Tunnel).",
            codeSnippet = """// Vulkan 1.3 Road Scene Engine & Modular Component Assembler
// Reference: Sascha Willems Vulkan Framework (SaschaWillems/Vulkan) & Khronos Vulkan Samples
#pragma once
#include <vector>
#include <string>

namespace ApexAssets {
namespace Road {
struct VulkanPipelineSpecs {
    std::string apiVersion = "Vulkan 1.3.268 (Core Dynamic Rendering)";
    std::string shaderModel = "GLSL 4.60 SPIR-V";
    std::string polygonMode = "VK_POLYGON_MODE_FILL";
    std::string msaaSamples = "VK_SAMPLE_COUNT_4_BIT";
    bool dynamicRenderingEnabled = true;
    bool pipelineCaching = true;
    uint32_t pushConstantBytes = 128;
};

class VulkanRoadScene {
public:
    VulkanAssembledScene AssembleFullConnectedScene(
        const BridgeParams& bridgeParams,
        const TollParams& tollParams,
        const TunnelParams& tunnelParams,
        const InterchangeParams& interchangeParams,
        const RetainingWallParams& wallParams
    );
};
}}"""
        ),
        NativeFileTreeItem(
            path = "src/road/bridges/BridgeParams.h",
            name = "BridgeParams.h",
            category = "Bridge Architecture",
            lines = 85,
            description = "AASHTO LRFD / Eurocode parametric bridge specifications: Cable-stayed, segmental box girder, steel truss, parabolic arch, bending radius, and superelevation banking.",
            codeSnippet = """// Modular Road Component: Bridge Architecture & Parametric Modeler
// Standards: AASHTO LRFD Bridge Design & Eurocode EN 1991-2
#pragma once

namespace ApexAssets {
namespace Road {
enum class BridgeType : uint32_t {
    CableStayed = 0,    // A-frame pylons, semi-fan stay cables, aerodynamic box deck
    ConcreteBoxGirder,  // Post-tensioned box girder, hammerhead piers
    SteelTrussViaduct,  // Warren through-truss with sway bracing
    ParabolicArch       // Parabolic arch rib with vertical spandrel hangers
};

struct BridgeParams {
    BridgeType type = BridgeType::CableStayed;
    float spanLengthM = 160.0f;
    float deckWidthM = 24.0f;
    float pylonHeightM = 58.0f;
    float curveBendAngleDeg = 0.0f; // Bending manipulation (-45° to +45°)
    float superelevationDeg = 3.5f;  // Banking angle for lateral stability
    uint32_t cablePairsCount = 14;
};
}}"""
        ),
        NativeFileTreeItem(
            path = "src/road/bridges/BridgeGenerator.h",
            name = "BridgeGenerator.h",
            category = "Bridge 3D Engine",
            lines = 92,
            description = "Evaluates 3D curved centerline splines, Frenet-Serret normal frames, aerodynamic box decks, pylon towers, and catenary stay cables.",
            codeSnippet = """// Modular Road Component: Bridge 3D Mesh Generator
#pragma once
#include "BridgeParams.h"
#include <vector>

namespace ApexAssets {
namespace Road {
class BridgeGenerator {
public:
    static BridgeMeshBuffer GenerateBridgeMesh(const BridgeParams& params);
    static void SampleCenterline(
        float t, const BridgeParams& params,
        float& outX, float& outY, float& outZ,
        float& outTangentX, float& outTangentY, float& outTangentZ,
        float& outBankRad
    );
};
}}"""
        ),
        NativeFileTreeItem(
            path = "src/road/tolls/TollParams.h",
            name = "TollParams.h",
            category = "Toll Plaza Architecture",
            lines = 78,
            description = "Highway toll plaza parameters: Canopy styles (aerodynamic airfoil, space-frame truss), electronic toll collection (ETC) overhead gantries, crash attenuators, and dynamic VMS signals.",
            codeSnippet = """// Modular Road Component: Toll Plaza Architecture & Telemetry
// Follows FHWA & ASECAP Highway Toll Standards
#pragma once

namespace ApexAssets {
namespace Road {
enum class TollPlazaType : uint32_t {
    CanopyHighwayPlaza = 0, // Monumental multi-lane spatial canopy with concrete islands
    OverheadETCGantry,      // High-speed barrier-free electronic toll collection (RFID + ALPR)
    ExpressBorderCheckpoint,// Weigh-in-motion dynamic scale plates
    RampBarrierGate         // Interchange slip ramp gate with automated dispenser
};

struct TollParams {
    TollPlazaType type = TollPlazaType::CanopyHighwayPlaza;
    uint32_t laneCount = 6;
    float laneWidthM = 3.8f;
    float plazaLengthM = 64.0f;
    float canopyClearanceM = 5.5f;
    bool hasDynamicVMSDisplay = true;
    bool hasCrashAttenuators = true;
};
}}"""
        ),
        NativeFileTreeItem(
            path = "src/road/tolls/TollPlazaGenerator.h",
            name = "TollPlazaGenerator.h",
            category = "Toll 3D Engine",
            lines = 84,
            description = "Generates 3D concrete foundation aprons, raised islands with crash bullnoses, curved canopy roof ribs, and overhead RFID/ALPR gantry trusses.",
            codeSnippet = """// Modular Road Component: Toll Plaza 3D Mesh Generator
#pragma once
#include "TollParams.h"
#include <vector>

namespace ApexAssets {
namespace Road {
class TollPlazaGenerator {
public:
    static TollMeshBuffer GenerateTollMesh(const TollParams& params);
};
}}"""
        ),
        NativeFileTreeItem(
            path = "src/road/tunnels/TunnelParams.h",
            name = "TunnelParams.h",
            category = "Tunnel Architecture",
            lines = 88,
            description = "Subterranean tunnel engineering (NFPA 502 / PIARC): Mountain horseshoe NATM vault, circular TBM bore, cut-and-cover box, flared acoustic portal hoods, and jet fans.",
            codeSnippet = """// Modular Road Component: Tunnel Architecture & Subterranean Engineering
// Standards: NFPA 502 & PIARC Road Tunnel Guidelines
#pragma once

namespace ApexAssets {
namespace Road {
enum class TunnelBoreType : uint32_t {
    MountainHorseshoe = 0, // NATM drill & blast horseshoe vault with cast RC lining
    TwinBoreCircularTBM,   // Mechanized TBM circular tunnel with segmental rings
    CutAndCoverBox,        // Rectangular reinforced concrete multi-cell box
    FlaredPortalTransition // Monumental entrance portal with acoustic flare
};

struct TunnelParams {
    TunnelBoreType boreType = TunnelBoreType::MountainHorseshoe;
    float internalRadiusM = 5.8f;
    float tunnelLengthM = 120.0f;
    float curveBendAngleDeg = 0.0f; // Bending curvature through mountain
    bool hasFlaredPortalHood = true;
    bool hasJetVentilationFans = true;
    float jetFanSpacingM = 35.0f;
};
}}"""
        ),
        NativeFileTreeItem(
            path = "src/road/tunnels/TunnelGenerator.h",
            name = "TunnelGenerator.h",
            category = "Tunnel 3D Engine",
            lines = 82,
            description = "Extrudes curved 3D tunnel bore rings along 3D spatial alignment, generates portal entrance headwalls, and places ceiling jet fans and emergency niches.",
            codeSnippet = """// Modular Road Component: Tunnel 3D Mesh Generator
#pragma once
#include "TunnelParams.h"
#include <vector>

namespace ApexAssets {
namespace Road {
class TunnelGenerator {
public:
    static TunnelMeshBuffer GenerateTunnelMesh(const TunnelParams& params);
    static void SampleTunnelCenterline(
        float t, const TunnelParams& params,
        float& outX, float& outY, float& outZ,
        float& outTx, float& outTy, float& outTz
    );
};
}}"""
        ),
        NativeFileTreeItem(
            path = "src/road/interchanges/InterchangeParams.h",
            name = "InterchangeParams.h",
            category = "Interchanges & Ramps",
            lines = 68,
            description = "AASHTO Green Book geometric interchange design: 270° cloverleaf loop ramps, directional flyovers, modern multilane roundabouts, and clothoid spiral transitions.",
            codeSnippet = """// Modular Road Component: Interchange & Ramp Architecture
// Follows AASHTO Green Book: Geometric Design of Highways
#pragma once

namespace ApexAssets {
namespace Road {
enum class InterchangeType : uint32_t {
    CloverleafLoop = 0,    // 270-degree loop slip ramp
    DirectionalFlyover,    // Elevated curved flyover bridge ramp
    DiamondSlipRamp,       // Diagonal deceleration slip lane
    ModernRoundabout       // Circulating roadway with truck apron
};

struct InterchangeParams {
    InterchangeType type = InterchangeType::CloverleafLoop;
    float loopRadiusM = 55.0f;
    float totalArcAngleDeg = 270.0f;
    float rampWidthM = 7.5f;
    float gradeElevationDeltaM = 7.5f;
    float superelevationBankingDeg = 6.0f;
    float designSpeedKmH = 45.0f;
};
}}"""
        ),
        NativeFileTreeItem(
            path = "src/road/retaining_walls/RetainingWallParams.h",
            name = "RetainingWallParams.h",
            category = "Retaining Walls & Slopes",
            lines = 64,
            description = "FHWA GEC 011 earth retention systems: Mechanically Stabilized Earth (MSE) cruciform panels, terraced rock gabions, cantilever RC stem walls, and Coulomb earth pressure.",
            codeSnippet = """// Modular Road Component: Retaining Wall & Highway Embankment Architecture
// Follows FHWA GEC 011 & Eurocode 7 Geotechnical Design
#pragma once

namespace ApexAssets {
namespace Road {
enum class RetainingWallType : uint32_t {
    MSEModularPanel = 0, // Mechanically Stabilized Earth with cruciform panels
    SteppedRockGabion,   // Double-twisted wire mesh baskets with basalt/granite
    CantileverRCWall,    // Cast-in-place RC T-stem wall
    SoilNailShotcrete    // Top-down soil nailed wall
};

struct RetainingWallParams {
    RetainingWallType type = RetainingWallType::MSEModularPanel;
    float wallHeightM = 6.5f;
    float wallLengthM = 60.0f;
    float wallBatterAngleDeg = 4.0f;
    bool hasWeepholes = true;
    bool hasTopCopigSlab = true;
};
}}"""
        ),
        NativeFileTreeItem(
            path = "src/road/RoadNetwork.h",
            name = "RoadNetwork.h",
            category = "Road Graph & Intersections",
            lines = 72,
            description = "Road topological network & 3D junction mesh generator: Signalized 4-Way Crossroad, Arterial T-Junction, Y-Fork Gore, and 2x2 District Street Grid.",
            codeSnippet = """// Modular Road Component: Road Network & Signalized Intersection 3D Generator
// Path: native-assets/src/road/RoadNetwork.h
#pragma once
#include <cstdint>
#include <vector>

namespace ApexAssets {
namespace Road {

enum class RoadNetworkType : uint32_t {
    Signalized4WayIntersection = 0,
    TJunctionArterial,
    YForkBifurcation,
    DistrictStreetGrid
};

struct RoadNetworkParams {
    RoadNetworkType type = RoadNetworkType::Signalized4WayIntersection;
    float roadWidthM = 12.0f;       // Carriageway width curb-to-curb (8.0m to 18.0m)
    float armSpanM = 56.0f;         // Total network arm footprint width/length (36.0m to 100.0m)
    uint32_t laneCount = 3;         // Lanes across main roadway (2 to 4)
    float cornerRadiusM = 8.0f;     // Fillet curb radius at corners (4.0m to 16.0m)
    bool hasTrafficSignals = true;  // Cantilever traffic signal masts, LED heads & street lamps
};

class RoadNetworkGenerator {
public:
    static RoadNetworkMeshBuffer GenerateNetworkMesh(const RoadNetworkParams& params);
};
}}"""
        ),
        NativeFileTreeItem(
            path = "src/road/RoadSplineGraph.h",
            name = "RoadSplineGraph.h",
            category = "Spline Curves & Banking",
            lines = 78,
            description = "Catmull-Rom & Euler clothoid spline evaluator with physics superelevation θ = arctan(v² / gR), dashed median, F-kerbs, and RC viaduct piers.",
            codeSnippet = """// Modular Road Component: Hermite & Catmull-Rom Spline Alignment 3D Generator
// Path: native-assets/src/road/RoadSplineGraph.h
#pragma once
#include <cstdint>
#include <vector>

namespace ApexAssets {
namespace Road {

enum class SplineCurveType : uint32_t {
    ClothoidSCurve = 0,
    HairpinSwitchback,
    CatmullRomCorridor,
    BankedSpiralHelix
};

struct RoadSplineParams {
    SplineCurveType type = SplineCurveType::ClothoidSCurve;
    float splineLengthM = 110.0f;      // Path extent / corridor span (60.0m to 180.0m)
    float roadWidthM = 10.5f;          // Asphalt pavement width (7.0m to 16.0m)
    float designSpeedKmH = 80.0f;      // Used to compute physics banking angle theta = atan(v^2 / (g*R))
    float elevationGainM = 8.0f;       // Vertical climb across spline length (0.0m to 22.0m)
    float curvatureIntensity = 1.0f;   // Control-point lateral amplitude multiplier (0.3 to 1.8)
};

class RoadSplineGraph {
public:
    static float ComputeSuperelevationRad(float designSpeedKmH, float radiusM);
    static RoadSplineMeshBuffer GenerateSplineMesh(const RoadSplineParams& params);
};
}}"""
        ),
        NativeFileTreeItem(
            path = "src/road/RoadTileGen.h",
            name = "RoadTileGen.h",
            category = "Road Tiles & Surface States",
            lines = 65,
            description = "Terrain-conforming road tile generator & surface weather/distress simulator: Cut & Fill Hillside, Quadtree Urban Tile, Wet Puddles, Muddy Ruts, Potholes, and Black-Ice.",
            codeSnippet = """// Modular Road Component: Streaming LOD Road Tile & Surface State Generator
// Path: native-assets/src/road/RoadTileGen.h
#pragma once
#include <cstdint>
#include <vector>

namespace ApexAssets {
namespace Road {

enum class RoadTileType : uint32_t {
    CutFillHillsideTile = 0,
    QuadtreeUrbanTile,
    WetPuddleStateTile,
    MuddyGravelRutTile,
    PotholedCrackedTile,
    SnowyIcyCorridorTile
};

struct RoadTileParams {
    RoadTileType type = RoadTileType::CutFillHillsideTile;
    float tileSizeM = 36.0f;          // Square/longitudinal tile span (24.0m to 72.0m)
    float roadWidthM = 11.0f;         // Active roadway width (8.0m to 16.0m)
    float cutFillHeightM = 4.5f;      // Hillside cut wall / fill embankment height (0.0m to 10.0m)
    float distressDepthM = 0.06f;     // Wheel rut / pothole / washboard depth (0.0m to 0.15m)
    bool hasDrainageAndCurbs = true;  // Concrete V-ditches, storm catch basins, kerbs or snow poles
};

class RoadTileGen {
public:
    static RoadTileMeshBuffer GenerateRoadTileMesh(const RoadTileParams& params);
};
}}"""
        ),
        NativeFileTreeItem(
            path = "src/road/signage/SignpostParams.h",
            name = "SignpostParams.h",
            category = "Traffic Signage & Gantries",
            lines = 35,
            description = "FHWA MUTCD highway sign gantries, cantilever truss masts, emissive DMS LED matrices, curve chevrons, and butterfly gore split signs.",
            codeSnippet = """// Modular Road Component: Signpost & Overhead Gantry Architecture
#pragma once
namespace ApexAssets {
namespace Road {
enum class SignpostType : uint32_t {
    CantileverHighwaySign = 0,
    FullSpanTrussGantry,
    VariableMessageMatrix,
    RegulatoryChevronCurveSet,
    ButterflySplitSign
};
struct SignpostParams {
    SignpostType type = SignpostType::CantileverHighwaySign;
    float gantrySpanWidthM = 18.0f;
    float clearanceHeightM = 5.8f;
    float signBoardWidthM = 6.5f;
    uint32_t signCount = 3;
    bool hasEmissiveDMS = true;
};
}}"""
        ),
        NativeFileTreeItem(
            path = "src/road/asphalt/AsphaltParams.h",
            name = "AsphaltParams.h",
            category = "Expressway Corridor",
            lines = 35,
            description = "AASHTO divided 6-lane freeways, elevated urban viaducts, exit gore merge tapers, smart inductive EV lanes, and mountain bench cuts.",
            codeSnippet = """// Modular Road Component: Expressway Architecture
#pragma once
namespace ApexAssets {
namespace Road {
enum class ExpresswayType : uint32_t {
    SixLaneDividedFreeway = 0,
    ElevatedUrbanViaductDeck,
    ExpresswayTollMergeTaper,
    SmartManagedEVCorridor,
    MountainSwitchbackCut
};
struct AsphaltParams {
    ExpresswayType type = ExpresswayType::SixLaneDividedFreeway;
    uint32_t laneCountPerDir = 3;
    float sectionLengthM = 120.0f;
    float curveBendAngleDeg = 14.0f;
    float superelevationDeg = 4.5f;
    bool hasStreetLighting = true;
};
}}"""
        ),
        NativeFileTreeItem(
            path = "src/road/barriers/BarrierParams.h",
            name = "BarrierParams.h",
            category = "Safety Barriers & Guardrails",
            lines = 33,
            description = "MASH 2016 F-shape Jersey barriers, galvanized W-beam guardrails, 4-strand cable barriers, acoustic noise walls, and EVA roller crash cushions.",
            codeSnippet = """// Modular Road Component: Safety Barrier & Guardrail Architecture
#pragma once
namespace ApexAssets {
namespace Road {
enum class BarrierType : uint32_t {
    NewJerseyFShapeConcrete = 0,
    GalvanizedWBeamGuardrail,
    HighTensionCableBarrier,
    AcousticNoiseBarrierWall,
    RollerImpactCrashCushion
};
struct BarrierParams {
    BarrierType type = BarrierType::NewJerseyFShapeConcrete;
    float barrierLengthM = 48.0f;
    float barrierHeightM = 1.10f;
    float curveBendAngleDeg = 12.0f;
    float postSpacingM = 2.0f;
    bool hasReflectorDelineators = true;
};
}}"""
        ),
        NativeFileTreeItem(
            path = "src/road/roadblocks/RoadBlockParams.h",
            name = "RoadBlockParams.h",
            category = "Road Blocks & Workzones",
            lines = 33,
            description = "MUTCD workzone drum tapers + LED trailers, water-filled Jersey barricades, ASTM F2656 K12 anti-ram bollards, spike chicanes, and dragon teeth.",
            codeSnippet = """// Modular Road Component: Road Block & Security Checkpoint Architecture
#pragma once
namespace ApexAssets {
namespace Road {
enum class RoadBlockType : uint32_t {
    JerseyAndWaterBarricadeLine = 0,
    HydraAntiRamBollardArray,
    TacticalSpikeAndChicane,
    ConstructionLaneClosureZone,
    ConcreteDragonTeethChicane
};
struct RoadBlockParams {
    RoadBlockType type = RoadBlockType::JerseyAndWaterBarricadeLine;
    float roadWidthM = 12.0f;
    float zoneLengthM = 34.0f;
    uint32_t unitCount = 6;
    bool hasWarningBeacons = true;
};
}}"""
        ),
        NativeFileTreeItem(
            path = "src/road/shaders/include/road_common.glsl",
            name = "road_common.glsl",
            category = "GLSL 4.60 Common & BRDF",
            lines = 121,
            description = "Shared Vulkan 1.3 GLSL noise (Hash, FBM, Voronoi crack distance), SDF road marking evaluator, and Cook-Torrance GGX PBR BRDF.",
            codeSnippet = """// Shared Road Network Vulkan 1.3 GLSL Common Functions & PBR Lighting
// Path: src/road/shaders/include/road_common.glsl
#ifndef APEX_ROAD_COMMON_GLSL
#define APEX_ROAD_COMMON_GLSL

float roadFbm(vec2 p);
float roadVoronoiEdgeDist(vec2 uv, out vec2 cellId);
float evaluateDashedLineMask(vec2 uv, float centerU, float halfW, float dashPeriod, float duty);
vec3 evaluateRoadPBR(vec3 N, vec3 V, vec3 L, vec3 albedo, float roughness, float metallic, vec3 lightRadiance);

#endif"""
        ),
        NativeFileTreeItem(
            path = "src/road/shaders/include/road_types.glsl",
            name = "road_types.glsl",
            category = "GLSL 4.60 SSBO Buffers",
            lines = 54,
            description = "GPU buffer layouts matching C++ 48-byte RoadGpuVertex, Catmull-Rom control points, and Quadtree tile descriptors.",
            codeSnippet = """// Shared Vulkan 1.3 Road SSBO & Push Constant Structs
// Path: src/road/shaders/include/road_types.glsl
struct RoadGpuVertex {
    vec4 posAndNx;   // xyz + normal.x
    vec4 nyNzUv;     // normal.yz + uv.xy
    vec4 color;      // rgba linear
};
struct RoadSplineControlPoint {
    vec4 posAndWidth;
    vec4 bankAndFlags;
};"""
        ),
        NativeFileTreeItem(
            path = "src/road/shaders/road_network.vert",
            name = "road_network.vert",
            category = "GLSL Vertex Shader",
            lines = 56,
            description = "Vulkan 1.3 vertex shader supporting horizontal alignment bend radius, superelevation banking roll, and dynamic UBO transforms.",
            codeSnippet = """#version 460
#extension GL_ARB_separate_shader_objects : enable

layout(location = 0) in vec3 inPosition;
layout(location = 1) in vec3 inNormal;
layout(location = 2) in vec2 inUV;
layout(location = 3) in vec4 inColor;

layout(push_constant) uniform RoadPushConstants {
    mat4 model;
    float curveBendRad;
    float superelevationRad;
    float timeSec;
    uint materialFlags;
} pc;

void main() {
    vec3 p = inPosition;
    float cB = cos(pc.superelevationRad), sB = sin(pc.superelevationRad);
    p.xy = mat2(cB, -sB, sB, cB) * p.xy;
    gl_Position = ubo.viewProj * (pc.model * vec4(p, 1.0));
}"""
        ),
        NativeFileTreeItem(
            path = "src/road/shaders/road_network.frag",
            name = "road_network.frag",
            category = "GLSL Fragment Shader",
            lines = 104,
            description = "GGX PBR fragment shader for modular road surfaces with procedural asphalt albedo, standing puddle mirror reflection, retroreflective paint, and LED pulse.",
            codeSnippet = """#version 460
#extension GL_ARB_separate_shader_objects : enable
#include "include/road_common.glsl"

layout(location = 0) out vec4 outFragColor;

void main() {
    vec3 N = normalize(inWorldNormal);
    vec3 V = normalize(ubo.cameraPos.xyz - inWorldPos);
    vec3 L = normalize(ubo.sunDirIntensity.xyz);
    vec3 direct = evaluateRoadPBR(N, V, L, albedo, roughness, metallic, ubo.sunDirIntensity.www);
    vec3 hdr = direct + ambient + retroGlow + emissive;
    outFragColor = vec4(pow(hdr / (hdr + 1.0), vec3(1.0 / 2.2)), inColor.a);
}"""
        ),
        NativeFileTreeItem(
            path = "src/road/shaders/road_network.comp",
            name = "road_network.comp",
            category = "Vulkan Compute Geometry",
            lines = 78,
            description = "Compute shader extruding topological RoadNetwork segments into dual-triangle indexed GPU geometry in SSBO.",
            codeSnippet = """#version 460
layout(local_size_x = 64, local_size_y = 1, local_size_z = 1) in;
// Evaluates intersection segment ribbons and emits 48-byte RoadGpuVertex pairs."""
        ),
        NativeFileTreeItem(
            path = "src/road/shaders/road_spline.comp",
            name = "road_spline.comp",
            category = "Vulkan Compute Geometry",
            lines = 88,
            description = "Compute shader sampling Catmull-Rom centerlines and computing θ = arctan(v²/(gR)) superelevated road prisms.",
            codeSnippet = """#version 460
layout(local_size_x = 64, local_size_y = 1, local_size_z = 1) in;
// Samples Catmull-Rom splines & extrudes superelevated Frenet-Serret road prisms."""
        ),
        NativeFileTreeItem(
            path = "src/road/shaders/road_tile.comp",
            name = "road_tile.comp",
            category = "Vulkan Compute Terrain Tile",
            lines = 82,
            description = "Compute shader generating terrain-conforming Quadtree road tile heightfields, V-ditch cut/fill trenches, and surface state splat masks.",
            codeSnippet = """#version 460
layout(local_size_x = 16, local_size_y = 16, local_size_z = 1) in;
// Generates Cut & Fill terrain heights and RGBA splat masks for road tiles."""
        ),
        NativeFileTreeItem(
            path = "src/road/shaders/road_markings_tex.comp",
            name = "road_markings_tex.comp",
            category = "Compute Procedural Texture",
            lines = 68,
            description = "Procedural compute texture kernel synthesizing double-yellow medians, dashed white lanes, crosswalks, gore chevrons, and glass-bead retroreflection masks.",
            codeSnippet = """#version 460
layout(local_size_x = 16, local_size_y = 16, local_size_z = 1) in;
layout(set = 0, binding = 0, rgba8) uniform writeonly image2D outMarkingAlbedo;
layout(set = 0, binding = 1, r8) uniform writeonly image2D outRetroMask;"""
        ),
        NativeFileTreeItem(
            path = "src/road/shaders/road_surface_state_tex.comp",
            name = "road_surface_state_tex.comp",
            category = "Compute Procedural Texture",
            lines = 91,
            description = "Multi-state road weather & distress texture synthesizer for Dry Asphalt, Wet Puddles, Muddy Ruts, Gravel, Potholes/Cracks, and Black-Ice.",
            codeSnippet = """#version 460
#include "include/road_common.glsl"
layout(local_size_x = 16, local_size_y = 16, local_size_z = 1) in;
layout(set = 0, binding = 0, rgba8) uniform writeonly image2D outStateAlbedo;
layout(set = 0, binding = 1, rgba8) uniform writeonly image2D outStateNormalRoughness;"""
        ),
        NativeFileTreeItem(
            path = "src/road/asphalt/shaders/asphalt_albedo.comp",
            name = "asphalt_albedo.comp",
            category = "Compute Asphalt Texture",
            lines = 48,
            description = "Procedural Voronoi granite/basalt aggregate & bitumen oxidation albedo compute kernel with wheel-track polish.",
            codeSnippet = """#version 460
#include "../../shaders/include/road_common.glsl"
layout(local_size_x = 16, local_size_y = 16, local_size_z = 1) in;
layout(set = 0, binding = 0, rgba8) uniform writeonly image2D outAsphaltAlbedo;"""
        ),
        NativeFileTreeItem(
            path = "src/road/asphalt/shaders/asphalt_height.comp",
            name = "asphalt_height.comp",
            category = "Compute Asphalt Texture",
            lines = 44,
            description = "Compute shader outputting R16F asphalt macro-texture stone heightfield and crocodile crack grooves.",
            codeSnippet = """#version 460
#include "../../shaders/include/road_common.glsl"
layout(local_size_x = 16, local_size_y = 16, local_size_z = 1) in;
layout(set = 0, binding = 0, r16f) uniform writeonly image2D outAsphaltHeight;"""
        ),
        NativeFileTreeItem(
            path = "src/road/asphalt/shaders/asphalt_normal.comp",
            name = "asphalt_normal.comp",
            category = "Compute Asphalt Texture",
            lines = 55,
            description = "Central-difference tangent-space normal map compute kernel derived from aggregate chip relief.",
            codeSnippet = """#version 460
#include "../../shaders/include/road_common.glsl"
layout(local_size_x = 16, local_size_y = 16, local_size_z = 1) in;
layout(set = 0, binding = 0, rgba8) uniform writeonly image2D outAsphaltNormal;"""
        ),
        NativeFileTreeItem(
            path = "src/road/asphalt/shaders/asphalt_orm.comp",
            name = "asphalt_orm.comp",
            category = "Compute Asphalt Texture",
            lines = 45,
            description = "Packed Occlusion / Roughness / Metallic (ORM) compute generator incorporating rain puddles and tire polish.",
            codeSnippet = """#version 460
#include "../../shaders/include/road_common.glsl"
layout(local_size_x = 16, local_size_y = 16, local_size_z = 1) in;
layout(set = 0, binding = 0, rgba8) uniform writeonly image2D outAsphaltOrm;"""
        ),
        NativeFileTreeItem(
            path = "src/road/barriers/shaders/jersey_barrier.comp",
            name = "jersey_barrier.comp",
            category = "Compute Barrier Texture",
            lines = 54,
            description = "F-Shape precast concrete barrier panel texture generator with tire scrape marks, road grime, and amber delineators.",
            codeSnippet = """#version 460
#include "../../shaders/include/road_common.glsl"
layout(local_size_x = 16, local_size_y = 16, local_size_z = 1) in;
layout(set = 0, binding = 0, rgba8) uniform writeonly image2D outBarrierAlbedo;"""
        ),
        NativeFileTreeItem(
            path = "src/road/barriers/shaders/guardrail.comp",
            name = "guardrail.comp",
            category = "Compute Barrier Texture",
            lines = 52,
            description = "Galvanized zinc spangle & corrugated W-beam guardrail texture kernel with splice bolt arrays.",
            codeSnippet = """#version 460
#include "../../shaders/include/road_common.glsl"
layout(local_size_x = 16, local_size_y = 16, local_size_z = 1) in;
layout(set = 0, binding = 0, rgba8) uniform writeonly image2D outGuardrailAlbedo;"""
        ),
        NativeFileTreeItem(
            path = "src/road/barriers/shaders/bollard.comp",
            name = "bollard.comp",
            category = "Compute Barrier Texture",
            lines = 50,
            description = "ASTM F2656 brushed steel & safety-yellow bollard generator with retroreflective warning collar.",
            codeSnippet = """#version 460
#include "../../shaders/include/road_common.glsl"
layout(local_size_x = 16, local_size_y = 16, local_size_z = 1) in;
layout(set = 0, binding = 0, rgba8) uniform writeonly image2D outBollardAlbedo;"""
        ),
        NativeFileTreeItem(
            path = "src/road/bridges/shaders/bridge_pbr.vert",
            name = "bridge_pbr.vert",
            category = "GLSL Bridge Vertex",
            lines = 54,
            description = "Bridge vertex shader evaluating AASHTO HL-93 midspan elastic deflection and stay-cable harmonic vibration.",
            codeSnippet = """#version 460
// Evaluates parabolic midspan deflection & wind stay-cable oscillation."""
        ),
        NativeFileTreeItem(
            path = "src/road/bridges/shaders/bridge_pbr.frag",
            name = "bridge_pbr.frag",
            category = "GLSL Bridge Fragment",
            lines = 60,
            description = "Bridge GGX PBR fragment shader blending structural steel patina and precast concrete pier textures.",
            codeSnippet = """#version 460
#include "../../shaders/include/road_common.glsl"
// Evaluates weathering Corten steel girders and concrete caisson piers."""
        ),
        NativeFileTreeItem(
            path = "src/road/bridges/shaders/bridge_steel_tex.comp",
            name = "bridge_steel_tex.comp",
            category = "Compute Bridge Texture",
            lines = 52,
            description = "Compute shader generating structural steel gusset plate rivets, weld seams, and Corten oxidation.",
            codeSnippet = """#version 460
#include "../../shaders/include/road_common.glsl"
layout(set = 0, binding = 0, rgba8) uniform writeonly image2D outSteelAlbedo;"""
        ),
        NativeFileTreeItem(
            path = "src/road/bridges/shaders/bridge_concrete_tex.comp",
            name = "bridge_concrete_tex.comp",
            category = "Compute Bridge Texture",
            lines = 54,
            description = "Compute shader generating segmental concrete formwork lift seams, tie-rod cone holes, and tidal stains.",
            codeSnippet = """#version 460
#include "../../shaders/include/road_common.glsl"
layout(set = 0, binding = 0, rgba8) uniform writeonly image2D outConcreteAlbedo;"""
        ),
        NativeFileTreeItem(
            path = "src/road/tunnels/shaders/tunnel_lighting.frag",
            name = "tunnel_lighting.frag",
            category = "GLSL Tunnel Fragment",
            lines = 54,
            description = "CIE 88 tunnel portal luminance adaptation & sodium-vapor / LED ceiling fixture shader.",
            codeSnippet = """#version 460
#include "../../shaders/include/road_common.glsl"
// Computes CIE 88 portal luminance transition and periodic bore fixtures."""
        ),
        NativeFileTreeItem(
            path = "src/road/tunnels/shaders/tunnel_lining_tex.comp",
            name = "tunnel_lining_tex.comp",
            category = "Compute Tunnel Texture",
            lines = 58,
            description = "NATM rough shotcrete & TBM segmental ring lining generator with reflective ceramic wainscots.",
            codeSnippet = """#version 460
#include "../../shaders/include/road_common.glsl"
layout(set = 0, binding = 0, rgba8) uniform writeonly image2D outLiningAlbedo;"""
        ),
        NativeFileTreeItem(
            path = "src/road/tolls/shaders/toll_vms_led.frag",
            name = "toll_vms_led.frag",
            category = "GLSL Toll LED Shader",
            lines = 48,
            description = "64x16 RGB LED dot-matrix canopy Variable Message Sign (VMS) shader with animated open arrows and X indicators.",
            codeSnippet = """#version 460
// 64x16 RGB LED pixel matrix with animated green lane-open chevrons."""
        ),
        NativeFileTreeItem(
            path = "src/road/tolls/shaders/toll_canopy_tex.comp",
            name = "toll_canopy_tex.comp",
            category = "Compute Toll Texture",
            lines = 52,
            description = "Toll canopy anodized aluminum panel seams and monocrystalline solar PV roof texture kernel.",
            codeSnippet = """#version 460
#include "../../shaders/include/road_common.glsl"
layout(set = 0, binding = 0, rgba8) uniform writeonly image2D outCanopyAlbedo;"""
        ),
        NativeFileTreeItem(
            path = "src/road/interchanges/shaders/interchange_gore_tex.comp",
            name = "interchange_gore_tex.comp",
            category = "Compute Interchange Texture",
            lines = 48,
            description = "Diagonal exit gore chevron markings & skid-worn thermoplastic paint mask generator.",
            codeSnippet = """#version 460
#include "../../shaders/include/road_common.glsl"
layout(set = 0, binding = 0, rgba8) uniform writeonly image2D outGoreAlbedo;"""
        ),
        NativeFileTreeItem(
            path = "src/road/retaining_walls/shaders/retaining_wall_tex.comp",
            name = "retaining_wall_tex.comp",
            category = "Compute Retaining Wall Texture",
            lines = 60,
            description = "MSE cruciform panels, hexagonal gabion basalt cage, and weephole shotcrete texture generator.",
            codeSnippet = """#version 460
#include "../../shaders/include/road_common.glsl"
layout(set = 0, binding = 0, rgba8) uniform writeonly image2D outWallAlbedo;"""
        ),
        NativeFileTreeItem(
            path = "src/road/signage/shaders/retroreflective_sign.frag",
            name = "retroreflective_sign.frag",
            category = "GLSL Signage Fragment",
            lines = 52,
            description = "ASTM D4956 Type XI microprismatic retroreflective sign face shader responding to headlight observation angles.",
            codeSnippet = """#version 460
#include "../../shaders/include/road_common.glsl"
// Computes microprismatic retroreflection gain for MUTCD signs."""
        ),
        NativeFileTreeItem(
            path = "src/road/signage/shaders/signage_atlas_tex.comp",
            name = "signage_atlas_tex.comp",
            category = "Compute Signage Texture",
            lines = 52,
            description = "Procedural MUTCD green guide, yellow warning, and regulatory sign face border/legend texture atlas kernel.",
            codeSnippet = """#version 460
#include "../../shaders/include/road_common.glsl"
layout(set = 0, binding = 0, rgba8) uniform writeonly image2D outSignAlbedo;"""
        ),
        NativeFileTreeItem(
            path = "src/road/roadblocks/shaders/hazard_stripe_tex.comp",
            name = "hazard_stripe_tex.comp",
            category = "Compute Roadblock Texture",
            lines = 46,
            description = "MUTCD Type IV orange/white & red/white diagonal barricade chevron stripe generator with mud splash.",
            codeSnippet = """#version 460
#include "../../shaders/include/road_common.glsl"
layout(set = 0, binding = 0, rgba8) uniform writeonly image2D outHazardAlbedo;"""
        )
    )
}
