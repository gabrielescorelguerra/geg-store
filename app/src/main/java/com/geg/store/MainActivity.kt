package com.geg.store

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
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
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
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
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Um app listado em apps.json. */
data class AppEntry(val name: String, val repo: String, val pkg: String = "", val icon: String = "")

/** Última release do GitHub que contém um .apk. */
data class Release(val tag: String, val publicUrl: String, val apiUrl: String, val size: Long)

/** Progresso de download: pct -1 = ainda sem tamanho conhecido. */
data class Prog(val pct: Int, val done: Long, val total: Long)

/** Lançada na thread de download quando o usuário toca em Cancelar. */
class Canceled : Exception()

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
    private val progress = mutableMapOf<String, Prog>()
    private val canceled = ConcurrentHashMap.newKeySet<String>() // downloads que o usuário cancelou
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
                if (found == null) errors[app.repo] = "Release sem APK"
                adapter.notifyDataSetChanged()
            }
        } catch (e: Exception) {
            ui.post { errors[app.repo] = describe(e); adapter.notifyDataSetChanged() }
        }
    }

    /** Repetir: baixa de novo se já há release; senão busca a release outra vez. */
    private fun retry(app: AppEntry) {
        if (releases[app.repo] != null) { download(app); return }
        errors.remove(app.repo); releases.remove(app.repo); adapter.notifyDataSetChanged()
        pool.execute { fetchRelease(app) }
    }

    /** Mensagem curta para o usuário (catálogo do DESIGN.md). */
    private fun describe(e: Exception, pct: Int = -1): String {
        val m = e.message.orEmpty()
        return when {
            e is java.net.UnknownHostException || e is java.net.ConnectException -> "Sem internet"
            e is java.net.SocketTimeoutException ->
                if (pct in 0..99) "Download parou em $pct% · tempo esgotado" else "Tempo esgotado"
            m == "HTTP 404" -> "Release não encontrada"
            m == "HTTP 403" || m == "HTTP 429" -> "Limite do GitHub atingido"
            m.startsWith("HTTP") -> "Erro $m"
            m.isNotEmpty() -> m
            else -> e.javaClass.simpleName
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
        errors.remove(app.repo); canceled.remove(app.repo)
        progress[app.repo] = Prog(-1, 0L, rel.size); adapter.notifyDataSetChanged()
        pool.execute {
            var last = -2
            try {
                val dir = File(cacheDir, "apks").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                val out = File(dir, app.repo.replace("/", "_") + ".apk")
                val t = token.ifEmpty { null }
                val c = if (t != null) open(rel.apiUrl, t, "application/octet-stream") else open(rel.publicUrl, null, null)
                val total = if (c.contentLengthLong > 0) c.contentLengthLong else rel.size
                var done = 0L
                c.inputStream.use { inp ->
                    out.outputStream().use { o ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (canceled.contains(app.repo)) throw Canceled()
                            val n = inp.read(buf); if (n < 0) break
                            o.write(buf, 0, n); done += n
                            val pct = if (total > 0) (done * 100 / total).toInt() else -1
                            if (pct != last) {
                                last = pct
                                val pg = Prog(pct, done, total)
                                ui.post { progress[app.repo] = pg; adapter.notifyDataSetChanged() }
                            }
                        }
                    }
                }
                val pkgInfo = packageManager.getPackageArchiveInfo(out.path, 0) ?: throw RuntimeException("APK inválido")
                prefs.edit().putString("pkg_${app.repo}", pkgInfo.packageName).apply()
                ui.post { progress.remove(app.repo); adapter.notifyDataSetChanged(); install(app, rel, out) }
            } catch (e: Canceled) {
                ui.post { progress.remove(app.repo); canceled.remove(app.repo); adapter.notifyDataSetChanged() }
            } catch (e: Exception) {
                val msg = describe(e, last)
                ui.post { progress.remove(app.repo); errors[app.repo] = msg; adapter.notifyDataSetChanged() }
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

    private val isDark get() =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun mbNum(bytes: Long) = String.format(Locale("pt", "BR"), "%.1f", bytes / 1048576.0)
    private fun mb(bytes: Long) = if (bytes > 0) mbNum(bytes) + " MB" else "APK"

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = apps.size
        override fun getItem(i: Int) = apps[i]
        override fun getItemId(i: Int) = i.toLong()

        private val dp get() = resources.displayMetrics.density
        private fun px(v: Int) = (v * dp).toInt()
        private fun col(id: Int) = getColor(id)
        private fun shape(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = radius * dp }
        private val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

        private fun text(t: String, size: Float, color: Int, face: Typeface): TextView {
            val v = TextView(this@MainActivity)
            v.text = t; v.textSize = size; v.setTextColor(color); v.typeface = face
            v.maxLines = 1; v.ellipsize = android.text.TextUtils.TruncateAt.END
            return v
        }

        private fun iconView(app: AppEntry, loading: Boolean): View {
            val size = px(52)
            val drawable: Drawable? = if (loading) null else try { packageManager.getApplicationIcon(pkgOf(app).ifEmpty { "-" }) }
                catch (e: Exception) { icons[app.repo] }
            val box = FrameLayout(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(size, size).also { it.rightMargin = px(14) }
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, 14 * dp) }
                }
                clipToOutline = true
            }
            if (loading) {
                box.background = shape(col(R.color.esqueleto), 14)
            } else if (drawable != null) {
                box.addView(ImageView(this@MainActivity).apply { setImageDrawable(drawable); scaleType = ImageView.ScaleType.FIT_CENTER })
            } else {
                val hue = ((app.name.hashCode() % 360) + 360) % 360
                box.background = shape(Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.55f, 0.80f)), 14)
                box.addView(TextView(this@MainActivity).apply {
                    text = app.name.firstOrNull()?.uppercase() ?: "?"
                    textSize = 22f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                }, FrameLayout.LayoutParams(-1, -1))
            }
            return box
        }

        /** Botão em pílula, sempre com 132 dp; [glyph] < 0 = sem ícone (esqueleto). */
        private fun actionButton(label: String, glyph: Int, bg: Int, fg: Int, onClick: (() -> Unit)?): View {
            val b = LinearLayout(this@MainActivity)
            b.orientation = LinearLayout.HORIZONTAL
            b.gravity = Gravity.CENTER
            val lp = LinearLayout.LayoutParams(px(132), px(36))
            lp.leftMargin = px(10)
            b.layoutParams = lp
            val base = shape(bg, 999)
            if (onClick != null) {
                b.background = RippleDrawable(android.content.res.ColorStateList.valueOf(0x33808080), base, shape(Color.BLACK, 999))
                b.isClickable = true
                b.setOnClickListener { onClick() }
            } else {
                b.background = base
            }
            if (glyph >= 0) {
                b.addView(Glyph(this@MainActivity, glyph, fg), LinearLayout.LayoutParams(px(16), px(16)))
                val t = text(label, 14f, fg, Typeface.DEFAULT_BOLD)
                val tlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                tlp.leftMargin = px(6)
                b.addView(t, tlp)
            }
            return b
        }

        override fun getView(i: Int, convert: View?, parent: ViewGroup): View {
            val app = apps[i]
            val st = state(app)
            val rel = releases[app.repo]
            val pr = progress[app.repo]
            val err = errors[app.repo]
            val loading = pr == null && err == null && !releases.containsKey(app.repo)

            val info = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            info.addView(text(app.name, 16f, col(R.color.texto), Typeface.DEFAULT_BOLD))

            val second = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            }
            val button: View
            when {
                pr != null -> {
                    val line = if (pr.pct >= 0) "${pr.pct}% · ${mbNum(pr.done)} de ${mb(pr.total)}" else "Preparando…"
                    second.addView(text(line, 13f, col(R.color.sobre_primaria_suave), medium))
                    button = actionButton("Cancelar", Glyph.CLOSE, col(R.color.neutro_tonal), col(R.color.texto)) { canceled.add(app.repo) }
                }
                err != null -> {
                    if (rel != null) second.addView(text(mb(rel.size), 13f, col(R.color.texto_2), medium))
                    val warn = Glyph(this@MainActivity, Glyph.WARN, col(R.color.erro), col(R.color.superficie))
                    val wlp = LinearLayout.LayoutParams(px(15), px(15))
                    if (rel != null) wlp.leftMargin = px(6)
                    second.addView(warn, wlp)
                    button = actionButton("Repetir", Glyph.REFRESH, col(R.color.erro_suave), col(R.color.erro)) { retry(app) }
                }
                loading -> {
                    val sk = View(this@MainActivity)
                    sk.background = shape(col(R.color.esqueleto), 5)
                    second.addView(sk, LinearLayout.LayoutParams(px(64), px(10)))
                    button = actionButton("", -1, col(R.color.esqueleto), col(R.color.esqueleto), null)
                }
                st == "install" -> {
                    second.addView(text(mb(rel?.size ?: 0L), 13f, col(R.color.texto_2), medium))
                    button = actionButton("Baixar", Glyph.DOWNLOAD, col(R.color.primaria), col(R.color.sobre_primaria)) { download(app) }
                }
                st == "update" -> {
                    second.addView(text(mb(rel?.size ?: 0L), 13f, col(R.color.texto_2), medium))
                    button = actionButton("Atualizar", Glyph.UPLOAD, col(R.color.primaria), col(R.color.sobre_primaria)) { download(app) }
                }
                else -> {
                    second.addView(text(mb(rel?.size ?: 0L), 13f, col(R.color.texto_2), medium))
                    button = actionButton("Atualizado", Glyph.CHECK, col(R.color.primaria_suave), col(R.color.sobre_primaria_suave), null)
                }
            }
            val slp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            slp.topMargin = px(if (loading) 6 else 2)
            info.addView(second, slp)
            if (pr != null) {
                val frac = if (pr.pct >= 0) pr.pct / 100f else 0f
                val blp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(4))
                blp.topMargin = px(6)
                info.addView(BarView(this@MainActivity, frac, col(R.color.trilho), col(R.color.primaria)), blp)
            }

            val bg = shape(col(R.color.superficie), 20)
            if (isDark) bg.setStroke(px(1), 0x0FFFFFFF)   // escuro: sem sombra, borda branca a 6%
            val card = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(px(14), px(14), px(14), px(14))
                background = bg; elevation = if (isDark) 0f else 2 * dp
                addView(iconView(app, loading)); addView(info); addView(button)
            }
            return FrameLayout(this@MainActivity).apply {
                setPadding(px(16), px(5), px(16), px(5)); addView(card)
            }
        }
    }
}

/** Barra de progresso reta (a onda do DESIGN.md fica para depois). */
private class BarView(ctx: Context, private val frac: Float, private val track: Int, private val fill: Int) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        val r = height / 2f
        paint.color = track
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
        if (frac > 0f) {
            paint.color = fill
            canvas.drawRoundRect(0f, 0f, width * frac.coerceIn(0f, 1f), height.toFloat(), r, r, paint)
        }
    }
}

/** Ícones de interface: traço de 2 em grade de 24, pontas arredondadas (estilo Lucide). */
private class Glyph(ctx: Context, private val kind: Int, tint: Int, private val cutout: Int = 0) : View(ctx) {
    companion object {
        const val DOWNLOAD = 0
        const val UPLOAD = 1
        const val CHECK = 2
        const val CLOSE = 3
        const val REFRESH = 4
        const val WARN = 5
    }

    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    init {
        line.style = Paint.Style.STROKE
        line.strokeCap = Paint.Cap.ROUND
        line.strokeJoin = Paint.Join.ROUND
        line.color = tint
    }

    override fun onDraw(canvas: Canvas) {
        if (kind == WARN) { drawWarn(canvas); return }
        val s = width / 24f
        canvas.scale(s, s)
        line.strokeWidth = 2f
        path.reset()
        when (kind) {
            DOWNLOAD -> {
                path.moveTo(12f, 17f); path.lineTo(12f, 3f)
                path.moveTo(6f, 11f); path.lineTo(12f, 17f); path.lineTo(18f, 11f)
                path.moveTo(19f, 21f); path.lineTo(5f, 21f)
            }
            UPLOAD -> {
                path.moveTo(12f, 7f); path.lineTo(12f, 21f)
                path.moveTo(6f, 13f); path.lineTo(12f, 7f); path.lineTo(18f, 13f)
                path.moveTo(5f, 3f); path.lineTo(19f, 3f)
            }
            CHECK -> {
                path.moveTo(20f, 6f); path.lineTo(9f, 17f); path.lineTo(4f, 12f)
            }
            CLOSE -> {
                path.moveTo(18f, 6f); path.lineTo(6f, 18f)
                path.moveTo(6f, 6f); path.lineTo(18f, 18f)
            }
            REFRESH -> {
                path.moveTo(21f, 12f)
                path.arcTo(RectF(3f, 3f, 21f, 21f), 0f, 270f, false)
                path.cubicTo(14.52f, 3f, 16.93f, 4f, 18.74f, 5.74f)
                path.lineTo(21f, 8f)
                path.moveTo(21f, 3f); path.lineTo(21f, 8f); path.lineTo(16f, 8f)
            }
        }
        canvas.drawPath(path, line)
    }

    /** Triângulo de alerta preenchido (grade de 15) com "!" na cor [cutout]. */
    private fun drawWarn(canvas: Canvas) {
        val s = width / 15f
        canvas.scale(s, s)
        line.style = Paint.Style.FILL_AND_STROKE
        line.strokeWidth = 2f
        path.reset()
        path.moveTo(7.5f, 2.2f); path.lineTo(13.4f, 12.8f); path.lineTo(1.6f, 12.8f); path.close()
        canvas.drawPath(path, line)
        val mark = Paint(Paint.ANTI_ALIAS_FLAG)
        mark.color = cutout
        mark.style = Paint.Style.STROKE
        mark.strokeCap = Paint.Cap.ROUND
        mark.strokeWidth = 1.5f
        canvas.drawLine(7.5f, 6.2f, 7.5f, 9.0f, mark)
        canvas.drawPoint(7.5f, 11.0f, mark)
        line.style = Paint.Style.STROKE
    }
}
