package com.owntek.ownnet.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.owntek.ownnet.data.PriorityAppSort
import com.owntek.ownnet.data.PrioritySettings
import com.owntek.ownnet.ui.theme.BurgundyHeroCard
import com.owntek.ownnet.ui.theme.ClassicIconBadge
import com.owntek.ownnet.ui.theme.OwnNetColors
import com.owntek.ownnet.ui.theme.ownNetSwitchColors
import com.owntek.ownnet.util.ArabicLocale

// ============ شاشة أولوية التطبيقات في طابور الشبكة (0 إلى 10) ============

private val ColorPrioLow = OwnNetColors.SilverMetallic
private val ColorPrioMid = OwnNetColors.SteelWifi
private val ColorPrioHigh = OwnNetColors.AmberGold

@Composable
fun PriorityScreen(vm: PriorityViewModel = viewModel()) {
    val settings by vm.settings.collectAsState()
    val vpnRunning by vm.vpnRunning.collectAsState()
    val apps by vm.visibleApps.collectAsState()
    val isLoadingApps by vm.isLoadingApps.collectAsState()
    val search by vm.search.collectAsState()

    var sortMenuExpanded by remember { mutableStateOf(false) }
    var showResetDialog by remember { mutableStateOf(false) }

    val prioritizedCount = settings.prioritizedCount

    Column(modifier = Modifier.fillMaxSize()) {

        // 1) البطاقة العلوية: تفعيل/إيقاف محرك الأولوية + الحالة
        BurgundyHeroCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            active = settings.enabled && prioritizedCount > 0
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ClassicIconBadge(
                        icon = Icons.Filled.Bolt,
                        active = settings.enabled,
                        size = 40.dp
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (settings.enabled) "طابور الأولوية مفعّل" else "طابور الأولوية متوقف",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = OwnNetColors.SilverBright
                        )
                        val subtitle = when {
                            !settings.enabled -> "جميع التطبيقات تعمل بأولوية متساوية"
                            prioritizedCount == 0 -> "الافتراضي للجميع 0 — ارفع أولوية الألعاب والتطبيقات المهمة"
                            else -> "$prioritizedCount تطبيق بأولوية مرتفعة • يُمرّر الأعلى أولاً بدون مجاعة"
                        }
                        Text(
                            text = subtitle,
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

                if (settings.enabled && prioritizedCount > 0 && !vpnRunning) {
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
                                text = "خدمة VPN متوقفة — شغّلها لتفعيل طابور الأولوية",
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

        // 2) شريط البحث
        OutlinedTextField(
            value = search,
            onValueChange = vm::setSearch,
            placeholder = { Text("ابحث بالاسم أو اسم الحزمة...") },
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
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 2.dp)
        )

        // 3) تشيك بوكس عرض تطبيقات النظام + الترتيب حسب الاسم أو الأولوية + تصفير الكل
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .clickable { vm.setShowSystemApps(!settings.showSystemApps) }
                    .padding(end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(
                    checked = settings.showSystemApps,
                    onCheckedChange = vm::setShowSystemApps
                )
                Text(
                    text = "عرض النظام",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium
                )
            }

            Spacer(Modifier.weight(1f))

            if (prioritizedCount > 0) {
                IconButton(
                    onClick = { showResetDialog = true },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "تصفير الأولويات إلى 0",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Box {
                FilterChip(
                    selected = settings.sort != PriorityAppSort.NAME_ASC,
                    onClick = { sortMenuExpanded = true },
                    label = { Text(prioritySortLabel(settings.sort), style = MaterialTheme.typography.labelMedium) },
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
                        PriorityAppSort.PRIORITY_DESC to "الأولوية (الأعلى أولاً)",
                        PriorityAppSort.PRIORITY_ASC to "الأولوية (الأقل أولاً)",
                        PriorityAppSort.NAME_ASC to "الاسم (أ ← ي)",
                        PriorityAppSort.NAME_DESC to "الاسم (ي ← أ)"
                    ).forEach { (option, label) ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            trailingIcon = if (settings.sort == option) {
                                { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            } else null,
                            onClick = {
                                vm.setSort(option)
                                sortMenuExpanded = false
                            }
                        )
                    }
                }
            }
        }

        // شريط توضيحي مختصر للمستويات
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "المعروض: ${apps.size}  •  ذات أولوية: $prioritizedCount",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "النطاق: 0 (افتراضي) ← 10 (أقصى أولوية)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        HorizontalDivider(modifier = Modifier.padding(top = 4.dp))

        // 4) قائمة التطبيقات مع الأيقونة + الاسم + اسم الحزمة + أزرار - و +
        when {
            isLoadingApps && apps.isEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            apps.isEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "لا توجد تطبيقات مطابقة للبحث",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 14.dp)
                ) {
                    items(apps, key = { it.packageName }) { app ->
                        PriorityAppRow(
                            app = app,
                            enabled = settings.enabled,
                            onDecrease = { vm.changePriority(app.packageName, -1) },
                            onIncrease = { vm.changePriority(app.packageName, +1) }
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

    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            title = { Text("تصفير جميع الأولويات") },
            text = { Text("هل تريد إعادة أولوية جميع التطبيقات إلى 0 (الافتراضي)؟") },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.resetAllPriorities()
                        showResetDialog = false
                    }
                ) {
                    Text("تصفير الكل")
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) {
                    Text("إلغاء")
                }
            }
        )
    }
}

@Composable
private fun PriorityAppRow(
    app: PriorityAppItem,
    enabled: Boolean,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit
) {
    val accent = priorityColor(app.priority)
    val canDecrease = app.priority > PrioritySettings.MIN_PRIORITY
    val canIncrease = app.priority < PrioritySettings.MAX_PRIORITY

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 9.dp)
            .alpha(if (enabled) 1f else 0.65f),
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
                if (app.isSystem) {
                    Spacer(Modifier.width(6.dp))
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer
                    ) {
                        Text(
                            text = "نظام",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
            }
            Text(
                text = ArabicLocale.ltr(app.packageName),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (app.priority > 0) {
                Text(
                    text = priorityTierDescription(app.priority),
                    style = MaterialTheme.typography.labelSmall,
                    color = accent,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        Spacer(Modifier.width(8.dp))

        // عنصر التحكم بالأولوية: زر (-) + الرقم (0..10) + زر (+)
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = if (app.priority > 0) accent.copy(alpha = 0.10f)
            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            border = BorderStroke(
                1.dp,
                if (app.priority > 0) accent.copy(alpha = 0.45f)
                else MaterialTheme.colorScheme.outlineVariant
            )
        ) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp)
                ) {
                    IconButton(
                        onClick = onDecrease,
                        enabled = canDecrease,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Remove,
                            contentDescription = "تقليل الأولوية",
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    Text(
                        text = "${app.priority}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = if (app.priority > 0) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.width(28.dp)
                    )

                    IconButton(
                        onClick = onIncrease,
                        enabled = canIncrease,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = "زيادة الأولوية",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun priorityColor(priority: Int): Color = when {
    priority >= 8 -> ColorPrioHigh
    priority >= 4 -> ColorPrioMid
    priority >= 1 -> ColorPrioLow
    else -> Color.Gray
}

private fun priorityTierDescription(priority: Int): String = when {
    priority >= 8 -> "أولوية قصوى (ألعاب وبث مباشر)"
    priority >= 4 -> "أولوية عالية (تطبيقات تفاعلية)"
    else -> "أولوية متقدمة"
}

private fun prioritySortLabel(sort: PriorityAppSort): String = when (sort) {
    PriorityAppSort.PRIORITY_DESC -> "ترتيب: الأعلى أولوية"
    PriorityAppSort.PRIORITY_ASC -> "ترتيب: الأقل أولوية"
    PriorityAppSort.NAME_ASC -> "ترتيب: الاسم (أ-ي)"
    PriorityAppSort.NAME_DESC -> "ترتيب: الاسم (ي-أ)"
}
