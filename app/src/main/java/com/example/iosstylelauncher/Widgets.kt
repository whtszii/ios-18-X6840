package com.example.iosstylelauncher

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

// Widget di "Tampilan Hari Ini" (halaman di kiri layar utama, seperti iOS).
// size: 0 = kecil (1x1), 1 = sedang (2x1), 2 = besar (2x2).
class WidgetEntry(val id: String, val type: String, var size: Int, var data: String = "")

val WIDGET_TYPES = arrayOf("clock", "calendar", "weather", "battery", "photo")
val WIDGET_NAMES = arrayOf("Jam", "Kalender", "Cuaca", "Baterai", "Foto")
val SIZE_NAMES = arrayOf("Kecil", "Sedang", "Besar")

fun widgetName(t: String): String = WIDGET_NAMES.getOrElse(WIDGET_TYPES.indexOf(t)) { t }

fun isNight(c: Context): Boolean =
    (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

class Palette(c: Context) {
    private val night = isNight(c)
    val bg = if (night) 0xE61C1C1E.toInt() else 0xEBFFFFFF.toInt()
    val fg = if (night) Color.WHITE else 0xFF1C1C1E.toInt()
    val fg2 = if (night) 0x99FFFFFF.toInt() else 0x99000000.toInt()
    val face = if (night) 0xFF000000.toInt() else 0xFFF2F2F7.toInt()
    val red = 0xFFFF3B30.toInt()
    val green = 0xFF30D158.toInt()
}

private fun label(a: MainActivity, t: String, sp: Float, color: Int, bold: Boolean = false): TextView =
    TextView(a).apply {
        text = t
        textSize = sp
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
    }

fun buildWidget(a: MainActivity, w: WidgetEntry): FrameLayout {
    val p = Palette(a)
    val card = FrameLayout(a)
    card.background = GradientDrawable().apply {
        cornerRadius = a.dp(24).toFloat()
        setColor(if (w.type == "photo") 0x33808080 else p.bg)
    }
    card.clipToOutline = true
    card.elevation = a.dp(2).toFloat()
    val content: View = when (w.type) {
        "clock" -> clockContent(a, p, w.size)
        "calendar" -> calendarContent(a, p, w.size)
        "weather" -> WeatherView(a, p, w.size)
        "battery" -> batteryContent(a, p, w.size)
        else -> photoContent(a, w)
    }
    val lp = FrameLayout.LayoutParams(-1, -1)
    if (w.type != "photo") {
        val pad = a.dp(14)
        lp.setMargins(pad, pad, pad, pad)
    }
    card.addView(content, lp)
    return card
}

// ---------------- Jam ----------------

private fun clockContent(a: MainActivity, p: Palette, size: Int): View {
    if (size == 0) return AnalogClockView(a, p)
    val date = TextClock(a).apply {
        format12Hour = "EEEE, d MMMM"
        format24Hour = "EEEE, d MMMM"
        setTextColor(p.fg2)
        textSize = 14f
    }
    val time = TextClock(a).apply {
        setTextColor(p.fg)
        textSize = if (size == 1) 38f else 48f
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    }
    if (size == 1) {
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(AnalogClockView(a, p), LinearLayout.LayoutParams(0, -1, 1f))
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
        col.addView(time)
        col.addView(date)
        row.addView(col, LinearLayout.LayoutParams(0, -1, 1f).apply { leftMargin = a.dp(10) })
        return row
    }
    val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
    col.addView(AnalogClockView(a, p), LinearLayout.LayoutParams(-1, 0, 1f))
    col.addView(time, LinearLayout.LayoutParams(-2, -2).apply { topMargin = a.dp(8) })
    col.addView(date)
    return col
}

class AnalogClockView(c: Context, private val p: Palette) : View(c) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rx = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, i: Intent?) { invalidate() }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val f = IntentFilter(Intent.ACTION_TIME_TICK)
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED)
        f.addAction(Intent.ACTION_TIME_CHANGED)
        context.registerReceiver(rx, f)
    }

    override fun onDetachedFromWindow() {
        try { context.unregisterReceiver(rx) } catch (e: Exception) { }
        super.onDetachedFromWindow()
    }

    private fun hand(cv: Canvas, cx: Float, cy: Float, deg: Float, len: Float, w: Float, color: Int) {
        val a = Math.toRadians(deg.toDouble())
        paint.color = color
        paint.strokeWidth = w
        cv.drawLine(cx, cy, cx + sin(a).toFloat() * len, cy - cos(a).toFloat() * len, paint)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(cx, cy) - 2f * resources.displayMetrics.density
        if (r <= 0f) return
        paint.style = Paint.Style.FILL
        paint.color = p.face
        canvas.drawCircle(cx, cy, r, paint)
        paint.strokeCap = Paint.Cap.ROUND
        for (i in 0 until 12) {
            val ang = Math.toRadians(i * 30.0)
            val major = i % 3 == 0
            paint.color = if (major) p.fg else p.fg2
            paint.strokeWidth = r * (if (major) 0.045f else 0.025f)
            val s = sin(ang).toFloat()
            val co = cos(ang).toFloat()
            canvas.drawLine(cx + s * r * 0.82f, cy - co * r * 0.82f, cx + s * r * 0.92f, cy - co * r * 0.92f, paint)
        }
        val cal = Calendar.getInstance()
        val m = cal.get(Calendar.MINUTE)
        val h = cal.get(Calendar.HOUR) + m / 60f
        hand(canvas, cx, cy, h * 30f, r * 0.5f, r * 0.07f, p.fg)
        hand(canvas, cx, cy, m * 6f, r * 0.76f, r * 0.045f, p.fg)
        paint.color = 0xFFFF9F0A.toInt()
        canvas.drawCircle(cx, cy, r * 0.05f, paint)
    }
}

// ---------------- Kalender ----------------

private fun calendarContent(a: MainActivity, p: Palette, size: Int): View {
    val cal = Calendar.getInstance()
    val dow = SimpleDateFormat("EEEE", Locale.getDefault()).format(cal.time).uppercase()
    val month = SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(cal.time)
    val day = cal.get(Calendar.DAY_OF_MONTH).toString()
    if (size == 2) {
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        col.addView(label(a, month.uppercase(), 15f, p.red, true))
        col.addView(MonthGridView(a, p), LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = a.dp(8) })
        return col
    }
    val left = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    left.addView(label(a, dow, 12f, p.red, true))
    left.addView(label(a, day, if (size == 0) 54f else 46f, p.fg).apply {
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    })
    if (size == 0) {
        left.addView(label(a, month, 11f, p.fg2))
        return left
    }
    val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
    left.addView(label(a, month, 12f, p.fg2))
    row.addView(left, LinearLayout.LayoutParams(0, -1, 1f))
    row.addView(MonthGridView(a, p), LinearLayout.LayoutParams(0, -1, 1.5f).apply { leftMargin = a.dp(8) })
    return row
}

class MonthGridView(c: Context, private val p: Palette) : View(c) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    private fun drawCentered(cv: Canvas, t: String, x: Float, y: Float) {
        cv.drawText(t, x, y - (paint.ascent() + paint.descent()) / 2f, paint)
    }

    override fun onDraw(canvas: Canvas) {
        val cal = Calendar.getInstance()
        val today = cal.get(Calendar.DAY_OF_MONTH)
        cal.set(Calendar.DAY_OF_MONTH, 1)
        val fd = cal.firstDayOfWeek
        val offset = (cal.get(Calendar.DAY_OF_WEEK) - fd + 7) % 7
        val dim = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val rows = (offset + dim + 6) / 7
        val cw = width / 7f
        val ch = height / (rows + 1f)
        val unit = min(cw, ch)
        paint.textSize = unit * 0.5f
        val names = DateFormatSymbols.getInstance().shortWeekdays
        for (c in 0 until 7) {
            val wd = ((fd - 1 + c) % 7) + 1
            paint.color = p.fg2
            paint.typeface = Typeface.DEFAULT
            drawCentered(canvas, names[wd].take(1).uppercase(), c * cw + cw / 2f, ch / 2f)
        }
        for (d in 1..dim) {
            val idx = offset + d - 1
            val x = (idx % 7) * cw + cw / 2f
            val y = (idx / 7 + 1) * ch + ch / 2f
            if (d == today) {
                paint.color = p.red
                canvas.drawCircle(x, y, unit * 0.44f, paint)
                paint.color = Color.WHITE
                paint.typeface = Typeface.DEFAULT_BOLD
            } else {
                paint.color = p.fg
                paint.typeface = Typeface.DEFAULT
            }
            drawCentered(canvas, d.toString(), x, y)
        }
    }
}

// ---------------- Baterai ----------------

private fun batteryContent(a: MainActivity, p: Palette, size: Int): View {
    val ring = BatteryRing(a, p)
    if (size == 0) return ring
    val title = label(a, "Baterai", 15f, p.fg, true)
    val status = label(a, "", 13f, p.fg2)
    ring.onChange = { lvl, chg ->
        status.text = if (chg) "Mengisi daya • $lvl%" else "Tidak mengisi • $lvl%"
    }
    val text = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    text.addView(title)
    text.addView(status, LinearLayout.LayoutParams(-2, -2).apply { topMargin = a.dp(4) })
    if (size == 1) {
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(ring, LinearLayout.LayoutParams(0, -1, 1f))
        text.gravity = Gravity.CENTER_VERTICAL
        row.addView(text, LinearLayout.LayoutParams(0, -1, 1.3f).apply { leftMargin = a.dp(10) })
        return row
    }
    val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
    col.addView(ring, LinearLayout.LayoutParams(-1, 0, 1f))
    text.gravity = Gravity.CENTER_HORIZONTAL
    col.addView(text, LinearLayout.LayoutParams(-2, -2).apply { topMargin = a.dp(8) })
    return col
}

class BatteryRing(c: Context, private val p: Palette) : View(c) {
    var level = 0
    var charging = false
    var onChange: ((Int, Boolean) -> Unit)? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rx = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, i: Intent?) { read(i) }
    }

    private fun read(i: Intent?) {
        if (i == null) return
        val l = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val s = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        if (l >= 0 && s > 0) level = l * 100 / s
        charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        onChange?.invoke(level, charging)
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        read(context.registerReceiver(rx, IntentFilter(Intent.ACTION_BATTERY_CHANGED)))
    }

    override fun onDetachedFromWindow() {
        try { context.unregisterReceiver(rx) } catch (e: Exception) { }
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val sw = min(cx, cy) * 0.22f
        val r = min(cx, cy) - sw / 2f - 2f
        if (r <= 0f) return
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = sw
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = (p.fg and 0x00FFFFFF) or 0x33000000
        canvas.drawCircle(cx, cy, r, paint)
        paint.color = if (level <= 20 && !charging) p.red else p.green
        canvas.drawArc(cx - r, cy - r, cx + r, cy + r, -90f, 360f * level / 100f, false, paint)
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.color = p.fg
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = r * 0.55f
        canvas.drawText("$level%", cx, cy - (paint.ascent() + paint.descent()) / 2f, paint)
    }
}

// ---------------- Foto ----------------

private fun photoContent(a: MainActivity, w: WidgetEntry): View {
    val fl = FrameLayout(a)
    val iv = ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    fl.addView(iv, FrameLayout.LayoutParams(-1, -1))
    val msg = TextView(a).apply {
        textSize = 13f
        gravity = Gravity.CENTER
        setTextColor(0xCCFFFFFF.toInt())
        setPadding(a.dp(12), 0, a.dp(12), 0)
    }
    fl.addView(msg, FrameLayout.LayoutParams(-1, -1))
    if (w.data.isEmpty()) {
        msg.text = "Ketuk untuk memilih foto"
    } else {
        val target = a.resources.displayMetrics.widthPixels / (if (w.size == 0) 2 else 1)
        loadPhoto(a, Uri.parse(w.data), target) { bmp ->
            if (bmp != null) { iv.setImageBitmap(bmp); msg.text = "" } else msg.text = "Foto tidak dapat dibuka"
        }
    }
    return fl
}

private fun loadPhoto(ctx: Context, uri: Uri, target: Int, done: (Bitmap?) -> Unit) {
    val app = ctx.applicationContext
    Thread {
        val bmp = try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var s = 1
            while (bounds.outWidth / (s * 2) >= target && bounds.outHeight / (s * 2) >= target) s *= 2
            val o = BitmapFactory.Options().apply { inSampleSize = s }
            app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        } catch (e: Exception) {
            null
        }
        Handler(Looper.getMainLooper()).post { done(bmp) }
    }.start()
}

// ---------------- Cuaca (Open-Meteo, lokasi kasar) ----------------

class WeatherData(
    val temp: Int, val code: Int,
    val dates: List<String>, val codes: List<Int>, val hi: List<Int>, val lo: List<Int>
)

object Weather {
    const val MAX_AGE = 30 * 60 * 1000L

    fun hasPermission(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun cached(ctx: Context): Pair<WeatherData, Long>? {
        val sp = ctx.getSharedPreferences("weather", Context.MODE_PRIVATE)
        val s = sp.getString("json", null) ?: return null
        return try { Pair(parse(JSONObject(s)), sp.getLong("ts", 0L)) } catch (e: Exception) { null }
    }

    private fun parse(o: JSONObject): WeatherData {
        val cur = o.getJSONObject("current")
        val d = o.getJSONObject("daily")
        val t = d.getJSONArray("time")
        val c = d.getJSONArray("weather_code")
        val hi = d.getJSONArray("temperature_2m_max")
        val lo = d.getJSONArray("temperature_2m_min")
        val dates = ArrayList<String>()
        val codes = ArrayList<Int>()
        val his = ArrayList<Int>()
        val los = ArrayList<Int>()
        for (i in 0 until t.length()) {
            dates.add(t.getString(i))
            codes.add(c.getInt(i))
            his.add(Math.round(hi.getDouble(i)).toInt())
            los.add(Math.round(lo.getDouble(i)).toInt())
        }
        return WeatherData(Math.round(cur.getDouble("temperature_2m")).toInt(), cur.getInt("weather_code"), dates, codes, his, los)
    }

    fun fetch(ctx: Context, done: (WeatherData?, String?) -> Unit) {
        val app = ctx.applicationContext
        Thread {
            var result: WeatherData? = null
            var err: String? = null
            try {
                val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                var loc: Location? = null
                for (prov in listOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER, LocationManager.GPS_PROVIDER)) {
                    try {
                        val l = lm.getLastKnownLocation(prov)
                        if (l != null && (loc == null || l.time > loc.time)) loc = l
                    } catch (e: Exception) {
                        // Penyedia tidak tersedia / tidak diizinkan: lewati.
                    }
                }
                if (loc == null) {
                    err = "Lokasi belum tersedia"
                } else {
                    val url = URL(
                        "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f".format(Locale.US, loc.latitude, loc.longitude) +
                            "&current=temperature_2m,weather_code&daily=weather_code,temperature_2m_max,temperature_2m_min&timezone=auto&forecast_days=5"
                    )
                    val conn = url.openConnection() as HttpURLConnection
                    conn.connectTimeout = 8000
                    conn.readTimeout = 8000
                    val text = conn.inputStream.bufferedReader().use { it.readText() }
                    conn.disconnect()
                    val o = JSONObject(text)
                    result = parse(o)
                    app.getSharedPreferences("weather", Context.MODE_PRIVATE).edit()
                        .putString("json", text).putLong("ts", System.currentTimeMillis()).apply()
                }
            } catch (e: Exception) {
                err = "Cuaca tidak tersedia"
            }
            val r = result
            val m = err
            Handler(Looper.getMainLooper()).post { done(r, m) }
        }.start()
    }

    fun emoji(code: Int): String = when (code) {
        0 -> "\u2600\uFE0F"
        1 -> "\uD83C\uDF24\uFE0F"
        2 -> "\u26C5"
        3 -> "\u2601\uFE0F"
        45, 48 -> "\uD83C\uDF2B\uFE0F"
        in 51..57 -> "\uD83C\uDF26\uFE0F"
        in 61..67, in 80..82 -> "\uD83C\uDF27\uFE0F"
        in 71..77, 85, 86 -> "\u2744\uFE0F"
        in 95..99 -> "\u26C8\uFE0F"
        else -> "\u2601\uFE0F"
    }

    fun text(code: Int): String = when (code) {
        0 -> "Cerah"
        1 -> "Cerah berawan"
        2 -> "Berawan sebagian"
        3 -> "Berawan"
        45, 48 -> "Berkabut"
        in 51..57 -> "Gerimis"
        in 61..67, in 80..82 -> "Hujan"
        in 71..77, 85, 86 -> "Salju"
        in 95..99 -> "Badai petir"
        else -> "Berawan"
    }
}

class WeatherView(private val a: MainActivity, private val p: Palette, private val size: Int) : FrameLayout(a) {
    private var data: WeatherData? = null
    private var msg: String? = null
    private var loading = false

    init { render() }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        load()
    }

    private fun load() {
        val c = Weather.cached(a)
        if (c != null) { data = c.first; render() }
        if (!Weather.hasPermission(a)) {
            if (data == null) { msg = "Ketuk untuk mengizinkan lokasi"; render() }
            return
        }
        if (c != null && System.currentTimeMillis() - c.second < Weather.MAX_AGE) return
        if (loading) return
        loading = true
        Weather.fetch(a) { d, err ->
            loading = false
            if (d != null) { data = d; msg = null } else if (data == null) msg = err ?: "Cuaca tidak tersedia"
            render()
        }
    }

    private fun dayName(s: String): String = try {
        val d = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(s)
        if (d == null) s else SimpleDateFormat("EEE", Locale.getDefault()).format(d)
    } catch (e: Exception) { s }

    private fun current(d: WeatherData): LinearLayout {
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
        col.addView(label(a, Weather.emoji(d.code), if (size == 0) 26f else 30f, p.fg))
        col.addView(label(a, "${d.temp}\u00B0", if (size == 0) 38f else 44f, p.fg).apply {
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        })
        col.addView(label(a, Weather.text(d.code), 12f, p.fg, true))
        if (d.hi.isNotEmpty()) col.addView(label(a, "T:${d.hi[0]}\u00B0  R:${d.lo[0]}\u00B0", 12f, p.fg2))
        return col
    }

    private fun dayColumn(d: WeatherData, i: Int): View {
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        col.addView(label(a, dayName(d.dates[i]), 12f, p.fg2))
        col.addView(label(a, Weather.emoji(d.codes[i]), 22f, p.fg).apply { setPadding(0, a.dp(4), 0, a.dp(4)) })
        col.addView(label(a, "${d.hi[i]}\u00B0", 13f, p.fg, true))
        col.addView(label(a, "${d.lo[i]}\u00B0", 13f, p.fg2))
        return col
    }

    private fun render() {
        removeAllViews()
        val d = data
        if (d == null) {
            val t = label(a, msg ?: "Memuat cuaca\u2026", 13f, p.fg2).apply { gravity = Gravity.CENTER }
            addView(t, LayoutParams(-1, -1))
            return
        }
        val days = (1 until d.dates.size).toList()
        if (size == 0 || days.isEmpty()) {
            addView(current(d), LayoutParams(-1, -1))
            return
        }
        if (size == 1) {
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(current(d), LinearLayout.LayoutParams(0, -1, 1f))
            for (i in days.take(3)) row.addView(dayColumn(d, i), LinearLayout.LayoutParams(0, -2, 0.8f))
            addView(row, LayoutParams(-1, -1))
            return
        }
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        col.addView(current(d), LinearLayout.LayoutParams(-1, 0, 1f))
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        for (i in days.take(4)) row.addView(dayColumn(d, i), LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(row, LinearLayout.LayoutParams(-1, -2))
        addView(col, LayoutParams(-1, -1))
    }
}
