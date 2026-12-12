package com.geg.store

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Um app listado em apps.json. */
data class AppEntry(val name: String, val repo: String, val pkg: String = "", val icon: String = "")

/** Última release do GitHub que contém um .apk. */
data class Release(val tag: String, val publicUrl: String, val apiUrl: String, val size: Long)

class MainActivity : Activity() {

    companion object {
        // Lista de apps buscada daqui (editar apps.json no GitHub não exige recompilar a loja).
        val OWNERS = listOf("geg-labs", "gabrielescorelguerra")
        const val APPS_URL = "https://raw.githubusercontent.com/geg-labs/geg-store/main/apps.json"
    }

    private val ui = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(4)
    private val apps = mutableListOf<AppEntry>()
    private val releases = mutableMapOf<String, Release?>()   // chave = package
    private val errors = mutableMapOf<String, String>()
    private val icons = mutableMapOf<String, Drawable>()      // ícones baixados do repo
    private val iconTried = mutableSetOf<String>()
    private val progress = mutableMapOf<String, Int>()        // -1 = indeterminado
    private lateinit var adapter: Adapter
    private val prefs by lazy { getSharedPreferences("store", MODE_PRIVATE) }
    private val token get() = prefs.getString("token", "").orEmpty()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "GEG Store"
        adapter = Adapter()
        val dp = resources.displayMetrics.density
        // desenha por baixo da barra de status (o cabeçalho em gradiente ocupa o topo)
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        val sbId = resources.getIdentifier("status_bar_height", "dimen", "android")
        val top = if (sbId > 0) resources.getDimensionPixelSize(sbId) else (24 * dp).toInt()
        val barH = (44 * dp).toInt()

        val root = FrameLayout(this)

        // 1) gradiente: barra (44) + 16 de respiro + 40 que os cartões sobrepõem
        val header = View(this)
        header.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(getColor(R.color.cabecalho_inicio), getColor(R.color.cabecalho_fim))
        )
        root.addView(header, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, top + (100 * dp).toInt()))

        // 2) lista: começa logo abaixo da barra; os cartões ficam sobre o gradiente
        val list = ListView(this)
        list.adapter = adapter
        list.divider = null
        list.selector = android.graphics.drawable.ColorDrawable(0)
        list.clipToPadding = false
        list.setPadding(0, (10 * dp).toInt(), 0, (24 * dp).toInt())
        val listLp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        listLp.topMargin = top + barH
        root.addView(list, listLp)

        // 3) barra: título + menu ⋮
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding((20 * dp).toInt(), top, (8 * dp).toInt(), 0)
        val titleView = TextView(this)
        titleView.text = "GEG Store"
        titleView.textSize = 24f
        titleView.typeface = Typeface.DEFAULT_BOLD
        titleView.setTextColor(Color.WHITE)
        bar.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val menuBtn = object : View(this) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            override fun onDraw(canvas: Canvas) {
                val cx = width / 2f
                val cy = height / 2f
                val r = 2f * dp
                val gap = 6f * dp
                canvas.drawCircle(cx, cy - gap, r, paint)
                canvas.drawCircle(cx, cy, r, paint)
                canvas.drawCircle(cx, cy + gap, r, paint)
            }
        }
        val tv = TypedValue()
        if (theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)) {
            menuBtn.setBackgroundResource(tv.resourceId)
        }
        menuBtn.contentDescription = "Menu"
        menuBtn.setOnClickListener { showMenu(it) }
        bar.addView(menuBtn, LinearLayout.LayoutParams(barH, barH))
        root.addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, top + barH))

        setContentView(root)
        reload()
    }

    override fun onResume() {
        super.onResume()
        if (apps.isNotEmpty()) adapter.notifyDataSetChanged() // reavalia o que foi instalado
    }

    private fun showMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Buscar novidades")
        popup.menu.add(0, 3, 1, "Escolher apps")
        popup.menu.add(0, 2, 2, "Token do GitHub (repos privados)")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) { 1 -> reload(); 2 -> askToken(); 3 -> pickApps() }
            true
        }
        popup.show()
    }

    private fun askToken() {
        val input = EditText(this).apply {
            setText(token); hint = "github_pat_..."
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this)
            .setTitle("Token do GitHub")
            .setMessage("Opcional. Só para repositórios privados (leitura de Contents).")
            .setView(input)
            .setPositiveButton("Salvar") { _, _ ->
                prefs.edit().putString("token", input.text.toString().trim()).apply(); reload()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun pickApps() {
        Toast.makeText(this, "Carregando repositórios…", Toast.LENGTH_SHORT).show()
        pool.execute {
            try {
                // com token: tudo que o usuário acessa (inclui privados e da organização); sem token: repos públicos de cada dono
                val names = mutableSetOf<String>()
                val urls = if (token.isNotEmpty())
                    listOf("https://api.github.com/user/repos?affiliation=owner,collaborator,organization_member&per_page=100")
                else OWNERS.map { "https://api.github.com/users/$it/repos?per_page=100" }
                for (base in urls) {
                    for (page in 1..3) {
                        val arr = JSONArray(httpText("$base&page=$page", token.ifEmpty { null }))
                        for (i in 0 until arr.length()) names.add(arr.getJSONObject(i).getString("full_name"))
                        if (arr.length() < 100) break
                    }
                }
                val repos = names.filter { n -> OWNERS.any { n.startsWith("$it/") } }.sorted()
                val fixed = apps.map { it.repo }.toSet()
                val sel = prefs.getStringSet("selected", emptySet()).orEmpty().toMutableSet()
                ui.post {
                    val checked = BooleanArray(repos.size) { repos[it] in sel }
                    AlertDialog.Builder(this)
                        .setTitle("Quais apps mostrar?")
                        .setMultiChoiceItems(repos.toTypedArray(), checked) { _, i, on ->
                            if (on) sel.add(repos[i]) else sel.remove(repos[i])
                        }
                        .setPositiveButton("OK") { _, _ ->
                            prefs.edit().putStringSet("selected", sel.filter { it !in fixed }.toSet()).apply(); reload()
                        }
                        .setNegativeButton("Cancelar", null)
                        .show()
                }
            } catch (e: Exception) {
                ui.post { Toast.makeText(this, "Erro: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }
    }

    // ---------- carregamento ----------

    private fun reload() {
        errors.clear()
        pool.execute {
            val list = try {
                parseApps(httpText(APPS_URL, null))
            } catch (e: Exception) {
                parseApps(assets.open("apps.json").bufferedReader().readText())
            }
            val chosen = prefs.getStringSet("selected", emptySet()).orEmpty()
                .filter { r -> list.none { it.repo == r } }.sorted()
                .map { AppEntry(it.substringAfter('/'), it) }
            val all = list + chosen
            ui.post { apps.clear(); apps.addAll(all); releases.clear(); adapter.notifyDataSetChanged() }
            all.forEach { app -> pool.execute { fetchRelease(app) } }
        }
    }

    private fun parseApps(json: String): List<AppEntry> {
        val arr = JSONArray(json)
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            AppEntry(o.getString("name"), o.getString("repo"), o.optString("package"), o.optString("icon"))
        }
    }

    private fun fetchRelease(app: AppEntry) {
        try {
            val arr = JSONArray(httpText("https://api.github.com/repos/${app.repo}/releases?per_page=10", token.ifEmpty { null }))
            var found: Release? = null
            for (i in 0 until arr.length()) {            // a mais recente que tenha .apk
                val r = arr.getJSONObject(i)
                if (r.optBoolean("draft")) continue
                val assets = r.getJSONArray("assets")
                for (j in 0 until assets.length()) {
                    val a: JSONObject = assets.getJSONObject(j)
                    if (a.getString("name").endsWith(".apk")) {
                        found = Release(r.getString("tag_name"), a.getString("browser_download_url"), a.getString("url"), a.optLong("size"))
                        break
                    }
                }
                if (found != null) break
            }
            ui.post {
                releases[app.repo] = found
                loadRemoteIcon(app)
                if (found == null) errors[app.repo] = "Nenhuma release com .apk"
                adapter.notifyDataSetChanged()
            }
        } catch (e: Exception) {
            ui.post { errors[app.repo] = "Erro: ${e.message}"; adapter.notifyDataSetChanged() }
        }
    }

    // ---------- HTTP ----------

    /** Segue redirects manualmente; o token só é enviado para api.github.com. */
    private fun open(url: String, auth: String?, accept: String?): HttpURLConnection {
        var u = url
        repeat(8) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15000; c.readTimeout = 30000
            c.setRequestProperty("User-Agent", "geg-store")
            if (accept != null) c.setRequestProperty("Accept", accept)
            if (auth != null && URL(u).host == "api.github.com") c.setRequestProperty("Authorization", "Bearer $auth")
            val code = c.responseCode
            if (code in 300..399) {
                u = URL(URL(u), c.getHeaderField("Location")).toString(); c.disconnect()
            } else {
                if (code !in 200..299) throw RuntimeException("HTTP $code")
                return c
            }
        }
        throw RuntimeException("redirects demais")
    }

    private fun httpText(url: String, auth: String?): String =
        open(url, auth, "application/vnd.github+json").inputStream.bufferedReader().use { it.readText() }

    // ---------- instalação ----------

    /** package do apps.json, ou o que a loja aprendeu ao baixar o APK. */
    private fun pkgOf(app: AppEntry) = app.pkg.ifEmpty { prefs.getString("pkg_${app.repo}", "").orEmpty() }

    private fun installedInfo(pkg: String) = if (pkg.isEmpty()) null else try {
        packageManager.getPackageInfo(pkg, 0)
    } catch (e: PackageManager.NameNotFoundException) { null }

    private fun state(app: AppEntry): String {
        val rel = releases[app.repo] ?: return "none"
        val info = installedInfo(pkgOf(app)) ?: return "install"
        // confirma instalação pendente (o usuário concluiu o instalador)
        prefs.getString("pending_${app.repo}", null)?.let { p ->
            val (tag, t) = p.split("|")
            if (info.lastUpdateTime > t.toLong()) {
                prefs.edit().putString("tag_${app.repo}", tag).remove("pending_${app.repo}").apply()
            }
        }
        val v = info.versionName.orEmpty()
        val same = v == rel.tag || v == rel.tag.removePrefix("v") || prefs.getString("tag_${app.repo}", null) == rel.tag
        return if (same) "ok" else "update"
    }

    private fun download(app: AppEntry) {
        val rel = releases[app.repo] ?: return
        if (!packageManager.canRequestPackageInstalls()) {
            Toast.makeText(this, "Permita instalar apps desta fonte e toque de novo", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        progress[app.repo] = -1; adapter.notifyDataSetChanged()
        pool.execute {
            try {
                val dir = File(cacheDir, "apks").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                val out = File(dir, app.repo.replace("/", "_") + ".apk")
                val t = token.ifEmpty { null }
                val c = if (t != null) open(rel.apiUrl, t, "application/octet-stream") else open(rel.publicUrl, null, null)
                val total = if (c.contentLengthLong > 0) c.contentLengthLong else rel.size
                var done = 0L; var last = -2
                c.inputStream.use { inp ->
                    out.outputStream().use { o ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = inp.read(buf); if (n < 0) break
                            o.write(buf, 0, n); done += n
                            val pct = if (total > 0) (done * 100 / total).toInt() else -1
                            if (pct != last) { last = pct; ui.post { progress[app.repo] = pct; adapter.notifyDataSetChanged() } }
                        }
                    }
                }
                packageManager.getPackageArchiveInfo(out.path, 0)?.packageName?.let {
                    prefs.edit().putString("pkg_${app.repo}", it).apply()
                }
                ui.post { progress.remove(app.repo); adapter.notifyDataSetChanged(); install(app, rel, out) }
            } catch (e: Exception) {
                ui.post {
                    progress.remove(app.repo); adapter.notifyDataSetChanged()
                    Toast.makeText(this, "Falha no download: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun install(app: AppEntry, rel: Release, file: File) {
        val last = installedInfo(pkgOf(app))?.lastUpdateTime ?: 0L
        prefs.edit().putString("pending_${app.repo}", "${rel.tag}|$last").apply()
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
    }

    /** Tenta o icon do apps.json, senão icon.png na raiz do repo (público). Falhou → letra colorida. */
    private fun loadRemoteIcon(app: AppEntry) {
        if (!iconTried.add(app.repo)) return
        pool.execute {
            val urls = listOfNotNull(app.icon.ifEmpty { null }, "https://raw.githubusercontent.com/${app.repo}/HEAD/icon.png")
            for (u in urls) {
                try {
                    val bmp = open(u, null, null).inputStream.use { BitmapFactory.decodeStream(it) } ?: continue
                    ui.post { icons[app.repo] = BitmapDrawable(resources, bmp); adapter.notifyDataSetChanged() }
                    return@execute
                } catch (e: Exception) { /* tenta o próximo */ }
            }
        }
    }

    // ---------- lista ----------

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = apps.size
        override fun getItem(i: Int) = apps[i]
        override fun getItemId(i: Int) = i.toLong()

        private val dp get() = resources.displayMetrics.density
        private fun px(v: Int) = (v * dp).toInt()
        private fun col(id: Int) = getColor(id)
        private fun shape(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = radius * dp }

        private fun iconView(app: AppEntry): View {
            val size = px(52)
            val drawable: Drawable? = try { packageManager.getApplicationIcon(pkgOf(app).ifEmpty { "-" }) }
                catch (e: Exception) { icons[app.repo] }
            val box = FrameLayout(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(size, size).also { it.rightMargin = px(14) }
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, 13 * dp) }
                }
                clipToOutline = true
            }
            if (drawable != null) {
                box.addView(ImageView(this@MainActivity).apply { setImageDrawable(drawable); scaleType = ImageView.ScaleType.FIT_CENTER })
            } else {
                val hue = ((app.name.hashCode() % 360) + 360) % 360
                box.background = shape(android.graphics.Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.55f, 0.80f)), 13)
                box.addView(TextView(this@MainActivity).apply {
                    text = app.name.firstOrNull()?.uppercase() ?: "?"
                    textSize = 22f; typeface = Typeface.DEFAULT_BOLD; setTextColor(0xFFFFFFFF.toInt()); gravity = Gravity.CENTER
                }, FrameLayout.LayoutParams(-1, -1))
            }
            return box
        }

        override fun getView(i: Int, convert: View?, parent: ViewGroup): View {
            val app = apps[i]
            val st = state(app)
            val rel = releases[app.repo]
            val installed = installedInfo(pkgOf(app))?.versionName
            val pr = progress[app.repo]

            val (status, statusColor) = when {
                pr != null -> (if (pr >= 0) "Baixando… $pr%" else "Preparando…") to col(R.color.primaria)
                errors[app.repo] != null -> errors[app.repo]!! to col(R.color.erro)
                !releases.containsKey(app.repo) -> "Carregando…" to col(R.color.texto_2)
                st == "install" -> "Não instalado · ${rel?.tag}" to col(R.color.texto_2)
                st == "update" -> "Nova versão ${rel?.tag} (instalada: $installed)" to col(R.color.primaria)
                st == "ok" -> "Atualizado · ${rel?.tag}" to col(R.color.primaria)
                else -> "Sem release" to col(R.color.texto_2)
            }

            val info = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            info.addView(TextView(this@MainActivity).apply {
                text = app.name; textSize = 16f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(col(R.color.texto)); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            })
            info.addView(TextView(this@MainActivity).apply {
                text = status; textSize = 13f; setTextColor(statusColor); setPadding(0, px(2), 0, 0)
            })
            if (pr != null) {
                info.addView(ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                    isIndeterminate = pr < 0; max = 100; progress = pr.coerceAtLeast(0)
                    progressTintList = android.content.res.ColorStateList.valueOf(col(R.color.primaria))
                    layoutParams = LinearLayout.LayoutParams(-1, px(6)).also { it.topMargin = px(8) }
                })
            }

            val enabled = pr == null && (st == "install" || st == "update")
            val label = when { pr != null -> "…"; st == "install" -> "Baixar"; st == "update" -> "Atualizar"; st == "ok" -> "Atualizado"; else -> "—" }
            val button = Button(this@MainActivity).apply {
                text = label; isAllCaps = false; textSize = 14f; typeface = Typeface.DEFAULT_BOLD
                stateListAnimator = null; minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
                setPadding(px(18), 0, px(18), 0)
                background = shape(if (enabled) col(R.color.primaria) else col(R.color.primaria_suave), 20)
                setTextColor(if (enabled) col(R.color.sobre_primaria) else col(R.color.sobre_primaria_suave))
                isEnabled = enabled
                if (enabled) setOnClickListener { download(app) }
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(40)).also { it.leftMargin = px(10) }
            }

            val card = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(px(14), px(14), px(14), px(14))
                background = shape(col(R.color.superficie), 18); elevation = 2 * dp
                addView(iconView(app)); addView(info); addView(button)
            }
            return FrameLayout(this@MainActivity).apply {
                setPadding(px(16), px(6), px(16), px(6)); addView(card)
            }
        }
    }
}
