package com.owntek.ownnet.ui

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.owntek.ownnet.R
import com.owntek.ownnet.data.GameIsolationMode
import com.owntek.ownnet.data.GameListFilter
import com.owntek.ownnet.ui.theme.BurgundyHeroCard
import com.owntek.ownnet.ui.theme.ClassicCard
import com.owntek.ownnet.ui.theme.ClassicIconBadge
import com.owntek.ownnet.ui.theme.ClassicStatusPill
import com.owntek.ownnet.ui.theme.OwnNetColors
import com.owntek.ownnet.ui.theme.ownNetSwitchColors
import com.owntek.ownnet.util.ArabicLocale
import com.owntek.ownnet.vpn.GameModeEngine
import com.owntek.ownnet.vpn.NetworkQualitySnapshot
import com.owntek.ownnet.vpn.NetworkStabilityGrade

@Composable
fun GameModeScreen(vm: GameModeViewModel = viewModel()) {
    val ctx = LocalContext.current
    val settings by vm.settings.collectAsState()
    val vpnRunning by vm.vpnRunning.collectAsState()
    val quality by vm.networkQuality.collectAsState()
    val apps by vm.visibleApps.collectAsState()
    val isLoadingApps by vm.isLoadingApps.collectAsState()
    val search by vm.search.collectAsState()

    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            vm.setShowNotification(true)
            vm.syncNotificationNow()
        } else {
            Toast.makeText(ctx, "يلزم منح إذن الإشعارات لإظهار زر التحكم في شريط الإشعارات", Toast.LENGTH_SHORT).show()
        }
    }

    DisposableEffect(Unit) {
        vm.startQualityMonitor()
        onDispose { vm.stopQualityMonitor() }
    }

    val isEffectivelyActive = settings.enabled && vpnRunning
    val selectedCount = settings.selectedGames.size

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1) بطاقة التشغيل الرئيسية لوضع الألعاب
        item {
            BurgundyHeroCard(
                modifier = Modifier.fillMaxWidth(),
                active = isEffectivelyActive
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ClassicIconBadge(
                            icon = Icons.Filled.SportsEsports,
                            active = isEffectivelyActive,
                            size = 46.dp
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "وضع الألعاب",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = OwnNetColors.SilverBright
                            )
                            val subtitle = when {
                                isEffectivelyActive ->
                                    "نشط الآن • المسار المباشر مفعّل لـ $selectedCount لعبة"
                                settings.enabled && !vpnRunning ->
                                    "بانتظار تشغيل VPN لتفعيل عزل الخلفية"
                                else ->
                                    "يخصص الشبكة للعبتك، يثبّت البنج ويمنع الدمج الوهمي"
                            }
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isEffectivelyActive) OwnNetColors.EmeraldActive else OwnNetColors.SilverMetallic
                            )
                        }
                        Switch(
                            checked = settings.enabled,
                            onCheckedChange = vm::setGameModeEnabled,
                            colors = ownNetSwitchColors()
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ClassicStatusPill(
                            text = if (isEffectivelyActive) "الشبكة مخصصة للألعاب" else "الوضع العادي",
                            accent = OwnNetColors.EmeraldActive,
                            active = isEffectivelyActive
                        )
                        if (isEffectivelyActive) {
                            ClassicStatusPill(
                                text = if (settings.isolationMode == GameIsolationMode.STRICT_BLOCK) {
                                    "عزل كامل للخلفية"
                                } else {
                                    "خنق ذكي للخلفية"
                                },
                                accent = OwnNetColors.AmberGold,
                                active = true
                            )
                        }
                    }

                    if (settings.enabled && !vpnRunning) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.errorContainer
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Warning,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "خدمة VPN متوقفة — شغّلها لتفعيل حماية وضع الألعاب",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    onClick = vm::startVpn,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) {
                                    Text("تشغيل الآن", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2) بطاقة إظهار زر التحكم في الإشعارات + اختصار الإعدادات السريعة
        item {
            ClassicCard(
                modifier = Modifier.fillMaxWidth(),
                highlighted = settings.showNotification
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ClassicIconBadge(
                            icon = Icons.Filled.NotificationsActive,
                            active = settings.showNotification,
                            size = 38.dp
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "إظهار في الإشعارات",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = OwnNetColors.SilverBright
                            )
                            Text(
                                text = "يعرض زر تشغيل وإيقاف وضع الألعاب في شريط الإشعارات للتحكم به فوراً من داخل اللعبة.",
                                style = MaterialTheme.typography.bodySmall,
                                color = OwnNetColors.SilverMuted
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = settings.showNotification,
                            onCheckedChange = { wantShow ->
                                if (wantShow && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) !=
                                    PackageManager.PERMISSION_GRANTED
                                ) {
                                    notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    vm.setShowNotification(wantShow)
                                }
                            },
                            colors = ownNetSwitchColors()
                        )
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        OutlinedButton(
                            onClick = { requestAddGameModeTile(ctx) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Widgets,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("إضافة زر وضع الألعاب للإعدادات السريعة")
                        }
                    }
                }
            }
        }

        // 3) بطاقة رادار البنج وتذبذب الحزم (Jitter) وضياع الحزم
        item {
            GameNetworkRadarCard(
                snapshot = quality,
                selectedHost = settings.probeHost,
                onSelectHost = vm::setProbeHost,
                onRefresh = vm::restartQualityMonitor
            )
        }

        // 4) بطاقة قوة العزل وتحسينات الاستجابة ومنع ضياع الحزم
        item {
            ClassicCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "مستوى عزل البرامج الأخرى",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = OwnNetColors.SilverBright
                        )
                    }

                    IsolationModeOption(
                        title = "خنق ذكي للخلفية (موصى به)",
                        description = "يخرج اللعبة بالمسار المباشر (0ms)، ويقيّد بقية التطبيقات بـ 32 KB/s ونافذة ضيقة 8 KB لمنع ارتفاع البنج مع بقاء الرسائل النصية الخفيفة.",
                        icon = Icons.Filled.Bolt,
                        selected = settings.isolationMode == GameIsolationMode.SMART_SQUEEZE,
                        onClick = { vm.setIsolationMode(GameIsolationMode.SMART_SQUEEZE) }
                    )

                    IsolationModeOption(
                        title = "عزل كامل للخلفية (أقصى أداء للبطولات)",
                        description = "يقطع الإنترنت مؤقتاً عن جميع التطبيقات غير المحددة بالأسفل ليكرّس 100% من الشبكة والراوتر للعبتك فقط.",
                        icon = Icons.Filled.Lock,
                        selected = settings.isolationMode == GameIsolationMode.STRICT_BLOCK,
                        onClick = { vm.setIsolationMode(GameIsolationMode.STRICT_BLOCK) }
                    )

                    HorizontalDivider(color = OwnNetColors.CharcoalBorder.copy(alpha = 0.65f))

                    OptimizationToggleRow(
                        title = "تثبيت شريحة الواي فاي منخفض التأخير",
                        description = "يمنع خمول شريحة Wi-Fi بين الحزم لتقليل التذبذب (Jitter) والدمج الوهمي.",
                        icon = Icons.Filled.Wifi,
                        checked = settings.lowLatencyWifi,
                        onCheckedChange = vm::setLowLatencyWifi
                    )

                    OptimizationToggleRow(
                        title = "كبح عواصف QUIC والاتصالات في الخلفية",
                        description = "يمنع تطبيقات الفيديو والتحديثات من إغراق الراوتر بدفعات UDP تسبب ضياع حزم اللعبة.",
                        icon = Icons.Filled.NetworkCheck,
                        checked = settings.blockBackgroundQuic,
                        onCheckedChange = vm::setBlockBackgroundQuic
                    )

                    OptimizationToggleRow(
                        title = "تشغيل تلقائي عند فتح اللعبة",
                        description = "يفعّل وضع الألعاب تلقائياً فور دخولك لأي لعبة محددة ويعيد الوضع الطبيعي بعد خروجك منها.",
                        icon = Icons.Filled.SportsEsports,
                        checked = settings.autoDetectForegroundGame,
                        onCheckedChange = { enable ->
                            if (enable && !GameModeEngine.hasUsageStatsPermission(ctx)) {
                                Toast.makeText(
                                    ctx,
                                    "امنح إذن «الوصول إلى بيانات الاستخدام» لتفعيل الاكتشاف التلقائي للألعاب",
                                    Toast.LENGTH_LONG
                                ).show()
                                runCatching {
                                    ctx.startActivity(
                                        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                    )
                                }
                            }
                            vm.setAutoDetectForegroundGame(enable)
                        }
                    )
                }
            }
        }

        // 5) ترويسة اختيار الألعاب وتطبيقات المحادثة الصوتية المستثناة للمسار المباشر
        item {
            ClassicCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "الألعاب المسرَّعة بالمسار المباشر ($selectedCount)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = OwnNetColors.SilverBright
                            )
                            Text(
                                text = "الألعاب المحددة تتجاوز نفق الـ VPN وتخرج مباشرة من النواة بأقصى استجابة، ويمكنك أيضاً تحديد تطبيق صوتي مثل Discord.",
                                style = MaterialTheme.typography.bodySmall,
                                color = OwnNetColors.SilverMuted
                            )
                        }
                        IconButton(onClick = vm::rescanInstalledGames) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = "إعادة فحص الألعاب المثبتة",
                                tint = OwnNetColors.SilverBright
                            )
                        }
                    }

                    OutlinedTextField(
                        value = search,
                        onValueChange = vm::setSearch,
                        placeholder = { Text("ابحث عن لعبة أو تطبيق (مثل PUBG أو Discord)...") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        trailingIcon = {
                            if (search.isNotEmpty()) {
                                IconButton(onClick = { vm.setSearch("") }) {
                                    Icon(Icons.Filled.Close, contentDescription = "مسح")
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = settings.listFilter == GameListFilter.GAMES_AND_SELECTED,
                            onClick = { vm.setListFilter(GameListFilter.GAMES_AND_SELECTED) },
                            label = { Text("الألعاب") }
                        )
                        FilterChip(
                            selected = settings.listFilter == GameListFilter.SELECTED_ONLY,
                            onClick = { vm.setListFilter(GameListFilter.SELECTED_ONLY) },
                            label = { Text("المحددة ($selectedCount)") }
                        )
                        FilterChip(
                            selected = settings.listFilter == GameListFilter.ALL_APPS,
                            onClick = { vm.setListFilter(GameListFilter.ALL_APPS) },
                            label = { Text("كل التطبيقات") }
                        )
                    }
                }
            }
        }

        if (isLoadingApps) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }
        } else if (apps.isEmpty()) {
            item {
                ClassicCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "لا توجد ألعاب مطابقة حالياً. اختر «كل التطبيقات» أو ابحث بالاسم لإضافة أي لعبة يدوياً.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = OwnNetColors.SilverMuted
                    )
                }
            }
        } else {
            items(apps, key = { it.packageName }) { app ->
                GameAppSelectionRow(
                    app = app,
                    onToggle = { vm.toggleGameSelection(app.packageName) }
                )
            }
        }
    }
}

@Composable
private fun GameNetworkRadarCard(
    snapshot: NetworkQualitySnapshot,
    selectedHost: String,
    onSelectHost: (String) -> Unit,
    onRefresh: () -> Unit
) {
    val gradeAccent = when (snapshot.grade) {
        NetworkStabilityGrade.CHECKING -> OwnNetColors.SteelWifi
        NetworkStabilityGrade.EXCELLENT -> OwnNetColors.EmeraldActive
        NetworkStabilityGrade.MODERATE -> OwnNetColors.AmberGold
        NetworkStabilityGrade.UNSTABLE -> OwnNetColors.CrimsonError
    }

    ClassicCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Filled.NetworkCheck,
                    contentDescription = null,
                    tint = gradeAccent,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "رادار البنج والدمج الوهمي المباشر",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = OwnNetColors.SilverBright
                    )
                    Text(
                        text = snapshot.statusTitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = gradeAccent,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                IconButton(onClick = onRefresh, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "إعادة القياس",
                        tint = OwnNetColors.SilverMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RadarMetricBox(
                    modifier = Modifier.weight(1f),
                    label = "البنج (Ping)",
                    value = if (snapshot.samples == 0) "--" else "${snapshot.pingMs} ms",
                    accent = when {
                        snapshot.samples == 0 -> OwnNetColors.SilverMuted
                        snapshot.pingMs < 85 -> OwnNetColors.EmeraldActive
                        snapshot.pingMs < 150 -> OwnNetColors.AmberGold
                        else -> OwnNetColors.CrimsonError
                    }
                )
                RadarMetricBox(
                    modifier = Modifier.weight(1f),
                    label = "التذبذب (Jitter)",
                    value = if (snapshot.samples < 2) "--" else "${snapshot.jitterMs} ms",
                    accent = when {
                        snapshot.samples < 2 -> OwnNetColors.SilverMuted
                        snapshot.jitterMs < 12 -> OwnNetColors.EmeraldActive
                        snapshot.jitterMs < 30 -> OwnNetColors.AmberGold
                        else -> OwnNetColors.CrimsonError
                    }
                )
                RadarMetricBox(
                    modifier = Modifier.weight(1f),
                    label = "ضياع الحزم",
                    value = if (snapshot.samples == 0) "--" else "${snapshot.packetLossPercent}%",
                    accent = when {
                        snapshot.samples == 0 -> OwnNetColors.SilverMuted
                        snapshot.packetLossPercent == 0 -> OwnNetColors.EmeraldActive
                        snapshot.packetLossPercent < 4 -> OwnNetColors.AmberGold
                        else -> OwnNetColors.CrimsonError
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "سيرفر القياس:",
                    style = MaterialTheme.typography.labelSmall,
                    color = OwnNetColors.SilverMuted
                )
                listOf(
                    "1.1.1.1" to "Cloudflare (1.1.1.1)",
                    "8.8.8.8" to "Google (8.8.8.8)"
                ).forEach { (host, label) ->
                    FilterChip(
                        selected = selectedHost == host,
                        onClick = { onSelectHost(host) },
                        label = {
                            Text(
                                text = ArabicLocale.ltr(label),
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun RadarMetricBox(
    modifier: Modifier = Modifier,
    label: String,
    value: String,
    accent: Color
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = accent.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.28f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = OwnNetColors.SilverMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = ArabicLocale.ltr(value),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.ExtraBold,
                color = accent,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun IsolationModeOption(
    title: String,
    description: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    val bg = if (selected) OwnNetColors.BurgundyContainer else OwnNetColors.CharcoalSurfaceElevated
    val border = if (selected) OwnNetColors.BurgundyBright else OwnNetColors.CharcoalBorder

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = bg,
        border = BorderStroke(if (selected) 1.3.dp else 1.dp, border)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(selected = selected, onClick = onClick)
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (selected) OwnNetColors.AmberGold else OwnNetColors.SilverMuted,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = OwnNetColors.SilverBright
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = OwnNetColors.SilverMuted
                )
            }
        }
    }
}

@Composable
private fun OptimizationToggleRow(
    title: String,
    description: String,
    icon: ImageVector,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ClassicIconBadge(
            icon = icon,
            active = checked,
            size = 34.dp
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = OwnNetColors.SilverBright
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = OwnNetColors.SilverMuted
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = ownNetSwitchColors()
        )
    }
}

@Composable
private fun GameAppSelectionRow(
    app: GameAppItem,
    onToggle: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onToggle),
        shape = RoundedCornerShape(14.dp),
        color = if (app.isSelected) OwnNetColors.CharcoalSurfaceElevated else OwnNetColors.CharcoalSurface,
        border = BorderStroke(
            width = 1.dp,
            color = if (app.isSelected) OwnNetColors.BurgundyBorder else OwnNetColors.CharcoalBorder.copy(alpha = 0.7f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppIconView(packageName = app.packageName, size = 42.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = app.appName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = OwnNetColors.SilverBright,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (app.isDetectedGame) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = OwnNetColors.AmberGold.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, OwnNetColors.AmberGold.copy(alpha = 0.4f))
                        ) {
                            Text(
                                text = "لعبة",
                                style = MaterialTheme.typography.labelSmall,
                                color = OwnNetColors.AmberGold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                            )
                        }
                    }
                }
                Text(
                    text = ArabicLocale.ltr(app.packageName),
                    style = MaterialTheme.typography.labelSmall,
                    color = OwnNetColors.SilverMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (app.isSelected) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(top = 2.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = OwnNetColors.EmeraldActive,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "مسار مباشر سريع (0ms بدون تأخير VPN)",
                            style = MaterialTheme.typography.labelSmall,
                            color = OwnNetColors.EmeraldActive
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            Checkbox(
                checked = app.isSelected,
                onCheckedChange = { onToggle() }
            )
        }
    }
}

private fun requestAddGameModeTile(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val statusBarManager = context.getSystemService(StatusBarManager::class.java) ?: return
    statusBarManager.requestAddTileService(
        ComponentName(context, "com.owntek.ownnet.tile.GameModeTileService"),
        context.getString(R.string.game_tile_label),
        Icon.createWithResource(context, R.drawable.ic_tile_game),
        context.mainExecutor
    ) { resultCode ->
        val msg = when (resultCode) {
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ->
                "تمت إضافة زر وضع الألعاب إلى لوحة الإشعارات السريعة"
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                "زر وضع الألعاب مضاف بالفعل في لوحة الإشعارات السريعة"
            else -> null
        }
        if (msg != null) {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }
}
