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
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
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
data class AppEntry(val name: String, val repo: String, val pkg: String = "")

/** Última release do GitHub que contém um .apk. */
data class Release(val tag: String, val publicUrl: String, val apiUrl: String, val size: Long)

class MainActivity : Activity() {

    companion object {
        // Lista de apps buscada daqui (editar apps.json no GitHub não exige recompilar a loja).
        const val OWNER = "gabrielescorelguerra"
        const val APPS_URL = "https://raw.githubusercontent.com/gabrielescorelguerra/geg-store/main/apps.json"
    }

    private val ui = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(4)
    private val apps = mutableListOf<AppEntry>()
    private val releases = mutableMapOf<String, Release?>()   // chave = package
    private val errors = mutableMapOf<String, String>()
    private val progress = mutableMapOf<String, Int>()        // -1 = indeterminado
    private lateinit var adapter: Adapter
    private val prefs by lazy { getSharedPreferences("store", MODE_PRIVATE) }
    private val token get() = prefs.getString("token", "").orEmpty()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "GEG Store"
        adapter = Adapter()
        setContentView(ListView(this).also { it.adapter = adapter; it.divider = null })
        reload()
    }

    override fun onResume() {
        super.onResume()
        if (apps.isNotEmpty()) adapter.notifyDataSetChanged() // reavalia o que foi instalado
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "Atualizar lista")
        menu.add(0, 3, 1, "Escolher apps")
        menu.add(0, 2, 2, "Token do GitHub (repos privados)")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) { 1 -> reload(); 2 -> askToken(); 3 -> pickApps() }
        return true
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
                val url = if (token.isNotEmpty()) "https://api.github.com/user/repos?per_page=100&affiliation=owner"
                          else "https://api.github.com/users/$OWNER/repos?per_page=100"
                val arr = JSONArray(httpText(url, token.ifEmpty { null }))
                val repos = (0 until arr.length()).map { arr.getJSONObject(it).getString("full_name") }
                    .filter { it.startsWith("$OWNER/") }.sorted()
                val fixed = apps.map { it.repo }.toSet()
                val sel = prefs.getStringSet("selected", emptySet()).orEmpty().toMutableSet()
                ui.post {
                    val checked = BooleanArray(repos.size) { repos[it] in sel }
                    AlertDialog.Builder(this)
                        .setTitle("Quais apps mostrar?")
                        .setMultiChoiceItems(repos.map { it.substringAfter('/') }.toTypedArray(), checked) { _, i, on ->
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
            AppEntry(o.getString("name"), o.getString("repo"), o.optString("package"))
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

    // ---------- lista ----------

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = apps.size
        override fun getItem(i: Int) = apps[i]
        override fun getItemId(i: Int) = i.toLong()

        override fun getView(i: Int, convert: View?, parent: ViewGroup): View {
            val app = apps[i]
            val dp = resources.displayMetrics.density
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            val texts = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            texts.addView(TextView(this@MainActivity).apply { text = app.name; textSize = 18f })
            val st = state(app)
            val installed = installedInfo(pkgOf(app))?.versionName
            val sub = when {
                errors[app.repo] != null -> errors[app.repo]!!
                !releases.containsKey(app.repo) -> "Carregando…"
                else -> "Instalado: ${installed ?: "—"}  •  Disponível: ${releases[app.repo]?.tag ?: "—"}"
            }
            texts.addView(TextView(this@MainActivity).apply { text = sub; textSize = 13f; alpha = 0.7f })
            row.addView(texts)
            val pr = progress[app.repo]
            row.addView(Button(this@MainActivity).apply {
                when {
                    pr != null -> { text = if (pr >= 0) "$pr%" else "…"; isEnabled = false }
                    st == "install" -> { text = "Baixar"; setOnClickListener { download(app) } }
                    st == "update" -> { text = "Atualizar"; setOnClickListener { download(app) } }
                    st == "ok" -> { text = "Atualizado"; isEnabled = false }
                    else -> { text = "—"; isEnabled = false }
                }
            })
            return row
        }
    }
}
