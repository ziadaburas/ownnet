package com.owntek.ownnet.ui

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DashboardCustomize
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.owntek.ownnet.data.AppSort
import com.owntek.ownnet.data.AppTypeFilter
import com.owntek.ownnet.data.ProfileEntity
import com.owntek.ownnet.tile.ProfileTileManager
import com.owntek.ownnet.ui.theme.BurgundyHeroCard
import com.owntek.ownnet.ui.theme.ClassicIconBadge
import com.owntek.ownnet.ui.theme.OwnNetColors
import com.owntek.ownnet.ui.theme.ownNetSwitchColors
import com.owntek.ownnet.util.ArabicLocale

// ============ شاشة التطبيقات والبروفايلات (جدار الحماية) ============

private val ColorAllowed = OwnNetColors.EmeraldActive
private val ColorBlocked = OwnNetColors.CrimsonError

@Composable
fun AppsScreen(vm: AppsViewModel = viewModel()) {
    val ctx = LocalContext.current
    val apps by vm.apps.collectAsState()
    val profiles by vm.profiles.collectAsState()
    val active by vm.activeProfile.collectAsState()
    val firewallEnabled by vm.firewallEnabled.collectAsState()
    val vpnRunning by vm.vpnRunning.collectAsState()
    val search by vm.search.collectAsState()
    val typeFilter by vm.typeFilter.collectAsState()
    val sort by vm.sort.collectAsState()
    val allowedCount by vm.allowedCount.collectAsState()
    val blockedCount by vm.blockedCount.collectAsState()
    val isLoading by vm.isLoading.collectAsState()

    var showNewProfile by remember { mutableStateOf(false) }
    var editingProfile by remember { mutableStateOf<ProfileEntity?>(null) }
    var deletingProfile by remember { mutableStateOf<ProfileEntity?>(null) }
    var filterMenuExpanded by remember { mutableStateOf(false) }
    var sortMenuExpanded by remember { mutableStateOf(false) }

    val isFiltered = typeFilter != AppTypeFilter.ALL || search.isNotBlank()

    Column(Modifier.fillMaxSize()) {

        // 1) بطاقة التفعيل/الإلغاء الرئيسي للحظر
        BurgundyHeroCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            active = firewallEnabled && active != null
        ) {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ClassicIconBadge(
                        icon = Icons.Filled.Shield,
                        active = firewallEnabled && active != null,
                        size = 40.dp
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (firewallEnabled) "حظر التطبيقات مفعّل" else "حظر التطبيقات معطّل",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = OwnNetColors.SilverBright
                        )
                        val subtitle = when {
                            !firewallEnabled -> "الإنترنت مسموح لجميع التطبيقات حالياً"
                            active == null -> "أنشئ بروفايل لتخصيص التطبيقات المسموحة والمحظورة"
                            else -> "البروفايل: ${active!!.name}  •  مسموح $allowedCount | محظور $blockedCount"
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
                        checked = firewallEnabled,
                        onCheckedChange = vm::setFirewallEnabled,
                        colors = ownNetSwitchColors()
                    )
                }

                // تنبيه سريع إذا كان الحظر مفعّلاً على بروفايل بينما خدمة VPN متوقفة
                if (firewallEnabled && active != null && !vpnRunning) {
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "خدمة VPN متوقفة — شغّلها ليبدأ تطبيق الحظر",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        TextButton(
                            onClick = vm::startVpn,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text("تشغيل VPN")
                        }
                    }
                }
            }
        }

        // 2) شريط البروفايلات القابل للتمرير الأفقي
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items(profiles, key = { it.id }) { p ->
                val isSelected = active?.id == p.id
                FilterChip(
                    selected = isSelected,
                    onClick = { vm.activateProfile(p.id) },
                    label = { Text(p.name) },
                    leadingIcon = if (isSelected) {
                        { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    } else null
                )
            }

            item(key = "add_profile") {
                AssistChip(
                    onClick = { showNewProfile = true },
                    label = { Text("بروفايل جديد") },
                    leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp)) }
                )
            }
        }

        // 3) شريط أدوات البروفايل النشط: فك حظر الكل / حظر الكل + اختصار الإشعارات + تعديل / حذف
        val activeProf = active
        if (activeProf == null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "لا يوجد بروفايل حالياً — أنشئ بروفايل لتخصيص قواعد الإنترنت وتفعيل اختصاره في لوحة الإشعارات.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { showNewProfile = true }) {
                        Text("إنشاء")
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { vm.setAllVisibleAllowed(true) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = ColorAllowed,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (isFiltered) "فك حظر المعروض" else "فك حظر الكل",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium
                    )
                }

                OutlinedButton(
                    onClick = { vm.setAllVisibleAllowed(false) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Block,
                        contentDescription = null,
                        tint = ColorBlocked,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (isFiltered) "حظر المعروض" else "حظر الكل",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium
                    )
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    IconButton(
                        onClick = {
                            ProfileTileManager.requestAddProfileTile(ctx, activeProf, profiles)
                        },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DashboardCustomize,
                            contentDescription = "إضافة اختصار في لوحة الإشعارات",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                IconButton(
                    onClick = { editingProfile = activeProf },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Edit,
                        contentDescription = "تعديل البروفايل"
                    )
                }

                IconButton(
                    onClick = { deletingProfile = activeProf },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = "حذف البروفايل",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        // 4) البحث
        OutlinedTextField(
            value = search,
            onValueChange = vm::setSearch,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.ContentOrRtl),
            singleLine = true,
            placeholder = { Text("ابحث عن تطبيق...") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = if (search.isNotEmpty()) {
                {
                    IconButton(onClick = { vm.setSearch("") }) {
                        Icon(Icons.Filled.Close, contentDescription = "مسح البحث")
                    }
                }
            } else null
        )

        // 5) شريط الفلترة (النظام / المستخدم / الكل) والترتيب (المسموحة أولاً / المحظورة أولاً / أبجدي)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                FilterChip(
                    selected = typeFilter != AppTypeFilter.ALL,
                    onClick = { filterMenuExpanded = true },
                    label = { Text(filterLabel(typeFilter)) },
                    leadingIcon = { Icon(Icons.Filled.FilterList, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp)) }
                )
                DropdownMenu(
                    expanded = filterMenuExpanded,
                    onDismissRequest = { filterMenuExpanded = false }
                ) {
                    listOf(
                        AppTypeFilter.ALL to "الكل",
                        AppTypeFilter.USER to "تطبيقات المستخدم",
                        AppTypeFilter.SYSTEM to "تطبيقات النظام"
                    ).forEach { (option, label) ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            trailingIcon = if (typeFilter == option) {
                                { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            } else null,
                            onClick = {
                                vm.setTypeFilter(option)
                                filterMenuExpanded = false
                            }
                        )
                    }
                }
            }

            Box {
                FilterChip(
                    selected = sort != AppSort.NAME,
                    onClick = { sortMenuExpanded = true },
                    label = { Text(sortLabel(sort)) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp)) }
                )
                DropdownMenu(
                    expanded = sortMenuExpanded,
                    onDismissRequest = { sortMenuExpanded = false }
                ) {
                    listOf(
                        AppSort.NAME to "أبجدي",
                        AppSort.ALLOWED_FIRST to "المسموحة أولاً",
                        AppSort.BLOCKED_FIRST to "المحظورة أولاً"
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

            Spacer(Modifier.weight(1f))

            Text(
                text = "${apps.size} تطبيق",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        HorizontalDivider(modifier = Modifier.padding(top = 4.dp))

        // 6) قائمة التطبيقات مع أيقونة كل تطبيق
        when {
            isLoading -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            apps.isEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "لا توجد تطبيقات مطابقة",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            else -> {
                val canEditRules = active != null
                LazyColumn(Modifier.fillMaxSize()) {
                    items(apps, key = { it.packageName }) { app ->
                        val effectiveAlpha = if (firewallEnabled && canEditRules) 1f else 0.7f
                        ListItem(
                            modifier = Modifier
                                .clickable(enabled = canEditRules) {
                                    vm.setAllowed(app, !app.allowed)
                                }
                                .alpha(effectiveAlpha),
                            leadingContent = {
                                AppIconView(packageName = app.packageName)
                            },
                            headlineContent = {
                                Text(
                                    text = app.appName,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            supportingContent = {
                                Text(
                                    text = "${ArabicLocale.ltr(app.packageName)}  •  ${if (app.isSystem) "نظام" else "مستخدم"}",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = if (app.allowed) "مسموح" else "محظور",
                                        color = if (app.allowed) ColorAllowed else ColorBlocked,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(end = 8.dp)
                                    )
                                    Switch(
                                        checked = app.allowed,
                                        onCheckedChange = { vm.setAllowed(app, it) },
                                        enabled = canEditRules
                                    )
                                }
                            }
                        )
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }

    // نافذة إنشاء بروفايل جديد
    if (showNewProfile) {
        ProfileNameDialog(
            title = "بروفايل جديد",
            confirmText = "إنشاء",
            initialName = "",
            existingNames = profiles.map { it.name },
            onDismiss = { showNewProfile = false },
            onConfirm = { newName ->
                showNewProfile = false
                vm.createProfile(newName) { created, allProfiles ->
                    // على Android 13+ نعرض مباشرة نافذة إضافة اختصار البروفايل إلى لوحة الإشعارات
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        ProfileTileManager.requestAddProfileTile(ctx, created, allProfiles)
                    }
                }
            }
        )
    }

    // نافذة تعديل اسم البروفايل
    editingProfile?.let { target ->
        ProfileNameDialog(
            title = "تعديل البروفايل",
            confirmText = "حفظ",
            initialName = target.name,
            existingNames = profiles.filter { it.id != target.id }.map { it.name },
            onDismiss = { editingProfile = null },
            onConfirm = { newName ->
                vm.renameProfile(target.id, newName)
                editingProfile = null
            }
        )
    }

    // نافذة تأكيد حذف البروفايل
    deletingProfile?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingProfile = null },
            title = { Text("حذف البروفايل") },
            text = {
                Text("هل أنت متأكد من حذف البروفايل «${target.name}» وجميع قواعد التطبيقات الخاصة به؟ سيتم أيضاً تعطيل اختصاره في لوحة الإشعارات.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deleteProfile(target)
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
private fun ProfileNameDialog(
    title: String,
    confirmText: String,
    initialName: String,
    existingNames: List<String>,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    val trimmed = name.trim()
    val errorText = when {
        trimmed.isNotEmpty() && existingNames.any { it.equals(trimmed, ignoreCase = true) } ->
            "يوجد بروفايل بهذا الاسم بالفعل"
        else -> null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.ContentOrRtl),
                    singleLine = true,
                    isError = errorText != null,
                    placeholder = { Text("مثلاً: الألعاب أو العمل") },
                    supportingText = errorText?.let { err -> { Text(err) } }
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(trimmed) },
                enabled = trimmed.isNotEmpty() && errorText == null
            ) {
                Text(confirmText)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("إلغاء")
            }
        }
    )
}

private fun filterLabel(filter: AppTypeFilter): String = when (filter) {
    AppTypeFilter.ALL -> "فلترة: الكل"
    AppTypeFilter.USER -> "فلترة: المستخدم"
    AppTypeFilter.SYSTEM -> "فلترة: النظام"
}

private fun sortLabel(sort: AppSort): String = when (sort) {
    AppSort.NAME -> "ترتيب: أبجدي"
    AppSort.ALLOWED_FIRST -> "المسموحة أولاً"
    AppSort.BLOCKED_FIRST -> "المحظورة أولاً"
}
