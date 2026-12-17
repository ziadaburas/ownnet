package com.owntek.ownnet.ui

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.owntek.ownnet.data.NetworkConfig
import com.owntek.ownnet.ui.theme.BurgundyHeroCard
import com.owntek.ownnet.ui.theme.ClassicCard
import com.owntek.ownnet.ui.theme.ClassicIconBadge
import com.owntek.ownnet.ui.theme.OwnNetColors
import com.owntek.ownnet.ui.theme.ownNetSwitchColors
import com.owntek.ownnet.util.ArabicLocale
import kotlin.math.roundToInt

// ============ شاشة التحكم بحجم MTU ============

@Composable
fun MtuSettingsScreen(vm: NetworkConfigViewModel = viewModel()) {
    val ctx = LocalContext.current
    val cfg by vm.config.collectAsState()
    val vpnRunning by vm.vpnRunning.collectAsState()

    var inputText by remember(cfg.customMtuValue) { mutableStateOf(cfg.customMtuValue.toString()) }
    var sliderValue by remember(cfg.customMtuValue) { mutableFloatStateOf(cfg.customMtuValue.toFloat()) }

    val parsedInput = inputText.toIntOrNull()
    val inputError = when {
        inputText.isBlank() -> "أدخل قيمة بين ${NetworkConfig.MIN_MTU} و ${NetworkConfig.MAX_MTU}"
        parsedInput == null -> "قيمة غير صالحة"
        parsedInput < NetworkConfig.MIN_MTU -> "الحد الأدنى المسموح هو ${NetworkConfig.MIN_MTU} بايت"
        parsedInput > NetworkConfig.MAX_MTU -> "الحد الأقصى القياسي هو ${NetworkConfig.MAX_MTU} بايت"
        else -> null
    }
    val effectiveMtu = cfg.effectiveMtu
    val approxMssV4 = (effectiveMtu - 40).coerceAtLeast(536)

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1) البطاقة العلوية: زر التشغيل / الإيقاف الرئيسي لحجم MTU المخصص
        item {
            BurgundyHeroCard(
                modifier = Modifier.fillMaxWidth(),
                active = cfg.customMtuEnabled
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ClassicIconBadge(
                            icon = Icons.Filled.SettingsEthernet,
                            active = cfg.customMtuEnabled,
                            size = 42.dp
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = if (cfg.customMtuEnabled) "حجم MTU المخصص مفعّل" else "حجم MTU الافتراضي",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = OwnNetColors.SilverBright
                            )
                            Text(
                                text = if (cfg.customMtuEnabled) {
                                    "النفق يستخدم القيمة المخصصة: ${ArabicLocale.ltr("$effectiveMtu")} بايت"
                                } else {
                                    "النفق يستخدم القيمة الافتراضية القياسية (${ArabicLocale.ltr("${NetworkConfig.DEFAULT_MTU}")} بايت)"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = OwnNetColors.SilverMetallic,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Switch(
                            checked = cfg.customMtuEnabled,
                            onCheckedChange = { enabled ->
                                vm.setCustomMtuEnabled(enabled)
                                val msg = if (enabled) {
                                    "تم تفعيل حجم MTU المخصص ($effectiveMtu بايت)"
                                } else {
                                    "تم التبديل إلى حجم MTU الافتراضي (${NetworkConfig.DEFAULT_MTU} بايت)"
                                }
                                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                            },
                            colors = ownNetSwitchColors()
                        )
                    }

                    // شريط عرض القيمة الفعالة حالياً وMSS
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MtuStatBox(
                            modifier = Modifier.weight(1f),
                            label = "MTU الفعلي",
                            value = "${ArabicLocale.ltr("$effectiveMtu")} بايت",
                            accent = if (cfg.customMtuEnabled) OwnNetColors.BurgundyBright else OwnNetColors.SilverMetallic
                        )
                        MtuStatBox(
                            modifier = Modifier.weight(1f),
                            label = "حمولة TCP التقريبية",
                            value = "${ArabicLocale.ltr("$approxMssV4")} بايت",
                            accent = OwnNetColors.SteelWifi
                        )
                    }

                    if (cfg.customMtuEnabled && !vpnRunning) {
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
                                    text = "خدمة VPN متوقفة — شغّلها لتطبيق حجم MTU المخصص",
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

        // 2) بطاقة التحكم اليدوي والمنزلق والقيم الجاهزة
        item {
            ClassicCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (cfg.customMtuEnabled) 1f else 0.78f),
                highlighted = cfg.customMtuEnabled
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "تخصيص قيمة MTU",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = ArabicLocale.ltr("${sliderValue.roundToInt()} B"),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.ExtraBold,
                            color = OwnNetColors.BurgundyBright
                        )
                    }

                    // حقل إدخال القيمة المباشر + زر التطبيق
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        OutlinedTextField(
                            value = inputText,
                            onValueChange = { raw ->
                                val digits = raw.mapNotNull { ch ->
                                    when (ch) {
                                        in '0'..'9' -> ch
                                        in '٠'..'٩' -> ('0' + (ch - '٠'))
                                        else -> null
                                    }
                                }.joinToString("").take(4)
                                inputText = digits
                                digits.toIntOrNull()?.let { v ->
                                    if (v in NetworkConfig.MIN_MTU..NetworkConfig.MAX_MTU) {
                                        sliderValue = v.toFloat()
                                    }
                                }
                            },
                            label = { Text("قيمة MTU (بايت)") },
                            placeholder = { Text("1500") },
                            isError = inputError != null,
                            supportingText = {
                                Text(inputError ?: "النطاق المسموح: ${NetworkConfig.MIN_MTU} إلى ${NetworkConfig.MAX_MTU} بايت")
                            },
                            textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        )

                        Button(
                            onClick = {
                                val v = parsedInput ?: return@Button
                                vm.applyMtuPreset(v)
                                Toast.makeText(ctx, "تم حفظ وتطبيق MTU: $v بايت", Toast.LENGTH_SHORT).show()
                            },
                            enabled = inputError == null,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .padding(top = 6.dp)
                                .height(50.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = OwnNetColors.BurgundyPrimary,
                                contentColor = OwnNetColors.SilverBright
                            )
                        ) {
                            Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("تطبيق", fontWeight = FontWeight.Bold)
                        }
                    }

                    // شريط التمرير الدقيق (LTR رقمي لتسهيل السحب الطبيعي من الأقل للأعلى)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Slider(
                                value = sliderValue,
                                onValueChange = { v ->
                                    sliderValue = v
                                    inputText = v.roundToInt().toString()
                                },
                                onValueChangeFinished = {
                                    vm.setCustomMtuValue(sliderValue.roundToInt())
                                },
                                valueRange = NetworkConfig.MIN_MTU.toFloat()..NetworkConfig.MAX_MTU.toFloat(),
                                colors = SliderDefaults.colors(
                                    thumbColor = OwnNetColors.SilverBright,
                                    activeTrackColor = OwnNetColors.BurgundyAccent,
                                    inactiveTrackColor = OwnNetColors.CharcoalSurfaceVariant
                                )
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "الأقصى: ${NetworkConfig.MAX_MTU}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "الأدنى: ${NetworkConfig.MIN_MTU}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // تنبيه ذكي عند اختيار قيمة أقل من 1280
                    if ((parsedInput ?: cfg.customMtuValue) < NetworkConfig.IPV6_MIN_MTU) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = OwnNetColors.AmberGold.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, OwnNetColors.AmberGold.copy(alpha = 0.35f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Warning,
                                    contentDescription = null,
                                    tint = OwnNetColors.AmberGold,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "تنبيه: القيم الأقل من 1280 تعمل على IPv4 فقط لأن معيار IPv6 يتطلب 1280 بايت كحد أدنى.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = OwnNetColors.AmberGold
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

                    // قيم جاهزة سريعة
                    Text(
                        text = "قيم مقترحة سريعة",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    val presets = remember {
                        listOf(
                            1500 to "1500 (قياسي)",
                            1492 to "1492 (PPPoE)",
                            1420 to "1420 (جوال 4G/5G)",
                            1400 to "1400 (ألعاب مستقر)",
                            1360 to "1360 (شبكات مقيدة)",
                            1280 to "1280 (الحد الأدنى IPv6)"
                        )
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(presets, key = { it.first }) { (valMtu, label) ->
                            val selected = cfg.customMtuEnabled && cfg.customMtuValue == valMtu
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    sliderValue = valMtu.toFloat()
                                    inputText = valMtu.toString()
                                    vm.applyMtuPreset(valMtu)
                                    Toast.makeText(ctx, "تم تطبيق MTU: $valMtu بايت", Toast.LENGTH_SHORT).show()
                                },
                                leadingIcon = if (selected) {
                                    { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(15.dp)) }
                                } else null,
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            sliderValue = NetworkConfig.DEFAULT_MTU.toFloat()
                            inputText = NetworkConfig.DEFAULT_MTU.toString()
                            vm.resetMtuDefault()
                            Toast.makeText(ctx, "تمت استعادة حجم MTU الافتراضي (1500)", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("استعادة الافتراضي (1500 بايت)")
                    }
                }
            }
        }

        // 3) بطاقة إرشادية حول MTU
        item {
            ClassicCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = null,
                            tint = OwnNetColors.SteelWifi,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "ما هو حجم MTU ومتى تعدّله؟",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "يمثّل MTU أقصى حجم للحزمة الواحدة التي تمر عبر الشبكة دون تجزئة. القيمة الافتراضية (1500) مناسبة لمعظم شبكات الواي فاي، بينما تخفيضها إلى 1420 أو 1400 قد يحل مشاكل التقطيع أو فشل تحميل بعض الصفحات والألعاب على شبكات الجوال وشبكات PPPoE.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun MtuStatBox(
    modifier: Modifier = Modifier,
    label: String,
    value: String,
    accent: androidx.compose.ui.graphics.Color
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = accent.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.28f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = OwnNetColors.SilverMuted
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.ExtraBold,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
