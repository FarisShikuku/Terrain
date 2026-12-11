package com.example.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Terrain
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.MainAppView
import com.example.ui.theme.*

@Composable
fun ApexDrawerContent(
    currentView: MainAppView,
    onSelectView: (MainAppView) -> Unit,
    modifier: Modifier = Modifier
) {
    ModalDrawerSheet(
        drawerContainerColor = DarkSurface,
        drawerContentColor = TextPrimary,
        modifier = modifier
            .widthIn(max = 330.dp)
            .fillMaxHeight()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = DarkBackground,
                border = androidx.compose.foundation.BorderStroke(1.dp, GlowingCyanBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = CyberCyan.copy(alpha = 0.15f),
                            border = androidx.compose.foundation.BorderStroke(1.dp, CyberCyan),
                            modifier = Modifier.size(36.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Terrain,
                                    contentDescription = "Magadi & C58 Engine",
                                    tint = CyberCyan,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "MAGADI & C58 GIS",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Black,
                                letterSpacing = 1.sp,
                                color = TextPrimary
                            )
                            Text(
                                text = "Binary Datasets & Terrain Engine",
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                color = CyberCyan
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TechPill(text = "BIN v3", color = NeonLime)
                        TechPill(text = "4 BINARY DATASETS", color = LaserOrange)
                        TechPill(text = "TERRAIN C++", color = HologramBlue)
                    }
                }
            }

            Text(
                text = "BINARY GIS & TERRAIN DATASETS",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = CyberCyan,
                letterSpacing = 1.sp,
                modifier = Modifier.padding(horizontal = 4.dp)
            )

            DrawerItemCard(
                title = "Magadi Town 3×5km (1m)",
                subtitle = "Binary OSM Roads, Buildings & 1m DEM",
                emoji = "🏙️",
                badge = ".bin + 1m",
                badgeColor = NeonLime,
                isSelected = currentView == MainAppView.MAGADI_TOWN_3X5,
                testTag = "drawer_item_magadi_town_3x5",
                onClick = { onSelectView(MainAppView.MAGADI_TOWN_3X5) }
            )

            DrawerItemCard(
                title = "Route C58 ±1.5km Map",
                subtitle = "Non-Box 3km Ribbon • Buildings & Roads",
                emoji = "🛣️",
                badge = "±1.5km Swath",
                badgeColor = CyberCyan,
                isSelected = currentView == MainAppView.C58_CORRIDOR_3KM,
                testTag = "drawer_item_c58_corridor_3km",
                onClick = { onSelectView(MainAppView.C58_CORRIDOR_3KM) }
            )

            DrawerItemCard(
                title = "Lang'ata Road ±1.5km Map",
                subtitle = "Nairobi Non-Box 3km Ribbon • ~9.5m DEM",
                emoji = "🛣️",
                badge = "Lang'ata ±1.5km",
                badgeColor = NeonLime,
                isSelected = currentView == MainAppView.LANGATA_CORRIDOR_3KM,
                testTag = "drawer_item_langata_corridor_3km",
                onClick = { onSelectView(MainAppView.LANGATA_CORRIDOR_3KM) }
            )

            DrawerItemCard(
                title = "Mombasa County (1m)",
                subtitle = "Combined Coastal OSM, Roads & DEM",
                emoji = "🏝️",
                badge = "Mombasa",
                badgeColor = CyberCyan,
                isSelected = currentView == MainAppView.MOMBASA_BLOCKS,
                testTag = "drawer_item_mombasa_blocks",
                onClick = { onSelectView(MainAppView.MOMBASA_BLOCKS) }
            )

            DrawerItemCard(
                title = "Magadi & C58 Binary Data",
                subtitle = "10km Corridor Ribbon & 25 Terrain Chunks",
                emoji = "🗺️",
                badge = "Binary Packs",
                badgeColor = NeonLime,
                isSelected = currentView == MainAppView.KENYA_GRID_VIEW,
                testTag = "drawer_item_kenya_grid",
                onClick = { onSelectView(MainAppView.KENYA_GRID_VIEW) }
            )

            DrawerItemCard(
                title = "Procedural Terrain",
                subtitle = "Magadi 50km Terrain, Contours & CDLOD",
                emoji = "⛰️",
                badge = "C++ Engine",
                badgeColor = CyberCyan,
                isSelected = currentView == MainAppView.TERRAIN_VIEW,
                testTag = "drawer_item_terrain",
                onClick = { onSelectView(MainAppView.TERRAIN_VIEW) }
            )

            DrawerItemCard(
                title = "Road Network System",
                subtitle = "C++ Bridges, Splines, Lanes & Shaders",
                emoji = "🛣️",
                badge = "Spline 3D",
                badgeColor = NeonLime,
                isSelected = currentView == MainAppView.ROAD_VIEW,
                testTag = "drawer_item_road",
                onClick = { onSelectView(MainAppView.ROAD_VIEW) }
            )

            Spacer(modifier = Modifier.weight(1f))

            Surface(
                shape = RoundedCornerShape(8.dp),
                color = DarkBackground.copy(alpha = 0.6f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = NeonLime,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Binary Datasets Ready • Magadi, C58, Lang'ata & Mombasa",
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = TextSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun DrawerItemCard(
    title: String,
    subtitle: String,
    emoji: String,
    badge: String,
    badgeColor: Color,
    isSelected: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (isSelected) CyberCyan.copy(alpha = 0.12f) else DarkSurfaceElevated.copy(alpha = 0.6f),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (isSelected) CyberCyan else Color.White.copy(alpha = 0.08f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(emoji, fontSize = 22.sp)
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = title,
                        fontSize = 12.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                        color = if (isSelected) CyberCyan else TextPrimary
                    )
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = badgeColor.copy(alpha = 0.18f),
                        modifier = Modifier.padding(start = 4.dp)
                    ) {
                        Text(
                            text = badge,
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = badgeColor,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    text = subtitle,
                    fontSize = 10.sp,
                    color = TextSecondary,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun TechPill(text: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = color.copy(alpha = 0.15f),
        border = androidx.compose.foundation.BorderStroke(0.5.dp, color.copy(alpha = 0.5f))
    ) {
        Text(
            text = text,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = color,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}
