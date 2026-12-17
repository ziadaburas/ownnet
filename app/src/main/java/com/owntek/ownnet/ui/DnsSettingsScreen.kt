package com.owntek.ownnet.ui

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.NetworkPing
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.owntek.ownnet.data.NetworkConfig
import com.owntek.ownnet.data.NetworkConfigRepository
import com.owntek.ownnet.ui.theme.BurgundyHeroCard
import com.owntek.ownnet.ui.theme.ClassicCard
import com.owntek.ownnet.ui.theme.ClassicIconBadge
import com.owntek.ownnet.ui.theme.OwnNetColors
import com.owntek.ownnet.ui.theme.ownNetSwitchColors
import com.owntek.ownnet.util.ArabicLocale

// ============ شاشة التحكم والتخصيص الكامل لـ DNS ============

@Composable
fun DnsSettingsScreen(vm: NetworkConfigViewModel = viewModel()) {
    val ctx = LocalContext.current
    val cfg by vm.config.collectAsState()
    val vpnRunning by vm.vpnRunning.collectAsState()
    val isTestingDns by vm.isTestingDns.collectAsState()
    val testResult by vm.dnsTestResult.collectAsState()

    var primaryV4 by remember(cfg.primaryDnsV4) { mutableStateOf(cfg.primaryDnsV4) }
    var secondaryV4 by remember(cfg.secondaryDnsV4) { mutableStateOf(cfg.secondaryDnsV4) }
    var ipv6Enabled by remember(cfg.customIpv6DnsEnabled) { mutableStateOf(cfg.customIpv6DnsEnabled) }
    var primaryV6 by remember(cfg.primaryDnsV6) { mutableStateOf(cfg.primaryDnsV6) }
    var secondaryV6 by remember(cfg.secondaryDnsV6) { mutableStateOf(cfg.secondaryDnsV6) }
    var timeoutText by remember(cfg.dnsTimeoutMs) { mutableStateOf(cfg.dnsTimeoutMs.toString()) }

    val primaryV4Error = if (primaryV4.isBlank()) {
        "أدخل عنوان DNS أساسي صالح (مثلاً 1.1.1.1)"
    } else if (!NetworkConfigRepository.isValidIpv4(primaryV4)) {
        "عنوان IPv4 غير صالح"
    } else null

    val secondaryV4Error = if (secondaryV4.isNotBlank() && !NetworkConfigRepository.isValidIpv4(secondaryV4)) {
        "عنوان IPv4 غير صالح (أو اتركه فارغاً)"
    } else null

    val primaryV6Error = if (ipv6Enabled && primaryV6.isBlank()) {
        "أدخل عنوان IPv6 أساسي صالح"
    } else if (ipv6Enabled && !NetworkConfigRepository.isValidIpv6(primaryV6)) {
        "عنوان IPv6 غير صالح"
    } else null

    val secondaryV6Error = if (ipv6Enabled && secondaryV6.isNotBlank() && !NetworkConfigRepository.isValidIpv6(secondaryV6)) {
        "عنوان IPv6 غير صالح (أو اتركه فارغاً)"
    } else null

    val canSaveServers = primaryV4Error == null &&
        secondaryV4Error == null &&
        primaryV6Error == null &&
        secondaryV6Error == null

    val activePresetId = remember(cfg.primaryDnsV4, cfg.secondaryDnsV4, cfg.customDnsEnabled) {
        if (!cfg.customDnsEnabled) null
        else NetworkConfigRepository.DNS_PRESETS.firstOrNull {
            it.primaryV4 == cfg.primaryDnsV4.trim() && it.secondaryV4 == cfg.secondaryDnsV4.trim()
        }?.id
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 18.dp)
    ) {
        // 1) البطاقة العلوية: زر التشغيل / الإيقاف الرئيسي لخوادم DNS المخصصة
        item {
            BurgundyHeroCard(
                modifier = Modifier.fillMaxWidth(),
                active = cfg.customDnsEnabled
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ClassicIconBadge(
                            icon = Icons.Filled.Dns,
                            active = cfg.customDnsEnabled,
                            size = 42.dp
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = if (cfg.customDnsEnabled) "DNS المخصص مفعّل" else "DNS الافتراضي (من الشبكة)",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = OwnNetColors.SilverBright
                            )
                            val subtitle = if (cfg.customDnsEnabled) {
                                val sec = cfg.secondaryDnsV4.trim()
                                if (sec.isNotEmpty()) {
                                    "النشط: ${ArabicLocale.ltr(cfg.primaryDnsV4.trim())}  •  ${ArabicLocale.ltr(sec)}"
                                } else {
                                    "النشط: ${ArabicLocale.ltr(cfg.primaryDnsV4.trim())}"
                                }
                            } else {
                                "يستخدم خوادم DNS التلقائية لشبكة الواي فاي أو بيانات الجوال"
                            }
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = OwnNetColors.SilverMetallic,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Switch(
                            checked = cfg.customDnsEnabled,
                            onCheckedChange = { enabled ->
                                if (enabled && !canSaveServers) {
                                    Toast.makeText(ctx, "يرجى التأكد من صحة عناوين DNS أولاً", Toast.LENGTH_SHORT).show()
                                } else {
                                    if (enabled) {
                                        vm.saveDnsServers(primaryV4, secondaryV4, ipv6Enabled, primaryV6, secondaryV6)
                                    }
                                    vm.setCustomDnsEnabled(enabled)
                                    val msg = if (enabled) "تم تفعيل خوادم DNS المخصصة" else "تم التبديل إلى DNS الافتراضي"
                                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                            colors = ownNetSwitchColors()
                        )
                    }

                    if (cfg.customDnsEnabled && !vpnRunning) {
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
                                    text = "خدمة VPN متوقفة — شغّلها لتفعيل خوادم DNS المخصصة",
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
        }

        // 2) بطاقة مزوّدات DNS الجاهزة بضغطة واحدة
        item {
            ClassicCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Public,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "مزوّدات DNS جاهزة",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "اختر مزوّداً جاهزاً ليتم تعبئة الخوادم وتفعيلها فوراً:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(NetworkConfigRepository.DNS_PRESETS, key = { it.id }) { preset ->
                            val isSelected = activePresetId == preset.id
                            Surface(
                                modifier = Modifier
                                    .width(156.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable {
                                        primaryV4 = preset.primaryV4
                                        secondaryV4 = preset.secondaryV4
                                        primaryV6 = preset.primaryV6
                                        secondaryV6 = preset.secondaryV6
                                        vm.applyDnsPreset(preset)
                                        Toast.makeText(ctx, "تم تطبيق ${preset.name}", Toast.LENGTH_SHORT).show()
                                    },
                                shape = RoundedCornerShape(14.dp),
                                color = if (isSelected) {
                                    OwnNetColors.BurgundyContainer
                                } else {
                                    OwnNetColors.CharcoalSurfaceElevated
                                },
                                border = BorderStroke(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) OwnNetColors.BurgundyBright else OwnNetColors.CharcoalBorder
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = preset.name,
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = OwnNetColors.SilverBright,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (isSelected) {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = null,
                                                tint = OwnNetColors.EmeraldActive,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = preset.subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = OwnNetColors.SilverMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = ArabicLocale.ltr(preset.primaryV4),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isSelected) OwnNetColors.BurgundyBright else OwnNetColors.SteelWifi
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3) بطاقة عناوين خوادم DNS اليدوية (IPv4 + IPv6) واختبار سرعة الاستجابة
        item {
            ClassicCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (cfg.customDnsEnabled) 1f else 0.82f),
                highlighted = cfg.customDnsEnabled
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "عناوين خوادم DNS المخصصة",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    OutlinedTextField(
                        value = primaryV4,
                        onValueChange = { primaryV4 = it.trim() },
                        label = { Text("خادم DNS الأساسي (IPv4)") },
                        placeholder = { Text(ArabicLocale.ltr("1.1.1.1")) },
                        isError = primaryV4Error != null,
                        supportingText = primaryV4Error?.let { err -> { Text(err) } },
                        trailingIcon = if (primaryV4.isNotEmpty()) {
                            {
                                IconButton(onClick = { primaryV4 = "" }) {
                                    Icon(Icons.Filled.Close, contentDescription = "مسح", modifier = Modifier.size(16.dp))
                                }
                            }
                        } else null,
                        textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = secondaryV4,
                        onValueChange = { secondaryV4 = it.trim() },
                        label = { Text("خادم DNS الثانوي (IPv4 — اختياري)") },
                        placeholder = { Text(ArabicLocale.ltr("1.0.0.1")) },
                        isError = secondaryV4Error != null,
                        supportingText = secondaryV4Error?.let { err -> { Text(err) } },
                        trailingIcon = if (secondaryV4.isNotEmpty()) {
                            {
                                IconButton(onClick = { secondaryV4 = "" }) {
                                    Icon(Icons.Filled.Close, contentDescription = "مسح", modifier = Modifier.size(16.dp))
                                }
                            }
                        } else null,
                        textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    // تفعيل خوادم IPv6 المخصصة
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "تخصيص خوادم DNS لشبكات IPv6",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "يُطبق تلقائياً عند الاتصال بشبكة تدعم IPv6",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Switch(
                                checked = ipv6Enabled,
                                onCheckedChange = { checked ->
                                    ipv6Enabled = checked
                                    if (canSaveServers) {
                                        vm.saveDnsServers(primaryV4, secondaryV4, checked, primaryV6, secondaryV6)
                                    }
                                },
                                colors = ownNetSwitchColors()
                            )
                        }
                    }

                    if (ipv6Enabled) {
                        OutlinedTextField(
                            value = primaryV6,
                            onValueChange = { primaryV6 = it.trim() },
                            label = { Text("خادم DNS الأساسي (IPv6)") },
                            placeholder = { Text(ArabicLocale.ltr("2606:4700:4700::1111")) },
                            isError = primaryV6Error != null,
                            supportingText = primaryV6Error?.let { err -> { Text(err) } },
                            textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = secondaryV6,
                            onValueChange = { secondaryV6 = it.trim() },
                            label = { Text("خادم DNS الثانوي (IPv6 — اختياري)") },
                            placeholder = { Text(ArabicLocale.ltr("2606:4700:4700::1001")) },
                            isError = secondaryV6Error != null,
                            supportingText = secondaryV6Error?.let { err -> { Text(err) } },
                            textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    // أزرار الحفظ والاختبار
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                vm.saveDnsServers(primaryV4, secondaryV4, ipv6Enabled, primaryV6, secondaryV6)
                                if (!cfg.customDnsEnabled) {
                                    vm.setCustomDnsEnabled(true)
                                }
                                Toast.makeText(ctx, "تم حفظ وتطبيق خوادم DNS بنجاح", Toast.LENGTH_SHORT).show()
                            },
                            enabled = canSaveServers,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = OwnNetColors.BurgundyPrimary,
                                contentColor = OwnNetColors.SilverBright
                            )
                        ) {
                            Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("حفظ وتطبيق", fontWeight = FontWeight.Bold)
                        }

                        OutlinedButton(
                            onClick = { vm.testDnsLatency(primaryV4, secondaryV4) },
                            enabled = !isTestingDns && primaryV4Error == null,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            if (isTestingDns) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(Icons.Filled.NetworkPing, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.width(4.dp))
                            Text(if (isTestingDns) "جاري الفحص..." else "اختبار السرعة")
                        }
                    }

                    // عرض نتيجة اختبار سرعة استجابة DNS
                    testResult?.let { res ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = OwnNetColors.CharcoalSurfaceElevated,
                            border = BorderStroke(1.dp, OwnNetColors.CharcoalBorder)
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "نتيجة اختبار استجابة DNS",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = OwnNetColors.SilverBright
                                )
                                DnsLatencyRow("الأساسي", res.primaryServer, res.primaryLatencyMs)
                                if (res.secondaryServer.isNotEmpty()) {
                                    DnsLatencyRow("الثانوي", res.secondaryServer, res.secondaryLatencyMs)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4) بطاقة التحكم المتقدم بـ DNS (التخصيص الكامل للمستخدم)
        item {
            ClassicCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Security,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "خيارات DNS المتقدمة",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    DnsToggleRow(
                        title = "فرض توجيه جميع استعلامات DNS (المنفذ 53)",
                        description = "يعيد توجيه أي تطبيق أو لعبة تستخدم DNS مدمجاً (مثل 8.8.8.8) تلقائياً إلى الخادم الذي اخترته.",
                        checked = cfg.forceRedirectDns53,
                        enabled = cfg.customDnsEnabled,
                        onCheckedChange = vm::setForceRedirectDns53
                    )

                    DnsToggleRow(
                        title = "أولوية قصوى لحزم DNS",
                        description = "يمرر طلبات واستجابات DNS عبر المسار الفوري لتسريع فتح المواقع وتقليل تأخير الألعاب.",
                        checked = cfg.prioritizeDnsPackets,
                        enabled = true,
                        onCheckedChange = vm::setPrioritizeDnsPackets
                    )

                    DnsToggleRow(
                        title = "السماح لـ DNS النظام عبر جدار الحماية",
                        description = "يسمح لخدمة حل الأسماء في النظام بالمرور عند تفعيل جدار الحماية لضمان عمل التطبيقات المسموحة.",
                        checked = cfg.allowSystemDnsThroughFirewall,
                        enabled = true,
                        onCheckedChange = vm::setAllowSystemDnsThroughFirewall
                    )

                    DnsToggleRow(
                        title = "حجب DNS المشفر للتطبيقات (DoT - المنفذ 853)",
                        description = "يمنع التطبيقات من تجاوز خادم DNS المخصص (مفيد عند استخدام AdGuard أو DNS العائلي).",
                        checked = cfg.blockDotPort853,
                        enabled = cfg.customDnsEnabled,
                        onCheckedChange = vm::setBlockDotPort853
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

                    // مهلة انتظار رد DNS
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Timer,
                            contentDescription = null,
                            tint = OwnNetColors.SteelWifi,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "مهلة انتظار استعلام DNS",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "${ArabicLocale.ltr("${cfg.dnsTimeoutMs}")} م.ث",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = OwnNetColors.SteelWifi
                        )
                    }

                    val timeoutPresets = remember {
                        listOf(
                            3_000 to "3 ثوانٍ",
                            5_000 to "5 ثوانٍ",
                            10_000 to "10 ثوانٍ",
                            15_000 to "15 ثانية",
                            20_000 to "20 ثانية"
                        )
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(timeoutPresets, key = { it.first }) { (ms, label) ->
                            val selected = cfg.dnsTimeoutMs == ms
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    timeoutText = ms.toString()
                                    vm.setDnsTimeoutMs(ms)
                                },
                                leadingIcon = if (selected) {
                                    { Icon(Icons.Filled.Bolt, contentDescription = null, modifier = Modifier.size(14.dp)) }
                                } else null,
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    OutlinedTextField(
                        value = timeoutText,
                        onValueChange = { raw ->
                            val digits = raw.mapNotNull { ch ->
                                when (ch) {
                                    in '0'..'9' -> ch
                                    in '٠'..'٩' -> ('0' + (ch - '٠'))
                                    else -> null
                                }
                            }.joinToString("").take(5)
                            timeoutText = digits
                            digits.toIntOrNull()?.let { v ->
                                if (v in NetworkConfig.MIN_DNS_TIMEOUT_MS..NetworkConfig.MAX_DNS_TIMEOUT_MS) {
                                    vm.setDnsTimeoutMs(v)
                                }
                            }
                        },
                        label = { Text("مهلة DNS مخصصة (${NetworkConfig.MIN_DNS_TIMEOUT_MS} - ${NetworkConfig.MAX_DNS_TIMEOUT_MS})") },
                        suffix = { Text("م.ث") },
                        textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedButton(
                        onClick = {
                            vm.resetDnsDefaults()
                            Toast.makeText(ctx, "تمت استعادة إعدادات DNS الافتراضية", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("استعادة إعدادات DNS الافتراضية")
                    }
                }
            }
        }
    }
}

@Composable
private fun DnsToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f),
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.55f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
                colors = ownNetSwitchColors()
            )
        }
    }
}

@Composable
private fun DnsLatencyRow(label: String, server: String, latencyMs: Long?) {
    val badgeColor: Color
    val statusText: String
    when {
        latencyMs == null -> {
            badgeColor = OwnNetColors.CrimsonError
            statusText = "لم يستجب"
        }
        latencyMs <= 60L -> {
            badgeColor = OwnNetColors.EmeraldActive
            statusText = "${ArabicLocale.ltr("$latencyMs")} م.ث (ممتاز)"
        }
        latencyMs <= 140L -> {
            badgeColor = OwnNetColors.AmberGold
            statusText = "${ArabicLocale.ltr("$latencyMs")} م.ث (جيد)"
        }
        else -> {
            badgeColor = OwnNetColors.CrimsonError
            statusText = "${ArabicLocale.ltr("$latencyMs")} م.ث (بطيء)"
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "$label: ${ArabicLocale.ltr(server)}",
            style = MaterialTheme.typography.bodySmall,
            color = OwnNetColors.SilverMetallic
        )
        Text(
            text = statusText,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = badgeColor
        )
    }
}
