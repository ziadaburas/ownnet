package com.owntek.ownnet.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.owntek.ownnet.data.AppTypeFilter
import com.owntek.ownnet.data.BandwidthUnit
import com.owntek.ownnet.data.LimiterAppSort
import com.owntek.ownnet.data.SpeedLimitScope
import com.owntek.ownnet.ui.theme.BurgundyHeroCard
import com.owntek.ownnet.ui.theme.ClassicCard
import com.owntek.ownnet.ui.theme.ClassicIconBadge
import com.owntek.ownnet.ui.theme.OwnNetColors
import com.owntek.ownnet.ui.theme.ownNetSwitchColors
import com.owntek.ownnet.util.ArabicLocale

// ============ شاشة تحديد سرعة الإنترنت للتطبيقات (TCP / UDP / Sockets) ============

private val ColorLimiterActive = OwnNetColors.BurgundyBright
private val ColorLimiterDown = OwnNetColors.EmeraldActive
private val ColorLimiterUp = OwnNetColors.SteelWifi
private val ColorLimitedBadge = OwnNetColors.AmberGold

@Composable
fun SpeedLimiterScreen(vm: SpeedLimiterViewModel = viewModel()) {
    val settings by vm.settings.collectAsState()
    val vpnRunning by vm.vpnRunning.collectAsState()
    val apps by vm.visibleApps.collectAsState()
    val isLoadingApps by vm.isLoadingApps.collectAsState()
    val search by vm.search.collectAsState()
    val limitedCount by vm.limitedCount.collectAsState()
    val unlimitedCount by vm.unlimitedCount.collectAsState()

    var filterMenuExpanded by remember { mutableStateOf(false) }
    var sortMenuExpanded by remember { mutableStateOf(false) }

    val downBytes = settings.downloadLimitBytesPerSec
    val upBytes = settings.uploadLimitBytesPerSec
    val isFiltered = settings.appTypeFilter != AppTypeFilter.ALL || search.isNotBlank()

    Column(modifier = Modifier.fillMaxSize()) {

        // 1) البطاقة العلوية الثابتة: زر التشغيل / الإيقاف الرئيسي لتحديد السرعة
        BurgundyHeroCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            active = settings.enabled
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ClassicIconBadge(
                        icon = Icons.Filled.Speed,
                        active = settings.enabled,
                        size = 40.dp
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (settings.enabled) "تحديد السرعة مفعّل" else "تحديد السرعة متوقف",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = OwnNetColors.SilverBright
                        )
                        val summary = if (!settings.enabled) {
                            "جميع التطبيقات تعمل بالسرعة الكاملة حالياً"
                        } else if (limitedCount == 0) {
                            "فعّلت القيد — اختر التطبيقات من القائمة بالأسفل"
                        } else {
                            val dStr = if (downBytes > 0L) ArabicLocale.ltr("↓ ${formatLimitRate(downBytes)}") else "↓ مفتوح"
                            val uStr = if (upBytes > 0L) ArabicLocale.ltr("↑ ${formatLimitRate(upBytes)}") else "↑ مفتوح"
                            "$limitedCount تطبيق مقيّد  •  $dStr  |  $uStr"
                        }
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = OwnNetColors.SilverMetallic,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Switch(
                        checked = settings.enabled,
                        onCheckedChange = vm::setEnabled,
                        colors = ownNetSwitchColors()
                    )
                }

                // تنبيه مباشر إذا كان تحديد السرعة مفعّلاً بينما خدمة VPN متوقفة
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
                                text = "خدمة VPN متوقفة — شغّلها لتطبيق القيد فوراً",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = vm::startVpn,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text("تشغيل VPN", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }

        // 2) محتوى قابل للتمرير بسلاسة: حقول السرعة + أدوات الفلترة + قائمة التطبيقات الكاملة
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            // بطاقة إعداد سرعة التحميل وسرعة الرفع مع الوحدات
            item(key = "speed_inputs_card") {
                ClassicCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.Tune,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "حدود السرعة (التحميل والرفع)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "اتركه فارغاً أو 0 لسرعة مفتوحة",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        // حقل سرعة التحميل + وحدة القياس
                        SpeedLimitInputRow(
                            label = "سرعة التحميل",
                            value = settings.downloadValue,
                            unit = settings.downloadUnit,
                            resolvedBytesPerSec = downBytes,
                            icon = Icons.Filled.ArrowDownward,
                            accent = ColorLimiterDown,
                            onValueChange = vm::setDownloadValue,
                            onUnitChange = vm::setDownloadUnit
                        )

                        // حقل سرعة الرفع + وحدة القياس
                        SpeedLimitInputRow(
                            label = "سرعة الرفع",
                            value = settings.uploadValue,
                            unit = settings.uploadUnit,
                            resolvedBytesPerSec = upBytes,
                            icon = Icons.Filled.ArrowUpward,
                            accent = ColorLimiterUp,
                            onValueChange = vm::setUploadValue,
                            onUnitChange = vm::setUploadUnit
                        )

                        // اختصارات سريعة للسرعة
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val presets = listOf(
                                Triple("512 B/s", "512", BandwidthUnit.B_S),
                                Triple("64 KB/s", "64", BandwidthUnit.KB_S),
                                Triple("256 KB/s", "256", BandwidthUnit.KB_S),
                                Triple("512 KB/s", "512", BandwidthUnit.KB_S),
                                Triple("1 MB/s", "1", BandwidthUnit.MB_S),
                                Triple("2 MB/s", "2", BandwidthUnit.MB_S),
                                Triple("5 MB/s", "5", BandwidthUnit.MB_S),
                                Triple("10 MB/s", "10", BandwidthUnit.MB_S),
                                Triple("مفتوح", "", BandwidthUnit.KB_S)
                            )
                            items(presets, key = { it.first }) { (label, v, u) ->
                                AssistChip(
                                    onClick = { vm.applyQuickPreset(v, u) },
                                    label = {
                                        Text(
                                            text = if (v.isEmpty()) label else ArabicLocale.ltr(label),
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

                        // نطاق تطبيق القيد (مستقل لكل تطبيق / مشترك) + حماية DNS والألعاب
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilterChip(
                                selected = settings.scope == SpeedLimitScope.PER_APP,
                                onClick = { vm.setScope(SpeedLimitScope.PER_APP) },
                                label = { Text("لكل تطبيق", style = MaterialTheme.typography.labelSmall) },
                                leadingIcon = if (settings.scope == SpeedLimitScope.PER_APP) {
                                    { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(14.dp)) }
                                } else null
                            )
                            FilterChip(
                                selected = settings.scope == SpeedLimitScope.SHARED,
                                onClick = { vm.setScope(SpeedLimitScope.SHARED) },
                                label = { Text("حد مشترك", style = MaterialTheme.typography.labelSmall) },
                                leadingIcon = if (settings.scope == SpeedLimitScope.SHARED) {
                                    { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(14.dp)) }
                                } else null
                            )
                            Spacer(Modifier.weight(1f))
                            FilterChip(
                                selected = settings.exemptDns,
                                onClick = { vm.setExemptDns(!settings.exemptDns) },
                                label = { Text("استثناء DNS", style = MaterialTheme.typography.labelSmall) },
                                leadingIcon = {
                                    Icon(Icons.Filled.Shield, contentDescription = null, modifier = Modifier.size(14.dp))
                                }
                            )
                        }

                        Text(
                            text = "محرك TCP/UDP ذكي: يطبّق التحكم التلقائي بنافذة TCP ويمنع تراكم حزم UDP للحفاظ على استقرار الألعاب والاتصالات الحية دون انقطاع.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // شريط البحث + الفلترة (الكل / المستخدم / النظام) + الترتيب
            item(key = "apps_controls") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = search,
                        onValueChange = vm::setSearch,
                        placeholder = { Text("ابحث عن تطبيق بالاسم أو الحزمة...") },
                        textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.ContentOrRtl),
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        trailingIcon = if (search.isNotEmpty()) {
                            {
                                IconButton(onClick = { vm.setSearch("") }) {
                                    Icon(Icons.Filled.Close, contentDescription = "مسح")
                                }
                            }
                        } else null,
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // دروب داون الفلترة (الكل / المستخدم / النظام)
                        Box {
                            FilterChip(
                                selected = settings.appTypeFilter != AppTypeFilter.ALL,
                                onClick = { filterMenuExpanded = true },
                                label = { Text(limiterFilterLabel(settings.appTypeFilter)) },
                                leadingIcon = {
                                    Icon(Icons.Filled.FilterList, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                trailingIcon = {
                                    Icon(Icons.Filled.ArrowDropDown, contentDescription = null, modifier = Modifier.size(16.dp))
                                }
                            )
                            DropdownMenu(
                                expanded = filterMenuExpanded,
                                onDismissRequest = { filterMenuExpanded = false }
                            ) {
                                listOf(
                                    AppTypeFilter.ALL to "الكل (مستخدم ونظام)",
                                    AppTypeFilter.USER to "تطبيقات المستخدم فقط",
                                    AppTypeFilter.SYSTEM to "تطبيقات النظام فقط"
                                ).forEach { (opt, label) ->
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        trailingIcon = if (settings.appTypeFilter == opt) {
                                            { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                        } else null,
                                        onClick = {
                                            vm.setAppTypeFilter(opt)
                                            filterMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }

                        // دروب داون الترتيب (أبجدي أ-ي / ي-أ / المقيّدة أولاً / غير المقيّدة أولاً)
                        Box {
                            FilterChip(
                                selected = settings.appSort != LimiterAppSort.NAME_ASC,
                                onClick = { sortMenuExpanded = true },
                                label = { Text(limiterSortLabel(settings.appSort)) },
                                leadingIcon = {
                                    Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                trailingIcon = {
                                    Icon(Icons.Filled.ArrowDropDown, contentDescription = null, modifier = Modifier.size(16.dp))
                                }
                            )
                            DropdownMenu(
                                expanded = sortMenuExpanded,
                                onDismissRequest = { sortMenuExpanded = false }
                            ) {
                                listOf(
                                    LimiterAppSort.NAME_ASC to "أبجدياً (أ ← ي)",
                                    LimiterAppSort.NAME_DESC to "أبجدياً (ي ← أ)",
                                    LimiterAppSort.LIMITED_FIRST to "المقيّدة أولاً",
                                    LimiterAppSort.UNLIMITED_FIRST to "غير المقيّدة أولاً"
                                ).forEach { (opt, label) ->
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        trailingIcon = if (settings.appSort == opt) {
                                            { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                        } else null,
                                        onClick = {
                                            vm.setAppSort(opt)
                                            sortMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // شريط الإجراءات الجماعية والعدادات
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { vm.setAllVisibleLimited(true) },
                            enabled = apps.isNotEmpty(),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (isFiltered) "تقييد المعروض" else "تقييد الكل",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1
                            )
                        }
                        OutlinedButton(
                            onClick = { vm.setAllVisibleLimited(false) },
                            enabled = apps.isNotEmpty(),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.RemoveCircleOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (isFiltered) "إلغاء المعروض" else "إلغاء الكل",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "التطبيقات المعروضة: ${apps.size}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "مقيّد: $limitedCount  •  غير مقيّد: $unlimitedCount",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = ColorLimitedBadge
                        )
                    }

                    HorizontalDivider()
                }
            }

            // قائمة التطبيقات
            when {
                isLoadingApps && apps.isEmpty() -> {
                    item(key = "loading_apps") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(180.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                }
                apps.isEmpty() -> {
                    item(key = "empty_apps") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(160.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "لا توجد تطبيقات مطابقة للبحث أو الفلتر الحالي",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                else -> {
                    items(apps, key = { it.packageName }) { app ->
                        LimiterAppRow(
                            app = app,
                            limiterEnabled = settings.enabled,
                            onToggle = { checked -> vm.setAppLimited(app.packageName, checked) }
                        )
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SpeedLimitInputRow(
    label: String,
    value: String,
    unit: BandwidthUnit,
    resolvedBytesPerSec: Long,
    icon: ImageVector,
    accent: Color,
    onValueChange: (String) -> Unit,
    onUnitChange: (BandwidthUnit) -> Unit
) {
    var unitMenuExpanded by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                label = { Text(label) },
                placeholder = { Text("غير محدود") },
                textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                leadingIcon = {
                    Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
                },
                trailingIcon = if (value.isNotEmpty()) {
                    {
                        IconButton(onClick = { onValueChange("") }) {
                            Icon(Icons.Filled.Close, contentDescription = "مسح", modifier = Modifier.size(16.dp))
                        }
                    }
                } else null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f)
            )

            // قائمة اختيار وحدة السرعة (بايت / كيلو / ميجا / جيجا)
            Box {
                Surface(
                    modifier = Modifier
                        .height(56.dp)
                        .width(88.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { unitMenuExpanded = true },
                    shape = RoundedCornerShape(12.dp),
                    color = accent.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = ArabicLocale.ltr(unit.shortLabel),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = accent,
                            maxLines = 1
                        )
                        Icon(
                            imageVector = Icons.Filled.ArrowDropDown,
                            contentDescription = "اختر الوحدة",
                            tint = accent,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                DropdownMenu(
                    expanded = unitMenuExpanded,
                    onDismissRequest = { unitMenuExpanded = false }
                ) {
                    BandwidthUnit.entries.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(option.arabicLabel) },
                            trailingIcon = if (unit == option) {
                                { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            } else null,
                            onClick = {
                                onUnitChange(option)
                                unitMenuExpanded = false
                            }
                        )
                    }
                }
            }
        }

        val hint = if (resolvedBytesPerSec > 0L) {
            "الحد الفعلي: ${ArabicLocale.ltr(formatLimitRate(resolvedBytesPerSec))}"
        } else {
            "غير محدود (السرعة الكاملة)"
        }
        Text(
            text = hint,
            style = MaterialTheme.typography.labelSmall,
            color = if (resolvedBytesPerSec > 0L) accent else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp)
        )
    }
}

@Composable
private fun LimiterAppRow(
    app: LimiterAppItem,
    limiterEnabled: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggle(!app.isLimited) }
            .padding(horizontal = 12.dp, vertical = 9.dp)
            .alpha(if (limiterEnabled) 1f else 0.72f),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AppIconView(packageName = app.packageName, size = 40.dp)
        Spacer(Modifier.width(10.dp))

        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = app.appName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(6.dp))
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (app.isSystem) MaterialTheme.colorScheme.tertiaryContainer
                    else MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = if (app.isSystem) "نظام" else "مستخدم",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
            }
            Text(
                text = ArabicLocale.ltr(app.packageName),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (app.isLimited) "ينطبق عليه تحديد السرعة" else "سرعة مفتوحة (غير مقيّد)",
                style = MaterialTheme.typography.labelSmall,
                color = if (app.isLimited) ColorLimitedBadge else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (app.isLimited) FontWeight.SemiBold else FontWeight.Normal
            )
        }

        Spacer(Modifier.width(8.dp))

        Switch(
            checked = app.isLimited,
            onCheckedChange = onToggle,
            colors = ownNetSwitchColors()
        )
    }
}

private fun limiterFilterLabel(filter: AppTypeFilter): String = when (filter) {
    AppTypeFilter.ALL -> "الفلتر: الكل"
    AppTypeFilter.USER -> "الفلتر: المستخدم"
    AppTypeFilter.SYSTEM -> "الفلتر: النظام"
}

private fun limiterSortLabel(sort: LimiterAppSort): String = when (sort) {
    LimiterAppSort.NAME_ASC -> "ترتيب: أ ← ي"
    LimiterAppSort.NAME_DESC -> "ترتيب: ي ← أ"
    LimiterAppSort.LIMITED_FIRST -> "ترتيب: المقيّدة"
    LimiterAppSort.UNLIMITED_FIRST -> "ترتيب: المفتوحة"
}

private fun formatLimitRate(bytesPerSec: Long): String {
    val b = bytesPerSec.coerceAtLeast(0L)
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        b >= gb -> String.format(java.util.Locale.US, "%.2f GB/s", b / gb)
        b >= mb -> String.format(java.util.Locale.US, "%.2f MB/s", b / mb)
        b >= kb -> String.format(java.util.Locale.US, "%.1f KB/s", b / kb)
        else -> "$b B/s"
    }
}
