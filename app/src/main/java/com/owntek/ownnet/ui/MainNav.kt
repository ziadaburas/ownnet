package com.owntek.ownnet.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.owntek.ownnet.data.GameModeSettings
import com.owntek.ownnet.data.NetworkConfig
import com.owntek.ownnet.ui.theme.ClassicIconBadge
import com.owntek.ownnet.ui.theme.ClassicStatusPill
import com.owntek.ownnet.ui.theme.OwnNetColors
import com.owntek.ownnet.util.ArabicLocale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

@Composable
fun MainNav(
    requestedRoute: StateFlow<String?> = MutableStateFlow(null),
    onRouteConsumed: () -> Unit = {}
) {
    val nav = rememberNavController()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val coroutineScope = rememberCoroutineScope()

    // ربط الـ ViewModels بنطاق النشاط حتى لا يُعاد تحميل التطبيقات أو مسح الفلاتر عند التنقل بين الشاشات
    val connectionsVm: ConnectionsViewModel = viewModel()
    val appsVm: AppsViewModel = viewModel()
    val limiterVm: SpeedLimiterViewModel = viewModel()
    val priorityVm: PriorityViewModel = viewModel()
    val statsVm: StatsViewModel = viewModel()
    val settingsVm: SettingsViewModel = viewModel()
    val netConfigVm: NetworkConfigViewModel = viewModel()
    val gameModeVm: GameModeViewModel = viewModel()

    val vpnRunning by connectionsVm.vpnRunning.collectAsState()
    val speedRunning by settingsVm.speedRunning.collectAsState()
    val speedVisible by settingsVm.speedNotificationVisible.collectAsState()
    val netConfig by netConfigVm.config.collectAsState()
    val gameSettings by gameModeVm.settings.collectAsState()
    val pendingExternalRoute by requestedRoute.collectAsState()
    val currentRoute = nav.currentBackStackEntryAsState().value?.destination?.route ?: "home"

    val context = LocalContext.current
    val logoBitmap = remember(context) {
        runCatching {
            context.assets.open("images/ownnet_logo.png").use { stream ->
                BitmapFactory.decodeStream(stream)?.asImageBitmap()
            }
        }.getOrNull()
    }

    val items = listOf(
        Triple("home", "الرئيسية", Icons.Filled.Home),
        Triple("apps", "التطبيقات", Icons.Filled.Apps),
        Triple("limiter", "السرعة", Icons.Filled.Speed),
        Triple("priority", "الأولوية", Icons.Filled.Bolt)
    )

    val isSubScreen = currentRoute == "game_mode" ||
        currentRoute == "mtu" ||
        currentRoute == "dns" ||
        currentRoute == "stats" ||
        currentRoute == "notifications"

    val screenTitle = when (currentRoute) {
        "home" -> "الاتصالات والتحكم بالـ VPN"
        "apps" -> "جدار الحماية والتطبيقات"
        "limiter" -> "تحديد سرعة الإنترنت"
        "priority" -> "أولوية الشبكة"
        "game_mode" -> "وضع الألعاب وتحسين البنج"
        "stats" -> "إحصائيات الاستهلاك"
        "notifications" -> "الإشعارات ومراقب السرعة"
        "mtu" -> "تعديل حجم MTU"
        "dns" -> "تعديل وإعدادات DNS"
        else -> "OwnNet"
    }

    fun navigateFromDrawer(route: String) {
        coroutineScope.launch { drawerState.close() }
        if (currentRoute == route) return
        if (route == "home") {
            nav.navigate("home") {
                popUpTo(nav.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        } else {
            nav.navigate(route) {
                if (isSubScreen) {
                    popUpTo(currentRoute) {
                        inclusive = true
                    }
                }
                launchSingleTop = true
            }
        }
    }

    LaunchedEffect(pendingExternalRoute) {
        val target = pendingExternalRoute
        if (!target.isNullOrBlank()) {
            onRouteConsumed()
            if (currentRoute != target) {
                nav.navigate(target) {
                    launchSingleTop = true
                }
            }
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            OwnNetDrawerSheet(
                logoBitmap = logoBitmap,
                vpnRunning = vpnRunning,
                speedRunning = speedRunning,
                speedVisible = speedVisible,
                netConfig = netConfig,
                gameSettings = gameSettings,
                currentRoute = currentRoute,
                onSelectRoute = ::navigateFromDrawer
            )
        }
    ) {
        Scaffold(
            containerColor = OwnNetColors.CharcoalBg,
            topBar = {
                OwnNetHeaderBar(
                    logoBitmap = logoBitmap,
                    subtitle = screenTitle,
                    vpnRunning = vpnRunning,
                    isSubScreen = isSubScreen,
                    onOpenDrawer = { coroutineScope.launch { drawerState.open() } },
                    onNavigateBack = { nav.popBackStack() }
                )
            },
            bottomBar = {
                if (!isSubScreen) {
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
            }
        ) { pad ->
            NavHost(nav, startDestination = "home", modifier = Modifier.padding(pad)) {
                composable("home") { ConnectionsScreen(connectionsVm) }
                composable("apps") { AppsScreen(appsVm) }
                composable("limiter") { SpeedLimiterScreen(limiterVm) }
                composable("priority") { PriorityScreen(priorityVm) }
                composable("game_mode") { GameModeScreen(gameModeVm) }
                composable("stats") { StatsScreen(statsVm) }
                composable("notifications") { NotificationsScreen(settingsVm) }
                composable("mtu") { MtuSettingsScreen(netConfigVm) }
                composable("dns") { DnsSettingsScreen(netConfigVm) }
            }
        }
    }
}

@Composable
private fun OwnNetDrawerSheet(
    logoBitmap: ImageBitmap?,
    vpnRunning: Boolean,
    speedRunning: Boolean,
    speedVisible: Boolean,
    netConfig: NetworkConfig,
    gameSettings: GameModeSettings,
    currentRoute: String,
    onSelectRoute: (String) -> Unit
) {
    val headerBrush = Brush.verticalGradient(
        colors = listOf(
            OwnNetColors.BurgundyDeep,
            Color(0xFF2B0B14),
            OwnNetColors.CharcoalSurface
        )
    )

    ModalDrawerSheet(
        modifier = Modifier.width(305.dp),
        drawerContainerColor = OwnNetColors.CharcoalSurface,
        drawerContentColor = OwnNetColors.SilverBright,
        windowInsets = WindowInsets(0, 0, 0, 0)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // ترويسة الدراور: أيقونة التطبيق + الاسم + الوصف + حالة VPN
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(headerBrush)
                    .statusBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color.Transparent,
                        border = BorderStroke(1.2.dp, OwnNetColors.SilverMetallic.copy(alpha = 0.45f)),
                        shadowElevation = 4.dp,
                        modifier = Modifier.size(52.dp)
                    ) {
                        if (logoBitmap != null) {
                            Image(
                                bitmap = logoBitmap,
                                contentDescription = "OwnNet",
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(14.dp))
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "OwnNet",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.ExtraBold,
                            color = OwnNetColors.SilverBright,
                            letterSpacing = 0.6.sp
                        )
                        Text(
                            text = "تحكم كامل ومخصص بالشبكة",
                            style = MaterialTheme.typography.labelSmall,
                            color = OwnNetColors.SilverMetallic.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                ClassicStatusPill(
                    text = if (vpnRunning) "خدمة VPN نشطة" else "خدمة VPN متوقفة",
                    accent = OwnNetColors.EmeraldActive,
                    active = vpnRunning
                )
            }

            HorizontalDivider(
                thickness = 1.dp,
                color = OwnNetColors.BurgundyBorder.copy(alpha = 0.6f)
            )

            // قائمة عناصر الدراور
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "الألعاب والأداء",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = OwnNetColors.SilverMuted,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )

                val gameActive = gameSettings.enabled && vpnRunning
                val gameSummary = when {
                    gameActive -> "نشط • المسار المباشر وعزل الخلفية"
                    gameSettings.enabled -> "مفعّل • بانتظار تشغيل VPN"
                    else -> "تحسين البنج ومنع الدمج الوهمي"
                }
                DrawerOptionCard(
                    title = "وضع الألعاب",
                    subtitle = gameSummary,
                    icon = Icons.Filled.SportsEsports,
                    selected = currentRoute == "game_mode",
                    featureActive = gameActive,
                    onClick = { onSelectRoute("game_mode") }
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = OwnNetColors.CharcoalBorder.copy(alpha = 0.6f)
                )

                Text(
                    text = "المراقبة والإحصائيات",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = OwnNetColors.SilverMuted,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )

                // 1) الإشعارات ومراقب سرعة الإنترنت
                val speedSummary = when {
                    speedRunning && speedVisible -> "نشط في شريط الحالة"
                    speedRunning -> "مفعّل • بانتظار اتصال الإنترنت"
                    else -> "مراقب سرعة النت واختصارات الإشعارات"
                }
                DrawerOptionCard(
                    title = "الإشعارات ومراقب السرعة",
                    subtitle = speedSummary,
                    icon = Icons.Filled.Notifications,
                    selected = currentRoute == "notifications",
                    featureActive = speedRunning,
                    onClick = { onSelectRoute("notifications") }
                )

                // 2) إحصائيات الاستهلاك
                DrawerOptionCard(
                    title = "إحصائيات الاستهلاك",
                    subtitle = "استهلاك الواي فاي والبيانات والتطبيقات",
                    icon = Icons.Filled.BarChart,
                    selected = currentRoute == "stats",
                    featureActive = false,
                    onClick = { onSelectRoute("stats") }
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = OwnNetColors.CharcoalBorder.copy(alpha = 0.6f)
                )

                Text(
                    text = "إعدادات النفق والشبكة",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = OwnNetColors.SilverMuted,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )

                // 3) حجم MTU
                val mtuSummary = if (netConfig.customMtuEnabled) {
                    "مفعّل • ${ArabicLocale.ltr("${netConfig.effectiveMtu}")} بايت"
                } else {
                    "افتراضي (${ArabicLocale.ltr("${NetworkConfig.DEFAULT_MTU}")} بايت)"
                }
                DrawerOptionCard(
                    title = "حجم MTU",
                    subtitle = mtuSummary,
                    icon = Icons.Filled.SettingsEthernet,
                    selected = currentRoute == "mtu",
                    featureActive = netConfig.customMtuEnabled,
                    onClick = { onSelectRoute("mtu") }
                )

                // 4) تعديل DNS
                val dnsSummary = if (netConfig.customDnsEnabled) {
                    "مفعّل • ${ArabicLocale.ltr(netConfig.primaryDnsV4.trim())}"
                } else {
                    "افتراضي (من الشبكة الحالية)"
                }
                DrawerOptionCard(
                    title = "تعديل DNS",
                    subtitle = dnsSummary,
                    icon = Icons.Filled.Dns,
                    selected = currentRoute == "dns",
                    featureActive = netConfig.customDnsEnabled,
                    onClick = { onSelectRoute("dns") }
                )
            }

            HorizontalDivider(color = OwnNetColors.CharcoalBorder.copy(alpha = 0.5f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "OwnNet",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = OwnNetColors.SilverMuted
                )
                Text(
                    text = "الإصدار ${ArabicLocale.ltr("1.0")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = OwnNetColors.SilverSubtle
                )
            }
        }
    }
}

@Composable
private fun DrawerOptionCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    featureActive: Boolean,
    onClick: () -> Unit
) {
    val bg = when {
        selected -> OwnNetColors.BurgundyContainer
        else -> OwnNetColors.CharcoalSurfaceElevated
    }
    val border = when {
        selected -> OwnNetColors.BurgundyBright
        featureActive -> OwnNetColors.BurgundyBorder
        else -> OwnNetColors.CharcoalBorder.copy(alpha = 0.7f)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = bg,
        border = BorderStroke(if (selected) 1.3.dp else 1.dp, border)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ClassicIconBadge(
                icon = icon,
                active = selected || featureActive,
                size = 38.dp
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = OwnNetColors.SilverBright,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (featureActive) OwnNetColors.EmeraldActive else OwnNetColors.SilverMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = OwnNetColors.SilverMuted,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun OwnNetHeaderBar(
    logoBitmap: ImageBitmap?,
    subtitle: String,
    vpnRunning: Boolean,
    isSubScreen: Boolean,
    onOpenDrawer: () -> Unit,
    onNavigateBack: () -> Unit
) {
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
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = if (isSubScreen) onNavigateBack else onOpenDrawer,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = if (isSubScreen) Icons.AutoMirrored.Filled.ArrowBack else Icons.Filled.Menu,
                    contentDescription = if (isSubScreen) "رجوع" else "القائمة الجانبية",
                    tint = OwnNetColors.SilverBright
                )
            }
            Spacer(Modifier.width(4.dp))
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
            Spacer(Modifier.width(6.dp))
            ClassicStatusPill(
                text = if (vpnRunning) "VPN نشط" else "VPN متوقف",
                accent = OwnNetColors.EmeraldActive,
                active = vpnRunning
            )
            Spacer(Modifier.width(4.dp))
        }
        HorizontalDivider(
            thickness = 1.dp,
            color = OwnNetColors.BurgundyBorder.copy(alpha = 0.65f)
        )
    }
}
