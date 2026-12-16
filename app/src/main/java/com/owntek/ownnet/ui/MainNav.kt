package com.owntek.ownnet.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.owntek.ownnet.ui.theme.ClassicStatusPill
import com.owntek.ownnet.ui.theme.OwnNetColors

@Composable
fun MainNav() {
    val nav = rememberNavController()
    // ربط الـ ViewModels بنطاق النشاط حتى لا يُعاد تحميل التطبيقات أو مسح الفلاتر عند التنقل بين الشاشات
    val connectionsVm: ConnectionsViewModel = viewModel()
    val appsVm: AppsViewModel = viewModel()
    val limiterVm: SpeedLimiterViewModel = viewModel()
    val priorityVm: PriorityViewModel = viewModel()
    val statsVm: StatsViewModel = viewModel()
    val settingsVm: SettingsViewModel = viewModel()

    val vpnRunning by connectionsVm.vpnRunning.collectAsState()
    val currentRoute = nav.currentBackStackEntryAsState().value?.destination?.route ?: "home"

    val items = listOf(
        Triple("home", "الرئيسية", Icons.Filled.Home),
        Triple("apps", "التطبيقات", Icons.Filled.Apps),
        Triple("limiter", "السرعة", Icons.Filled.Speed),
        Triple("priority", "الأولوية", Icons.Filled.Bolt),
        Triple("stats", "الإحصائيات", Icons.Filled.BarChart),
        Triple("notifications", "الإشعارات", Icons.Filled.Notifications)
    )

    val screenTitle = when (currentRoute) {
        "home" -> "الاتصالات والتحكم بالـ VPN"
        "apps" -> "جدار الحماية والتطبيقات"
        "limiter" -> "تحديد سرعة الإنترنت"
        "priority" -> "أولوية الشبكة (QoS)"
        "stats" -> "إحصائيات الاستهلاك"
        "notifications" -> "الإشعارات ومراقب السرعة"
        else -> "OwnNet"
    }

    Scaffold(
        containerColor = OwnNetColors.CharcoalBg,
        topBar = {
            OwnNetHeaderBar(
                subtitle = screenTitle,
                vpnRunning = vpnRunning
            )
        },
        bottomBar = {
            Column {
                HorizontalDivider(
                    thickness = 1.dp,
                    color = OwnNetColors.CharcoalBorder.copy(alpha = 0.7f)
                )
                NavigationBar(
                    containerColor = OwnNetColors.CharcoalSurface,
                    tonalElevation = 0.dp
                ) {
                    items.forEach { (route, label, icon) ->
                        val isSelected = currentRoute == route
                        NavigationBarItem(
                            selected = isSelected,
                            onClick = {
                                if (!isSelected) {
                                    nav.navigate(route) {
                                        popUpTo(nav.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                }
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = OwnNetColors.SilverBright,
                                selectedTextColor = OwnNetColors.SilverBright,
                                indicatorColor = OwnNetColors.BurgundyPrimary.copy(alpha = 0.55f),
                                unselectedIconColor = OwnNetColors.SilverMuted,
                                unselectedTextColor = OwnNetColors.SilverMuted
                            ),
                            icon = { Icon(icon, contentDescription = label) },
                            label = {
                                Text(
                                    text = label,
                                    fontSize = 10.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        )
                    }
                }
            }
        }
    ) { pad ->
        NavHost(nav, startDestination = "home", modifier = Modifier.padding(pad)) {
            composable("home") { ConnectionsScreen(connectionsVm) }
            composable("apps") { AppsScreen(appsVm) }
            composable("limiter") { SpeedLimiterScreen(limiterVm) }
            composable("priority") { PriorityScreen(priorityVm) }
            composable("stats") { StatsScreen(statsVm) }
            composable("notifications") { NotificationsScreen(settingsVm) }
        }
    }
}

@Composable
private fun OwnNetHeaderBar(
    subtitle: String,
    vpnRunning: Boolean
) {
    val context = LocalContext.current
    val logoBitmap = remember(context) {
        runCatching {
            context.assets.open("images/ownnet_logo.png").use { stream ->
                BitmapFactory.decodeStream(stream)?.asImageBitmap()
            }
        }.getOrNull()
    }
    val headerBrush = Brush.verticalGradient(
        colors = listOf(
            OwnNetColors.BurgundyDeep,
            Color(0xFF280A12),
            OwnNetColors.CharcoalSurface
        )
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(headerBrush)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color.Transparent,
                border = BorderStroke(1.dp, OwnNetColors.SilverMetallic.copy(alpha = 0.35f)),
                modifier = Modifier.size(34.dp)
            ) {
                if (logoBitmap != null) {
                    Image(
                        bitmap = logoBitmap,
                        contentDescription = "OwnNet",
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(10.dp))
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = "OwnNet",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = OwnNetColors.SilverBright,
                    letterSpacing = 0.6.sp
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = OwnNetColors.SilverMetallic.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ClassicStatusPill(
                text = if (vpnRunning) "VPN نشط" else "VPN متوقف",
                accent = OwnNetColors.EmeraldActive,
                active = vpnRunning
            )
        }
        HorizontalDivider(
            thickness = 1.dp,
            color = OwnNetColors.BurgundyBorder.copy(alpha = 0.65f)
        )
    }
}
