package com.owntek.ownnet.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import com.owntek.ownnet.data.ConnectionProfile
import com.owntek.ownnet.data.ConnectionProfileRepository
import com.owntek.ownnet.ui.theme.BurgundyHeroCard
import com.owntek.ownnet.ui.theme.ClassicIconBadge
import com.owntek.ownnet.ui.theme.ClassicStatusPill
import com.owntek.ownnet.ui.theme.OwnNetColors
import com.owntek.ownnet.util.ArabicLocale
import com.owntek.ownnet.vpn.LiveConnection
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ============ الشاشة الرئيسية: التحكم بالـ VPN والمراقبة الحية للاتصالات ============

private val ColorVpnActive = Color(0xFF2E7D32)

@Composable
fun ConnectionsScreen(vm: ConnectionsViewModel = viewModel()) {
    val vpnOn by vm.vpnRunning.collectAsState()
    val display by vm.display.collectAsState()
    val profiles by vm.profiles.collectAsState()
    val selectedProfile by vm.selectedProfile.collectAsState()
    val selectedStates by vm.selectedStates.collectAsState()
    val sort by vm.sort.collectAsState()
    val installedApps by vm.installedApps.collectAsState()
    val down by vm.totalDown.collectAsState()
    val up by vm.totalUp.collectAsState()

    var expandedKey by remember { mutableStateOf<String?>(null) }
    var profileMenuExpanded by remember { mutableStateOf(false) }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var editingProfile by remember { mutableStateOf<ConnectionProfile?>(null) }
    var deletingProfile by remember { mutableStateOf<ConnectionProfile?>(null) }

    val ctx = LocalContext.current
    val allStatesChecked = selectedStates.containsAll(ConnectionProfileRepository.ALL_STATES)
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    var pendingExportSnapshot by remember { mutableStateOf<List<LiveConnection>>(emptyList()) }
    val exportJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val snapshot = pendingExportSnapshot
        pendingExportSnapshot = emptyList()
        if (uri != null) {
            vm.exportConnectionsToUri(uri, snapshot) { result ->
                result.onSuccess { count ->
                    Toast.makeText(ctx, "تم تصدير $count اتصال إلى ملف JSON بنجاح", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(
                        ctx,
                        "تعذر تصدير الملف: ${err.message ?: "خطأ غير معروف"}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {

        // 0) أول عنصر في الشاشة الرئيسية: بطاقة تشغيل وإيقاف خدمة VPN مع ملخص الجلسة
        BurgundyHeroCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 6.dp),
            active = vpnOn
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ClassicIconBadge(
                        icon = Icons.Filled.VpnKey,
                        active = vpnOn,
                        size = 38.dp,
                        tint = if (vpnOn) OwnNetColors.SilverBright else OwnNetColors.SilverMuted
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "خدمة VPN والمراقبة",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = OwnNetColors.SilverBright
                        )
                        Text(
                            text = "${ArabicLocale.ltr("↓ ${fmtBytes(down)}")}  •  ${ArabicLocale.ltr("↑ ${fmtBytes(up)}")}  •  الاتصالات: ${display.size}",
                            style = MaterialTheme.typography.labelSmall,
                            color = OwnNetColors.SilverMetallic,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    ClassicStatusPill(
                        text = if (vpnOn) "نشطة" else "متوقفة",
                        accent = OwnNetColors.EmeraldActive,
                        active = vpnOn
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { vm.toggleVpn(true) },
                        enabled = !vpnOn,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = OwnNetColors.BurgundyPrimary,
                            contentColor = OwnNetColors.SilverBright,
                            disabledContainerColor = OwnNetColors.CharcoalSurfaceVariant,
                            disabledContentColor = OwnNetColors.SilverSubtle
                        ),
                        contentPadding = PaddingValues(vertical = 8.dp)
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("تشغيل", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = { vm.toggleVpn(false) },
                        enabled = vpnOn,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(
                            1.dp,
                            if (vpnOn) OwnNetColors.SilverMetallic.copy(alpha = 0.5f)
                            else OwnNetColors.CharcoalBorder
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = OwnNetColors.SilverBright,
                            disabledContentColor = OwnNetColors.SilverSubtle
                        ),
                        contentPadding = PaddingValues(vertical = 8.dp)
                    ) {
                        Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("إيقاف", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // 2) شريط بروفايلات الاتصالات (قائمة منسدلة + إضافة + تعديل + حذف) وزر الترتيب المنسدل
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // دروب داون البروفايلات (الافتراضي: الكل)
            Box(modifier = Modifier.weight(1f)) {
                OutlinedButton(
                    onClick = { profileMenuExpanded = true },
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.FilterList,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = selectedProfile?.let { "${it.name} (${it.packageNames.size})" } ?: "البروفايل: الكل",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.Filled.ArrowDropDown,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                }

                DropdownMenu(
                    expanded = profileMenuExpanded,
                    onDismissRequest = { profileMenuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("الكل (افتراضي)") },
                        trailingIcon = if (selectedProfile == null) {
                            { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null,
                        onClick = {
                            vm.selectProfile(null)
                            profileMenuExpanded = false
                        }
                    )
                    if (profiles.isNotEmpty()) {
                        HorizontalDivider()
                    }
                    profiles.forEach { p ->
                        val isSelected = selectedProfile?.id == p.id
                        DropdownMenuItem(
                            text = { Text("${p.name} (${p.packageNames.size})") },
                            trailingIcon = if (isSelected) {
                                { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            } else null,
                            onClick = {
                                vm.selectProfile(p.id)
                                profileMenuExpanded = false
                            }
                        )
                    }
                }
            }

            // زر إضافة بروفايل اتصالات جديد
            FilledTonalIconButton(
                onClick = { showCreateDialog = true },
                modifier = Modifier.size(38.dp)
            ) {
                Icon(Icons.Filled.Add, contentDescription = "إضافة بروفايل")
            }

            // زرا تعديل وحذف للبروفايل المختار (عند اختيار بروفايل غير "الكل")
            val activeProf = selectedProfile
            if (activeProf != null) {
                IconButton(
                    onClick = { editingProfile = activeProf },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(Icons.Filled.Edit, contentDescription = "تعديل البروفايل")
                }
                IconButton(
                    onClick = { deletingProfile = activeProf },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = "حذف البروفايل",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        // 3) أزرار التشيك بوكس لحالات الاتصال (الكل / نشط / منتهي / خطأ) + زر الترتيب دروب داون واحد
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CompactCheckboxItem(
                    label = "الكل",
                    checked = allStatesChecked,
                    onClick = vm::toggleAllStates
                )
                CompactCheckboxItem(
                    label = "نشط",
                    checked = "ACTIVE" in selectedStates,
                    onClick = { vm.toggleState("ACTIVE") }
                )
                CompactCheckboxItem(
                    label = "منتهي",
                    checked = "FINISHED" in selectedStates,
                    onClick = { vm.toggleState("FINISHED") }
                )
                CompactCheckboxItem(
                    label = "خطأ",
                    checked = "ERROR" in selectedStates,
                    onClick = { vm.toggleState("ERROR") }
                )
            }

            // زر الترتيب الواحد (دروب داون)
            Box {
                FilterChip(
                    selected = sort != ConnSort.TIME_DESC,
                    onClick = { sortMenuExpanded = true },
                    label = { Text(connSortLabel(sort), style = MaterialTheme.typography.labelMedium) },
                    leadingIcon = {
                        Icon(
                            Icons.AutoMirrored.Filled.Sort,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    trailingIcon = {
                        Icon(
                            Icons.Filled.ArrowDropDown,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                )
                DropdownMenu(
                    expanded = sortMenuExpanded,
                    onDismissRequest = { sortMenuExpanded = false }
                ) {
                    listOf(
                        ConnSort.TIME_DESC to "الوقت",
                        ConnSort.APP_NAME to "التطبيق",
                        ConnSort.SIZE to "الحجم"
                    ).forEach { (option, label) ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            trailingIcon = if (sort == option) {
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

        HorizontalDivider(modifier = Modifier.padding(top = 2.dp))

        // 4) قائمة الاتصالات مع أيقونة كل تطبيق
        if (display.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "لا توجد اتصالات مطابقة للفلتر الحالي",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 148.dp)
            ) {
                items(display, key = { it.flowKey }) { c ->
                    val displayHost = c.domain?.takeIf { it.isNotBlank() } ?: c.host
                    val fullUrl = c.url.ifBlank { "${c.host}:${c.port}" }
                    val urlSummary = if (c.httpMethod != null) "${c.httpMethod} $fullUrl" else fullUrl

                    ListItem(
                        modifier = Modifier.clickable {
                            expandedKey = if (expandedKey == c.flowKey) null else c.flowKey
                        },
                        leadingContent = {
                            AppIconView(packageName = c.packageName, size = 38.dp)
                        },
                        headlineContent = {
                            Text(
                                text = "${c.appName} ← ${ArabicLocale.ltr("$displayHost:${c.port}")}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        supportingContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = ArabicLocale.ltr(urlSummary),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = OwnNetColors.SteelWifi,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${ArabicLocale.ltr(c.protocol)}  •  ${ArabicLocale.ltr("${c.host}:${c.port}")}  •  ${ArabicLocale.ltr(fmtBytes(c.bytesUp + c.bytesDown))}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = OwnNetColors.SilverMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        },
                        trailingContent = {
                            Text(
                                text = stateLabel(c.state),
                                color = Color(stateColor(c.state)),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    )
                    if (expandedKey == c.flowKey) {
                        Column(
                            modifier = Modifier.padding(start = 24.dp, end = 16.dp, bottom = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text("التطبيق: ${c.appName} (${ArabicLocale.ltr(c.packageName)})", style = MaterialTheme.typography.bodySmall)
                            Text(
                                text = "الهوست: ${c.domain?.takeIf { it.isNotBlank() }?.let { ArabicLocale.ltr(it) } ?: "غير متوفر (اتصال مباشر بالـ IP)"}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "الرابط: ${ArabicLocale.ltr(fullUrl)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = OwnNetColors.SteelWifi
                            )
                            Text("عنوان IP: ${ArabicLocale.ltr("${c.host}:${c.port}")}", style = MaterialTheme.typography.bodySmall)
                            val protoText = if (c.httpMethod != null) "${c.protocol} (${c.httpMethod})" else c.protocol
                            Text("البروتوكول: ${ArabicLocale.ltr(protoText)}", style = MaterialTheme.typography.bodySmall)
                            Text("المعرّف: ${ArabicLocale.ltr(c.flowKey)}", style = MaterialTheme.typography.bodySmall)
                            Text("رفع: ${ArabicLocale.ltr(fmtBytes(c.bytesUp))} — تنزيل: ${ArabicLocale.ltr(fmtBytes(c.bytesDown))} (تحديث مباشر)", style = MaterialTheme.typography.bodySmall)
                            Text("البداية: ${ArabicLocale.ltr(timeFormatter.format(Date(c.startedAt)))}", style = MaterialTheme.typography.bodySmall)
                            Text("آخر نشاط: ${ArabicLocale.ltr(timeFormatter.format(Date(c.lastActiveAt)))}", style = MaterialTheme.typography.bodySmall)
                            c.error?.let { Text("خطأ: ${ArabicLocale.formatConnectionError(it)}", color = Color.Red, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }

    // أزرار الإجراءات العائمة في الشاشة الرئيسية فقط (تصدير JSON + حذف الاتصالات من الشاشة)
    Column(
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        FloatingActionButton(
            onClick = {
                if (display.isEmpty()) {
                    Toast.makeText(ctx, "لا توجد اتصالات لتصديرها", Toast.LENGTH_SHORT).show()
                } else {
                    pendingExportSnapshot = display
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    exportJsonLauncher.launch("ownnet_connections_$stamp.json")
                }
            },
            containerColor = OwnNetColors.BurgundyPrimary,
            contentColor = OwnNetColors.SilverBright,
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Download,
                    contentDescription = "تصدير الاتصالات إلى ملف JSON",
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "JSON",
                    fontSize = 9.sp,
                    fontWeight = FontWeight.ExtraBold,
                    lineHeight = 10.sp
                )
            }
        }

        FloatingActionButton(
            onClick = {
                if (display.isEmpty()) {
                    Toast.makeText(ctx, "لا توجد اتصالات لحذفها", Toast.LENGTH_SHORT).show()
                } else {
                    expandedKey = null
                    vm.clearScreenConnections()
                    Toast.makeText(ctx, "تم حذف الاتصالات من الشاشة", Toast.LENGTH_SHORT).show()
                }
            },
            containerColor = Color(0xFF991B2B),
            contentColor = OwnNetColors.SilverBright,
            shape = RoundedCornerShape(16.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.DeleteSweep,
                contentDescription = "حذف الاتصالات من الشاشة",
                modifier = Modifier.size(24.dp)
            )
        }
    }
    }

    // نافذة إضافة بروفايل اتصالات جديد
    if (showCreateDialog) {
        ConnectionProfileEditorDialog(
            title = "إضافة بروفايل اتصالات",
            confirmLabel = "إنشاء",
            initialName = "",
            initialSelectedPackages = emptySet(),
            existingNames = profiles.map { it.name },
            installedApps = installedApps,
            onDismiss = { showCreateDialog = false },
            onConfirm = { name, selectedPkgs ->
                vm.createProfile(name, selectedPkgs)
                showCreateDialog = false
            }
        )
    }

    // نافذة تعديل بروفايل اتصالات
    editingProfile?.let { target ->
        ConnectionProfileEditorDialog(
            title = "تعديل بروفايل الاتصالات",
            confirmLabel = "حفظ",
            initialName = target.name,
            initialSelectedPackages = target.packageNames,
            existingNames = profiles.filter { it.id != target.id }.map { it.name },
            installedApps = installedApps,
            onDismiss = { editingProfile = null },
            onConfirm = { name, selectedPkgs ->
                vm.updateProfile(target.id, name, selectedPkgs)
                editingProfile = null
            }
        )
    }

    // نافذة تأكيد حذف بروفايل الاتصالات
    deletingProfile?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingProfile = null },
            title = { Text("حذف البروفايل") },
            text = { Text("هل أنت متأكد من حذف بروفايل الاتصالات «${target.name}»؟") },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deleteProfile(target.id)
                        deletingProfile = null
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("حذف")
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingProfile = null }) {
                    Text("إلغاء")
                }
            }
        )
    }
}

@Composable
private fun CompactCheckboxItem(
    label: String,
    checked: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(end = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = { onClick() },
            modifier = Modifier.size(32.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun ConnectionProfileEditorDialog(
    title: String,
    confirmLabel: String,
    initialName: String,
    initialSelectedPackages: Set<String>,
    existingNames: List<String>,
    installedApps: List<InstalledApp>,
    onDismiss: () -> Unit,
    onConfirm: (String, Set<String>) -> Unit
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    var search by remember { mutableStateOf("") }
    var showSystemApps by remember {
        mutableStateOf(
            installedApps.any { it.isSystem && it.packageName in initialSelectedPackages }
        )
    }
    var selectedPackages by remember(initialSelectedPackages) {
        mutableStateOf(initialSelectedPackages)
    }

    val trimmed = name.trim()
    val nameError = when {
        trimmed.equals("الكل", ignoreCase = true) -> "الاسم «الكل» محجوز للوضع الافتراضي"
        trimmed.isNotEmpty() && existingNames.any { it.equals(trimmed, ignoreCase = true) } ->
            "يوجد بروفايل بهذا الاسم بالفعل"
        else -> null
    }

    val visibleApps = remember(installedApps, showSystemApps, search) {
        val q = search.trim().lowercase()
        installedApps.filter { app ->
            val matchesSystem = showSystemApps || !app.isSystem
            val matchesSearch = q.isEmpty() ||
                app.appName.lowercase().contains(q) ||
                app.packageName.lowercase().contains(q)
            matchesSystem && matchesSearch
        }
    }

    val allVisibleSelected = visibleApps.isNotEmpty() &&
        visibleApps.all { it.packageName in selectedPackages }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.86f),
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp)
            ) {
                // العنوان
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, contentDescription = "إغلاق")
                    }
                }

                // اسم البروفايل
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("اسم البروفايل") },
                    placeholder = { Text("مثلاً: تطبيقات التواصل") },
                    textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.ContentOrRtl),
                    singleLine = true,
                    isError = nameError != null,
                    supportingText = nameError?.let { err -> { Text(err) } },
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(6.dp))

                // مربع البحث عن التطبيقات
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("ابحث بالاسم أو الحزمة...") },
                    textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.ContentOrRtl),
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = if (search.isNotEmpty()) {
                        {
                            IconButton(onClick = { search = "" }) {
                                Icon(Icons.Filled.Close, contentDescription = "مسح")
                            }
                        }
                    } else null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                // زرا التشيك بوكس: عرض تطبيقات النظام + تحديد/إلغاء تحديد الكل
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.clickable { showSystemApps = !showSystemApps },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = showSystemApps,
                            onCheckedChange = { showSystemApps = it }
                        )
                        Text("عرض تطبيقات النظام", style = MaterialTheme.typography.bodySmall)
                    }

                    Row(
                        modifier = Modifier.clickable {
                            val visiblePkgs = visibleApps.map { it.packageName }.toSet()
                            selectedPackages = if (allVisibleSelected) {
                                selectedPackages - visiblePkgs
                            } else {
                                selectedPackages + visiblePkgs
                            }
                        },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = allVisibleSelected,
                            onCheckedChange = { checked ->
                                val visiblePkgs = visibleApps.map { it.packageName }.toSet()
                                selectedPackages = if (checked) {
                                    selectedPackages + visiblePkgs
                                } else {
                                    selectedPackages - visiblePkgs
                                }
                            }
                        )
                        Text(
                            text = if (allVisibleSelected) "إلغاء تحديد الكل" else "تحديد الكل",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                Text(
                    text = "المحدد: ${selectedPackages.size}  •  المعروض: ${visibleApps.size}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 4.dp)
                )

                HorizontalDivider()

                // قائمة جميع التطبيقات (الأيقونة + الاسم + الحزمة + النوع نظام/مستخدم)
                if (visibleApps.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "لا توجد تطبيقات مطابقة",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) {
                        items(visibleApps, key = { it.packageName }) { app ->
                            val isChecked = app.packageName in selectedPackages
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selectedPackages = if (isChecked) {
                                            selectedPackages - app.packageName
                                        } else {
                                            selectedPackages + app.packageName
                                        }
                                    }
                                    .padding(vertical = 8.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = { checked ->
                                        selectedPackages = if (checked) {
                                            selectedPackages + app.packageName
                                        } else {
                                            selectedPackages - app.packageName
                                        }
                                    }
                                )
                                Spacer(Modifier.width(4.dp))
                                AppIconView(packageName = app.packageName, size = 36.dp)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = app.appName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = ArabicLocale.ltr(app.packageName),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(Modifier.width(6.dp))
                                Surface(
                                    shape = MaterialTheme.shapes.extraSmall,
                                    color = if (app.isSystem) {
                                        MaterialTheme.colorScheme.tertiaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    }
                                ) {
                                    Text(
                                        text = if (app.isSystem) "نظام" else "مستخدم",
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }

                HorizontalDivider()

                // أزرار الحفظ والإلغاء
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("إلغاء")
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onConfirm(trimmed, selectedPackages) },
                        enabled = trimmed.isNotEmpty() && nameError == null
                    ) {
                        Text("$confirmLabel (${selectedPackages.size})")
                    }
                }
            }
        }
        }
    }
}

private fun connSortLabel(sort: ConnSort): String = when (sort) {
    ConnSort.TIME_DESC -> "ترتيب: الوقت"
    ConnSort.APP_NAME -> "ترتيب: التطبيق"
    ConnSort.SIZE -> "ترتيب: الحجم"
}

private fun stateLabel(s: String) = when (s) {
    "ACTIVE" -> "نشط"; "FINISHED" -> "منتهي"; "ERROR" -> "خطأ"; else -> s
}

private fun stateColor(s: String) = when (s) {
    "ACTIVE" -> 0xFF4CAF7D.toInt(); "FINISHED" -> 0xFF9198A6.toInt(); else -> 0xFFE25565.toInt()
}

fun fmtBytes(b: Long): String {
    val v = b.coerceAtLeast(0L)
    return when {
        v >= 1_073_741_824L -> String.format(Locale.US, "%.2f GB", v / 1_073_741_824.0)
        v >= 1_048_576L -> String.format(Locale.US, "%.2f MB", v / 1_048_576.0)
        v >= 1024L -> String.format(Locale.US, "%.1f KB", v / 1024.0)
        else -> "$v B"
    }
}
