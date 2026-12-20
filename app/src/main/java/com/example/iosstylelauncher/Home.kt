package com.example.iosstylelauncher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

sealed class Entry
class AppEntry(val app: AppItem) : Entry()
class FolderEntry(var name: String, val apps: MutableList<AppItem>) : Entry()

// Menyimpan susunan layar utama, dock, aplikasi tersembunyi, hitungan buka, dan pengaturan.
class HomeStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("home_layout", Context.MODE_PRIVATE)
    val entries = mutableListOf<Entry>()
    val dock = mutableListOf<AppItem>()
    val hidden = HashSet<String>()
    val libHidden = HashSet<String>() // disembunyikan di Pustaka Aplikasi (kartu "Tersembunyi")
    val widgets = mutableListOf<WidgetEntry>()
    private val counts = HashMap<String, Int>()
    private var knownKeys: List<String> = emptyList()

    // ---- Pengaturan ----
    var iconStyle: Int
        get() = sp.getInt("style", 0)
        set(v) { sp.edit().putInt("style", v).apply() }
    var iconSize: Int // 0 kecil, 1 sedang, 2 besar
        get() = sp.getInt("size", 1)
        set(v) { sp.edit().putInt("size", v).apply() }
    var showLabels: Boolean
        get() = sp.getBoolean("labels", true)
        set(v) { sp.edit().putBoolean("labels", v).apply() }
    var cols: Int
        get() = sp.getInt("cols", 4)
        set(v) { sp.edit().putInt("cols", v).apply() }
    var newToLibrary: Boolean
        get() = sp.getBoolean("newlib", false)
        set(v) { sp.edit().putBoolean("newlib", v).apply() }
    var tintIdx: Int
        get() = sp.getInt("tint", 0).coerceIn(0, TINTS.size - 1)
        set(v) { sp.edit().putInt("tint", v).apply() }
    var blur: Boolean
        get() = sp.getBoolean("blur", true)
        set(v) { sp.edit().putBoolean("blur", v).apply() }

    init {
        try {
            val o = JSONObject(sp.getString("counts", null) ?: "{}")
            val it = o.keys()
            while (it.hasNext()) {
                val k = it.next()
                counts[k] = o.getInt(k)
            }
        } catch (e: Exception) {
            counts.clear()
        }
        try {
            val h = sp.getString("hidden", null)
            if (h != null) {
                val arr = JSONArray(h)
                for (i in 0 until arr.length()) hidden.add(arr.getString(i))
            }
        } catch (e: Exception) {
            hidden.clear()
        }
        try {
            val h = sp.getString("libhidden", null)
            if (h != null) {
                val arr = JSONArray(h)
                for (i in 0 until arr.length()) libHidden.add(arr.getString(i))
            }
        } catch (e: Exception) {
            libHidden.clear()
        }
        loadWidgets()
    }

    private fun loadWidgets() {
        val s = sp.getString("widgets", null)
        if (s == null) {
            widgets.add(WidgetEntry("w1", "clock", 0))
            widgets.add(WidgetEntry("w2", "calendar", 0))
            widgets.add(WidgetEntry("w3", "weather", 1))
            widgets.add(WidgetEntry("w4", "battery", 0))
            widgets.add(WidgetEntry("w5", "photo", 0))
            saveWidgets()
            return
        }
        try {
            val arr = JSONArray(s)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                widgets.add(WidgetEntry(o.getString("i"), o.getString("t"), o.getInt("s").coerceIn(0, 2), o.optString("d", "")))
            }
        } catch (e: Exception) {
            widgets.clear()
        }
    }

    fun saveWidgets() {
        val arr = JSONArray()
        for (w in widgets) {
            arr.put(JSONObject().put("i", w.id).put("t", w.type).put("s", w.size).put("d", w.data))
        }
        sp.edit().putString("widgets", arr.toString()).apply()
    }

    fun setLibHidden(key: String, on: Boolean) {
        if (on) libHidden.add(key) else libHidden.remove(key)
        val arr = JSONArray()
        for (k in libHidden) arr.put(k)
        sp.edit().putString("libhidden", arr.toString()).apply()
    }

    fun bump(key: String) {
        counts[key] = (counts[key] ?: 0) + 1
        val o = JSONObject()
        for ((k, v) in counts) o.put(k, v)
        sp.edit().putString("counts", o.toString()).apply()
    }

    // Aplikasi yang paling sering dibuka (untuk kartu "Disarankan").
    fun topLaunched(all: List<AppItem>, n: Int): List<AppItem> =
        all.filter { (counts[it.key] ?: 0) > 0 }.sortedByDescending { counts[it.key] ?: 0 }.take(n)

    // Cocokkan susunan tersimpan dengan aplikasi yang terpasang saat ini.
    fun sync(all: List<AppItem>, defaultDock: () -> List<AppItem>) {
        val byKey = all.associateBy { it.key }
        val used = HashSet<String>()
        entries.clear()
        dock.clear()

        fun grab(k: String): AppItem? {
            val a = byKey[k] ?: return null
            return if (used.add(k)) a else null
        }

        val savedDock = sp.getString("dock", null)
        if (savedDock != null) {
            try {
                val arr = JSONArray(savedDock)
                for (i in 0 until arr.length()) {
                    val a = grab(arr.getString(i))
                    if (a != null) dock.add(a)
                }
            } catch (e: Exception) {
                dock.clear(); used.clear()
            }
        } else {
            for (d in defaultDock()) {
                val a = grab(d.key)
                if (a != null) dock.add(a)
            }
        }
        val dockKeys = HashSet<String>(used)

        val saved = sp.getString("layout", null)
        if (saved != null) {
            try {
                val arr = JSONArray(saved)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    if (o.getString("t") == "a") {
                        val a = grab(o.getString("c"))
                        if (a != null) entries.add(AppEntry(a))
                    } else {
                        val ks = o.getJSONArray("c")
                        val list = mutableListOf<AppItem>()
                        for (j in 0 until ks.length()) {
                            val a = grab(ks.getString(j))
                            if (a != null) list.add(a)
                        }
                        if (list.size >= 2) entries.add(FolderEntry(o.optString("n", "Folder"), list))
                        else if (list.size == 1) entries.add(AppEntry(list[0]))
                    }
                }
            } catch (e: Exception) {
                entries.clear(); used.clear(); used.addAll(dockKeys)
            }
        }

        // Aplikasi yang sudah dikenal sebelumnya (null = peluncuran pertama).
        var known: Set<String>? = null
        val knownStr = sp.getString("known", null)
        if (knownStr != null) {
            try {
                val arr = JSONArray(knownStr)
                val s = HashSet<String>()
                for (i in 0 until arr.length()) s.add(arr.getString(i))
                known = s
            } catch (e: Exception) {
                known = null
            }
        }

        // Aplikasi baru: ke layar utama, atau hanya ke Pustaka Aplikasi sesuai pengaturan.
        for (a in all) {
            if (a.key in used) continue
            if (a.key in hidden) continue
            if (known != null && a.key !in known && newToLibrary) {
                hidden.add(a.key)
                continue
            }
            used.add(a.key)
            entries.add(AppEntry(a))
        }
        knownKeys = all.map { it.key }
        save()
    }

    fun save() {
        val arr = JSONArray()
        for (e in entries) {
            val o = JSONObject()
            when (e) {
                is AppEntry -> { o.put("t", "a"); o.put("c", e.app.key) }
                is FolderEntry -> {
                    o.put("t", "f"); o.put("n", e.name)
                    val ks = JSONArray()
                    for (a in e.apps) ks.put(a.key)
                    o.put("c", ks)
                }
            }
            arr.put(o)
        }
        val d = JSONArray()
        for (a in dock) d.put(a.key)
        val h = JSONArray()
        for (k in hidden) h.put(k)
        val kn = JSONArray()
        for (k in knownKeys) kn.put(k)
        sp.edit()
            .putString("layout", arr.toString())
            .putString("dock", d.toString())
            .putString("hidden", h.toString())
            .putString("known", kn.toString())
            .apply()
    }

    fun reset() {
        hidden.clear()
        sp.edit().remove("layout").remove("dock").remove("hidden").remove("known").apply()
    }

    // Keluarkan aplikasi dari layar utama / folder.
    fun detach(app: AppItem) {
        val it = entries.listIterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e is AppEntry && e.app.key == app.key) {
                it.remove()
            } else if (e is FolderEntry && e.apps.any { a -> a.key == app.key }) {
                e.apps.removeAll { a -> a.key == app.key }
                if (e.apps.size <= 1) {
                    it.remove()
                    for (a in e.apps) it.add(AppEntry(a))
                }
            }
        }
    }

    // Sembunyikan dari layar utama (tetap ada di Pustaka Aplikasi).
    fun hide(app: AppItem) {
        detach(app)
        dock.removeAll { it.key == app.key }
        hidden.add(app.key)
        save()
    }

    fun unhide(app: AppItem) {
        if (hidden.remove(app.key)) {
            entries.add(AppEntry(app))
            save()
        }
    }
}
