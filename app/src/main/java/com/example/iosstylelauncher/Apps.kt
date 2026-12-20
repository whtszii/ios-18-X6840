package com.example.iosstylelauncher

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.util.LruCache
import android.view.View

// key unik per aplikasi (komponen + profil). Aplikasi profil utama memakai key tanpa akhiran.
class AppItem(val label: String, val info: LauncherActivityInfo, val key: String) {
    val component: ComponentName get() = info.componentName
    val pkg: String get() = info.componentName.packageName
    val category: Int get() = info.applicationInfo.category
}

// Warna tint untuk ikon mode "Berwarna" (Tinted) ala iOS 18.
val TINTS = intArrayOf(
    0xFF0A84FF.toInt(), 0xFFFF375F.toInt(), 0xFF30D158.toInt(), 0xFFFF9F0A.toInt(), 0xFFBF5AF2.toInt()
)
val TINT_NAMES = arrayOf("Biru", "Merah muda", "Hijau", "Oranye", "Ungu")

private val utilityWords = listOf(
    "calculator", "clock", "settings", "contacts", "dialer", "phone", "camera", "filemanager",
    "files", "weather", "notes", "recorder", "gallery", "compass", "torch", "flashlight",
    "calendar", "messaging", "mms", "sms"
)

// Pengelompokan Pustaka Aplikasi ala iOS.
fun groupName(a: AppItem): String = when (a.category) {
    ApplicationInfo.CATEGORY_SOCIAL -> "Sosial"
    ApplicationInfo.CATEGORY_GAME -> "Permainan"
    ApplicationInfo.CATEGORY_VIDEO, ApplicationInfo.CATEGORY_AUDIO -> "Hiburan"
    ApplicationInfo.CATEGORY_IMAGE -> "Kreativitas"
    ApplicationInfo.CATEGORY_NEWS -> "Informasi & Bacaan"
    ApplicationInfo.CATEGORY_MAPS -> "Perjalanan"
    ApplicationInfo.CATEGORY_PRODUCTIVITY -> "Produktivitas"
    else -> if (utilityWords.any { a.pkg.contains(it, true) }) "Utilitas" else "Lainnya"
}

class AppRepo(private val ctx: Context) {
    private val la = ctx.getSystemService(LauncherApps::class.java)
    private val um = ctx.getSystemService(UserManager::class.java)
    private val cache = LruCache<String, Bitmap>(200)
    private var px = (60 * ctx.resources.displayMetrics.density).toInt()
    var apps: List<AppItem> = emptyList()
        private set

    // 0 = terang, 1 = gelap, 2 = berwarna (tinted)
    var style = 0
    var tint = TINTS[0]

    // Dipanggil setiap aplikasi dibuka (untuk kartu "Disarankan").
    var onLaunch: ((AppItem) -> Unit)? = null

    fun setIconDp(dp: Int) {
        px = (dp * ctx.resources.displayMetrics.density).toInt()
        cache.evictAll()
    }

    fun clearCache() = cache.evictAll()

    // Memuat aplikasi dari SEMUA profil (utama, kerja, clone/dual apps).
    fun load() {
        val me = Process.myUserHandle()
        val list = ArrayList<AppItem>()
        val users = try { la.profiles } catch (e: Exception) { listOf(me) }
        for (u in users) {
            try {
                val suffix = if (u == me) "" else "@" + um.getSerialNumberForUser(u)
                for (i in la.getActivityList(null, u)) {
                    if (i.componentName.packageName == ctx.packageName) continue
                    list.add(AppItem(i.label.toString(), i, i.componentName.flattenToString() + suffix))
                }
            } catch (e: Exception) {
                // Profil terkunci atau tidak bisa dibaca: lewati.
            }
        }
        apps = list.sortedBy { it.label.lowercase() }
        cache.evictAll()
    }

    // Jika src diberikan, aplikasi dibuka dengan animasi membesar dari ikon (seperti iOS).
    fun launch(app: AppItem, src: View? = null) {
        onLaunch?.invoke(app)
        try {
            val opts = if (src != null && src.width > 0)
                ActivityOptions.makeScaleUpAnimation(src, 0, 0, src.width, src.height).toBundle()
            else null
            la.startMainActivity(app.component, app.info.user, null, opts)
        } catch (e: Exception) {
            // Aplikasi dinonaktifkan atau tidak bisa dibuka: abaikan.
        }
    }

    fun details(app: AppItem) {
        try {
            la.startAppDetailsActivity(app.component, app.info.user, null, null)
        } catch (e: Exception) {
            // Abaikan.
        }
    }

    fun registerCallback(onChange: () -> Unit) {
        la.registerCallback(object : LauncherApps.Callback() {
            override fun onPackageRemoved(p: String, u: UserHandle) = onChange()
            override fun onPackageAdded(p: String, u: UserHandle) = onChange()
            override fun onPackageChanged(p: String, u: UserHandle) = onChange()
            override fun onPackagesAvailable(p: Array<out String>, u: UserHandle, r: Boolean) = onChange()
            override fun onPackagesUnavailable(p: Array<out String>, u: UserHandle, r: Boolean) = onChange()
        })
    }

    fun icon(app: AppItem): Bitmap {
        return cache.get(app.key) ?: render(app).also { cache.put(app.key, it) }
    }

    // Ikon folder: kotak transparan berisi pratinjau 3x3 ikon di dalamnya.
    fun folderIcon(apps: List<AppItem>): Bitmap {
        val key = "folder:" + style + ":" + apps.joinToString(",") { it.key }
        return cache.get(key) ?: renderFolder(apps).also { cache.put(key, it) }
    }

    // Ikon dipotong menjadi rounded-square (radius ~22,37% seperti gaya iOS).
    private fun render(app: AppItem): Bitmap {
        val d = app.info.getBadgedIcon(0)
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val r = px * 0.2237f
        c.clipPath(Path().apply { addRoundRect(0f, 0f, px.toFloat(), px.toFloat(), r, r, Path.Direction.CW) })
        if (d !is AdaptiveIconDrawable) c.drawColor(Color.WHITE)
        d.setBounds(0, 0, px, px)
        d.draw(c)
        return stylize(bmp)
    }

    private fun stylize(src: Bitmap): Bitmap {
        if (style == 0) return src
        val cm = ColorMatrix()
        if (style == 1) {
            cm.setScale(0.6f, 0.6f, 0.6f, 1f)
        } else {
            // Tinted: abu-abu, lalu dipetakan ke warna tint (putih -> warna tint).
            cm.setSaturation(0f)
            val t = ColorMatrix()
            t.setScale(Color.red(tint) / 255f, Color.green(tint) / 255f, Color.blue(tint) / 255f, 1f)
            cm.postConcat(t)
        }
        val out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.colorFilter = ColorMatrixColorFilter(cm)
        Canvas(out).drawBitmap(src, 0f, 0f, p)
        return out
    }

    private fun renderFolder(apps: List<AppItem>): Bitmap {
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG)
        bg.color = 0x66FFFFFF
        val r = px * 0.2237f
        c.drawRoundRect(0f, 0f, px.toFloat(), px.toFloat(), r, r, bg)
        val pad = px * 0.10f
        val cell = (px - 2 * pad) / 3f
        val ip = cell * 0.82f
        val off = (cell - ip) / 2f
        val bp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        for ((i, a) in apps.take(9).withIndex()) {
            val x = pad + (i % 3) * cell + off
            val y = pad + (i / 3) * cell + off
            c.drawBitmap(icon(a), null, RectF(x, y, x + ip, y + ip), bp)
        }
        return bmp
    }
}
