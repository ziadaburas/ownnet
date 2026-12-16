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
import android.graphics.Typeface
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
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

        private val _downSpeed = MutableStateFlow(0L)
        val downSpeed: StateFlow<Long> = _downSpeed

        private val _upSpeed = MutableStateFlow(0L)
        val upSpeed: StateFlow<Long> = _upSpeed

        private val _sessionDownBytes = MutableStateFlow(0L)
        val sessionDownBytes: StateFlow<Long> = _sessionDownBytes

        private val _sessionUpBytes = MutableStateFlow(0L)
        val sessionUpBytes: StateFlow<Long> = _sessionUpBytes
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var settingsRepo: SettingsRepository
    private var settings = Settings()
    private var lastSources: Set<SpeedSource> = settings.speedSources
    private var lastRx = 0L
    private var lastTx = 0L
    private var lastTime = System.currentTimeMillis()
    private var channelCreated = false
    private var observingSettings = false
    private var loopJob: Job? = null
    private var stopJob: Job? = null
    @Volatile private var startingFromAction = false

    override fun onCreate() {
        super.onCreate()
        settingsRepo = SettingsRepository(this)
        isRunning = true
        TileUpdater.requestSpeedTileUpdate(this)

        resetBaseline(settings.speedSources)
        startForegroundCompat(buildNotification(0L, 0L))
        loopJob = scope.launch { loop() }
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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                loopJob?.cancel()
                isRunning = false
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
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
                startingFromAction = true
                settings = settings.copy(showSpeedNotification = true)
                if (!isRunning) {
                    isRunning = true
                    resetBaseline(settings.speedSources)
                    startForegroundCompat(buildNotification(0L, 0L))
                    TileUpdater.requestSpeedTileUpdate(this)
                }
                if (loopJob?.isActive != true) {
                    loopJob = scope.launch { loop() }
                }
                scope.launch {
                    runCatching { settingsRepo.setShowSpeed(true) }
                    startingFromAction = false
                }
            }
        }
        if (!observingSettings) {
            observingSettings = true
            scope.launch {
                settingsRepo.settings.collectLatest { s ->
                    val prevSources = settings.speedSources
                    if (startingFromAction) {
                        settings = s.copy(showSpeedNotification = true)
                    } else {
                        settings = s
                        if (!s.showSpeedNotification) {
                            stopSelf()
                            return@collectLatest
                        }
                    }
                    if (s.speedSources != prevSources) {
                        resetBaseline(s.speedSources)
                    }
                }
            }
        }
        return START_STICKY
    }

    private suspend fun loop() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        while (isRunning) {
            val interval = settings.updateIntervalMs.toLong().coerceAtLeast(250L)
            delay(interval)

            val currentSources = settings.speedSources
            if (currentSources != lastSources) {
                resetBaseline(currentSources)
                _downSpeed.value = 0L
                _upSpeed.value = 0L
                if (settings.showSpeedNotification || startingFromAction) {
                    nm.notify(NOTIF_ID, buildNotification(0L, 0L))
                }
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

            if (!settings.showSpeedNotification && !startingFromAction) {
                stopSelf()
                return
            }
            nm.notify(NOTIF_ID, buildNotification(downBytesPerSec, upBytesPerSec))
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
            .setContentText(sourcesSummary(settings.speedSources))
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
    private fun createSpeedStatusBitmap(down: Long, up: Long): Bitmap {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }

        // وضع الفصل: يعرض التنزيل بالأعلى والرفع بالأسفل في نفس الأيقونة
        if (settings.mode == SpeedMode.BOTH && settings.splitStatusBarSpeed) {
            val downText = formatCompactSplit(down)
            val upText = formatCompactSplit(up)
            val rowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.LEFT
            }

            // السطر العلوي: سهم تنزيل ↓ + قيمة التنزيل
            drawVerticalArrow(canvas, cx = 11f, cy = 24f, height = 28f, down = true, paint = arrowPaint)
            rowPaint.textSize = 36f
            while (rowPaint.measureText(downText) > size - 24f && rowPaint.textSize > 20f) {
                rowPaint.textSize -= 2f
            }
            val downBaseline = 24f - (rowPaint.descent() + rowPaint.ascent()) / 2f
            canvas.drawText(downText, 22f, downBaseline, rowPaint)

            // السطر السفلي: سهم رفع ↑ + قيمة الرفع
            drawVerticalArrow(canvas, cx = 11f, cy = 72f, height = 28f, down = false, paint = arrowPaint)
            rowPaint.textSize = 36f
            while (rowPaint.measureText(upText) > size - 24f && rowPaint.textSize > 20f) {
                rowPaint.textSize -= 2f
            }
            val upBaseline = 72f - (rowPaint.descent() + rowPaint.ascent()) / 2f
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

        val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = 58f
        }
        while (valuePaint.measureText(valueText) > size - 4f && valuePaint.textSize > 24f) {
            valuePaint.textSize -= 2f
        }

        val centerX = size / 2f
        val valueY = 54f
        canvas.drawText(valueText, centerX, valueY, valuePaint)

        val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = 30f
        }

        if (settings.mode == SpeedMode.BOTH) {
            // الاثنان معاً بدون سهم
            unitPaint.textAlign = Paint.Align.CENTER
            while (unitPaint.measureText(unitText) > size - 4f && unitPaint.textSize > 16f) {
                unitPaint.textSize -= 2f
            }
            canvas.drawText(unitText, centerX, 88f, unitPaint)
        } else {
            // تنزيل فقط أو رفع فقط: نرسم سهماً واضحاً بجانب الوحدة للتمييز
            val arrowWidth = 18f
            val gap = 4f
            while (unitPaint.measureText(unitText) + arrowWidth + gap > size - 4f && unitPaint.textSize > 16f) {
                unitPaint.textSize -= 2f
            }
            val textWidth = unitPaint.measureText(unitText)
            val totalWidth = arrowWidth + gap + textWidth
            val startX = (size - totalWidth) / 2f
            val arrowCx = startX + arrowWidth / 2f
            val arrowCy = 77f

            drawVerticalArrow(
                canvas = canvas,
                cx = arrowCx,
                cy = arrowCy,
                height = 24f,
                down = settings.mode == SpeedMode.DOWNLOAD,
                paint = arrowPaint
            )
            unitPaint.textAlign = Paint.Align.LEFT
            canvas.drawText(unitText, startX + arrowWidth + gap, 88f, unitPaint)
        }

        return bmp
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
        val path = Path()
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
        isRunning = false
        TileUpdater.requestSpeedTileUpdate(this)
        _downSpeed.value = 0L
        _upSpeed.value = 0L
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
