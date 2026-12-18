package com.owntek.ownnet.speed

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.graphics.drawable.IconCompat
import com.owntek.ownnet.MainActivity
import com.owntek.ownnet.data.Settings
import com.owntek.ownnet.data.SettingsRepository
import com.owntek.ownnet.data.SpeedMode
import com.owntek.ownnet.data.SpeedSource
import com.owntek.ownnet.data.SpeedUnit
import com.owntek.ownnet.tile.TileUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Collections
import java.util.Locale
import kotlin.math.roundToLong

/**
 * خدمة مقدمة مستقلة تماماً عن الـ VPN تعرض سرعة الإنترنت مباشرة في شريط الحالة
 * مع دعم تخصيص مصادر الشبكة وفصل سرعة الرفع والتحميل في الأيقونة.
 */
class SpeedNotificationService : Service() {

    companion object {
        const val ACTION_START = "com.owntek.ownnet.speed.START"
        const val ACTION_STOP = "com.owntek.ownnet.speed.STOP"
        const val CHANNEL_ID = "speed_channel"
        const val NOTIF_ID = 2001

        private val _isRunning = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunning
        var isRunning: Boolean
            get() = _isRunning.value
            private set(value) { _isRunning.value = value }

        private val _isNotificationVisible = MutableStateFlow(false)
        val isNotificationVisibleFlow: StateFlow<Boolean> = _isNotificationVisible

        private val _isInternetConnected = MutableStateFlow(false)
        val isInternetConnectedFlow: StateFlow<Boolean> = _isInternetConnected

        private val _downSpeed = MutableStateFlow(0L)
        val downSpeed: StateFlow<Long> = _downSpeed

        private val _upSpeed = MutableStateFlow(0L)
        val upSpeed: StateFlow<Long> = _upSpeed

        private val _sessionDownBytes = MutableStateFlow(0L)
        val sessionDownBytes: StateFlow<Long> = _sessionDownBytes

        private val _sessionUpBytes = MutableStateFlow(0L)
        val sessionUpBytes: StateFlow<Long> = _sessionUpBytes
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var settingsRepo: SettingsRepository
    @Volatile private var settings = Settings()
    private val _settingsState = MutableStateFlow(Settings())
    private val _startingFromAction = MutableStateFlow(false)
    @Volatile private var lastSources: Set<SpeedSource> = settings.speedSources
    private var lastRx = 0L
    private var lastTx = 0L
    private var lastTime = System.currentTimeMillis()
    @Volatile private var channelCreated = false
    @Volatile private var isInForeground = false
    @Volatile private var isNotifPosted = false
    private val notifLock = Any()
    private val activeInternetNetworks = Collections.synchronizedSet(mutableSetOf<Network>())
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var settingsJob: Job? = null
    private var initJob: Job? = null
    private var monitorJob: Job? = null
    private var stopJob: Job? = null
    private val drawLock = Any()
    private val cachedArrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val cachedRowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }
    private val cachedValuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val cachedUnitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    }
    private val cachedRect1 = Rect()
    private val cachedRect2 = Rect()
    private val cachedPath = Path()

    override fun onCreate() {
        super.onCreate()
        settingsRepo = SettingsRepository(this)
        isRunning = true
        TileUpdater.requestSpeedTileUpdate(this)
        registerNetworkMonitor()

        // نبدأ خدمة المقدمة فوراً بدون أي I/O على الخيط الرئيسي ثم نحمّل الإعدادات ونضبط العرض حسب حالة الاتصال
        synchronized(notifLock) {
            startForegroundCompat(buildNotification(0L, 0L))
            isInForeground = true
            isNotifPosted = true
        }
        initJob = scope.launch {
            val loaded = runCatching { settingsRepo.settings.first() }.getOrDefault(Settings())
            val initial = if (_startingFromAction.value) loaded.copy(showSpeedNotification = true) else loaded
            settings = initial
            _settingsState.value = initial
            if (!initial.showSpeedNotification && !_startingFromAction.value) {
                hideNotification()
                stopSelf()
                return@launch
            }
            startSettingsObserver()
            startVisibilityMonitor()
        }
    }

    private fun registerNetworkMonitor() {
        if (networkCallback != null) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        _isInternetConnected.value = NetworkSpeedReader.isConnectedToInternet(this)
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
                if (caps != null && NetworkSpeedReader.isInternetNetworkCapabilities(caps)) {
                    activeInternetNetworks.add(network)
                }
                refreshConnectivityState(fromLost = false)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val isNet = NetworkSpeedReader.isInternetNetworkCapabilities(networkCapabilities)
                if (isNet) {
                    activeInternetNetworks.add(network)
                } else {
                    activeInternetNetworks.remove(network)
                }
                refreshConnectivityState(fromLost = !isNet)
            }

            override fun onLost(network: Network) {
                activeInternetNetworks.remove(network)
                refreshConnectivityState(fromLost = true)
            }

            override fun onUnavailable() {
                activeInternetNetworks.clear()
                refreshConnectivityState(fromLost = true)
            }
        }
        runCatching {
            cm.registerNetworkCallback(request, cb)
            networkCallback = cb
        }
    }

    private fun unregisterNetworkMonitor() {
        val cb = networkCallback ?: return
        networkCallback = null
        activeInternetNetworks.clear()
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.unregisterNetworkCallback(cb)
        }
    }

    private fun refreshConnectivityState(fromLost: Boolean) {
        val connected = if (fromLost) {
            activeInternetNetworks.isNotEmpty()
        } else {
            activeInternetNetworks.isNotEmpty() || NetworkSpeedReader.isConnectedToInternet(this)
        }
        _isInternetConnected.value = connected
    }

    private fun shouldShowNotification(): Boolean {
        val enabled = settings.showSpeedNotification || _startingFromAction.value
        if (!enabled) return false
        return !settings.showSpeedOnlyWhenConnected || _isInternetConnected.value
    }

    private fun showOrUpdateNotification(down: Long, up: Long) = synchronized(notifLock) {
        if (!isRunning) return@synchronized
        val notif = buildNotification(down, up)
        if (!isInForeground) {
            val promoted = runCatching {
                startForegroundCompat(notif)
                true
            }.getOrDefault(false)
            if (promoted) {
                isInForeground = true
                isNotifPosted = true
                _isNotificationVisible.value = true
                return@synchronized
            }
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { nm.notify(NOTIF_ID, notif) }
        isNotifPosted = true
        _isNotificationVisible.value = true
    }

    private fun hideNotification() = synchronized(notifLock) {
        if (isInForeground) {
            runCatching {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
            isInForeground = false
        }
        if (isNotifPosted || _isNotificationVisible.value) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            runCatching { nm.cancel(NOTIF_ID) }
            isNotifPosted = false
        }
        _isNotificationVisible.value = false
        _downSpeed.value = 0L
        _upSpeed.value = 0L
    }

    private fun resetBaseline(sources: Set<SpeedSource>) {
        lastSources = sources
        val (rx, tx) = NetworkSpeedReader.readBytes(this, sources)
        lastRx = rx
        lastTx = tx
        lastTime = System.currentTimeMillis()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun startSettingsObserver() {
        if (settingsJob?.isActive == true) return
        settingsJob = scope.launch {
            settingsRepo.settings.collectLatest { s ->
                val prev = settings
                val effective = if (_startingFromAction.value) {
                    s.copy(showSpeedNotification = true)
                } else {
                    s
                }
                settings = effective
                _settingsState.value = effective
                if (!effective.showSpeedNotification && !_startingFromAction.value) {
                    hideNotification()
                    stopSelf()
                    return@collectLatest
                }
                if (effective.speedSources != prev.speedSources) {
                    resetBaseline(effective.speedSources)
                }
                if (_isNotificationVisible.value &&
                    (effective.unit != prev.unit ||
                        effective.mode != prev.mode ||
                        effective.splitStatusBarSpeed != prev.splitStatusBarSpeed)
                ) {
                    showOrUpdateNotification(_downSpeed.value, _upSpeed.value)
                }
            }
        }
    }

    private fun startVisibilityMonitor() {
        if (monitorJob?.isActive == true) return
        monitorJob = scope.launch {
            combine(_settingsState, _isInternetConnected, _startingFromAction) { s, connected, starting ->
                val enabled = s.showSpeedNotification || starting
                enabled && (!s.showSpeedOnlyWhenConnected || connected)
            }
                .distinctUntilChanged()
                .collectLatest { shouldShow ->
                    if (!isRunning) return@collectLatest
                    if (!shouldShow) {
                        hideNotification()
                        return@collectLatest
                    }
                    resetBaseline(settings.speedSources)
                    showOrUpdateNotification(0L, 0L)
                    loop()
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                initJob?.cancel()
                monitorJob?.cancel()
                isRunning = false
                hideNotification()
                TileUpdater.requestSpeedTileUpdate(this)
                stopJob?.cancel()
                stopJob = scope.launch {
                    runCatching { settingsRepo.setShowSpeed(false) }
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_START -> {
                stopJob?.cancel()
                _startingFromAction.value = true
                val updated = settings.copy(showSpeedNotification = true)
                settings = updated
                _settingsState.value = updated
                if (!isRunning) {
                    isRunning = true
                    registerNetworkMonitor()
                    TileUpdater.requestSpeedTileUpdate(this)
                }
                synchronized(notifLock) {
                    if (!isInForeground) {
                        runCatching {
                            startForegroundCompat(buildNotification(_downSpeed.value, _upSpeed.value))
                            isInForeground = true
                            isNotifPosted = true
                        }
                    }
                }
                // إذا كان المراقب قد بدأ بالفعل ولم يكن الجهاز متصلاً نخفي الإشعار فوراً بعد استيفاء startForeground
                if (monitorJob?.isActive == true && !shouldShowNotification()) {
                    hideNotification()
                } else if (initJob?.isActive != true && monitorJob?.isActive != true) {
                    startSettingsObserver()
                    startVisibilityMonitor()
                }
                scope.launch {
                    runCatching { settingsRepo.setShowSpeed(true) }
                    _startingFromAction.value = false
                }
            }
        }
        return START_STICKY
    }

    private suspend fun loop() {
        while (currentCoroutineContext().isActive && isRunning) {
            val interval = settings.updateIntervalMs.toLong().coerceAtLeast(250L)
            delay(interval)

            if (!shouldShowNotification()) {
                hideNotification()
                return
            }

            val currentSources = settings.speedSources
            if (currentSources != lastSources) {
                resetBaseline(currentSources)
                _downSpeed.value = 0L
                _upSpeed.value = 0L
                showOrUpdateNotification(0L, 0L)
                continue
            }

            val now = System.currentTimeMillis()
            val (totalRx, totalTx) = NetworkSpeedReader.readBytes(this, currentSources)
            val dt = ((now - lastTime).coerceAtLeast(1L)) / 1000.0

            val rxDelta = (totalRx - lastRx).coerceAtLeast(0L)
            val txDelta = (totalTx - lastTx).coerceAtLeast(0L)
            val downBytesPerSec = (rxDelta / dt).roundToLong().coerceAtLeast(0L)
            val upBytesPerSec = (txDelta / dt).roundToLong().coerceAtLeast(0L)

            lastRx = totalRx
            lastTx = totalTx
            lastTime = now

            _downSpeed.value = downBytesPerSec
            _upSpeed.value = upBytesPerSec
            _sessionDownBytes.value += rxDelta
            _sessionUpBytes.value += txDelta

            if (!settings.showSpeedNotification && !_startingFromAction.value) {
                hideNotification()
                stopSelf()
                return
            }
            if (!shouldShowNotification()) {
                hideNotification()
                return
            }
            showOrUpdateNotification(downBytesPerSec, upBytesPerSec)
        }
    }

    private fun fmt(bytesPerSec: Long): String {
        val kb = bytesPerSec / 1024.0
        return when (settings.unit) {
            SpeedUnit.KB -> String.format(Locale.US, "%.0f KB/s", kb)
            SpeedUnit.MB -> String.format(Locale.US, "%.2f MB/s", kb / 1024.0)
            SpeedUnit.AUTO -> when {
                kb >= 1024.0 -> String.format(Locale.US, "%.1f MB/s", kb / 1024.0)
                kb >= 1.0 -> String.format(Locale.US, "%.0f KB/s", kb)
                bytesPerSec > 0 -> "$bytesPerSec B/s"
                else -> "0 KB/s"
            }
        }
    }

    private fun formatIconParts(bytesPerSec: Long): Pair<String, String> {
        val kb = bytesPerSec / 1024.0
        val mb = kb / 1024.0
        return when (settings.unit) {
            SpeedUnit.KB -> {
                val num = when {
                    kb >= 10.0 -> String.format(Locale.US, "%.0f", kb)
                    kb >= 0.1 -> String.format(Locale.US, "%.1f", kb)
                    else -> "0"
                }
                num to "KB/s"
            }
            SpeedUnit.MB -> {
                val num = when {
                    mb >= 10.0 -> String.format(Locale.US, "%.1f", mb)
                    mb >= 0.01 -> String.format(Locale.US, "%.2f", mb)
                    else -> "0"
                }
                num to "MB/s"
            }
            SpeedUnit.AUTO -> when {
                mb >= 100.0 -> String.format(Locale.US, "%.0f", mb) to "MB/s"
                mb >= 1.0 -> String.format(Locale.US, "%.1f", mb) to "MB/s"
                kb >= 10.0 -> String.format(Locale.US, "%.0f", kb) to "KB/s"
                kb >= 1.0 -> String.format(Locale.US, "%.1f", kb) to "KB/s"
                bytesPerSec > 0 -> bytesPerSec.toString() to "B/s"
                else -> "0" to "KB/s"
            }
        }
    }

    private fun formatCompactSplit(bytesPerSec: Long): String {
        val kb = bytesPerSec / 1024.0
        val mb = kb / 1024.0
        return when (settings.unit) {
            SpeedUnit.KB -> when {
                kb >= 10.0 -> String.format(Locale.US, "%.0fK", kb)
                kb >= 0.1 -> String.format(Locale.US, "%.1fK", kb)
                else -> "0K"
            }
            SpeedUnit.MB -> when {
                mb >= 10.0 -> String.format(Locale.US, "%.0fM", mb)
                mb >= 1.0 -> String.format(Locale.US, "%.1fM", mb)
                mb >= 0.01 -> String.format(Locale.US, "%.2fM", mb)
                else -> "0M"
            }
            SpeedUnit.AUTO -> when {
                mb >= 100.0 -> String.format(Locale.US, "%.0fM", mb)
                mb >= 1.0 -> String.format(Locale.US, "%.1fM", mb)
                kb >= 1.0 -> String.format(Locale.US, "%.0fK", kb)
                bytesPerSec > 0 -> "${bytesPerSec}B"
                else -> "0K"
            }
        }
    }

    private fun sourcesSummary(sources: Set<SpeedSource>): String = when {
        sources.isEmpty() -> "لا توجد مصادر محددة"
        sources.size == SpeedSource.entries.size -> "المصادر: الكل"
        else -> "المصادر: " + sources.joinToString("، ") { sourceArabicName(it) }
    }

    private fun sourceArabicName(source: SpeedSource): String = when (source) {
        SpeedSource.WIFI -> "واي فاي"
        SpeedSource.MOBILE -> "بيانات الجوال"
        SpeedSource.HOTSPOT -> "نقطة الاتصال"
        SpeedSource.BLUETOOTH -> "البلوتوث"
    }

    private fun buildNotification(down: Long, up: Long): Notification {
        if (!channelCreated && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "سرعة الإنترنت",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(channel)
            channelCreated = true
        }

        val showDown = settings.mode != SpeedMode.UPLOAD
        val showUp = settings.mode != SpeedMode.DOWNLOAD
        val title = buildList {
            if (showDown) add("↓ ${fmt(down)}")
            if (showUp) add("↑ ${fmt(up)}")
        }.joinToString("   ")

        val openAppIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_LOW)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val iconBmp = createSpeedStatusBitmap(down, up)
            builder.setSmallIcon(IconCompat.createWithBitmap(iconBmp))
        } else {
            builder.setSmallIcon(android.R.drawable.stat_sys_download)
        }

        return builder.build()
    }

    /**
     * يرسم أيقونة شريط الحالة:
     * - عند اختيار تنزيل فقط: الرقم بالأعلى وسهم ↓ مع الوحدة بالأسفل.
     * - عند اختيار رفع فقط: الرقم بالأعلى وسهم ↑ مع الوحدة بالأسفل.
     * - عند اختيار الاثنان بدون فصل: الإجمالي (تنزيل+رفع) بدون سهم.
     * - عند اختيار الاثنان مع تفعيل الفصل: سطر علوي للتنزيل (↓) وسطر سفلي للرفع (↑).
     */
    private fun createSpeedStatusBitmap(down: Long, up: Long): Bitmap = synchronized(drawLock) {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val arrowPaint = cachedArrowPaint

        // وضع الفصل: يعرض التنزيل بالأعلى والرفع بالأسفل في نفس الأيقونة
        if (settings.mode == SpeedMode.BOTH && settings.splitStatusBarSpeed) {
            val downText = formatCompactSplit(down)
            val upText = formatCompactSplit(up)
            val rowPaint = cachedRowPaint

            // السطر العلوي: سهم تنزيل ↓ + قيمة التنزيل (متوسط عمودياً بدقة)
            val topCenterY = 26f
            drawVerticalArrow(canvas, cx = 11f, cy = topCenterY, height = 26f, down = true, paint = arrowPaint)
            rowPaint.textSize = 36f
            while (rowPaint.measureText(downText) > size - 24f && rowPaint.textSize > 20f) {
                rowPaint.textSize -= 2f
            }
            val downBounds = cachedRect1
            rowPaint.getTextBounds(downText, 0, downText.length, downBounds)
            val downBaseline = topCenterY - downBounds.exactCenterY()
            canvas.drawText(downText, 22f, downBaseline, rowPaint)

            // السطر السفلي: سهم رفع ↑ + قيمة الرفع (متوسط عمودياً بدقة)
            val bottomCenterY = 70f
            drawVerticalArrow(canvas, cx = 11f, cy = bottomCenterY, height = 26f, down = false, paint = arrowPaint)
            rowPaint.textSize = 36f
            while (rowPaint.measureText(upText) > size - 24f && rowPaint.textSize > 20f) {
                rowPaint.textSize -= 2f
            }
            val upBounds = cachedRect2
            rowPaint.getTextBounds(upText, 0, upText.length, upBounds)
            val upBaseline = bottomCenterY - upBounds.exactCenterY()
            canvas.drawText(upText, 22f, upBaseline, rowPaint)

            return bmp
        }

        // الوضع الأحادي (تنزيل فقط بسهم ↓، رفع فقط بسهم ↑، أو الاثنان معاً بدون سهم)
        val iconSpeed = when (settings.mode) {
            SpeedMode.DOWNLOAD -> down
            SpeedMode.UPLOAD -> up
            SpeedMode.BOTH -> down + up
        }
        val (valueText, unitText) = formatIconParts(iconSpeed)
        val digitCount = valueText.count { it.isDigit() }
        val baseValueSize = when {
            digitCount >= 4 -> 44f
            digitCount >= 3 -> 52f
            else -> 65f
        }

        val valuePaint = cachedValuePaint.apply { textSize = baseValueSize }
        while (valuePaint.measureText(valueText) > size - 4f && valuePaint.textSize > 24f) {
            valuePaint.textSize -= 2f
        }

        val unitPaint = cachedUnitPaint.apply { textSize = 30f }

        val arrowWidth = 16f
        val arrowGap = 4f
        if (settings.mode == SpeedMode.BOTH) {
            unitPaint.textAlign = Paint.Align.CENTER
            while (unitPaint.measureText(unitText) > size - 4f && unitPaint.textSize > 16f) {
                unitPaint.textSize -= 2f
            }
        } else {
            unitPaint.textAlign = Paint.Align.LEFT
            while (unitPaint.measureText(unitText) + arrowWidth + arrowGap > size - 4f && unitPaint.textSize > 16f) {
                unitPaint.textSize -= 2f
            }
        }

        // حساب التوسيط العمودي الدقيق للرقم والوحدة معاً داخل مربع 96×96
        val valueBounds = cachedRect1
        valuePaint.getTextBounds(valueText, 0, valueText.length, valueBounds)
        val unitBounds = cachedRect2
        unitPaint.getTextBounds(unitText, 0, unitText.length, unitBounds)

        val valueHeight = valueBounds.height().toFloat().coerceAtLeast(1f)
        val unitHeight = unitBounds.height().toFloat().coerceAtLeast(1f)
        val lineGap = 8f
        val totalBlockHeight = valueHeight + lineGap + unitHeight
        val blockTop = ((size - totalBlockHeight) / 2f).coerceAtLeast(2f)

        val centerX = size / 2f
        val valueBaseline = blockTop - valueBounds.top
        canvas.drawText(valueText, centerX, valueBaseline, valuePaint)

        val unitTop = blockTop + valueHeight + lineGap
        val unitBaseline = unitTop - unitBounds.top

        if (settings.mode == SpeedMode.BOTH) {
            canvas.drawText(unitText, centerX, unitBaseline, unitPaint)
        } else {
            val textWidth = unitPaint.measureText(unitText)
            val totalWidth = arrowWidth + arrowGap + textWidth
            val startX = (size - totalWidth) / 2f
            val arrowCx = startX + arrowWidth / 2f
            val arrowCy = unitTop + unitHeight / 2f

            drawVerticalArrow(
                canvas = canvas,
                cx = arrowCx,
                cy = arrowCy,
                height = unitHeight.coerceIn(18f, 24f),
                down = settings.mode == SpeedMode.DOWNLOAD,
                paint = arrowPaint
            )
            canvas.drawText(unitText, startX + arrowWidth + arrowGap, unitBaseline, unitPaint)
        }

        bmp
    }

    private fun drawVerticalArrow(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        height: Float,
        down: Boolean,
        paint: Paint
    ) {
        val halfH = height / 2f
        val halfW = height * 0.36f
        val stemHalfW = height * 0.13f
        val path = cachedPath
        path.reset()
        if (down) {
            val tipY = cy + halfH
            val headBaseY = cy + halfH * 0.05f
            val topY = cy - halfH
            path.moveTo(cx - stemHalfW, topY)
            path.lineTo(cx + stemHalfW, topY)
            path.lineTo(cx + stemHalfW, headBaseY)
            path.lineTo(cx + halfW, headBaseY)
            path.lineTo(cx, tipY)
            path.lineTo(cx - halfW, headBaseY)
            path.lineTo(cx - stemHalfW, headBaseY)
            path.close()
        } else {
            val tipY = cy - halfH
            val headBaseY = cy - halfH * 0.05f
            val bottomY = cy + halfH
            path.moveTo(cx - stemHalfW, bottomY)
            path.lineTo(cx + stemHalfW, bottomY)
            path.lineTo(cx + stemHalfW, headBaseY)
            path.lineTo(cx + halfW, headBaseY)
            path.lineTo(cx, tipY)
            path.lineTo(cx - halfW, headBaseY)
            path.lineTo(cx - stemHalfW, headBaseY)
            path.close()
        }
        canvas.drawPath(path, paint)
    }

    override fun onDestroy() {
        unregisterNetworkMonitor()
        isRunning = false
        hideNotification()
        TileUpdater.requestSpeedTileUpdate(this)
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
