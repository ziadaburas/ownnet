package com.owntek.ownnet.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.TrendingDown
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import com.owntek.ownnet.data.AppUsageEntry
import com.owntek.ownnet.data.AppUsageSort
import com.owntek.ownnet.data.StatsNetworkFilter
import com.owntek.ownnet.data.StatsPeriod
import com.owntek.ownnet.data.TimelineBucket
import com.owntek.ownnet.data.TimelineGranularity
import com.owntek.ownnet.data.UsageReport
import com.owntek.ownnet.data.UsageStatsRepository
import com.owntek.ownnet.ui.theme.BurgundyHeroCard
import com.owntek.ownnet.ui.theme.ClassicCard
import com.owntek.ownnet.ui.theme.OwnNetColors
import com.owntek.ownnet.util.ArabicLocale
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

// ============ شاشة إحصائيات الشبكة (تعتمد كلياً على إحصائيات النظام بدون خدمة خلفية) ============

private val ColorWifi = OwnNetColors.SteelWifi
private val ColorMobile = OwnNetColors.AmberGold
private val ColorRx = OwnNetColors.EmeraldActive
private val ColorTx = OwnNetColors.PlumUpload
private val ColorFg = OwnNetColors.SilverMetallic
private val ColorBg = OwnNetColors.SilverSubtle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(vm: StatsViewModel = viewModel()) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val hasPermission by vm.hasPermission.collectAsState()
    val period by vm.period.collectAsState()
    val activeRange by vm.activeRange.collectAsState()
    val networkFilter by vm.networkFilter.collectAsState()
    val granularityOverride by vm.granularityOverride.collectAsState()
    val selectedTab by vm.selectedTab.collectAsState()
    val report by vm.report.collectAsState()
    val isLoading by vm.isLoading.collectAsState()
    val errorMessage by vm.errorMessage.collectAsState()

    val filteredApps by vm.filteredApps.collectAsState()
    val appSearch by vm.appSearch.collectAsState()
    val appSort by vm.appSort.collectAsState()
    val showSystemApps by vm.showSystemApps.collectAsState()

    val filteredTimeline by vm.filteredTimeline.collectAsState()
    val hideEmptyTimeline by vm.hideEmptyTimeline.collectAsState()
    val timelineSortByUsage by vm.timelineSortByUsage.collectAsState()

    val inspectedBucket by vm.inspectedBucket.collectAsState()
    val inspectedBucketApps by vm.inspectedBucketApps.collectAsState()
    val isLoadingBucketApps by vm.isLoadingBucketApps.collectAsState()

    val inspectedApp by vm.inspectedApp.collectAsState()
    val inspectedAppTimeline by vm.inspectedAppTimeline.collectAsState()
    val isLoadingAppTimeline by vm.isLoadingAppTimeline.collectAsState()

    var showCustomRangeDialog by remember { mutableStateOf(false) }

    // إعادة فحص صلاحية الوصول لإحصائيات النظام تلقائياً عند العودة من الإعدادات
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.recheckPermissionAndLoad()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (!vm.isSupported) {
        UnsupportedDeviceView()
        return
    }

    if (!hasPermission) {
        PermissionRequiredView(onOpenSettings = { openUsageAccessSettings(ctx) })
        return
    }

    val now = System.currentTimeMillis()
    val canStepForward = activeRange.second < now - 60_000L

    Column(modifier = Modifier.fillMaxSize()) {
        // 1) الترويسة العلوية + زر التحديث
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(36.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.BarChart,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = "إحصائيات الشبكة",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "إحصائيات النظام المباشرة • بدون خدمة خلفية",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .padding(end = 12.dp)
                        .size(22.dp),
                    strokeWidth = 2.5.dp
                )
            } else {
                IconButton(onClick = vm::refresh) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "تحديث الإحصائيات"
                    )
                }
            }
        }

        // 2) شريط الفترات السريعة (اليوم، أمس، 7 أيام، 30 يوماً، هذا الشهر، الشهر الماضي، مخصص)
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val presets = listOf(
                StatsPeriod.TODAY to "اليوم",
                StatsPeriod.YESTERDAY to "أمس",
                StatsPeriod.LAST_7_DAYS to "7 أيام",
                StatsPeriod.LAST_30_DAYS to "30 يوماً",
                StatsPeriod.THIS_MONTH to "هذا الشهر",
                StatsPeriod.LAST_MONTH to "الشهر الماضي",
                StatsPeriod.CUSTOM to "فترة مخصصة"
            )
            items(presets, key = { it.first.name }) { (p, label) ->
                FilterChip(
                    selected = period == p,
                    onClick = {
                        if (p == StatsPeriod.CUSTOM) {
                            showCustomRangeDialog = true
                        } else {
                            vm.selectPeriod(p)
                        }
                    },
                    leadingIcon = if (p == StatsPeriod.CUSTOM) {
                        {
                            Icon(
                                imageVector = Icons.Filled.CalendarMonth,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    } else null,
                    label = {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                )
            }
        }

        // 3) شريط التنقل بالتاريخ والوقت (سابق / النطاق الحالي القابل للنقر / تالي)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { vm.shiftRange(-1) },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = "الفترة السابقة",
                        modifier = Modifier.size(20.dp)
                    )
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { showCustomRangeDialog = true }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.DateRange,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = formatRangeSummary(activeRange.first, activeRange.second),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(
                    onClick = { vm.shiftRange(+1) },
                    enabled = canStepForward,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = "الفترة التالية",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        // 4) فلتر الشبكة (الكل / واي فاي / بيانات الجوال)
        NetworkFilterBar(
            selected = networkFilter,
            onSelect = vm::setNetworkFilter,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
        )

        // 5) تبويبات الشاشة (الملخص / السجل الزمني / التطبيقات)
        val appsBadge = report?.appUsages?.count { it.totalFor(networkFilter) > 0L } ?: 0
        TabRow(
            selectedTabIndex = selectedTab.ordinal,
            modifier = Modifier.fillMaxWidth()
        ) {
            Tab(
                selected = selectedTab == StatsTab.OVERVIEW,
                onClick = { vm.setSelectedTab(StatsTab.OVERVIEW) },
                text = { Text("الملخص", maxLines = 1, overflow = TextOverflow.Ellipsis) }
            )
            Tab(
                selected = selectedTab == StatsTab.TIMELINE,
                onClick = { vm.setSelectedTab(StatsTab.TIMELINE) },
                text = { Text("السجل الزمني", maxLines = 1, overflow = TextOverflow.Ellipsis) }
            )
            Tab(
                selected = selectedTab == StatsTab.APPS,
                onClick = { vm.setSelectedTab(StatsTab.APPS) },
                text = {
                    val suffix = if (appsBadge > 0) " ($appsBadge)" else ""
                    Text("التطبيقات$suffix", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            )
        }

        if (isLoading && report == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator()
                    Text(
                        text = "جاري قراءة إحصائيات النظام...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else if (errorMessage != null && report == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = errorMessage ?: "حدث خطأ غير متوقع",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center
                    )
                    Button(onClick = vm::refresh) {
                        Text("إعادة المحاولة")
                    }
                }
            }
        } else {
            val currentReport = report
            if (currentReport != null) {
                when (selectedTab) {
                    StatsTab.OVERVIEW -> OverviewTabContent(
                        report = currentReport,
                        filter = networkFilter,
                        granularityOverride = granularityOverride,
                        onGranularityChange = vm::setGranularityOverride,
                        onInspectBucket = vm::inspectBucket,
                        onInspectApp = vm::inspectApp,
                        onViewAllApps = { vm.setSelectedTab(StatsTab.APPS) }
                    )
                    StatsTab.TIMELINE -> TimelineTabContent(
                        report = currentReport,
                        buckets = filteredTimeline,
                        filter = networkFilter,
                        hideEmpty = hideEmptyTimeline,
                        sortByUsage = timelineSortByUsage,
                        onToggleHideEmpty = vm::setHideEmptyTimeline,
                        onToggleSort = vm::setTimelineSortByUsage,
                        onInspectBucket = vm::inspectBucket
                    )
                    StatsTab.APPS -> AppsTabContent(
                        report = currentReport,
                        apps = filteredApps,
                        filter = networkFilter,
                        search = appSearch,
                        sort = appSort,
                        showSystemApps = showSystemApps,
                        onSearchChange = vm::setAppSearch,
                        onSortChange = vm::setAppSort,
                        onShowSystemChange = vm::setShowSystemApps,
                        onInspectApp = vm::inspectApp
                    )
                }
            }
        }
    }

    // نافذة تحديد فترة مخصصة بالتاريخ والوقت
    if (showCustomRangeDialog) {
        CustomDateTimeRangeDialog(
            initialStartMs = activeRange.first,
            initialEndMs = activeRange.second,
            onDismiss = { showCustomRangeDialog = false },
            onConfirm = { s, e ->
                vm.setCustomRange(s, e)
                showCustomRangeDialog = false
            }
        )
    }

    // نافذة تفاصيل فترة زمنية محددة (ساعة أو يوم)
    inspectedBucket?.let { bucket ->
        ModalBottomSheet(onDismissRequest = vm::dismissBucketSheet) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                BucketDetailSheetContent(
                    bucket = bucket,
                    apps = inspectedBucketApps,
                    isLoading = isLoadingBucketApps,
                    filter = networkFilter,
                    onSelectApp = { app ->
                        vm.dismissBucketSheet()
                        vm.inspectApp(app)
                    }
                )
            }
        }
    }

    // نافذة تفاصيل تطبيق محدد مع رسمه البياني الزمني
    inspectedApp?.let { app ->
        val rep = report
        if (rep != null) {
            ModalBottomSheet(onDismissRequest = vm::dismissAppSheet) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    AppDetailSheetContent(
                        app = app,
                        report = rep,
                        timeline = inspectedAppTimeline,
                        isLoadingTimeline = isLoadingAppTimeline,
                        filter = networkFilter
                    )
                }
            }
        }
    }
}

// ============================================================================
// شاشة طلب صلاحية إحصائيات النظام (بدون أي خدمة تسجيل خلفية)
// ============================================================================

@Composable
private fun PermissionRequiredView(onOpenSettings: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(84.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Filled.DataUsage,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(44.dp)
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        Text(
            text = "تفعيل قراءة إحصائيات النظام",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "لعرض إحصائيات الواي فاي وبيانات الجوال بالتاريخ والوقت واستهلاك كل تطبيق بدقة كاملة دون تشغيل أي خدمة تسجيل في الخلفية، يحتاج التطبيق إلى إذن «الوصول إلى بيانات الاستخدام».",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(20.dp))
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
            )
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PermissionBenefitRow(Icons.Filled.Wifi, "فصل دقيق لاستهلاك الواي فاي وبيانات الجوال")
                PermissionBenefitRow(Icons.Filled.Schedule, "توزيع زمني بالساعة واليوم وتحديد أي فترة بالتاريخ")
                PermissionBenefitRow(Icons.Filled.Apps, "تفاصيل استهلاك كل تطبيق (تحميل/رفع، واجهة/خلفية)")
                PermissionBenefitRow(Icons.Filled.Security, "قراءة فورية من النظام فقط — صفر استهلاك للبطارية")
            }
        }
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onOpenSettings,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            shape = RoundedCornerShape(14.dp)
        ) {
            Icon(Icons.Filled.Security, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text("منح صلاحية الوصول للاستخدام", fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = "اختر «OwnNet» من القائمة ثم فعّل السماح، وعند العودة ستُعرض الإحصائيات تلقائياً.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun PermissionBenefitRow(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(10.dp))
        Text(text = text, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun UnsupportedDeviceView() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(48.dp)
            )
            Text(
                text = "إحصائيات الشبكة من النظام تتطلب أندرويد 6.0 أو أحدث.",
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center
            )
        }
    }
}

// ============================================================================
// شريط فلترة الشبكة (الكل / واي فاي / بيانات الجوال)
// ============================================================================

@Composable
private fun NetworkFilterBar(
    selected: StatsNetworkFilter,
    onSelect: (StatsNetworkFilter) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        NetworkFilterPill(
            label = "الكل",
            icon = Icons.Filled.Layers,
            accent = MaterialTheme.colorScheme.primary,
            selected = selected == StatsNetworkFilter.ALL,
            onClick = { onSelect(StatsNetworkFilter.ALL) },
            modifier = Modifier.weight(1f)
        )
        NetworkFilterPill(
            label = "واي فاي",
            icon = Icons.Filled.Wifi,
            accent = ColorWifi,
            selected = selected == StatsNetworkFilter.WIFI,
            onClick = { onSelect(StatsNetworkFilter.WIFI) },
            modifier = Modifier.weight(1f)
        )
        NetworkFilterPill(
            label = "البيانات",
            icon = Icons.Filled.SignalCellularAlt,
            accent = ColorMobile,
            selected = selected == StatsNetworkFilter.MOBILE,
            onClick = { onSelect(StatsNetworkFilter.MOBILE) },
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun NetworkFilterPill(
    label: String,
    icon: ImageVector,
    accent: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = if (selected) accent.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    val border = if (selected) accent else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
    val content = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant

    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = bg,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, border)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

// ============================================================================
// التبويب الأول: الملخص (Overview)
// ============================================================================

@Composable
private fun OverviewTabContent(
    report: UsageReport,
    filter: StatsNetworkFilter,
    granularityOverride: TimelineGranularity?,
    onGranularityChange: (TimelineGranularity?) -> Unit,
    onInspectBucket: (TimelineBucket) -> Unit,
    onInspectApp: (AppUsageEntry) -> Unit,
    onViewAllApps: () -> Unit
) {
    val topApps = remember(report, filter) {
        report.appUsages
            .filter { it.totalFor(filter) > 0L }
            .sortedByDescending { it.totalFor(filter) }
            .take(5)
    }
    val canToggleHourly = remember(report.startMs, report.endMs) {
        UsageStatsRepository.canToggleHourlyManually(report.startMs, report.endMs)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1) البطاقة الرئيسية للإجمالي + مقارنة الفترة السابقة + توزيع الواي فاي والبيانات
        item {
            HeroUsageCard(report = report, filter = filter)
        }

        // 2) الرسم البياني التفاعلي للتوزيع الزمني (ساعي / يومي / أسبوعي)
        item {
            InteractiveTimelineChartCard(
                report = report,
                filter = filter,
                canToggleHourly = canToggleHourly,
                granularityOverride = granularityOverride,
                onGranularityChange = onGranularityChange,
                onInspectBucket = onInspectBucket
            )
        }

        // 3) شبكة المؤشرات التفصيلية (الذروة / المتوسط / الواجهة مقابل الخلفية / الحزم)
        item {
            InsightsGridSection(report = report, filter = filter)
        }

        // 4) أكثر 5 تطبيقات استهلاكاً
        item {
            TopAppsPreviewCard(
                apps = topApps,
                totalForFilter = report.totalFor(filter),
                totalAppsCount = report.appUsages.count { it.totalFor(filter) > 0L },
                filter = filter,
                onInspectApp = onInspectApp,
                onViewAll = onViewAllApps
            )
        }

        // تذييل وقت آخر تحديث
        item {
            val updatedFmt = remember { SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.US) }
            Text(
                text = "آخر قراءة من النظام: ${ArabicLocale.ltr(updatedFmt.format(Date(report.queriedAtMs)))}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun HeroUsageCard(report: UsageReport, filter: StatsNetworkFilter) {
    val total = report.totalFor(filter)
    val rx = report.rxFor(filter)
    val tx = report.txFor(filter)
    val deltaPct = report.deltaPercentFor(filter)
    val rxShare = if (total > 0L) (rx.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0.5f

    BurgundyHeroCard(
        modifier = Modifier.fillMaxWidth(),
        active = true
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = when (filter) {
                        StatsNetworkFilter.ALL -> "إجمالي الاستهلاك"
                        StatsNetworkFilter.WIFI -> "إجمالي الواي فاي"
                        StatsNetworkFilter.MOBILE -> "إجمالي بيانات الجوال"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (deltaPct != null) {
                    val isUp = deltaPct >= 0.0
                    val trendColor = if (isUp) ColorMobile else ColorRx
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = trendColor.copy(alpha = 0.14f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (isUp) Icons.Filled.TrendingUp else Icons.Filled.TrendingDown,
                                contentDescription = null,
                                tint = trendColor,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "${ArabicLocale.ltr(String.format(Locale.US, "%s%.1f%%", if (isUp) "+" else "-", abs(deltaPct)))} عن السابقة",
                                style = MaterialTheme.typography.labelSmall,
                                color = trendColor,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            // الرقم الرئيسي الكبير
            Text(
                text = ArabicLocale.ltr(formatDataSize(total)),
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.ExtraBold,
                color = when (filter) {
                    StatsNetworkFilter.ALL -> MaterialTheme.colorScheme.onSurface
                    StatsNetworkFilter.WIFI -> ColorWifi
                    StatsNetworkFilter.MOBILE -> ColorMobile
                }
            )

            // شريط التحميل مقابل الرفع
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.ArrowDownward,
                            contentDescription = null,
                            tint = ColorRx,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "تنزيل: ${ArabicLocale.ltr(formatDataSize(rx))}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = ColorRx
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.ArrowUpward,
                            contentDescription = null,
                            tint = ColorTx,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "رفع: ${ArabicLocale.ltr(formatDataSize(tx))}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = ColorTx
                        )
                    }
                }
                SplitRatioBar(
                    firstFraction = if (total > 0L) rxShare else 0f,
                    secondFraction = if (total > 0L) 1f - rxShare else 0f,
                    firstColor = ColorRx,
                    secondColor = ColorTx,
                    height = 7.dp
                )
            }

            // بطاقتا الواي فاي وبيانات الجوال عند عرض الكل
            if (filter == StatsNetworkFilter.ALL) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

                val grand = report.grandTotal
                val wifiShare = if (grand > 0L) (report.wifi.totalBytes.toFloat() / grand).coerceIn(0f, 1f) else 0f
                val mobileShare = if (grand > 0L) (report.mobile.totalBytes.toFloat() / grand).coerceIn(0f, 1f) else 0f

                SplitRatioBar(
                    firstFraction = wifiShare,
                    secondFraction = mobileShare,
                    firstColor = ColorWifi,
                    secondColor = ColorMobile,
                    height = 9.dp
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    NetworkBreakdownCard(
                        modifier = Modifier.weight(1f),
                        title = "واي فاي",
                        icon = Icons.Filled.Wifi,
                        accent = ColorWifi,
                        total = report.wifi.totalBytes,
                        rx = report.wifi.rxBytes,
                        tx = report.wifi.txBytes,
                        percent = if (grand > 0L) (wifiShare * 100f) else 0f,
                        extraNote = null
                    )
                    NetworkBreakdownCard(
                        modifier = Modifier.weight(1f),
                        title = "بيانات الجوال",
                        icon = Icons.Filled.SignalCellularAlt,
                        accent = ColorMobile,
                        total = report.mobile.totalBytes,
                        rx = report.mobile.rxBytes,
                        tx = report.mobile.txBytes,
                        percent = if (grand > 0L) (mobileShare * 100f) else 0f,
                        extraNote = if (report.mobile.roamingBytes > 0L) {
                            "تجوال: ${ArabicLocale.ltr(formatDataSize(report.mobile.roamingBytes))}"
                        } else null
                    )
                }
            } else if (filter == StatsNetworkFilter.MOBILE && report.mobile.roamingBytes > 0L) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = ColorMobile.copy(alpha = 0.1f)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Public,
                            contentDescription = null,
                            tint = ColorMobile,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "بيانات التجوال: ${ArabicLocale.ltr(formatDataSize(report.mobile.roamingBytes))}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = ColorMobile
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NetworkBreakdownCard(
    modifier: Modifier,
    title: String,
    icon: ImageVector,
    accent: Color,
    total: Long,
    rx: Long,
    tx: Long,
    percent: Float,
    extraNote: String?
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = accent.copy(alpha = 0.08f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.25f))
    ) {
        Column(
            modifier = Modifier.padding(11.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelMedium,
                        color = accent,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = ArabicLocale.ltr(String.format(Locale.US, "%.0f%%", percent)),
                    style = MaterialTheme.typography.labelSmall,
                    color = accent,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = ArabicLocale.ltr(formatDataSize(total)),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${ArabicLocale.ltr("↓ ${formatDataSizeCompact(rx)}")}  •  ${ArabicLocale.ltr("↑ ${formatDataSizeCompact(tx)}")}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (extraNote != null) {
                Text(
                    text = extraNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

// ============================================================================
// الرسم البياني التفاعلي للتوزيع الزمني
// ============================================================================

@Composable
private fun InteractiveTimelineChartCard(
    report: UsageReport,
    filter: StatsNetworkFilter,
    canToggleHourly: Boolean,
    granularityOverride: TimelineGranularity?,
    onGranularityChange: (TimelineGranularity?) -> Unit,
    onInspectBucket: (TimelineBucket) -> Unit
) {
    val buckets = report.timeline
    var selectedIndex by remember(report.startMs, report.endMs, report.granularity, filter) {
        val peakIdx = buckets.indices.maxByOrNull { buckets[it].totalFor(filter) }
        mutableStateOf(peakIdx?.takeIf { buckets[it].totalFor(filter) > 0L })
    }

    ClassicCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // العنوان + دقة التقسيم
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Filled.Timeline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "التوزيع الزمني للاستهلاك",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = when (report.granularity) {
                            TimelineGranularity.HOURLY -> "تقسيم بالساعة • اضغط على أي عمود للتفاصيل"
                            TimelineGranularity.DAILY -> "تقسيم باليوم • اضغط على أي عمود للتفاصيل"
                            TimelineGranularity.WEEKLY -> "تقسيم بالأسبوع • اضغط على أي عمود للتفاصيل"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (canToggleHourly) {
                    val isHourly = report.granularity == TimelineGranularity.HOURLY
                    FilterChip(
                        selected = isHourly,
                        onClick = {
                            val next = if (isHourly) TimelineGranularity.DAILY else TimelineGranularity.HOURLY
                            onGranularityChange(if (granularityOverride == next) null else next)
                        },
                        label = { Text(if (isHourly) "ساعي" else "يومي", style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }

            // مفتاح الألوان
            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (filter == StatsNetworkFilter.ALL) {
                    ChartLegendDot(ColorWifi, "واي فاي")
                    ChartLegendDot(ColorMobile, "بيانات الجوال")
                } else {
                    ChartLegendDot(ColorRx, "تنزيل ↓")
                    ChartLegendDot(ColorTx, "رفع ↑")
                }
            }

            if (buckets.isEmpty() || buckets.all { it.totalFor(filter) == 0L }) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "لا يوجد استهلاك مسجل في هذه الفترة",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                StackedBarChart(
                    buckets = buckets,
                    filter = filter,
                    selectedIndex = selectedIndex,
                    onSelectIndex = { idx ->
                        selectedIndex = if (selectedIndex == idx) null else idx
                    },
                    chartHeight = 165.dp
                )

                // بطاقة تفاصيل العمود المحدد
                val chosen = selectedIndex?.let { buckets.getOrNull(it) }
                if (chosen != null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = chosen.fullLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = ArabicLocale.ltr(formatDataSize(chosen.totalFor(filter))),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                if (filter != StatsNetworkFilter.MOBILE) {
                                    Text(
                                        text = "واي فاي: ${ArabicLocale.ltr(formatDataSizeCompact(chosen.wifiTotal))} (${ArabicLocale.ltr("↓${formatDataSizeCompact(chosen.wifiRx)}")} ${ArabicLocale.ltr("↑${formatDataSizeCompact(chosen.wifiTx)}")})",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ColorWifi
                                    )
                                }
                                if (filter != StatsNetworkFilter.WIFI) {
                                    Text(
                                        text = "بيانات: ${ArabicLocale.ltr(formatDataSizeCompact(chosen.mobileTotal))} (${ArabicLocale.ltr("↓${formatDataSizeCompact(chosen.mobileRx)}")} ${ArabicLocale.ltr("↑${formatDataSizeCompact(chosen.mobileTx)}")})",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ColorMobile
                                    )
                                }
                            }
                            if (chosen.total > 0L) {
                                TextButton(
                                    onClick = { onInspectBucket(chosen) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier.align(Alignment.End)
                                ) {
                                    Icon(Icons.Filled.Apps, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("عرض تطبيقات هذه الفترة", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StackedBarChart(
    buckets: List<TimelineBucket>,
    filter: StatsNetworkFilter,
    selectedIndex: Int?,
    onSelectIndex: (Int) -> Unit,
    chartHeight: Dp
) {
    val maxVal = remember(buckets, filter) {
        buckets.maxOfOrNull { it.totalFor(filter) }?.coerceAtLeast(1L) ?: 1L
    }
    val scrollState = rememberScrollState()
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    val selectedBg = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)

    // التمرير التلقائي نحو نهاية الرسم لعرض أحدث الفترات عندما تكون الأعمدة كثيرة
    LaunchedEffect(buckets.size) {
        if (buckets.size > 10) {
            scrollState.scrollTo(scrollState.maxValue)
        }
    }

    val barSlotWidth = when {
        buckets.size <= 7 -> 44.dp
        buckets.size <= 12 -> 36.dp
        else -> 32.dp
    }

    Row(modifier = Modifier.fillMaxWidth()) {
        // محور Y
        Column(
            modifier = Modifier
                .width(50.dp)
                .height(chartHeight),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.End
        ) {
            Text(
                text = formatDataSizeCompact(maxVal),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            Text(
                text = formatDataSizeCompact(maxVal / 2L),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            Text(
                text = "0",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }

        Spacer(Modifier.width(6.dp))

        // منطقة الأعمدة مع خطوط الشبكة الخلفية
        Box(modifier = Modifier.weight(1f)) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(chartHeight)
            ) {
                val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                listOf(0.05f, 0.5f, 0.98f).forEach { frac ->
                    val y = size.height * frac
                    drawLine(
                        color = gridColor,
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = 1.5f,
                        pathEffect = if (frac < 0.95f) dash else null
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(scrollState),
                verticalAlignment = Alignment.Bottom
            ) {
                buckets.forEachIndexed { idx, bucket ->
                    val total = bucket.totalFor(filter)
                    val totalRatio = (total.toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
                    val isSelected = selectedIndex == idx

                    val (bottomVal, topVal, bottomColor, topColor) = when (filter) {
                        StatsNetworkFilter.ALL -> Quad(bucket.wifiTotal, bucket.mobileTotal, ColorWifi, ColorMobile)
                        StatsNetworkFilter.WIFI -> Quad(bucket.wifiRx, bucket.wifiTx, ColorRx, ColorTx)
                        StatsNetworkFilter.MOBILE -> Quad(bucket.mobileRx, bucket.mobileTx, ColorRx, ColorTx)
                    }
                    val bottomFraction = if (total > 0L) (bottomVal.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                    val topFraction = if (total > 0L) (topVal.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f

                    val barMaxHeight = chartHeight - 8.dp
                    val barTotalHeight = if (total > 0L) {
                        (barMaxHeight * totalRatio).coerceAtLeast(4.dp)
                    } else {
                        0.dp
                    }

                    Column(
                        modifier = Modifier
                            .width(barSlotWidth)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isSelected) selectedBg else Color.Transparent)
                            .clickable { onSelectIndex(idx) }
                            .padding(vertical = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .height(chartHeight)
                                .fillMaxWidth(),
                            contentAlignment = Alignment.BottomCenter
                        ) {
                            if (total > 0L) {
                                Column(
                                    modifier = Modifier
                                        .width(if (isSelected) 18.dp else 14.dp)
                                        .height(barTotalHeight)
                                        .clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp))
                                ) {
                                    if (topFraction > 0.001f) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .weight(topFraction.coerceAtLeast(0.02f))
                                                .background(if (isSelected) topColor else topColor.copy(alpha = 0.85f))
                                        )
                                    }
                                    if (bottomFraction > 0.001f) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .weight(bottomFraction.coerceAtLeast(0.02f))
                                                .background(if (isSelected) bottomColor else bottomColor.copy(alpha = 0.85f))
                                        )
                                    }
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .width(12.dp)
                                        .height(2.dp)
                                        .background(gridColor)
                                )
                            }
                        }

                        Spacer(Modifier.height(4.dp))

                        val showLabel = buckets.size <= 14 || idx % 2 == 0 || isSelected
                        Text(
                            text = if (showLabel) bucket.shortLabel else "",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            color = if (isSelected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

@Composable
private fun ChartLegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// ============================================================================
// شبكة التحليلات المتقدمة (الذروة / المتوسط / الواجهة والخلفية / الحزم)
// ============================================================================

@Composable
private fun InsightsGridSection(report: UsageReport, filter: StatsNetworkFilter) {
    val peak = report.peakBucketFor(filter)
    val avg = report.averageActiveSlotFor(filter)
    val activeCount = report.activeBucketsCountFor(filter)
    val totalSlots = report.timeline.size
    val avgTitle = when (report.granularity) {
        TimelineGranularity.HOURLY -> "متوسط الساعة النشطة"
        TimelineGranularity.DAILY -> "متوسط اليوم النشط"
        TimelineGranularity.WEEKLY -> "متوسط الأسبوع النشط"
    }
    val activeSlotSubtitle = when (report.granularity) {
        TimelineGranularity.HOURLY -> "$activeCount من $totalSlots ساعة نشطة"
        TimelineGranularity.DAILY -> "$activeCount من $totalSlots يوم نشط"
        TimelineGranularity.WEEKLY -> "$activeCount من $totalSlots أسبوع نشط"
    }

    val fg = report.fgFor(filter)
    val bg = report.bgFor(filter)
    val fgBgSum = fg + bg
    val fgPct = if (fgBgSum > 0L) (fg * 100f / fgBgSum) else 0f
    val bgPct = if (fgBgSum > 0L) (bg * 100f / fgBgSum) else 0f

    val rxPkts = report.rxPacketsFor(filter)
    val txPkts = report.txPacketsFor(filter)

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            InsightMetricCard(
                modifier = Modifier.weight(1f),
                icon = Icons.Filled.TrendingUp,
                accent = ColorMobile,
                title = "وقت الذروة",
                value = peak?.let { ArabicLocale.ltr(formatDataSize(it.totalFor(filter))) } ?: ArabicLocale.ltr("0 B"),
                subtitle = peak?.let { "${it.dateLabel} • ${ArabicLocale.ltr(it.shortLabel)}" } ?: "لا يوجد نشاط"
            )
            InsightMetricCard(
                modifier = Modifier.weight(1f),
                icon = Icons.Filled.Speed,
                accent = ColorWifi,
                title = avgTitle,
                value = ArabicLocale.ltr(formatDataSize(avg)),
                subtitle = activeSlotSubtitle
            )
        }

        // بطاقة الواجهة مقابل الخلفية
        ClassicCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "استهلاك الواجهة مقابل الخلفية",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "حزم الشبكة: ${formatCompactNumber(rxPkts + txPkts)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                SplitRatioBar(
                    firstFraction = if (fgBgSum > 0L) fg.toFloat() / fgBgSum else 0f,
                    secondFraction = if (fgBgSum > 0L) bg.toFloat() / fgBgSum else 0f,
                    firstColor = ColorFg,
                    secondColor = ColorBg,
                    height = 8.dp
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            text = "في الواجهة (${ArabicLocale.ltr(String.format(Locale.US, "%.0f%%", fgPct))})",
                            style = MaterialTheme.typography.labelSmall,
                            color = ColorFg,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = ArabicLocale.ltr(formatDataSize(fg)),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = "في الخلفية (${ArabicLocale.ltr(String.format(Locale.US, "%.0f%%", bgPct))})",
                            style = MaterialTheme.typography.labelSmall,
                            color = ColorBg,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = ArabicLocale.ltr(formatDataSize(bg)),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "حزم الاستقبال: ${formatCompactNumber(rxPkts)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "حزم الإرسال: ${formatCompactNumber(txPkts)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun InsightMetricCard(
    modifier: Modifier,
    icon: ImageVector,
    accent: Color,
    title: String,
    value: String,
    subtitle: String
) {
    ClassicCard(
        modifier = modifier,
        contentPadding = PaddingValues(12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

// ============================================================================
// معاينة أعلى 5 تطبيقات في صفحة الملخص
// ============================================================================

@Composable
private fun TopAppsPreviewCard(
    apps: List<AppUsageEntry>,
    totalForFilter: Long,
    totalAppsCount: Int,
    filter: StatsNetworkFilter,
    onInspectApp: (AppUsageEntry) -> Unit,
    onViewAll: () -> Unit
) {
    ClassicCard(modifier = Modifier.fillMaxWidth()) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Apps,
                        contentDescription = null,
                        tint = OwnNetColors.BurgundyBright,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "أكثر التطبيقات استهلاكاً",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (totalAppsCount > 0) {
                    TextButton(onClick = onViewAll, contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Text("عرض الكل ($totalAppsCount)", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            if (apps.isEmpty()) {
                Text(
                    text = "لا توجد بيانات تطبيقات في هذه الفترة",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                val maxAppBytes = apps.first().totalFor(filter).coerceAtLeast(1L)
                apps.forEachIndexed { idx, app ->
                    AppUsageRowItem(
                        rank = idx + 1,
                        app = app,
                        filter = filter,
                        totalNetworkBytes = totalForFilter,
                        maxItemBytes = maxAppBytes,
                        onClick = { onInspectApp(app) }
                    )
                    if (idx < apps.lastIndex) {
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                    }
                }
            }
        }
    }
}

// ============================================================================
// التبويب الثاني: السجل الزمني بالتاريخ والوقت (Timeline)
// ============================================================================

@Composable
private fun TimelineTabContent(
    report: UsageReport,
    buckets: List<TimelineBucket>,
    filter: StatsNetworkFilter,
    hideEmpty: Boolean,
    sortByUsage: Boolean,
    onToggleHideEmpty: (Boolean) -> Unit,
    onToggleSort: (Boolean) -> Unit,
    onInspectBucket: (TimelineBucket) -> Unit
) {
    val peakVal = remember(report, filter) {
        report.timeline.maxOfOrNull { it.totalFor(filter) }?.coerceAtLeast(1L) ?: 1L
    }

    Column(Modifier.fillMaxSize()) {
        // شريط خيارات السجل الزمني
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = hideEmpty,
                onClick = { onToggleHideEmpty(!hideEmpty) },
                leadingIcon = if (hideEmpty) {
                    { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(15.dp)) }
                } else null,
                label = { Text("إخفاء الفترات الفارغة", style = MaterialTheme.typography.labelMedium) }
            )
            FilterChip(
                selected = sortByUsage,
                onClick = { onToggleSort(!sortByUsage) },
                leadingIcon = {
                    Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null, modifier = Modifier.size(15.dp))
                },
                label = {
                    Text(
                        text = if (sortByUsage) "الأعلى استهلاكاً" else "الأحدث زمنياً",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            )
        }

        if (buckets.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "لا توجد فترات زمنية مطابقة",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(buckets, key = { it.startMs }) { b ->
                    val slotTotal = b.totalFor(filter)
                    val wifiFrac = if (peakVal > 0L) (b.wifiTotal.toFloat() / peakVal).coerceIn(0f, 1f) else 0f
                    val mobFrac = if (peakVal > 0L) (b.mobileTotal.toFloat() / peakVal).coerceIn(0f, 1f) else 0f
                    val rxFrac = if (peakVal > 0L) (b.rxFor(filter).toFloat() / peakVal).coerceIn(0f, 1f) else 0f
                    val txFrac = if (peakVal > 0L) (b.txFor(filter).toFloat() / peakVal).coerceIn(0f, 1f) else 0f

                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = b.total > 0L) { onInspectBucket(b) },
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = b.dateLabel,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Filled.AccessTime,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = b.timeLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        text = ArabicLocale.ltr(formatDataSize(slotTotal)),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = if (slotTotal > 0L) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (slotTotal > 0L) {
                                        Text(
                                            text = "${ArabicLocale.ltr("↓ ${formatDataSizeCompact(b.rxFor(filter))}")}  ${ArabicLocale.ltr("↑ ${formatDataSizeCompact(b.txFor(filter))}")}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            if (filter == StatsNetworkFilter.ALL) {
                                SplitRatioBar(
                                    firstFraction = wifiFrac,
                                    secondFraction = mobFrac,
                                    firstColor = ColorWifi,
                                    secondColor = ColorMobile,
                                    height = 6.dp
                                )
                                if (b.total > 0L) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "واي فاي: ${ArabicLocale.ltr(formatDataSizeCompact(b.wifiTotal))} (${ArabicLocale.ltr("↓${formatDataSizeCompact(b.wifiRx)}")} ${ArabicLocale.ltr("↑${formatDataSizeCompact(b.wifiTx)}")})",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = ColorWifi
                                        )
                                        Text(
                                            text = "بيانات: ${ArabicLocale.ltr(formatDataSizeCompact(b.mobileTotal))}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = ColorMobile
                                        )
                                    }
                                }
                            } else {
                                SplitRatioBar(
                                    firstFraction = rxFrac,
                                    secondFraction = txFrac,
                                    firstColor = ColorRx,
                                    secondColor = ColorTx,
                                    height = 6.dp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ============================================================================
// التبويب الثالث: تفاصيل استهلاك التطبيقات (Apps)
// ============================================================================

@Composable
private fun AppsTabContent(
    report: UsageReport,
    apps: List<AppUsageEntry>,
    filter: StatsNetworkFilter,
    search: String,
    sort: AppUsageSort,
    showSystemApps: Boolean,
    onSearchChange: (String) -> Unit,
    onSortChange: (AppUsageSort) -> Unit,
    onShowSystemChange: (Boolean) -> Unit,
    onInspectApp: (AppUsageEntry) -> Unit
) {
    var sortMenuExpanded by remember { mutableStateOf(false) }
    val totalBytes = report.totalFor(filter)
    val maxAppBytes = apps.maxOfOrNull { it.totalFor(filter) }?.coerceAtLeast(1L) ?: 1L

    Column(Modifier.fillMaxSize()) {
        // مربع البحث
        OutlinedTextField(
            value = search,
            onValueChange = onSearchChange,
            placeholder = { Text("ابحث عن تطبيق بالاسم أو الحزمة...") },
            textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.ContentOrRtl),
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = if (search.isNotEmpty()) {
                {
                    IconButton(onClick = { onSearchChange("") }) {
                        Icon(Icons.Filled.Close, contentDescription = "مسح")
                    }
                }
            } else null,
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
        )

        // شريط الترتيب وتطبيقات النظام
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            FilterChip(
                selected = showSystemApps,
                onClick = { onShowSystemChange(!showSystemApps) },
                leadingIcon = if (showSystemApps) {
                    { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(15.dp)) }
                } else null,
                label = { Text("تطبيقات النظام", style = MaterialTheme.typography.labelMedium) }
            )

            Box {
                FilterChip(
                    selected = sort != AppUsageSort.TOTAL,
                    onClick = { sortMenuExpanded = true },
                    leadingIcon = {
                        Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null, modifier = Modifier.size(15.dp))
                    },
                    trailingIcon = {
                        Icon(Icons.Filled.ArrowDropDown, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    label = { Text(appSortLabel(sort), style = MaterialTheme.typography.labelMedium) }
                )
                DropdownMenu(
                    expanded = sortMenuExpanded,
                    onDismissRequest = { sortMenuExpanded = false }
                ) {
                    AppUsageSort.entries.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(appSortLabel(option)) },
                            trailingIcon = if (sort == option) {
                                { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            } else null,
                            onClick = {
                                onSortChange(option)
                                sortMenuExpanded = false
                            }
                        )
                    }
                }
            }
        }

        if (apps.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "لا توجد تطبيقات باستهلاك مطابق للفلتر الحالي",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
            ) {
                itemsIndexed(apps, key = { _, item -> "${item.uid}_${item.packageName}" }) { idx, app ->
                    AppUsageRowItem(
                        rank = idx + 1,
                        app = app,
                        filter = filter,
                        totalNetworkBytes = totalBytes,
                        maxItemBytes = maxAppBytes,
                        onClick = { onInspectApp(app) }
                    )
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                    )
                }
            }
        }
    }
}

@Composable
private fun AppUsageRowItem(
    rank: Int,
    app: AppUsageEntry,
    filter: StatsNetworkFilter,
    totalNetworkBytes: Long,
    maxItemBytes: Long,
    onClick: () -> Unit
) {
    val itemTotal = app.totalFor(filter)
    val sharePct = if (totalNetworkBytes > 0L) (itemTotal * 100f / totalNetworkBytes) else 0f
    val wifiFrac = if (maxItemBytes > 0L) (app.wifiTotal.toFloat() / maxItemBytes).coerceIn(0f, 1f) else 0f
    val mobFrac = if (maxItemBytes > 0L) (app.mobileTotal.toFloat() / maxItemBytes).coerceIn(0f, 1f) else 0f
    val rxFrac = if (maxItemBytes > 0L) (app.rxFor(filter).toFloat() / maxItemBytes).coerceIn(0f, 1f) else 0f
    val txFrac = if (maxItemBytes > 0L) (app.txFor(filter).toFloat() / maxItemBytes).coerceIn(0f, 1f) else 0f

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // رقم الترتيب
        Text(
            text = "$rank",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (rank <= 3) FontWeight.Bold else FontWeight.Normal,
            color = if (rank <= 3) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.width(24.dp)
        )

        Spacer(Modifier.width(4.dp))
        AppIconView(packageName = app.packageName, size = 40.dp)
        Spacer(Modifier.width(10.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = app.appName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = ArabicLocale.ltr(formatDataSize(itemTotal)),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            if (filter == StatsNetworkFilter.ALL) {
                SplitRatioBar(
                    firstFraction = wifiFrac,
                    secondFraction = mobFrac,
                    firstColor = ColorWifi,
                    secondColor = ColorMobile,
                    height = 5.dp
                )
            } else {
                SplitRatioBar(
                    firstFraction = rxFrac,
                    secondFraction = txFrac,
                    firstColor = ColorRx,
                    secondColor = ColorTx,
                    height = 5.dp
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val detailLine = when (filter) {
                    StatsNetworkFilter.ALL -> buildString {
                        if (app.wifiTotal > 0L) append("واي فاي ${ArabicLocale.ltr(formatDataSizeCompact(app.wifiTotal))}")
                        if (app.wifiTotal > 0L && app.mobileTotal > 0L) append("  •  ")
                        if (app.mobileTotal > 0L) append("بيانات ${ArabicLocale.ltr(formatDataSizeCompact(app.mobileTotal))}")
                    }
                    else -> "${ArabicLocale.ltr("↓ ${formatDataSizeCompact(app.rxFor(filter))}")}  •  ${ArabicLocale.ltr("↑ ${formatDataSizeCompact(app.txFor(filter))}")}"
                }
                Text(
                    text = detailLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = ArabicLocale.ltr(String.format(Locale.US, "%.1f%%", sharePct)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

// ============================================================================
// نافذة تفاصيل فترة زمنية محددة (Bottom Sheet)
// ============================================================================

@Composable
private fun BucketDetailSheetContent(
    bucket: TimelineBucket,
    apps: List<AppUsageEntry>,
    isLoading: Boolean,
    filter: StatsNetworkFilter,
    onSelectApp: (AppUsageEntry) -> Unit
) {
    val visibleApps = remember(apps, filter) {
        apps.filter { it.totalFor(filter) > 0L }.sortedByDescending { it.totalFor(filter) }
    }
    val maxApp = visibleApps.firstOrNull()?.totalFor(filter)?.coerceAtLeast(1L) ?: 1L

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 560.dp)
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "تفاصيل الفترة الزمنية",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = bucket.fullLabel,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            NetworkBreakdownCard(
                modifier = Modifier.weight(1f),
                title = "واي فاي",
                icon = Icons.Filled.Wifi,
                accent = ColorWifi,
                total = bucket.wifiTotal,
                rx = bucket.wifiRx,
                tx = bucket.wifiTx,
                percent = if (bucket.total > 0L) bucket.wifiTotal * 100f / bucket.total else 0f,
                extraNote = null
            )
            NetworkBreakdownCard(
                modifier = Modifier.weight(1f),
                title = "بيانات الجوال",
                icon = Icons.Filled.SignalCellularAlt,
                accent = ColorMobile,
                total = bucket.mobileTotal,
                rx = bucket.mobileRx,
                tx = bucket.mobileTx,
                percent = if (bucket.total > 0L) bucket.mobileTotal * 100f / bucket.total else 0f,
                extraNote = null
            )
        }

        Text(
            text = "التطبيقات النشطة في هذه الفترة (${visibleApps.size})",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )

        HorizontalDivider()

        when {
            isLoading -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }
            visibleApps.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(100.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "لا توجد بيانات تطبيقات مفصلة لهذه الفترة",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                ) {
                    itemsIndexed(visibleApps, key = { _, a -> "${a.uid}_${a.packageName}" }) { idx, app ->
                        AppUsageRowItem(
                            rank = idx + 1,
                            app = app,
                            filter = filter,
                            totalNetworkBytes = bucket.totalFor(filter),
                            maxItemBytes = maxApp,
                            onClick = { onSelectApp(app) }
                        )
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

// ============================================================================
// نافذة تفاصيل تطبيق محدد مع الرسم البياني الخاص به (Bottom Sheet)
// ============================================================================

@Composable
private fun AppDetailSheetContent(
    app: AppUsageEntry,
    report: UsageReport,
    timeline: List<TimelineBucket>,
    isLoadingTimeline: Boolean,
    filter: StatsNetworkFilter
) {
    var selectedBar by remember(app.uid, timeline) { mutableStateOf<Int?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // ترويسة التطبيق
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppIconView(packageName = app.packageName, size = 48.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = app.appName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${ArabicLocale.ltr(app.packageName)}  •  المعرّف ${app.uid}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (app.isSystem) MaterialTheme.colorScheme.tertiaryContainer
                else MaterialTheme.colorScheme.secondaryContainer
            ) {
                Text(
                    text = if (app.isSystem) "نظام" else "مستخدم",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }

        // الإجمالي الكلي للتطبيق
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = "إجمالي استهلاك التطبيق",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = ArabicLocale.ltr(formatDataSize(app.total)),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = ArabicLocale.ltr("↓ ${formatDataSize(app.totalRx)}"),
                        style = MaterialTheme.typography.bodySmall,
                        color = ColorRx,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = ArabicLocale.ltr("↑ ${formatDataSize(app.totalTx)}"),
                        style = MaterialTheme.typography.bodySmall,
                        color = ColorTx,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "الحزم: ${ArabicLocale.ltr(formatCompactNumber(app.totalPackets))}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // تفصيل الواي فاي مقابل بيانات الجوال للتطبيق
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            NetworkBreakdownCard(
                modifier = Modifier.weight(1f),
                title = "واي فاي",
                icon = Icons.Filled.Wifi,
                accent = ColorWifi,
                total = app.wifiTotal,
                rx = app.wifiRx,
                tx = app.wifiTx,
                percent = if (app.total > 0L) app.wifiTotal * 100f / app.total else 0f,
                extraNote = "واجهة ${ArabicLocale.ltr(formatDataSizeCompact(app.wifiFg))} • خلفية ${ArabicLocale.ltr(formatDataSizeCompact(app.wifiBg))}"
            )
            NetworkBreakdownCard(
                modifier = Modifier.weight(1f),
                title = "بيانات الجوال",
                icon = Icons.Filled.SignalCellularAlt,
                accent = ColorMobile,
                total = app.mobileTotal,
                rx = app.mobileRx,
                tx = app.mobileTx,
                percent = if (app.total > 0L) app.mobileTotal * 100f / app.total else 0f,
                extraNote = if (app.mobileRoaming > 0L) {
                    "تجوال: ${ArabicLocale.ltr(formatDataSizeCompact(app.mobileRoaming))}"
                } else {
                    "واجهة ${ArabicLocale.ltr(formatDataSizeCompact(app.mobileFg))} • خلفية ${ArabicLocale.ltr(formatDataSizeCompact(app.mobileBg))}"
                }
            )
        }

        // الواجهة مقابل الخلفية للتطبيق
        val fgBgTotal = app.totalFg + app.totalBg
        if (fgBgTotal > 0L) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "في الواجهة: ${ArabicLocale.ltr(formatDataSize(app.totalFg))}",
                        style = MaterialTheme.typography.labelSmall,
                        color = ColorFg,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "في الخلفية: ${ArabicLocale.ltr(formatDataSize(app.totalBg))}",
                        style = MaterialTheme.typography.labelSmall,
                        color = ColorBg,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                SplitRatioBar(
                    firstFraction = (app.totalFg.toFloat() / fgBgTotal).coerceIn(0f, 1f),
                    secondFraction = (app.totalBg.toFloat() / fgBgTotal).coerceIn(0f, 1f),
                    firstColor = ColorFg,
                    secondColor = ColorBg,
                    height = 7.dp
                )
            }
        }

        // الرسم البياني الزمني الخاص بالتطبيق
        Text(
            text = "التوزيع الزمني للتطبيق (${formatRangeSummary(report.startMs, report.endMs)})",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )

        when {
            isLoadingTimeline -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }
            timeline.isEmpty() || timeline.all { it.totalFor(filter) == 0L } -> {
                Text(
                    text = "لا يتوفر توزيع زمني تفصيلي لهذا المعرّف في النظام",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
            else -> {
                StackedBarChart(
                    buckets = timeline,
                    filter = filter,
                    selectedIndex = selectedBar,
                    onSelectIndex = { idx -> selectedBar = if (selectedBar == idx) null else idx },
                    chartHeight = 130.dp
                )
                selectedBar?.let { timeline.getOrNull(it) }?.let { chosen ->
                    Text(
                        text = "${chosen.fullLabel}  ←  ${ArabicLocale.ltr(formatDataSize(chosen.totalFor(filter)))} (واي فاي ${ArabicLocale.ltr(formatDataSizeCompact(chosen.wifiTotal))} • بيانات ${ArabicLocale.ltr(formatDataSizeCompact(chosen.mobileTotal))})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        Spacer(Modifier.height(20.dp))
    }
}

// ============================================================================
// نافذة اختيار الفترة الزمنية المخصصة بالتاريخ والوقت + تقويم نطاق كامل
// ============================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CustomDateTimeRangeDialog(
    initialStartMs: Long,
    initialEndMs: Long,
    onDismiss: () -> Unit,
    onConfirm: (Long, Long) -> Unit
) {
    var startMs by remember(initialStartMs) { mutableStateOf(initialStartMs) }
    var endMs by remember(initialEndMs) { mutableStateOf(initialEndMs) }

    var showCalendarRangePicker by remember { mutableStateOf(false) }
    var pickingDateForStart by remember { mutableStateOf<Boolean?>(null) }
    var pickingTimeForStart by remember { mutableStateOf<Boolean?>(null) }

    val dateFmt = remember { SimpleDateFormat("dd/MM/yyyy", Locale.US) }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.US) }
    val isValid = endMs > startMs

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.93f),
            shape = RoundedCornerShape(24.dp),
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.CalendarMonth,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "تحديد فترة بالتاريخ والوقت",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, contentDescription = "إغلاق")
                    }
                }

                // اختصارات زمنية سريعة
                Text(
                    text = "اختيارات سريعة",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val quickOptions = listOf(
                        "آخر ساعة" to 1L * 3_600_000L,
                        "آخر 6 ساعات" to 6L * 3_600_000L,
                        "آخر 12 ساعة" to 12L * 3_600_000L,
                        "آخر 24 ساعة" to 24L * 3_600_000L,
                        "آخر 14 يوماً" to 14L * 86_400_000L,
                        "آخر 90 يوماً" to 90L * 86_400_000L
                    )
                    items(quickOptions) { (label, durMs) ->
                        AssistChip(
                            onClick = {
                                val now = System.currentTimeMillis()
                                startMs = now - durMs
                                endMs = now
                            },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                // زر اختيار نطاق من التقويم بضغطتين
                FilledTonalButton(
                    onClick = { showCalendarRangePicker = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Filled.DateRange, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("اختيار نطاق أيام من التقويم")
                }

                HorizontalDivider()

                // تاريخ ووقت البداية (من)
                DateTimeRowPicker(
                    label = "من (البداية)",
                    dateText = dateFmt.format(Date(startMs)),
                    timeText = timeFmt.format(Date(startMs)),
                    onPickDate = { pickingDateForStart = true },
                    onPickTime = { pickingTimeForStart = true }
                )

                // تاريخ ووقت النهاية (إلى)
                DateTimeRowPicker(
                    label = "إلى (النهاية)",
                    dateText = dateFmt.format(Date(endMs)),
                    timeText = timeFmt.format(Date(endMs)),
                    onPickDate = { pickingDateForStart = false },
                    onPickTime = { pickingTimeForStart = false }
                )

                // شريط ملخص المدة والتحقق
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = if (isValid) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    else MaterialTheme.colorScheme.errorContainer
                ) {
                    Text(
                        text = if (isValid) {
                            "المدة المحددة: ${formatDurationArabic(endMs - startMs)}"
                        } else {
                            "يجب أن يكون وقت النهاية بعد وقت البداية"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isValid) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                    )
                }

                // أزرار التأكيد والإلغاء
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("إلغاء")
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onConfirm(startMs, endMs) },
                        enabled = isValid
                    ) {
                        Text("عرض الإحصائيات")
                    }
                }
            }
        }
        }
    }

    // منتقي نطاق الأيام من التقويم (DateRangePicker)
    if (showCalendarRangePicker) {
        val rangeState = rememberDateRangePickerState(
            initialSelectedStartDateMillis = localMsToUtcDateMillis(startMs),
            initialSelectedEndDateMillis = localMsToUtcDateMillis(endMs)
        )
        DatePickerDialog(
            onDismissRequest = { showCalendarRangePicker = false },
            confirmButton = {
                TextButton(
                    enabled = rangeState.selectedStartDateMillis != null,
                    onClick = {
                        val sUtc = rangeState.selectedStartDateMillis
                        val eUtc = rangeState.selectedEndDateMillis ?: sUtc
                        if (sUtc != null && eUtc != null) {
                            val now = System.currentTimeMillis()
                            startMs = utcDateMillisToLocalBoundary(sUtc, endOfDay = false)
                            endMs = utcDateMillisToLocalBoundary(eUtc, endOfDay = true).coerceAtMost(now)
                        }
                        showCalendarRangePicker = false
                    }
                ) {
                    Text("تطبيق")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCalendarRangePicker = false }) {
                    Text("إلغاء")
                }
            }
        ) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                DateRangePicker(
                    state = rangeState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(460.dp),
                    title = {
                        Text(
                            text = "اختر تاريخ البداية والنهاية",
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp),
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                )
            }
        }
    }

    // منتقي تاريخ مفرد (للبداية أو النهاية)
    pickingDateForStart?.let { isStart ->
        val currentVal = if (isStart) startMs else endMs
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = localMsToUtcDateMillis(currentVal)
        )
        DatePickerDialog(
            onDismissRequest = { pickingDateForStart = null },
            confirmButton = {
                TextButton(
                    onClick = {
                        pickerState.selectedDateMillis?.let { utcDate ->
                            val merged = mergeUtcDateWithLocalTime(utcDate, currentVal)
                            if (isStart) startMs = merged else endMs = merged
                        }
                        pickingDateForStart = null
                    }
                ) {
                    Text("تأكيد")
                }
            },
            dismissButton = {
                TextButton(onClick = { pickingDateForStart = null }) {
                    Text("إلغاء")
                }
            }
        ) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                DatePicker(
                    state = pickerState,
                    title = {
                        Text(
                            text = if (isStart) "اختر تاريخ البداية" else "اختر تاريخ النهاية",
                            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp),
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                )
            }
        }
    }

    // منتقي وقت مفرد (للبداية أو النهاية)
    pickingTimeForStart?.let { isStart ->
        val currentVal = if (isStart) startMs else endMs
        val cal = remember(currentVal) { Calendar.getInstance().apply { timeInMillis = currentVal } }
        val timeState = rememberTimePickerState(
            initialHour = cal.get(Calendar.HOUR_OF_DAY),
            initialMinute = cal.get(Calendar.MINUTE),
            is24Hour = true
        )
        AlertDialog(
            onDismissRequest = { pickingTimeForStart = null },
            title = { Text(if (isStart) "وقت البداية" else "وقت النهاية") },
            text = {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        TimePicker(state = timeState)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val updated = Calendar.getInstance().apply {
                            timeInMillis = currentVal
                            set(Calendar.HOUR_OF_DAY, timeState.hour)
                            set(Calendar.MINUTE, timeState.minute)
                            set(Calendar.SECOND, if (isStart) 0 else 59)
                            set(Calendar.MILLISECOND, if (isStart) 0 else 999)
                        }.timeInMillis
                        if (isStart) startMs = updated else endMs = updated
                        pickingTimeForStart = null
                    }
                ) {
                    Text("تأكيد")
                }
            },
            dismissButton = {
                TextButton(onClick = { pickingTimeForStart = null }) {
                    Text("إلغاء")
                }
            }
        )
    }
}

@Composable
private fun DateTimeRowPicker(
    label: String,
    dateText: String,
    timeText: String,
    onPickDate: () -> Unit,
    onPickTime: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onPickDate,
                modifier = Modifier.weight(1.3f),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Filled.CalendarMonth, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(dateText, maxLines = 1)
            }
            OutlinedButton(
                onClick = onPickTime,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Filled.AccessTime, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(timeText, maxLines = 1)
            }
        }
    }
}

// ============================================================================
// مكونات مساعدة ودوال التنسيق
// ============================================================================

@Composable
private fun SplitRatioBar(
    firstFraction: Float,
    secondFraction: Float,
    firstColor: Color,
    secondColor: Color,
    height: Dp
) {
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val f1 = firstFraction.coerceIn(0f, 1f)
    val f2 = secondFraction.coerceIn(0f, (1f - f1).coerceAtLeast(0f))
    val rem = (1f - f1 - f2).coerceAtLeast(0f)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(50))
            .background(trackColor)
    ) {
        if (f1 > 0.001f) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .weight(f1)
                    .background(firstColor)
            )
        }
        if (f2 > 0.001f) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .weight(f2)
                    .background(secondColor)
            )
        }
        if (rem > 0.001f) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .weight(rem)
                    .background(Color.Transparent)
            )
        }
    }
}

private fun openUsageAccessSettings(context: Context) {
    val pkgIntent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
        data = Uri.parse("package:${context.packageName}")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val started = runCatching { context.startActivity(pkgIntent) }.isSuccess
    if (!started) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}

private fun appSortLabel(sort: AppUsageSort): String = when (sort) {
    AppUsageSort.TOTAL -> "ترتيب: الإجمالي"
    AppUsageSort.WIFI -> "ترتيب: الواي فاي"
    AppUsageSort.MOBILE -> "ترتيب: البيانات"
    AppUsageSort.DOWNLOAD -> "ترتيب: التنزيل"
    AppUsageSort.UPLOAD -> "ترتيب: الرفع"
    AppUsageSort.BACKGROUND -> "ترتيب: الخلفية"
}

private fun formatRangeSummary(startMs: Long, endMs: Long): String {
    val c1 = Calendar.getInstance().apply { timeInMillis = startMs }
    val c2 = Calendar.getInstance().apply { timeInMillis = endMs }
    val sameDay = c1.get(Calendar.YEAR) == c2.get(Calendar.YEAR) &&
        c1.get(Calendar.DAY_OF_YEAR) == c2.get(Calendar.DAY_OF_YEAR)
    val dateFmt = SimpleDateFormat("dd/MM/yyyy", Locale.US)
    val timeFmt = SimpleDateFormat("HH:mm", Locale.US)
    return if (sameDay) {
        "${ArabicLocale.ltr(dateFmt.format(Date(startMs)))}  •  ${ArabicLocale.ltr("${timeFmt.format(Date(startMs))} - ${timeFmt.format(Date(endMs))}")}"
    } else {
        "${ArabicLocale.ltr("${dateFmt.format(Date(startMs))} (${timeFmt.format(Date(startMs))})")} ← ${ArabicLocale.ltr("${dateFmt.format(Date(endMs))} (${timeFmt.format(Date(endMs))})")}"
    }
}

private fun formatDurationArabic(durationMs: Long): String = ArabicLocale.formatDuration(durationMs)

private fun localMsToUtcDateMillis(localMs: Long): Long {
    val localCal = Calendar.getInstance().apply { timeInMillis = localMs }
    val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        clear()
        set(
            localCal.get(Calendar.YEAR),
            localCal.get(Calendar.MONTH),
            localCal.get(Calendar.DAY_OF_MONTH),
            0, 0, 0
        )
    }
    return utcCal.timeInMillis
}

private fun utcDateMillisToLocalBoundary(utcMs: Long, endOfDay: Boolean): Long {
    val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = utcMs }
    val localCal = Calendar.getInstance().apply {
        set(Calendar.YEAR, utcCal.get(Calendar.YEAR))
        set(Calendar.MONTH, utcCal.get(Calendar.MONTH))
        set(Calendar.DAY_OF_MONTH, utcCal.get(Calendar.DAY_OF_MONTH))
        if (endOfDay) {
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 59)
            set(Calendar.MILLISECOND, 999)
        } else {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
    }
    return localCal.timeInMillis
}

private fun mergeUtcDateWithLocalTime(utcDateMs: Long, existingLocalMs: Long): Long {
    val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = utcDateMs }
    val localCal = Calendar.getInstance().apply {
        timeInMillis = existingLocalMs
        set(Calendar.YEAR, utcCal.get(Calendar.YEAR))
        set(Calendar.MONTH, utcCal.get(Calendar.MONTH))
        set(Calendar.DAY_OF_MONTH, utcCal.get(Calendar.DAY_OF_MONTH))
    }
    return localCal.timeInMillis
}

fun formatDataSize(bytes: Long): String {
    val b = bytes.coerceAtLeast(0L)
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    val tb = gb * 1024.0
    return when {
        b >= tb -> String.format(Locale.US, "%.2f TB", b / tb)
        b >= gb -> String.format(Locale.US, "%.2f GB", b / gb)
        b >= mb -> String.format(Locale.US, "%.2f MB", b / mb)
        b >= kb -> String.format(Locale.US, "%.1f KB", b / kb)
        else -> "$b B"
    }
}

private fun formatDataSizeCompact(bytes: Long): String {
    val b = bytes.coerceAtLeast(0L)
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    val tb = gb * 1024.0
    return when {
        b >= tb -> String.format(Locale.US, "%.1f TB", b / tb)
        b >= gb -> String.format(Locale.US, "%.1f GB", b / gb)
        b >= 100 * mb -> String.format(Locale.US, "%.0f MB", b / mb)
        b >= mb -> String.format(Locale.US, "%.1f MB", b / mb)
        b >= kb -> String.format(Locale.US, "%.0f KB", b / kb)
        else -> "$b B"
    }
}

private fun formatCompactNumber(n: Long): String {
    val v = n.coerceAtLeast(0L)
    return when {
        v >= 1_000_000_000L -> String.format(Locale.US, "%.2fB", v / 1_000_000_000.0)
        v >= 1_000_000L -> String.format(Locale.US, "%.2fM", v / 1_000_000.0)
        v >= 10_000L -> String.format(Locale.US, "%.1fK", v / 1_000.0)
        else -> NumberFormat.getIntegerInstance(Locale.US).format(v)
    }
}
