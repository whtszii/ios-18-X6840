package com.example.iosstylelauncher

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.AlertDialog
import android.app.Dialog
import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doOnTextChanged
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import kotlin.math.abs

class MainActivity : ComponentActivity() {
    companion object {
        const val ROWS = 6
        const val VERSION = "0.4"
        const val TODAY = 0 // halaman Tampilan Hari Ini (widget), di kiri halaman utama
        const val HOME = 1  // halaman utama pertama
    }

    lateinit var repo: AppRepo
    lateinit var store: HomeStore
    var editMode = false
        private set
    private lateinit var pager: ViewPager2
    private lateinit var dots: DotsView
    private lateinit var dock: LinearLayout
    private lateinit var editBar: LinearLayout
    private lateinit var gestures: GestureDetector
    private val selected = HashSet<String>()
    private var dlg: Dialog? = null
    private var pendingPhoto: WidgetEntry? = null
    private var wallpaperColor = Color.WHITE
    private var colorsListener: Any? = null
    private val backCb = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (editMode) setEdit(false) else pager.setCurrentItem(HOME, true)
        }
    }
    private val photoPick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> onPhotoPicked(uri) }
    private val locPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { rebuild() }

    val cols: Int get() = store.cols
    val page: Int get() = store.cols * ROWS

    // Ukuran ikon (dp): kecil / sedang / besar, dibatasi agar muat di lebar layar.
    private val iconDp: Int
        get() {
            val base = intArrayOf(52, 60, 76)[store.iconSize]
            val cell = (resources.displayMetrics.widthPixels / resources.displayMetrics.density / store.cols).toInt() - 10
            return minOf(base, cell)
        }

    fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // 0 terang, 1 gelap, 2 berwarna; pilihan "Otomatis" mengikuti mode sistem.
    private fun resolvedStyle(): Int {
        val s = store.iconStyle
        return if (s == 3) (if (isNight(this)) 1 else 0) else s
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        repo = AppRepo(this)
        store = HomeStore(this)
        repo.style = resolvedStyle()
        repo.tint = TINTS[store.tintIdx]
        repo.setIconDp(iconDp)
        repo.onLaunch = { store.bump(it.key) }
        loadWallpaperColor()

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false }
        pager = ViewPager2(this)
        dots = DotsView(this)
        dock = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            elevation = dp(6).toFloat()
        }
        editBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(8), dp(8), dp(8), dp(4))
        }
        editBar.addView(pill("Buat folder") { makeFolder() }, pillLp())
        editBar.addView(pill("+ Widget") { addWidgetDialog() }, pillLp())
        editBar.addView(pill("Pengaturan") { showSettings() }, pillLp())
        editBar.addView(pill("Selesai") { setEdit(false) }, pillLp())

        root.addView(editBar, LinearLayout.LayoutParams(-1, -2))
        root.addView(pager, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(dots, LinearLayout.LayoutParams(-1, dp(24)))
        root.addView(dock, LinearLayout.LayoutParams(-1, dp(92)).apply { setMargins(dp(12), 0, dp(12), dp(8)) })
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                dots.pageIndex = maxOf(0, position - HOME)
                updateBack()
            }
        })
        // Transisi halus: halaman memudar dan sedikit mengecil saat digeser.
        pager.setPageTransformer { v, pos ->
            val t = minOf(abs(pos), 1f)
            v.alpha = 1f - 0.4f * t
            val s = 1f - 0.05f * t
            v.scaleX = s
            v.scaleY = s
        }
        onBackPressedDispatcher.addCallback(this, backCb)

        // Gestur geser ke bawah di layar utama membuka pencarian (seperti Spotlight).
        gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                val last = (pager.adapter?.itemCount ?: 1) - 1
                if (!editMode && e1 != null && pager.currentItem != last && pager.currentItem != TODAY &&
                    vy > 900f && e2.y - e1.y > dp(100) && Math.abs(vy) > Math.abs(vx) * 1.5f
                ) {
                    showList(null, repo.apps)
                }
                return false
            }
        })

        if (Build.VERSION.SDK_INT >= 27) {
            val l = WallpaperManager.OnColorsChangedListener { _, _ ->
                runOnUiThread { loadWallpaperColor(); buildDock() }
            }
            colorsListener = l
            WallpaperManager.getInstance(this).addOnColorsChangedListener(l, Handler(Looper.getMainLooper()))
        }

        repo.registerCallback { refresh() }
        refresh()
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= 27) {
            (colorsListener as? WallpaperManager.OnColorsChangedListener)?.let {
                WallpaperManager.getInstance(this).removeOnColorsChangedListener(it)
            }
        }
        super.onDestroy()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        gestures.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_MAIN) {
            dlg?.dismiss()
            if (editMode) setEdit(false) else pager.setCurrentItem(HOME, true)
        }
    }

    override fun onStop() { dlg?.dismiss(); super.onStop() }

    private fun updateBack() { backCb.isEnabled = editMode || pager.currentItem != HOME }

    private fun refresh() {
        repo.load()
        store.sync(repo.apps) { defaultDock() }
        buildDock()
        rebuild()
    }

    private fun rebuild() {
        val cur = if (pager.adapter == null) HOME else pager.currentItem
        val pages = maxOf(1, (store.entries.size + page - 1) / page)
        pager.adapter = PagerAdapter(this, pages)
        pager.setCurrentItem(minOf(cur, pages + 1), false)
        dots.pageCount = pages + 1
        dots.pageIndex = maxOf(0, pager.currentItem - HOME)
        updateBack()
    }

    // ---------- Dock ----------

    // Warna Dock menyesuaikan wallpaper (Android 8.1+); selain itu putih tembus pandang.
    private fun loadWallpaperColor() {
        if (Build.VERSION.SDK_INT >= 27) {
            try {
                val c = WallpaperManager.getInstance(this).getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
                if (c != null) wallpaperColor = c.primaryColor.toArgb()
            } catch (e: Exception) {
                // Abaikan: pakai warna bawaan.
            }
        }
    }

    private fun dockBg(): GradientDrawable {
        val night = isNight(this)
        val base = if (night) ColorUtils.blendARGB(wallpaperColor, Color.BLACK, 0.45f)
        else ColorUtils.blendARGB(wallpaperColor, Color.WHITE, 0.45f)
        return GradientDrawable().apply {
            cornerRadius = dp(32).toFloat()
            setColor(ColorUtils.setAlphaComponent(base, if (night) 0x70 else 0x88))
            setStroke(dp(1), 0x33FFFFFF)
        }
    }

    private fun buildDock() {
        dock.removeAllViews()
        dock.background = dockBg()
        dock.layoutParams.height = dp(iconDp + 30)
        for (a in store.dock) dock.addView(cell(a, false, null, true), LinearLayout.LayoutParams(0, -1, 1f))
        dock.requestLayout()
    }

    // Simpan perubahan, tutup dialog, lalu gambar ulang.
    private fun commit() {
        store.save()
        dlg?.dismiss()
        buildDock()
        rebuild()
    }

    // Dock default: telepon, pesan, browser, kamera (aplikasi default yang terpasang).
    private fun defaultDock(): List<AppItem> {
        val intents = listOf(
            Intent(Intent.ACTION_DIAL),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        )
        val pkgs = intents.mapNotNull {
            packageManager.resolveActivity(it, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        }.distinct()
        return pkgs.mapNotNull { p -> repo.apps.firstOrNull { it.pkg == p && it.key == it.component.flattenToString() } }.take(4)
    }

    // ---------- Mode edit ----------

    private fun setEdit(on: Boolean) {
        dlg?.dismiss()
        editMode = on
        selected.clear()
        editBar.visibility = if (on) View.VISIBLE else View.GONE
        dots.pill = on
        buildDock()
        rebuild()
    }

    private fun pill(t: String, action: () -> Unit): TextView = TextView(this).apply {
        text = t
        setTextColor(Color.WHITE)
        textSize = 12f
        gravity = Gravity.CENTER
        maxLines = 1
        setPadding(dp(6), dp(10), dp(6), dp(10))
        background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(0x55FFFFFF) }
        setOnClickListener { action() }
        springPress()
    }

    private fun pillLp() = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), 0, dp(3), 0) }

    private fun makeFolder() {
        val picked = store.entries.filterIsInstance<AppEntry>().filter { it.app.key in selected }
        if (picked.size < 2) {
            Toast.makeText(this, "Ketuk minimal 2 aplikasi dulu", Toast.LENGTH_SHORT).show()
            return
        }
        val at = store.entries.indexOf(picked[0])
        val g = groupName(picked[0].app)
        val folder = FolderEntry(if (g == "Lainnya") "Folder" else g, picked.map { it.app }.toMutableList())
        store.entries.removeAll(picked.toSet())
        store.entries.add(minOf(at, store.entries.size), folder)
        selected.clear()
        commit()
    }

    private fun ejectFromFolder(f: FolderEntry, app: AppItem) {
        val i = store.entries.indexOf(f)
        if (i < 0) return
        f.apps.remove(app)
        store.entries.add(i + 1, AppEntry(app))
        if (f.apps.size <= 1) {
            store.entries.removeAt(i)
            for (a in f.apps) store.entries.add(i, AppEntry(a))
        }
        commit()
    }

    private fun toggleDock(app: AppItem) {
        val i = store.dock.indexOfFirst { it.key == app.key }
        if (i >= 0) {
            store.dock.removeAt(i)
            store.entries.add(AppEntry(app))
        } else {
            if (store.dock.size >= 4) {
                Toast.makeText(this, "Dock penuh (maksimal 4)", Toast.LENGTH_SHORT).show()
                return
            }
            store.detach(app)
            store.hidden.remove(app.key)
            store.dock.add(app)
        }
        commit()
    }

    // Ikon bergoyang (jiggle) saat mode edit.
    private fun jiggle(v: View, amp: Float = 2f) {
        val a = ObjectAnimator.ofFloat(v, View.ROTATION, -amp, amp)
        a.duration = 120
        a.repeatMode = ValueAnimator.REVERSE
        a.repeatCount = ValueAnimator.INFINITE
        a.startDelay = (0..100).random().toLong()
        v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(x: View) { a.start() }
            override fun onViewDetachedFromWindow(x: View) { a.cancel(); x.rotation = 0f }
        })
    }

    // Tombol minus kecil di sudut kiri atas ikon (mode edit).
    private fun minusBadge(action: () -> Unit): View = TextView(this).apply {
        text = "\u2212"
        setTextColor(0xFF1C1C1E.toInt())
        textSize = 16f
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTypeface(typeface, Typeface.BOLD)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xE6E5E5EA.toInt()) }
        elevation = dp(2).toFloat()
        setOnClickListener { action() }
    }

    private fun confirmRemove(app: AppItem) {
        AlertDialog.Builder(this)
            .setTitle(app.label)
            .setItems(arrayOf("Hapus dari Layar Utama", "Hapus Aplikasi", "Batal")) { _, which ->
                when (which) {
                    0 -> { store.hide(app); commit() } // aplikasi tetap ada di Pustaka Aplikasi
                    1 -> uninstall(app)
                }
            }
            .show()
    }

    private fun confirmRemoveFolder(f: FolderEntry) {
        AlertDialog.Builder(this)
            .setTitle(f.name)
            .setMessage("Aplikasi di folder ini akan dipindahkan ke Pustaka Aplikasi.")
            .setPositiveButton("Hapus Folder") { _, _ ->
                for (a in f.apps) store.hidden.add(a.key)
                store.entries.remove(f)
                commit()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun uninstall(app: AppItem) {
        val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:" + app.pkg))
        intent.putExtra(Intent.EXTRA_USER, app.info.user)
        startActivity(intent)
    }

    // Satu halaman home: grid yang bisa diurutkan dengan tekan-tahan lalu geser (mode edit).
    fun pageView(): RecyclerView {
        val rv = RecyclerView(this)
        rv.layoutManager = object : GridLayoutManager(this, cols) {
            override fun canScrollVertically() = false
        }
        rv.overScrollMode = View.OVER_SCROLL_NEVER
        val helper = ItemTouchHelper(object : ItemTouchHelper.Callback() {
            override fun getMovementFlags(r: RecyclerView, vh: RecyclerView.ViewHolder): Int {
                if (!editMode) return 0
                val dirs = ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
                return ItemTouchHelper.Callback.makeMovementFlags(dirs, 0)
            }
            override fun isLongPressDragEnabled() = true
            override fun isItemViewSwipeEnabled() = false
            override fun onMove(r: RecyclerView, vh: RecyclerView.ViewHolder, t: RecyclerView.ViewHolder): Boolean {
                val pg = (r.tag as? Int) ?: return false
                val from = vh.bindingAdapterPosition
                val to = t.bindingAdapterPosition
                if (from < 0 || to < 0) return false
                val base = pg * page
                val list = store.entries
                if (base + from >= list.size || base + to >= list.size) return false
                val moved = list.removeAt(base + from)
                list.add(base + to, moved)
                r.adapter?.notifyItemMoved(from, to)
                return true
            }
            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {}
            override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, state: Int) {
                super.onSelectedChanged(vh, state)
                if (state == ItemTouchHelper.ACTION_STATE_DRAG) vh?.itemView?.springScale(1.12f, 1500f, 0.6f)
            }
            override fun clearView(r: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(r, vh)
                vh.itemView.springScale(1f, 1500f, 0.6f)
                store.save()
            }
        })
        helper.attachToRecyclerView(rv)
        return rv
    }

    // ---------- Sel ikon ----------

    private fun labelView(t: String): TextView = TextView(this).apply {
        text = t
        setTextColor(Color.WHITE)
        textSize = 11f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER
        setShadowLayer(4f, 0f, 1f, 0x99000000.toInt())
    }

    fun entryCell(e: Entry): View = when (e) {
        is AppEntry -> cell(e.app, true, null, true)
        is FolderEntry -> folderCell(e)
    }

    // editable = true untuk ikon di layar utama / dock / folder (menampilkan minus + jiggle saat mode edit).
    fun cell(app: AppItem, label: Boolean = true, folder: FolderEntry? = null, editable: Boolean = false): View {
        val inEdit = editMode && editable
        val selectable = inEdit && label && folder == null
        // Ikon besar: label disembunyikan (seperti iOS 18).
        val showText = label && ((store.showLabels && store.iconSize != 2) || folder != null)
        val sz = dp(iconDp)
        val box = FrameLayout(this)
        box.addView(ImageView(this).apply { setImageBitmap(repo.icon(app)) }, FrameLayout.LayoutParams(sz, sz, Gravity.CENTER))
        if (inEdit) {
            box.addView(minusBadge { confirmRemove(app) }, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP or Gravity.START))
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            if (label) minimumHeight = dp(100)
            addView(box, LinearLayout.LayoutParams(sz + dp(8), sz + dp(8)))
            if (showText) addView(labelView(app.label), LinearLayout.LayoutParams(-1, -2))
            if (inEdit) jiggle(this)
            if (selectable) alpha = if (app.key in selected) 0.4f else 1f
            setOnClickListener {
                if (selectable) {
                    if (!selected.add(app.key)) selected.remove(app.key)
                    alpha = if (app.key in selected) 0.4f else 1f
                } else if (!inEdit) {
                    repo.launch(app, this)
                }
            }
            setOnLongClickListener {
                if (editMode) false else { showMenu(this, app, folder); true }
            }
            springPress()
        }
    }

    private fun folderCell(f: FolderEntry): View {
        val sz = dp(iconDp)
        val box = FrameLayout(this)
        box.addView(ImageView(this).apply { setImageBitmap(repo.folderIcon(f.apps)) }, FrameLayout.LayoutParams(sz, sz, Gravity.CENTER))
        if (editMode) {
            box.addView(minusBadge { confirmRemoveFolder(f) }, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP or Gravity.START))
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumHeight = dp(100)
            addView(box, LinearLayout.LayoutParams(sz + dp(8), sz + dp(8)))
            if (store.showLabels && store.iconSize != 2) addView(labelView(f.name), LinearLayout.LayoutParams(-1, -2))
            if (editMode) jiggle(this)
            setOnClickListener { if (!editMode) openFolder(f) }
            setOnLongClickListener { if (editMode) false else { setEdit(true); true } }
            springPress()
        }
    }

    private fun showMenu(anchor: View, app: AppItem, folder: FolderEntry?) {
        val pm = PopupMenu(this, anchor)
        val inDock = store.dock.any { it.key == app.key }
        val isHidden = app.key in store.hidden
        val inLibHidden = app.key in store.libHidden
        pm.menu.add(0, 1, 0, "Edit layar utama")
        pm.menu.add(0, 2, 1, "Info aplikasi")
        pm.menu.add(0, 3, 2, "Copot pemasangan")
        pm.menu.add(0, 4, 3, if (inDock) "Hapus dari Dock" else "Tambah ke Dock")
        if (folder != null) pm.menu.add(0, 5, 4, "Keluarkan dari folder")
        if (isHidden) pm.menu.add(0, 6, 5, "Tampilkan di layar utama")
        else if (!inDock) pm.menu.add(0, 6, 5, "Sembunyikan dari layar utama")
        pm.menu.add(0, 8, 6, if (inLibHidden) "Tampilkan di Pustaka Aplikasi" else "Sembunyikan di Pustaka Aplikasi")
        pm.menu.add(0, 7, 7, "Pengaturan launcher")
        pm.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> setEdit(true)
                2 -> repo.details(app)
                3 -> uninstall(app)
                4 -> toggleDock(app)
                5 -> if (folder != null) ejectFromFolder(folder, app)
                6 -> {
                    if (isHidden) store.unhide(app) else store.hide(app)
                    commit()
                }
                7 -> showSettings()
                8 -> {
                    store.setLibHidden(app.key, !inLibHidden)
                    commit()
                }
            }
            true
        }
        pm.show()
    }

    // ---------- Tampilan Hari Ini (widget) ----------

    private fun widgetUnit() = (resources.displayMetrics.widthPixels - dp(20)) / 2

    fun todayView(): View {
        val rv = RecyclerView(this)
        val glm = GridLayoutManager(this, 2)
        glm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = if (store.widgets.getOrNull(position)?.size == 0) 1 else 2
        }
        rv.layoutManager = glm
        rv.setPadding(dp(10), dp(8), dp(10), dp(8))
        rv.clipToPadding = false
        rv.adapter = ViewAdapter(this, store.widgets.size, 0) { widgetCell(store.widgets[it]) }
        val helper = ItemTouchHelper(object : ItemTouchHelper.Callback() {
            override fun getMovementFlags(r: RecyclerView, vh: RecyclerView.ViewHolder): Int {
                if (!editMode) return 0
                val dirs = ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
                return ItemTouchHelper.Callback.makeMovementFlags(dirs, 0)
            }
            override fun isLongPressDragEnabled() = true
            override fun isItemViewSwipeEnabled() = false
            override fun onMove(r: RecyclerView, vh: RecyclerView.ViewHolder, t: RecyclerView.ViewHolder): Boolean {
                val from = vh.bindingAdapterPosition
                val to = t.bindingAdapterPosition
                if (from < 0 || to < 0 || from >= store.widgets.size || to >= store.widgets.size) return false
                val moved = store.widgets.removeAt(from)
                store.widgets.add(to, moved)
                r.adapter?.notifyItemMoved(from, to)
                return true
            }
            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {}
            override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, state: Int) {
                super.onSelectedChanged(vh, state)
                if (state == ItemTouchHelper.ACTION_STATE_DRAG) vh?.itemView?.springScale(1.05f, 1500f, 0.6f)
            }
            override fun clearView(r: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(r, vh)
                vh.itemView.springScale(1f, 1500f, 0.6f)
                store.saveWidgets()
            }
        })
        helper.attachToRecyclerView(rv)

        val fl = FrameLayout(this)
        fl.addView(rv, FrameLayout.LayoutParams(-1, -1))
        if (store.widgets.isEmpty()) {
            fl.addView(TextView(this).apply {
                text = "Belum ada widget.\nMasuk mode edit, lalu ketuk \u201C+ Widget\u201D."
                setTextColor(0xCCFFFFFF.toInt())
                textSize = 15f
                gravity = Gravity.CENTER
            }, FrameLayout.LayoutParams(-1, -1))
        }
        return fl
    }

    private fun widgetCell(w: WidgetEntry): View {
        val u = widgetUnit()
        val h = if (w.size == 2) u * 2 - dp(12) else u - dp(12)
        val frame = FrameLayout(this)
        frame.layoutParams = ViewGroup.LayoutParams(-1, -2)
        frame.addView(buildWidget(this, w), FrameLayout.LayoutParams(-1, h).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) })
        if (editMode) {
            frame.addView(minusBadge { confirmRemoveWidget(w) }, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP or Gravity.START))
            jiggle(frame, 0.8f)
        }
        frame.setOnClickListener { if (editMode) sizeDialog(w) else widgetTap(w) }
        frame.setOnLongClickListener { if (editMode) false else { widgetMenu(w); true } }
        return frame
    }

    private fun widgetTap(w: WidgetEntry) {
        when (w.type) {
            "photo" -> { pendingPhoto = w; photoPick.launch(arrayOf("image/*")) }
            "weather" -> if (!Weather.hasPermission(this)) locPerm.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }

    private fun onPhotoPicked(uri: Uri?) {
        val w = pendingPhoto ?: return
        pendingPhoto = null
        if (uri == null) return
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
            // Tidak semua penyedia mendukung izin persisten.
        }
        w.data = uri.toString()
        store.saveWidgets()
        rebuild()
    }

    private fun widgetMenu(w: WidgetEntry) {
        AlertDialog.Builder(this)
            .setTitle("Widget " + widgetName(w.type))
            .setItems(arrayOf("Ubah ukuran", "Hapus widget", "Edit layar utama")) { _, which ->
                when (which) {
                    0 -> sizeDialog(w)
                    1 -> { store.widgets.remove(w); store.saveWidgets(); rebuild() }
                    2 -> setEdit(true)
                }
            }
            .show()
    }

    private fun sizeDialog(w: WidgetEntry) {
        val names = Array(3) { (if (w.size == it) "\u2713 " else "") + SIZE_NAMES[it] }
        AlertDialog.Builder(this)
            .setTitle("Ukuran widget " + widgetName(w.type))
            .setItems(names) { _, i ->
                w.size = i
                store.saveWidgets()
                rebuild()
            }
            .show()
    }

    private fun confirmRemoveWidget(w: WidgetEntry) {
        AlertDialog.Builder(this)
            .setTitle("Widget " + widgetName(w.type))
            .setPositiveButton("Hapus") { _, _ -> store.widgets.remove(w); store.saveWidgets(); rebuild() }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun addWidgetDialog() {
        AlertDialog.Builder(this)
            .setTitle("Tambah widget")
            .setItems(WIDGET_NAMES) { _, ti ->
                AlertDialog.Builder(this)
                    .setTitle("Ukuran " + WIDGET_NAMES[ti])
                    .setItems(SIZE_NAMES) { _, si ->
                        store.widgets.add(WidgetEntry(System.currentTimeMillis().toString(), WIDGET_TYPES[ti], si))
                        store.saveWidgets()
                        rebuild()
                        pager.setCurrentItem(TODAY, true)
                    }
                    .show()
            }
            .show()
    }

    // ---------- Dialog ----------

    // Latar gelap tembus pandang + blur (Android 12+), mirip tampilan iOS.
    private fun styleDialog(d: Dialog) {
        val w = d.window ?: return
        w.setLayout(-1, -1)
        w.setBackgroundDrawable(ColorDrawable(0x88111114.toInt()))
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        if (store.blur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            w.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            val lp = w.attributes
            lp.blurBehindRadius = 50
            w.attributes = lp
        }
    }

    private fun newDialog(): Dialog = Dialog(this, android.R.style.Theme_Translucent_NoTitleBar)

    // Animasi buka: memudar + membesar halus.
    private fun animateIn(v: View) {
        v.alpha = 0f
        v.scaleX = 0.92f
        v.scaleY = 0.92f
        v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(DecelerateInterpolator()).start()
    }

    // Folder ala iPhone: nama di atas, panel membulat tembus pandang, 3x3 ikon per halaman.
    private fun openFolder(f: FolderEntry) {
        dlg?.dismiss()
        val d = newDialog()
        val pages = f.apps.chunked(9)
        val rowsOnPage = if (pages.size > 1) 3 else (f.apps.size + 2) / 3
        val vp = ViewPager2(this)
        vp.adapter = FolderPagerAdapter(this, f, pages)
        val fdots = DotsView(this)
        fdots.pageCount = pages.size
        vp.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) { fdots.pageIndex = position }
        })

        val name = EditText(this).apply {
            setText(f.name)
            setTextColor(Color.WHITE)
            textSize = 26f
            gravity = Gravity.CENTER
            setSingleLine()
            background = null
            setTypeface(typeface, Typeface.BOLD)
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(16), dp(12), dp(12))
            background = GradientDrawable().apply { cornerRadius = dp(38).toFloat(); setColor(0x66FFFFFF) }
            isClickable = true
        }
        panel.addView(vp, LinearLayout.LayoutParams(-1, rowsOnPage * dp(100)))
        if (pages.size > 1) panel.addView(fdots, LinearLayout.LayoutParams(-1, dp(20)))

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(name, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        box.addView(panel, LinearLayout.LayoutParams(-1, -2))

        val root = FrameLayout(this)
        root.setOnClickListener { d.dismiss() }
        root.addView(box, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply {
            setMargins(dp(24), dp(60), dp(24), dp(60))
        })
        d.setContentView(root)
        styleDialog(d)
        d.setOnDismissListener {
            val n = name.text.toString().trim()
            if (n.isNotEmpty() && n != f.name && store.entries.contains(f)) {
                f.name = n
                store.save()
                rebuild()
            }
            if (dlg === d) dlg = null
        }
        dlg = d
        d.show()
        box.scaleX = 0.8f
        box.scaleY = 0.8f
        box.alpha = 0f
        box.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(260).setInterpolator(OvershootInterpolator(1.1f)).start()
    }

    // ---------- Pustaka Aplikasi (ala iOS 18) ----------

    fun libraryView(): View {
        val sections = ArrayList<Pair<String, List<AppItem>>>()
        val vis = repo.apps.filter { it.key !in store.libHidden }
        val top = store.topLaunched(vis, 4)
        if (top.isNotEmpty()) sections.add(Pair("Disarankan", top))
        val recent = vis.sortedByDescending { it.info.firstInstallTime }.take(4)
        if (recent.isNotEmpty()) sections.add(Pair("Baru Ditambahkan", recent))
        val groups = vis.groupBy { groupName(it) }.entries
            .sortedWith(compareBy({ it.key == "Lainnya" }, { it.key }))
        for (g in groups) sections.add(Pair(g.key, g.value))
        sections.add(Pair("Tersembunyi", repo.apps.filter { it.key in store.libHidden }))

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), 0) }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val search = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(11), dp(16), dp(11))
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0x40FFFFFF) }
            setOnClickListener { showAlphaList() }
            springPress()
        }
        search.addView(ImageView(this).apply { setImageResource(R.drawable.ic_search); imageAlpha = 204 }, LinearLayout.LayoutParams(dp(18), dp(18)))
        search.addView(TextView(this).apply {
            text = "Pustaka Aplikasi"
            textSize = 15f
            setTextColor(0xCCFFFFFF.toInt())
        }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
        val gear = TextView(this).apply {
            text = "\u2699"
            textSize = 24f
            setTextColor(Color.WHITE)
            setPadding(dp(14), 0, dp(4), 0)
            setOnClickListener { showSettings() }
        }
        head.addView(search, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(gear, LinearLayout.LayoutParams(-2, -2))
        col.addView(head, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        val rv = RecyclerView(this)
        rv.layoutManager = GridLayoutManager(this, 2)
        rv.adapter = ViewAdapter(this, sections.size, 0) { card(sections[it].first, sections[it].second) }
        col.addView(rv, LinearLayout.LayoutParams(-1, 0, 1f))
        return col
    }

    private fun ghost(size: Int): View = View(this).apply {
        background = GradientDrawable().apply { cornerRadius = size * 0.2237f; setColor(0x26FFFFFF) }
    }

    // Kartu kategori: 3 ikon penuh + 1 kelompok mini 2x2 (ketuk untuk membuka seluruh kategori).
    private fun card(title: String, apps: List<AppItem>): View {
        val itemW = (resources.displayMetrics.widthPixels - dp(32)) / 2
        val panelW = itemW - dp(16)
        val slot = (panelW - dp(20)) / 2
        val iconSz = slot - dp(10)

        val slots = ArrayList<View>()
        if (apps.isEmpty()) {
            // Kartu kosong (mis. "Tersembunyi"): kotak-kotak samar seperti iOS.
            repeat(3) {
                slots.add(FrameLayout(this).apply {
                    addView(ghost(iconSz), FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER))
                })
            }
            val mini = iconSz / 2 - dp(2)
            val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            for (r in 0 until 2) {
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                for (c in 0 until 2) {
                    row.addView(ghost(mini), LinearLayout.LayoutParams(mini, mini).apply { setMargins(dp(1), dp(1), dp(1), dp(1)) })
                }
                grid.addView(row)
            }
            slots.add(FrameLayout(this).apply { addView(grid, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)) })
        } else {
            val lead = if (apps.size <= 4) apps else apps.take(3)
            for (a in lead) slots.add(iconSlot(a, slot, iconSz))
            if (apps.size > 4) slots.add(clusterSlot(apps.drop(3), slot, iconSz, title))
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(0x40FFFFFF) }
            setOnClickListener {
                if (apps.isEmpty()) Toast.makeText(context, "Belum ada aplikasi tersembunyi", Toast.LENGTH_SHORT).show()
                else showList(title, apps)
            }
        }
        for (r in 0 until 2) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until 2) {
                val i = r * 2 + c
                row.addView(if (i < slots.size) slots[i] else View(this), LinearLayout.LayoutParams(slot, slot))
            }
            panel.addView(row, LinearLayout.LayoutParams(-2, -2))
        }
        val tv = TextView(this).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 12f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            addView(panel, LinearLayout.LayoutParams(panelW, -2))
            addView(tv, LinearLayout.LayoutParams(panelW, -2).apply { topMargin = dp(4) })
            springPress()
        }
    }

    private fun iconSlot(app: AppItem, slot: Int, iconSz: Int): View {
        val fl = FrameLayout(this)
        fl.addView(ImageView(this).apply { setImageBitmap(repo.icon(app)) }, FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER))
        fl.setOnClickListener { repo.launch(app, fl) }
        fl.setOnLongClickListener { showMenu(fl, app, null); true }
        return fl
    }

    private fun clusterSlot(apps: List<AppItem>, slot: Int, iconSz: Int, title: String): View {
        val fl = FrameLayout(this)
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val mini = iconSz / 2 - dp(2)
        val four = apps.take(4)
        for (r in 0 until 2) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until 2) {
                val i = r * 2 + c
                if (i < four.size) {
                    row.addView(ImageView(this).apply { setImageBitmap(repo.icon(four[i])) },
                        LinearLayout.LayoutParams(mini, mini).apply { setMargins(dp(1), dp(1), dp(1), dp(1)) })
                } else {
                    row.addView(View(this), LinearLayout.LayoutParams(mini, mini).apply { setMargins(dp(1), dp(1), dp(1), dp(1)) })
                }
            }
            grid.addView(row)
        }
        fl.addView(grid, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        fl.setOnClickListener { showList(title, apps) }
        return fl
    }

    // Pencarian Pustaka Aplikasi: daftar A-Z dengan ikon dan nama, difilter langsung saat mengetik.
    private fun showAlphaList() {
        dlg?.dismiss()
        val d = newDialog()
        val rv = RecyclerView(this)
        rv.layoutManager = LinearLayoutManager(this)
        fun fill(q: String) {
            val items = ArrayList<Any>()
            var last = ""
            for (a in repo.apps) {
                if (q.isNotEmpty() && !a.label.contains(q, true)) continue
                val first = a.label.take(1).uppercase()
                val ch = if (first.isNotEmpty() && first[0].isLetter()) first else "#"
                if (ch != last) { items.add(ch); last = ch }
                items.add(a)
            }
            rv.adapter = ViewAdapter(this, items.size, 0) { i ->
                val x = items[i]
                if (x is AppItem) listRow(x) else headerRow(x.toString())
            }
        }
        fill("")
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(56), dp(16), 0) }
        col.addView(EditText(this).apply {
            hint = "Pustaka Aplikasi"
            setTextColor(Color.WHITE)
            setHintTextColor(0x99FFFFFF.toInt())
            setSingleLine()
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0x40FFFFFF) }
            doOnTextChanged { t, _, _, _ -> fill(t.toString()) }
            requestFocus()
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        col.addView(rv, LinearLayout.LayoutParams(-1, 0, 1f))
        d.setContentView(col)
        styleDialog(d)
        d.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        )
        d.setOnDismissListener { if (dlg === d) dlg = null }
        dlg = d
        d.show()
        animateIn(col)
    }

    private fun headerRow(t: String): View = TextView(this).apply {
        text = t
        textSize = 14f
        setTextColor(0x99FFFFFF.toInt())
        setPadding(dp(4), dp(14), dp(4), dp(4))
    }

    private fun listRow(app: AppItem): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(8), dp(4), dp(8))
        addView(ImageView(context).apply { setImageBitmap(repo.icon(app)) }, LinearLayout.LayoutParams(dp(44), dp(44)))
        addView(TextView(context).apply {
            text = app.label
            textSize = 17f
            setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(-1, -2).apply { leftMargin = dp(14) })
        setOnClickListener { repo.launch(app, this) }
        setOnLongClickListener { showMenu(this, app, null); true }
    }

    // title == null berarti mode pencarian (Spotlight).
    fun showList(title: String?, apps: List<AppItem>) {
        dlg?.dismiss()
        val d = newDialog()
        val rv = RecyclerView(this)
        rv.layoutManager = GridLayoutManager(this, cols)
        fun fill(l: List<AppItem>) { rv.adapter = ViewAdapter(this@MainActivity, l.size, 0) { cell(l[it]) } }
        fill(apps)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(56), dp(16), 0) }
        if (title == null) {
            col.addView(EditText(this).apply {
                hint = "Telusuri aplikasi"
                setTextColor(Color.WHITE)
                setHintTextColor(0x99FFFFFF.toInt())
                setSingleLine()
                setPadding(dp(16), dp(10), dp(16), dp(10))
                background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0x40FFFFFF) }
                doOnTextChanged { t, _, _, _ -> fill(apps.filter { it.label.contains(t.toString(), true) }) }
                requestFocus()
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        } else {
            col.addView(TextView(this).apply {
                text = title; textSize = 24f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        col.addView(rv, LinearLayout.LayoutParams(-1, 0, 1f))
        d.setContentView(col)
        styleDialog(d)
        var mode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        if (title == null) mode = mode or WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        d.window?.setSoftInputMode(mode)
        d.setOnDismissListener { if (dlg === d) dlg = null }
        dlg = d
        d.show()
        animateIn(col)
    }

    // ---------- Pengaturan ----------

    private fun applySettings() {
        repo.setIconDp(iconDp)
        repo.clearCache()
        buildDock()
        rebuild()
    }

    private fun showSettings() {
        dlg?.dismiss()
        val d = newDialog()
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        fun row(title: String, value: () -> String, tap: () -> Unit) {
            val t = TextView(this)
            t.text = title
            t.textSize = 16f
            t.setTextColor(Color.WHITE)
            val v = TextView(this)
            v.text = value()
            v.textSize = 15f
            v.setTextColor(0xCCFFFFFF.toInt())
            val r = LinearLayout(this)
            r.orientation = LinearLayout.HORIZONTAL
            r.gravity = Gravity.CENTER_VERTICAL
            r.setPadding(dp(8), dp(14), dp(8), dp(14))
            r.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(v, LinearLayout.LayoutParams(-2, -2))
            r.setOnClickListener { tap(); v.text = value() }
            list.addView(r, LinearLayout.LayoutParams(-1, -2))
        }

        row("Tampilan ikon", { arrayOf("Terang", "Gelap", "Berwarna", "Otomatis")[store.iconStyle] }) {
            store.iconStyle = (store.iconStyle + 1) % 4
            repo.style = resolvedStyle()
            applySettings()
        }
        row("Warna tint (mode Berwarna)", { TINT_NAMES[store.tintIdx] }) {
            store.tintIdx = (store.tintIdx + 1) % TINTS.size
            repo.tint = TINTS[store.tintIdx]
            applySettings()
        }
        row("Ukuran ikon", { arrayOf("Kecil", "Sedang", "Besar (tanpa nama)")[store.iconSize] }) {
            store.iconSize = (store.iconSize + 1) % 3
            applySettings()
        }
        row("Nama aplikasi", { if (store.showLabels) "Tampil" else "Sembunyi" }) {
            store.showLabels = !store.showLabels
            applySettings()
        }
        row("Kolom layar utama", { store.cols.toString() }) {
            store.cols = if (store.cols == 4) 5 else 4
            applySettings()
        }
        row("Aplikasi baru", { if (store.newToLibrary) "Pustaka saja" else "Layar utama" }) {
            store.newToLibrary = !store.newToLibrary
        }
        row("Blur latar", { if (store.blur) "Aktif" else "Mati" }) {
            store.blur = !store.blur
        }
        row("Atur ulang layar utama", { "\u203A" }) {
            AlertDialog.Builder(this)
                .setTitle("Atur ulang layar utama?")
                .setMessage("Folder, urutan ikon, dock, dan aplikasi tersembunyi akan dikembalikan ke awal.")
                .setPositiveButton("Atur ulang") { _, _ ->
                    store.reset()
                    d.dismiss()
                    refresh()
                }
                .setNegativeButton("Batal", null)
                .show()
        }
        row("Jadikan launcher default", { "\u203A" }) {
            try { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) } catch (e: Exception) { }
        }
        row("Versi", { VERSION }) { }

        val title = TextView(this).apply {
            text = "Pengaturan Launcher"
            textSize = 22f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(8), dp(4), dp(8), dp(8))
        }
        val scroll = ScrollView(this)
        scroll.addView(list)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(16), dp(14), dp(12))
            background = GradientDrawable().apply { cornerRadius = dp(28).toFloat(); setColor(0x66FFFFFF) }
            isClickable = true
        }
        panel.addView(title)
        panel.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        val root = FrameLayout(this)
        root.setOnClickListener { d.dismiss() }
        root.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply {
            setMargins(dp(20), dp(60), dp(20), dp(60))
        })
        d.setContentView(root)
        styleDialog(d)
        d.setOnDismissListener { if (dlg === d) dlg = null }
        dlg = d
        d.show()
        animateIn(panel)
    }
}

// rows > 0: tinggi baris = tinggi parent / rows (grid halaman home). rows == 0: wrap_content.
class ViewAdapter(private val ctx: Context, private val n: Int, private val rows: Int, private val make: (Int) -> View) :
    RecyclerView.Adapter<ViewAdapter.H>() {
    class H(v: FrameLayout) : RecyclerView.ViewHolder(v)
    override fun getItemCount() = n
    override fun onCreateViewHolder(p: ViewGroup, t: Int): H {
        val fallback = (100 * ctx.resources.displayMetrics.density).toInt()
        val h = if (rows == 0) -2 else if (p.height > 0) p.height / rows else fallback
        return H(FrameLayout(ctx).apply { layoutParams = RecyclerView.LayoutParams(-1, h) })
    }
    override fun onBindViewHolder(h: H, i: Int) {
        (h.itemView as FrameLayout).apply { removeAllViews(); addView(make(i)) }
    }
}

// Posisi 0 = Tampilan Hari Ini (widget), 1..pageCount = halaman utama, terakhir = Pustaka Aplikasi.
class PagerAdapter(private val a: MainActivity, private val pageCount: Int) :
    RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private class H(v: View) : RecyclerView.ViewHolder(v)
    override fun getItemCount() = pageCount + 2
    override fun getItemViewType(position: Int) = when {
        position == 0 -> 2
        position <= pageCount -> 0
        else -> 1
    }
    override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder {
        val v: View = when (type) {
            0 -> a.pageView()
            1 -> a.libraryView()
            else -> a.todayView()
        }
        v.layoutParams = ViewGroup.LayoutParams(-1, -1)
        return H(v)
    }
    override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
        if (position in 1..pageCount) {
            val rv = h.itemView as RecyclerView
            val pg = position - 1
            rv.tag = pg
            val start = pg * a.page
            val n = (a.store.entries.size - start).coerceIn(0, a.page)
            rv.adapter = ViewAdapter(a, n, MainActivity.ROWS) { a.entryCell(a.store.entries[start + it]) }
        }
    }
}

// Halaman-halaman isi folder (3 kolom, 9 ikon per halaman).
class FolderPagerAdapter(private val a: MainActivity, private val f: FolderEntry, private val pages: List<List<AppItem>>) :
    RecyclerView.Adapter<FolderPagerAdapter.FH>() {
    class FH(v: RecyclerView) : RecyclerView.ViewHolder(v)
    override fun getItemCount() = pages.size
    override fun onCreateViewHolder(p: ViewGroup, t: Int): FH {
        val rv = RecyclerView(a)
        rv.layoutManager = object : GridLayoutManager(a, 3) {
            override fun canScrollVertically() = false
        }
        rv.layoutParams = ViewGroup.LayoutParams(-1, -1)
        return FH(rv)
    }
    override fun onBindViewHolder(h: FH, i: Int) {
        val l = pages[i]
        (h.itemView as RecyclerView).adapter = ViewAdapter(a, l.size, 0) { a.cell(l[it], true, f, true) }
    }
}

class DotsView(c: Context) : View(c) {
    var pageCount = 0; set(v) { field = v; invalidate() }
    var pageIndex = 0; set(v) { field = v; invalidate() }
    var pill = false; set(v) { field = v; invalidate() } // kapsul tembus pandang di belakang titik (mode edit)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        if (pageCount <= 0) return
        val r = resources.displayMetrics.density * 3
        val gap = r * 5
        val total = (pageCount - 1) * gap
        val x0 = (width - total) / 2f
        if (pill) {
            p.color = 0x33FFFFFF
            canvas.drawRoundRect(x0 - r * 3, height / 2f - r * 2.6f, x0 + total + r * 3, height / 2f + r * 2.6f, r * 3, r * 3, p)
        }
        for (i in 0 until pageCount) {
            p.color = if (i == pageIndex) Color.WHITE else 0x66FFFFFF
            canvas.drawCircle(x0 + i * gap, height / 2f, r, p)
        }
    }
}
