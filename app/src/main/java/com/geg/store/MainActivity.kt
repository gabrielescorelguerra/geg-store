package com.geg.store

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.PopupWindow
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
data class Release(
    val tag: String, val publicUrl: String, val apiUrl: String, val size: Long,
    val fileName: String = "", val published: String = "", val notes: String = "", val pageUrl: String = ""
)

/** Contexto do último erro de um app (mostrado no cartão expandido). */
data class ErrMeta(val url: String, val tech: String, val at: Long, val tries: Int)

/** Linha da tela Escolher apps. type: 0 = título de grupo, 1 = repo, 2 = rodapé, 3 = mensagem; pos: 0 único, 1 primeiro, 2 meio, 3 último. */
data class PItem(val type: Int, val text: String = "", val repo: String = "", val pos: Int = 0)

/** Referências de um cartão da lista, para animar a expansão sem recriar a lista. */
class CardRefs(
    val repo: String, val card: LinearLayout, val chevron: View?, val hideChevronWhenCollapsed: Boolean,
    val build: () -> View, var details: View?
)

/** Fontes do design (assets/fonts); se falhar, cai nas do sistema com o mesmo peso. */
object Fonts {
    var medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    var bold: Typeface = Typeface.DEFAULT_BOLD
    var extra: Typeface = Typeface.DEFAULT_BOLD
    var mono: Typeface = Typeface.MONOSPACE
    private var ready = false

    fun init(assets: android.content.res.AssetManager) {
        if (ready) return
        ready = true
        try { medium = Typeface.createFromAsset(assets, "fonts/PlusJakartaSans-Medium.ttf") } catch (e: Exception) {}
        try { bold = Typeface.createFromAsset(assets, "fonts/PlusJakartaSans-Bold.ttf") } catch (e: Exception) {}
        try { extra = Typeface.createFromAsset(assets, "fonts/PlusJakartaSans-ExtraBold.ttf") } catch (e: Exception) {}
        try { mono = Typeface.createFromAsset(assets, "fonts/JetBrainsMono-Medium.ttf") } catch (e: Exception) {}
    }
}

/** Progresso de download: pct -1 = ainda sem tamanho conhecido. */
data class Prog(val pct: Int, val done: Long, val total: Long)

/** HTTP 403/429 com X-RateLimit-Remaining: 0; [resetAt] = epoch (s) em que o limite renova. */
class RateLimitException(val resetAt: Long) : RuntimeException("HTTP 403")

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
    private val errMeta = mutableMapOf<String, ErrMeta>()
    private var expanded: String? = null                      // repo do cartão aberto (um por vez)
    private val icons = mutableMapOf<String, Drawable>()      // ícones baixados do repo
    private val iconTried = mutableSetOf<String>()
    private val progress = mutableMapOf<String, Prog>()
    private val canceled = ConcurrentHashMap.newKeySet<String>() // downloads que o usuário cancelou
    private lateinit var adapter: Adapter
    private lateinit var mainRoot: View
    private lateinit var host: FrameLayout   // conteúdo da janela: as telas entram/saem aqui com transição
    private var statusTop = 0
    private var inSettings = false
    private var inPicker = false
    private val installing = mutableSetOf<String>()             // repos cujo instalador foi aberto (checa ao voltar)
    private var pickerList: ListView? = null
    private var pickerBusy = false                              // interruptor animando (ignora toques)
    private val repoTagFailAt = mutableMapOf<String, Long>()    // quando a consulta falhou (para tentar de novo)
    private val mainEnter = Stagger()                          // entrada em cascata da lista principal
    private val pickerEnter = Stagger()                        // idem, Escolher apps
    private val retryStart = mutableMapOf<String, Long>()      // Repetir em andamento (uptimeMillis do toque)
    private val shakeAt = mutableMapOf<String, Long>()         // Repetir falhou de novo: o botão balança
    private val revealAt = mutableMapOf<String, Long>()        // Repetir deu certo: 2ª linha e botão entram com fade
    private val linger = HashSet<String>()                     // continua no filtro "Com erro" por 1,5 s após dar certo
    private val failStart = mutableMapOf<String, Long>()       // quando o download falhou (animação da barra)
    private var fixed: Set<String> = emptySet()                 // repos do apps.json (não dá para desmarcar)
    private var pickerRepos: List<String> = emptyList()
    private var pickerLoading = false
    private var pickerError: String? = null
    private var pickerOwner: String? = null
    private var pickerQuery = ""
    private val repoTag = mutableMapOf<String, String>()        // tag com APK; "" = sem APK; "?" = falhou
    private val repoFetching = mutableSetOf<String>()
    private var pickerAdapter: PickerAdapter? = null
    private lateinit var listView: ListView
    private lateinit var chipsRow: LinearLayout
    private var chipsScroller: View? = null
    private var pullLabel: TextView? = null
    private var headerBase = 0
    private var pullPx = 0f
    private var pullY0 = 0f
    private var pulling = false
    private var refreshing = false
    private var pullAnim: ValueAnimator? = null
    @Volatile private var listLoaded = true
    private lateinit var barView: View
    private var headerView: HeaderView? = null
    private lateinit var searchBox: View
    private lateinit var searchEdit: EditText
    private var filter = "all"          // all | upd | ok | new | err
    private var query = ""
    private var searching = false
    private var chipSig = ""
    private val queue = java.util.ArrayDeque<String>()   // fila do "Atualizar tudo" (repos)
    private val prefs by lazy { getSharedPreferences("store", MODE_PRIVATE) }
    private val token get() = prefs.getString("token", "").orEmpty()

    /** Tema Sistema/Claro/Escuro: força o modo noturno da configuração antes de os recursos serem lidos. */
    override fun attachBaseContext(base: Context) {
        val mode = base.getSharedPreferences("store", MODE_PRIVATE).getString("theme", "system")
        if (mode == "light" || mode == "dark") {
            val cfg = Configuration(base.resources.configuration)
            val night = if (mode == "dark") Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            cfg.uiMode = (cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
            super.attachBaseContext(base.createConfigurationContext(cfg))
        } else {
            super.attachBaseContext(base)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("settings", inSettings)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (inSettings || inPicker) showMain() else if (searching) closeSearch() else super.onBackPressed()
    }

    /** Ícones da barra de status: claros sobre o gradiente, escuros sobre o fundo claro dos Ajustes. */
    private fun applySystemBars(lightBackground: Boolean) {
        var f = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        if (lightBackground) f = f or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        window.decorView.systemUiVisibility = f
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Fonts.init(assets)
        title = "GEG Store"
        adapter = Adapter()
        val dp = resources.displayMetrics.density
        // desenha por baixo da barra de status (o cabeçalho em gradiente ocupa o topo)
        applySystemBars(false)
        val sbId = resources.getIdentifier("status_bar_height", "dimen", "android")
        val top = if (sbId > 0) resources.getDimensionPixelSize(sbId) else (24 * dp).toInt()
        statusTop = top
        val barH = (44 * dp).toInt()
        val barTop = top + (12 * dp).toInt()   // Figma: barra de status 36, barra do app em y = 48

        val root = FrameLayout(this)

        // 1) gradiente: 12 + barra (44) + 20 + chips (36) + 24 de respiro + 40 que os cartões sobrepõem (212 no desenho)
        val header = HeaderView(this)
        header.topInset = top
        headerView = header
        headerBase = top + (176 * dp).toInt()
        root.addView(header, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, headerBase))

        // 2) lista: começa logo abaixo da barra; os cartões ficam sobre o gradiente
        val list = ListView(this)
        list.adapter = adapter
        list.divider = null
        list.selector = android.graphics.drawable.ColorDrawable(0)
        list.clipToPadding = false
        list.setPadding(0, (24 * dp).toInt(), 0, (24 * dp).toInt())
        listView = list
        list.setOnTouchListener { _, ev -> handlePull(ev) }
        // rolagem: os cartões esmaecem numa faixa de 32 dp no topo da lista e encolhem de leve (1 → 0,97)
        list.isVerticalFadingEdgeEnabled = true
        list.setFadingEdgeLength((32 * dp).toInt())
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) {}
            override fun onScroll(view: AbsListView?, firstVisibleItem: Int, visibleItemCount: Int, totalItemCount: Int) {
                val lv = view ?: return
                // cabeçalho encolhe até 46 dp (212 → 166 no desenho) conforme a lista rola
                val first = lv.getChildAt(0)
                val off = if (first == null) 0f
                    else if (firstVisibleItem > 0) 46f * dp
                    else (24f * dp - first.top).coerceIn(0f, 46f * dp)
                headerView?.shrink = off
                for (i in 0 until lv.childCount) {
                    val c = lv.getChildAt(i)
                    val out = if (i == 0 && c.top < 0 && c.height > 0) (-c.top / c.height.toFloat()).coerceIn(0f, 1f) else 0f
                    val sc = 1f - 0.03f * out
                    c.scaleX = sc
                    c.scaleY = sc
                }
            }
        })
        val listLp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        listLp.topMargin = barTop + (100 * dp).toInt()   // abaixo da barra e dos chips (cartões em y = 172)
        root.addView(list, listLp)

        // 3) barra: título + menu ⋮
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding((16 * dp).toInt(), barTop, (8 * dp).toInt(), 0)
        val titleView = TextView(this)
        titleView.text = "GEG Store"
        titleView.textSize = 24f
        titleView.typeface = Fonts.extra
        titleView.setTextColor(Color.WHITE)
        // logo = o próprio ícone do app (gradiente + padrão orgânico), raio 12, como no Figma
        val logo = ImageView(this)
        logo.setImageDrawable(try { packageManager.getApplicationIcon(packageName) } catch (e: Exception) { null })
        logo.scaleType = ImageView.ScaleType.FIT_CENTER
        logo.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, 12 * dp) }
        }
        logo.clipToOutline = true
        val logoLp = LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt())
        logoLp.rightMargin = (12 * dp).toInt()
        bar.addView(logo, logoLp)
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
        val searchBtn = FrameLayout(this)
        if (theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)) {
            searchBtn.setBackgroundResource(tv.resourceId)
        }
        searchBtn.contentDescription = "Buscar"
        searchBtn.setOnClickListener { openSearch() }
        searchBtn.addView(Glyph(this, Glyph.SEARCH, Color.WHITE), FrameLayout.LayoutParams((22 * dp).toInt(), (22 * dp).toInt(), Gravity.CENTER))
        bar.addView(searchBtn, 2, LinearLayout.LayoutParams(barH, barH))
        root.addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, barTop + barH))
        barView = bar

        // 4) campo de busca: ocupa o lugar da barra enquanto a busca está aberta
        val box = LinearLayout(this)
        box.orientation = LinearLayout.HORIZONTAL
        box.gravity = Gravity.CENTER_VERTICAL
        val boxColor = getColor(R.color.superficie)
        box.background = GradientDrawable().apply { setColor(boxColor); cornerRadius = 22 * dp }
        box.visibility = View.GONE
        val backS = FrameLayout(this)
        backS.contentDescription = "Fechar busca"
        backS.setOnClickListener { closeSearch() }
        backS.addView(Glyph(this, Glyph.ARROW_LEFT, getColor(R.color.texto_2)), FrameLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt(), Gravity.CENTER))
        box.addView(backS, LinearLayout.LayoutParams(barH, barH))
        val edit = EditText(this)
        edit.background = null
        edit.hint = "Buscar apps"
        edit.setHintTextColor(getColor(R.color.texto_2))
        edit.setTextColor(getColor(R.color.texto))
        edit.textSize = 16f
        edit.setSingleLine(true)
        edit.setPadding(0, 0, 0, 0)
        box.addView(edit, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        val clear = FrameLayout(this)
        clear.visibility = View.INVISIBLE
        clear.contentDescription = "Limpar"
        clear.setOnClickListener { edit.setText("") }
        clear.addView(Glyph(this, Glyph.CLOSE, getColor(R.color.texto_2)), FrameLayout.LayoutParams((18 * dp).toInt(), (18 * dp).toInt(), Gravity.CENTER))
        box.addView(clear, LinearLayout.LayoutParams(barH, barH))
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString().orEmpty()
                clear.visibility = if (query.isEmpty()) View.INVISIBLE else View.VISIBLE
                mainEnter.begin(35L)
                adapter.notifyDataSetChanged()
                listView.setSelection(0)
            }
        })
        val boxLp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, barH)
        boxLp.topMargin = barTop
        boxLp.leftMargin = (16 * dp).toInt()
        boxLp.rightMargin = (16 * dp).toInt()
        root.addView(box, boxLp)
        searchBox = box
        searchEdit = edit

        // 5) chips de filtro (rolam para o lado)
        val scroller = HorizontalScrollView(this)
        scroller.isHorizontalScrollBarEnabled = false
        scroller.overScrollMode = View.OVER_SCROLL_NEVER
        val cr = LinearLayout(this)
        cr.orientation = LinearLayout.HORIZONTAL
        cr.gravity = Gravity.CENTER_VERTICAL
        cr.setPadding((16 * dp).toInt(), 0, (8 * dp).toInt(), 0)
        scroller.addView(cr, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val chipsLp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (36 * dp).toInt())
        chipsLp.topMargin = barTop + barH + (20 * dp).toInt()
        root.addView(scroller, chipsLp)
        chipsRow = cr
        chipsScroller = scroller
        val label = TextView(this)
        label.textSize = 14f
        label.typeface = Fonts.bold
        label.setTextColor(Color.WHITE)
        label.gravity = Gravity.CENTER_VERTICAL
        label.setPadding((20 * dp).toInt(), 0, 0, 0)
        label.alpha = 0f
        pullLabel = label
        root.addView(label, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (36 * dp).toInt()).also { it.topMargin = chipsLp.topMargin })

        mainRoot = root
        host = FrameLayout(this)
        host.setBackgroundColor(getColor(R.color.fundo))
        host.addView(root)
        setContentView(host)
        if (savedInstanceState?.getBoolean("settings") == true) showSettings()
        if (prefs.getBoolean("bg_check", false)) UpdateChecker.ensureScheduled(this)
        reload()
    }

    override fun onStart() {
        super.onStart()
        headerView?.startWaves()
    }

    override fun onStop() {
        headerView?.stopWaves()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (apps.isNotEmpty()) adapter.notifyDataSetChanged() // reavalia o que foi instalado
        if (installing.isNotEmpty()) {
            // dá um tempo para o sistema registrar a instalação antes de decidir que foi cancelada
            val repos = installing.toList()
            installing.clear()
            ui.postDelayed({ repos.forEach { checkInstalled(it) }; adapter.notifyDataSetChanged() }, 1500L)
        }
        nextInQueue()                                          // segue a fila do Atualizar tudo
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
        }
    }

    /**
     * Menu ⋮ do Figma ("Menu ⋮ aberto"): cartão de 232 dp, raio 16, padding vertical 8, itens de 46 dp com ícone 20
     * + 14 + texto Corpo (14 Medium); sombra 0/10/28 a 22%. Abre logo abaixo da barra, a 14 dp da borda direita,
     * crescendo do canto do ⋮ (150 ms). Enquanto aberto, o ⋮ ganha um círculo branco a 20%.
     */
    private fun showMenu(anchor: View) {
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(0, px(8), 0, px(8))
        val bg = GradientDrawable().apply { setColor(getColor(R.color.superficie)); cornerRadius = 16 * dp }
        if (isDark) bg.setStroke(px(1), 0x0FFFFFFF)
        box.background = bg
        box.clipToOutline = true
        // a sombra precisa de espaço em volta do cartão: a janela tem margem e o cartão fica dentro dela
        val m = px(16)
        val wrap = FrameLayout(this)
        wrap.setPadding(m, 0, m, m)
        wrap.clipToPadding = false
        wrap.addView(box, FrameLayout.LayoutParams(px(232), ViewGroup.LayoutParams.WRAP_CONTENT))
        val popup = PopupWindow(wrap, px(232) + 2 * m, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        popup.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        popup.isOutsideTouchable = true
        popup.animationStyle = 0
        box.elevation = 14 * dp   // sombra difusa (≈ 0/10/28 a 22% do Figma)
        if (Build.VERSION.SDK_INT >= 28) {
            box.outlineAmbientShadowColor = 0x66000000
            box.outlineSpotShadowColor = 0xCC000000.toInt()
        }
        val items = listOf(
            Triple("Buscar novidades", Glyph.REFRESH) { reload() },
            Triple("Escolher apps", Glyph.LIST) { pickApps() },
            Triple("Ajustes", Glyph.SETTINGS) { showSettings() }
        )
        val ink = getColor(R.color.texto)
        for ((label, glyph, action) in items) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(px(16), 0, px(16), 0)
            row.background = RippleDrawable(android.content.res.ColorStateList.valueOf(0x1F808080), null,
                android.graphics.drawable.ColorDrawable(Color.BLACK))
            row.addView(Glyph(this, glyph, ink), LinearLayout.LayoutParams(px(20), px(20)))
            val t = TextView(this)
            t.text = label
            t.textSize = 14f
            t.typeface = Fonts.medium
            t.setTextColor(ink)
            t.maxLines = 1
            val tlp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            tlp.leftMargin = px(14)
            row.addView(t, tlp)
            row.setOnClickListener { popup.dismiss(); action() }
            box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(46)))
        }
        // ⋮ aberto: círculo branco a 20% (30 dp) atrás dos pontos
        val oldBg = anchor.background
        val inset = ((anchor.width - 30 * dp) / 2f).toInt().coerceAtLeast(0)
        anchor.background = android.graphics.drawable.InsetDrawable(
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x33FFFFFF) }, inset)
        popup.setOnDismissListener { anchor.background = oldBg }
        val loc = IntArray(2)
        anchor.getLocationInWindow(loc)
        val x = resources.displayMetrics.widthPixels - px(14) - px(232) - m
        val y = loc[1] + anchor.height
        popup.showAtLocation(anchor, Gravity.TOP or Gravity.START, x, y)
        box.pivotX = (px(232) - px(22)).toFloat()
        box.pivotY = 0f
        box.alpha = 0f; box.scaleX = 0.92f; box.scaleY = 0.92f
        box.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(150L).setInterpolator(DecelerateInterpolator()).start()
    }

    /** Entrada suave da lista depois de trocar filtro/busca/grupo: fade + deslocamento curto (≈180 ms). */
    private fun animateListIn(v: View, distDp: Float, startAlpha: Float) {
        val dp = resources.displayMetrics.density
        v.animate().cancel()
        v.alpha = startAlpha
        v.translationY = distDp * dp
        v.animate().alpha(1f).translationY(0f).setDuration(180L).start()
    }

    // ---------- expandir / recolher cartão (animado, no lugar) ----------

    private fun toggleCard(repo: String) {
        val prev = expanded
        expanded = if (prev == repo) null else repo
        for (i in 0 until listView.childCount) {
            val r = listView.getChildAt(i).tag as? CardRefs ?: continue
            if (prev != null && r.repo == prev) collapseCard(r)
            if (r.repo == expanded) expandCard(r)
        }
    }

    private fun expandCard(r: CardRefs) {
        if (r.details != null) return
        val d = r.build()
        r.details = d
        val w = r.card.width - r.card.paddingLeft - r.card.paddingRight
        d.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val target = d.measuredHeight
        r.card.addView(d, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0))
        d.alpha = 0f
        d.animate().alpha(1f).setDuration(250L).start()
        r.chevron?.visibility = View.VISIBLE
        r.chevron?.animate()?.rotation(180f)?.setDuration(250L)?.start()
        val a = ValueAnimator.ofInt(0, target)
        a.duration = 250L
        a.interpolator = AccelerateDecelerateInterpolator()
        a.addUpdateListener { anim ->
            d.layoutParams.height = anim.animatedValue as Int
            d.requestLayout()
        }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                d.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
                d.requestLayout()
                revealCard(r.card)
            }
        })
        a.start()
    }

    /** Depois de expandir, rola a lista o suficiente para o cartão aparecer inteiro. */
    private fun revealCard(card: View) {
        var v: View = card
        while (v.parent != null && v.parent !== listView) v = v.parent as? View ?: return
        if (v.parent !== listView) return
        val over = v.bottom - (listView.height - (16 * resources.displayMetrics.density).toInt())
        if (over > 0) listView.smoothScrollBy(over, 250)
    }

    // ---------- puxar para atualizar ----------

    private fun handlePull(ev: MotionEvent): Boolean {
        val dp = resources.displayMetrics.density
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { pullY0 = ev.rawY; pulling = false }
            MotionEvent.ACTION_MOVE -> {
                if (refreshing || inSettings || inPicker) return false
                if (listView.canScrollVertically(-1)) { pullY0 = ev.rawY; return false }
                val dy = ev.rawY - pullY0
                if (dy > 8 * dp) {
                    if (!pulling) {
                        pulling = true
                        pullAnim?.cancel()
                        val c = MotionEvent.obtain(ev)
                        c.action = MotionEvent.ACTION_CANCEL
                        listView.onTouchEvent(c)
                        c.recycle()
                    }
                    setPull(minOf(dy * 0.5f, 100 * dp))
                    return true
                } else if (pulling) {
                    // o dedo voltou: desfaz o puxão e devolve o gesto à lista (ela recebeu CANCEL ao começar a
                    // puxar e, sem um novo DOWN, ignoraria o resto do movimento e não rolaria)
                    pulling = false
                    setPull(0f)
                    pullY0 = ev.rawY
                    val down = MotionEvent.obtain(ev)
                    down.action = MotionEvent.ACTION_DOWN
                    listView.onTouchEvent(down)
                    down.recycle()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (pulling) {
                pulling = false
                if (ev.actionMasked == MotionEvent.ACTION_UP && pullPx >= 64 * dp) startRefresh() else animatePull(0f)
                return true
            }
        }
        return false
    }

    /** Estica o cabeçalho (e a lista) em [v] px; as ondas sobem até 1,7× e os chips dão lugar ao texto. */
    private fun setPull(v: Float) {
        val dp = resources.displayMetrics.density
        pullPx = v
        val h = headerView ?: return
        h.layoutParams.height = headerBase + v.toInt()
        h.requestLayout()
        listView.translationY = v
        val prog = (v / (64 * dp)).coerceIn(0f, 1f)
        h.boost = 1f + 0.7f * prog
        chipsScroller?.alpha = 1f - prog
        pullLabel?.alpha = prog
        if (!refreshing) pullLabel?.text = if (v >= 64 * dp) "Solte para buscar" else "Puxe para buscar"
    }

    private fun animatePull(to: Float, end: (() -> Unit)? = null) {
        pullAnim?.cancel()
        val a = ValueAnimator.ofFloat(pullPx, to)
        a.duration = 400L
        a.interpolator = DecelerateInterpolator()
        a.addUpdateListener { setPull(it.animatedValue as Float) }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) { end?.invoke() }
        })
        pullAnim = a
        a.start()
    }

    private fun startRefresh() {
        val dp = resources.displayMetrics.density
        refreshing = true
        headerView?.busy = true
        pullLabel?.text = "Buscando…"
        animatePull(56 * dp)
        listLoaded = false
        reload()
        val t0 = System.currentTimeMillis()
        val tick = object : Runnable {
            override fun run() {
                val done = apps.count { releases.containsKey(it.repo) || errors.containsKey(it.repo) }
                val finished = listLoaded && apps.isNotEmpty() && done >= apps.size
                if (finished || System.currentTimeMillis() - t0 > 45000L) {
                    refreshing = false
                    headerView?.busy = false
                    animatePull(0f) { headerView?.boost = 1f }
                    return
                }
                if (listLoaded) pullLabel?.text = "Buscando… $done de ${apps.size}"
                ui.postDelayed(this, 250L)
            }
        }
        ui.postDelayed(tick, 400L)
    }

    private fun collapseCard(r: CardRefs) {
        val d = r.details ?: return
        r.details = null
        d.animate().alpha(0f).setDuration(250L).start()
        r.chevron?.animate()?.rotation(0f)?.setDuration(250L)?.start()
        val a = ValueAnimator.ofInt(d.height, 0)
        a.duration = 250L
        a.interpolator = AccelerateDecelerateInterpolator()
        a.addUpdateListener { anim ->
            d.layoutParams.height = anim.animatedValue as Int
            d.requestLayout()
        }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                r.card.removeView(d)
                if (r.hideChevronWhenCollapsed) r.chevron?.visibility = View.GONE
            }
        })
        a.start()
    }

    // ---------- filtros, busca e Atualizar tudo ----------

    /** Categoria exclusiva do app para os chips: err | load | upd | ok | new. */
    private fun cat(app: AppEntry): String {
        if (errors[app.repo] != null) return "err"
        if (!releases.containsKey(app.repo)) return "load"
        return when (state(app)) { "update" -> "upd"; "ok" -> "ok"; "install" -> "new"; else -> "err" }
    }

    private fun rank(category: String): Int =
        when (category) { "upd" -> 0; "err" -> 1; "ok" -> 2; "new" -> 3; else -> 4 }

    private fun counts(): Map<String, Int> {
        val m = linkedMapOf("all" to apps.size, "upd" to 0, "ok" to 0, "new" to 0, "err" to 0)
        for (a in apps) {
            val c = cat(a)
            if (m.containsKey(c)) m[c] = (m[c] ?: 0) + 1
        }
        return m
    }

    /** Minúsculas e sem acentos, para a busca. */
    private fun norm(t: String): String =
        java.text.Normalizer.normalize(t, java.text.Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase()

    private fun updateChips() {
        if (!::chipsRow.isInitialized) return
        val cnt = counts()
        val sig = cnt.entries.joinToString(",") { it.key + it.value } + "|" + filter
        if (sig == chipSig) return
        chipSig = sig
        chipsRow.removeAllViews()
        if (apps.isEmpty()) return
        val dp = resources.displayMetrics.density
        val labels = listOf("all" to "Todos", "upd" to "Atualizações", "ok" to "Em dia", "new" to "Não instalados", "err" to "Com erro")
        for ((key, name) in labels) {
            val n = cnt[key] ?: 0
            if (key != "all" && n == 0 && !(key == filter && key == "err" && linger.isNotEmpty())) continue
            val sel = filter == key
            val fg = if (sel) 0xFF146C12.toInt() else Color.WHITE
            val c = LinearLayout(this)
            c.orientation = LinearLayout.HORIZONTAL
            c.gravity = Gravity.CENTER
            c.setPadding(((if (sel) 10 else 14) * dp).toInt(), 0, (14 * dp).toInt(), 0)
            c.background = GradientDrawable().apply {
                cornerRadius = 999 * dp
                if (sel) setColor(Color.WHITE) else { setColor(0x29FFFFFF); setStroke(dp.toInt().coerceAtLeast(1), 0x59FFFFFF) }
            }
            if (sel) {
                val ilp = LinearLayout.LayoutParams((16 * dp).toInt(), (16 * dp).toInt())
                ilp.rightMargin = (6 * dp).toInt()
                c.addView(Glyph(this, Glyph.CHECK, fg), ilp)
            }
            val label = TextView(this)
            label.text = name + "  " + n
            label.textSize = 14f
            label.typeface = Fonts.bold
            label.setTextColor(fg)
            c.addView(label)
            c.isClickable = true
            c.setOnClickListener {
                filter = key
                mainEnter.begin()
                adapter.notifyDataSetChanged()
                listView.setSelection(0)
            }
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (36 * dp).toInt())
            lp.rightMargin = (8 * dp).toInt()
            chipsRow.addView(c, lp)
        }
    }

    private fun openSearch() {
        searching = true
        searchBox.animate().cancel(); barView.animate().cancel()
        searchBox.alpha = 0f
        searchBox.visibility = View.VISIBLE
        searchBox.animate().alpha(1f).setDuration(150L).start()
        barView.animate().alpha(0f).setDuration(150L).withEndAction { if (searching) barView.visibility = View.GONE }.start()
        searchEdit.requestFocus()
        searchEdit.post {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(searchEdit, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun closeSearch() {
        searching = false
        searchEdit.setText("")
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(searchEdit.windowToken, 0)
        searchBox.animate().cancel(); barView.animate().cancel()
        barView.alpha = 0f
        barView.visibility = View.VISIBLE
        barView.animate().alpha(1f).setDuration(150L).start()
        searchBox.animate().alpha(0f).setDuration(150L).withEndAction { if (!searching) searchBox.visibility = View.GONE }.start()
    }

    /** Atualizar tudo: baixa e abre o instalador de um app por vez (a fila segue em onResume). */
    private fun updateAll() {
        val todo = apps.filter { cat(it) == "upd" }
        if (todo.isEmpty()) return
        if (!packageManager.canRequestPackageInstalls()) { download(todo[0]); return }  // pede a permissão
        queue.clear()
        todo.forEach { queue.add(it.repo) }
        Toast.makeText(this, "Atualizando ${todo.size} apps, um por vez…", Toast.LENGTH_LONG).show()
        nextInQueue()
    }

    private fun nextInQueue() {
        if (progress.isNotEmpty()) return
        while (true) {
            val repo = queue.pollFirst() ?: return
            val app = apps.firstOrNull { it.repo == repo } ?: continue
            if (cat(app) == "upd") { download(app); return }
        }
    }

    private fun showMain() {
        if (!inSettings && !inPicker) return
        inSettings = false
        inPicker = false
        applySystemBars(false)
        mainEnter.begin()
        showScreen(mainRoot, -1)
        adapter.notifyDataSetChanged()
    }

    /**
     * Troca de tela sem piscar: [dir] 1 = a nova entra por cima (fade + 24 dp da direita, 200 ms) e só depois a
     * anterior sai; -1 = a nova fica por baixo e a atual sai (fade + 24 dp para a direita, 180 ms); 0 = troca direta
     * (ex.: Ajustes se redesenhando depois de salvar o token).
     */
    private fun showScreen(v: View, dir: Int) {
        val dp = resources.displayMetrics.density
        val old = if (host.childCount > 0) host.getChildAt(host.childCount - 1) else null
        if (old === v) return
        (v.parent as? ViewGroup)?.removeView(v)
        v.animate().cancel()
        v.alpha = 1f; v.translationX = 0f
        fun keepOnly() {
            for (i in host.childCount - 1 downTo 0) {
                val c = host.getChildAt(i)
                if (c !== v) { c.animate().cancel(); c.alpha = 1f; c.translationX = 0f; host.removeViewAt(i) }
            }
        }
        when {
            dir > 0 && old != null -> {
                host.addView(v)
                v.alpha = 0f; v.translationX = 24 * dp
                v.animate().alpha(1f).translationX(0f).setDuration(200L)
                    .setInterpolator(DecelerateInterpolator()).withEndAction { keepOnly() }.start()
            }
            dir < 0 && old != null -> {
                host.addView(v, 0)
                old.animate().alpha(0f).translationX(24 * dp).setDuration(180L)
                    .setInterpolator(AccelerateDecelerateInterpolator()).withEndAction { keepOnly() }.start()
            }
            else -> { host.addView(v); keepOnly() }
        }
    }

    /** Tela de Ajustes (no lugar do diálogo de token): GitHub e Aparência. */
    private fun showSettings() {
        val again = inSettings   // já nos Ajustes (redesenho): troca direta, sem animar de novo
        inSettings = true
        applySystemBars(!isDark)
        val dp = resources.displayMetrics.density
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val medium = Fonts.medium
        fun px(v: Int) = (v * dp).toInt()
        fun col(id: Int) = getColor(id)
        fun shape(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = radius * dp }
        fun tv(t: String, size: Float, color: Int, face: Typeface): TextView {
            val v = TextView(this)
            v.text = t; v.textSize = size; v.setTextColor(color); v.typeface = face
            return v
        }
        fun section(t: String, first: Boolean): TextView {
            val v = tv(t.uppercase(), 12f, col(R.color.texto_2), Fonts.bold)
            v.letterSpacing = 0.08f
            val lp = LinearLayout.LayoutParams(match, wrap)
            lp.topMargin = px(if (first) 12 else 22); lp.bottomMargin = px(8); lp.leftMargin = px(12)
            v.layoutParams = lp
            return v
        }
        fun group(): LinearLayout {
            val g = LinearLayout(this)
            g.orientation = LinearLayout.VERTICAL
            val bg = shape(col(R.color.superficie), 20)
            if (isDark) bg.setStroke(px(1), 0x0FFFFFFF) else g.elevation = dp
            g.background = bg
            g.layoutParams = LinearLayout.LayoutParams(match, wrap)
            return g
        }
        fun row(): LinearLayout {
            val r = LinearLayout(this)
            r.orientation = LinearLayout.HORIZONTAL
            r.gravity = Gravity.CENTER_VERTICAL
            r.setPadding(px(16), px(12), px(16), px(12))
            return r
        }
        fun pill(label: String, onClick: () -> Unit): View {
            val v = tv(label, 13f, col(R.color.sobre_primaria_suave), Fonts.bold)
            v.gravity = Gravity.CENTER
            v.setPadding(px(14), px(7), px(14), px(7))
            v.background = RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33808080), shape(col(R.color.primaria_suave), 999), shape(Color.BLACK, 999)
            )
            v.isClickable = true
            v.setOnClickListener { onClick() }
            return v
        }

        fun divider(): View {
            val v = View(this)
            v.setBackgroundColor((col(R.color.contorno) and 0x00FFFFFF) or (179 shl 24))
            return v
        }
        fun dividerLp(): LinearLayout.LayoutParams {
            val l = LinearLayout.LayoutParams(match, px(1))
            l.leftMargin = px(16); l.rightMargin = px(16)
            return l
        }
        /** Linha com interruptor ligada a uma preferência booleana. */
        fun switchRow(title: String, sub: String?, key: String, def: Boolean, onChange: ((Boolean) -> Unit)? = null): View {
            val r = row()
            val left = LinearLayout(this)
            left.orientation = LinearLayout.VERTICAL
            left.addView(tv(title, 16f, col(R.color.texto), Fonts.bold))
            if (sub != null) {
                val s2 = tv(sub, 13f, col(R.color.texto_2), medium)
                s2.setPadding(0, px(2), 0, 0)
                left.addView(s2)
            }
            r.addView(left, LinearLayout.LayoutParams(0, wrap, 1f))
            var on = prefs.getBoolean(key, def)
            val sw = SwitchView(this, on, col(R.color.primaria), col(R.color.interruptor_off), col(R.color.sobre_primaria))
            val slp = LinearLayout.LayoutParams(px(48), px(28))
            slp.leftMargin = px(12)
            r.addView(sw, slp)
            r.isClickable = true
            r.setOnClickListener {
                on = !on
                sw.animateTo(on)
                prefs.edit().putBoolean(key, on).apply()
                if (onChange != null) onChange(on)
            }
            return r
        }

        val page = LinearLayout(this)
        page.orientation = LinearLayout.VERTICAL
        page.setPadding(px(16), statusTop, px(16), px(24))

        // barra: voltar + título
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        val backBox = FrameLayout(this)
        val tvr = TypedValue()
        if (theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tvr, true)) {
            backBox.setBackgroundResource(tvr.resourceId)
        }
        backBox.contentDescription = "Voltar"
        backBox.setOnClickListener { showMain() }
        backBox.addView(Glyph(this, Glyph.ARROW_LEFT, col(R.color.texto)), FrameLayout.LayoutParams(px(24), px(24), Gravity.CENTER))
        bar.addView(backBox, LinearLayout.LayoutParams(px(44), px(44)))
        val titleLp = LinearLayout.LayoutParams(wrap, wrap)
        titleLp.leftMargin = px(8)
        bar.addView(tv("Ajustes", 20f, col(R.color.texto), Fonts.bold), titleLp)
        page.addView(bar, LinearLayout.LayoutParams(match, px(44)))

        // GitHub · token
        page.addView(section("GitHub", true))
        val gh = group()
        val tokenRow = row()
        val left = LinearLayout(this)
        left.orientation = LinearLayout.VERTICAL
        left.addView(tv("Token de acesso", 16f, col(R.color.texto), Fonts.bold))
        val tokenText = if (token.isEmpty()) "Não configurado · só para repos privados"
            else "Configurado · termina em …" + token.takeLast(4)
        val sub = tv(tokenText, 13f, col(R.color.texto_2), medium)
        sub.setPadding(0, px(2), 0, 0)
        left.addView(sub)
        tokenRow.addView(left, LinearLayout.LayoutParams(0, wrap, 1f))
        if (token.isNotEmpty()) {
            val cl = LinearLayout.LayoutParams(wrap, wrap)
            cl.rightMargin = px(8)
            tokenRow.addView(pill("Limpar") {
                prefs.edit().remove("token").apply()
                Toast.makeText(this, "Token removido", Toast.LENGTH_SHORT).show()
                reload(); showSettings()
            }, cl)
            tokenRow.addView(pill("Alterar") { askToken() })
        } else {
            tokenRow.addView(pill("Adicionar") { askToken() })
        }
        gh.addView(tokenRow)

        // limite da API (GET /rate_limit não conta no próprio limite)
        gh.addView(divider(), dividerLp())
        val rateRow = LinearLayout(this)
        rateRow.orientation = LinearLayout.VERTICAL
        rateRow.setPadding(px(16), px(12), px(16), px(16))
        rateRow.addView(tv("Limite da API", 16f, col(R.color.texto), Fonts.bold))
        val rateSub = tv("Consultando…", 13f, col(R.color.texto_2), medium)
        rateSub.setPadding(0, px(2), 0, 0)
        rateRow.addView(rateSub)
        val rateBox = FrameLayout(this)
        rateBox.addView(FlatBar(this, 0f, col(R.color.trilho), col(R.color.primaria)), FrameLayout.LayoutParams(match, px(6)))
        val rateLp = LinearLayout.LayoutParams(match, px(6))
        rateLp.topMargin = px(10)
        rateRow.addView(rateBox, rateLp)
        gh.addView(rateRow)
        page.addView(gh)
        pool.execute {
            try {
                val core = JSONObject(httpText("https://api.github.com/rate_limit", token.ifEmpty { null }))
                    .getJSONObject("resources").getJSONObject("core")
                val limit = core.getInt("limit")
                val remaining = core.getInt("remaining")
                val reset = core.getLong("reset")
                ui.post {
                    if (inSettings) {
                        val br = Locale("pt", "BR")
                        rateSub.text = String.format(br, "%,d", remaining) + " de " + String.format(br, "%,d", limit) +
                            " restantes · renova às " + fmtDate(reset * 1000L, "HH:mm")
                        rateBox.removeAllViews()
                        val frac = if (limit > 0) remaining / limit.toFloat() else 0f
                        rateBox.addView(FlatBar(this, frac, col(R.color.trilho), col(R.color.primaria)), FrameLayout.LayoutParams(match, px(6)))
                    }
                }
            } catch (e: Exception) {
                ui.post { rateSub.text = "Não foi possível consultar" }
            }
        }

        // Aparência · tema
        page.addView(section("Aparência", false))
        val look = group()
        val themeRow = row()
        themeRow.addView(tv("Tema", 16f, col(R.color.texto), Fonts.bold), LinearLayout.LayoutParams(0, wrap, 1f))
        val seg = LinearLayout(this)
        seg.orientation = LinearLayout.HORIZONTAL
        seg.background = shape(col(R.color.superficie_2), 999)
        seg.setPadding(px(3), px(3), px(3), px(3))
        val current = prefs.getString("theme", "system")
        for ((key, name) in listOf("system" to "Sistema", "light" to "Claro", "dark" to "Escuro")) {
            val sel = current == key
            val o = tv(name, 13f, if (sel) col(R.color.sobre_primaria) else col(R.color.texto), if (sel) Fonts.bold else medium)
            o.gravity = Gravity.CENTER
            o.setPadding(px(14), px(7), px(14), px(7))
            if (sel) o.background = shape(col(R.color.primaria), 999)
            o.setOnClickListener {
                if (!sel) { prefs.edit().putString("theme", key).apply(); recreate() }
            }
            seg.addView(o)
        }
        themeRow.addView(seg)
        look.addView(themeRow)
        page.addView(look)

        // Atualizações em segundo plano
        page.addView(section("Atualizações", false))
        val upd = group()
        upd.addView(switchRow("Verificar em segundo plano", "A cada 6 horas", "bg_check", false) { on ->
            if (on) { askNotificationPermission(); UpdateChecker.ensureScheduled(this) } else UpdateChecker.cancel(this)
        })
        upd.addView(divider(), dividerLp())
        upd.addView(switchRow("Notificar quando houver novidade", null, "notify", true) { on ->
            if (on) askNotificationPermission()
        })
        upd.addView(divider(), dividerLp())
        upd.addView(switchRow("Baixar só no Wi-Fi", null, "wifi_only", false))
        page.addView(upd)

        // Armazenamento
        page.addView(section("Armazenamento", false))
        val store = group()
        val files = File(cacheDir, "apks").listFiles()?.filter { it.isFile }.orEmpty()
        val bytes = files.sumOf { it.length() }
        val storeRow = row()
        val storeLeft = LinearLayout(this)
        storeLeft.orientation = LinearLayout.VERTICAL
        storeLeft.addView(tv("APKs baixados", 16f, col(R.color.texto), Fonts.bold))
        val storeText = if (files.isEmpty()) "nenhum arquivo"
            else files.size.toString() + (if (files.size == 1) " arquivo" else " arquivos") + " · " + mb(bytes)
        val storeSub = tv(storeText, 13f, col(R.color.texto_2), medium)
        storeSub.setPadding(0, px(2), 0, 0)
        storeLeft.addView(storeSub)
        storeRow.addView(storeLeft, LinearLayout.LayoutParams(0, wrap, 1f))
        if (files.isNotEmpty()) {
            storeRow.addView(pill("Limpar") {
                files.forEach { it.delete() }
                showSettings()
            })
        }
        store.addView(storeRow)
        store.addView(divider(), dividerLp())
        store.addView(switchRow("Apagar APK depois de instalar", null, "delete_after", true))
        page.addView(store)

        // Sobre
        page.addView(section("Sobre", false))
        val about = group()
        val verName = try { packageManager.getPackageInfo(packageName, 0).versionName.orEmpty() } catch (e: Exception) { "" }
        val aboutRow = row()
        aboutRow.isClickable = true
        aboutRow.setOnClickListener { openUrl("https://github.com/geg-labs/geg-store") }
        val ico = ImageView(this)
        ico.setImageDrawable(packageManager.getApplicationIcon(packageName))
        ico.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, 10 * dp) }
        }
        ico.clipToOutline = true
        val icoLp = LinearLayout.LayoutParams(px(40), px(40))
        icoLp.rightMargin = px(12)
        aboutRow.addView(ico, icoLp)
        val aboutLeft = LinearLayout(this)
        aboutLeft.orientation = LinearLayout.VERTICAL
        aboutLeft.addView(tv("GEG Store " + verName, 16f, col(R.color.texto), Fonts.bold))
        val aboutSub = tv("geg-labs/geg-store", 13f, col(R.color.texto_2), medium)
        aboutSub.setPadding(0, px(2), 0, 0)
        aboutLeft.addView(aboutSub)
        aboutRow.addView(aboutLeft, LinearLayout.LayoutParams(0, wrap, 1f))
        aboutRow.addView(Glyph(this, Glyph.EXTERNAL, col(R.color.texto_2)), LinearLayout.LayoutParams(px(18), px(18)))
        about.addView(aboutRow)
        about.addView(divider(), dividerLp())
        val listRow = row()
        listRow.isClickable = true
        listRow.setOnClickListener { pickApps() }
        val listLeft = LinearLayout(this)
        listLeft.orientation = LinearLayout.VERTICAL
        listLeft.addView(tv("Lista de apps", 16f, col(R.color.texto), Fonts.bold))
        val listSub = tv("apps.json (main) · " + fixed.size + " fixos + " + selectedSet().size + " escolhidos", 13f, col(R.color.texto_2), medium)
        listSub.setPadding(0, px(2), 0, 0)
        listLeft.addView(listSub)
        listRow.addView(listLeft, LinearLayout.LayoutParams(0, wrap, 1f))
        val chev = Glyph(this, Glyph.CHEVRON_DOWN, col(R.color.texto_2))
        chev.rotation = -90f
        listRow.addView(chev, LinearLayout.LayoutParams(px(18), px(18)))
        about.addView(listRow)
        page.addView(about)

        val scroll = ScrollView(this)
        scroll.isFillViewport = true
        scroll.addView(page)
        showScreen(scroll, if (again) 0 else 1)
    }

    private fun askToken() {
        val input = dialogField("github_pat_...", token, password = true)
        showDialog(
            "Token do GitHub", "Opcional. Só para repositórios privados (leitura de Contents).", field = input,
            positive = "Salvar"
        ) {
            prefs.edit().putString("token", input.text.toString().trim()).apply(); reload()
            if (inSettings) showSettings()
        }
    }

    // ---------- Diálogo no estilo do design ----------

    /** Campo de texto do diálogo: caixa superficie_2, raio 14, 48 dp, sem sublinhado. */
    private fun dialogField(hint: String, value: String = "", password: Boolean = false): EditText {
        val dp = resources.displayMetrics.density
        val e = EditText(this)
        e.hint = hint
        e.setText(value)
        e.setSelection(value.length)
        e.setSingleLine(true)
        e.textSize = 15f
        e.typeface = Fonts.medium
        e.setTextColor(getColor(R.color.texto))
        e.setHintTextColor(getColor(R.color.texto_2))
        e.background = GradientDrawable().apply { setColor(getColor(R.color.superficie_2)); cornerRadius = 14 * dp }
        e.setPadding((14 * dp).toInt(), 0, (14 * dp).toInt(), 0)
        e.minHeight = (48 * dp).toInt()
        if (password) e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        return e
    }

    /**
     * Diálogo do app (no lugar do AlertDialog do sistema): cartão superficie com raio 28 e padding 24, título
     * Título/Seção (18 Bold), texto Corpo em texto_2, campo ou lista opcionais e botões em pílula à direita
     * (Cancelar tonal, ação em primaria). [items] = (título, detalhe) por linha; tocar numa linha chama [onItem].
     */
    private fun showDialog(
        title: String, message: String? = null, field: EditText? = null,
        items: List<Pair<String, String>>? = null, onItem: ((Int) -> Unit)? = null,
        negative: String = "Cancelar", positive: String? = null, onPositive: (() -> Unit)? = null
    ) {
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val d = android.app.Dialog(this)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(px(24), px(24), px(24), px(16))
        val bg = GradientDrawable().apply { setColor(getColor(R.color.superficie)); cornerRadius = 28 * dp }
        if (isDark) bg.setStroke(px(1), 0x0FFFFFFF)
        box.background = bg
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

        val t = TextView(this)
        t.text = title
        t.textSize = 18f
        t.typeface = Fonts.bold
        t.setTextColor(getColor(R.color.texto))
        box.addView(t)
        if (message != null) {
            val m = TextView(this)
            m.text = message
            m.textSize = 14f
            m.typeface = Fonts.medium
            m.setTextColor(getColor(R.color.texto_2))
            m.setLineSpacing(0f, 1.15f)
            val ml = LinearLayout.LayoutParams(match, wrap)
            ml.topMargin = px(8)
            box.addView(m, ml)
        }
        if (field != null) {
            val fl = LinearLayout.LayoutParams(match, wrap)
            fl.topMargin = px(16)
            box.addView(field, fl)
        }
        if (items != null) {
            val list = LinearLayout(this)
            list.orientation = LinearLayout.VERTICAL
            items.forEachIndexed { i, (main, sub) ->
                val row = LinearLayout(this)
                row.orientation = LinearLayout.VERTICAL
                row.gravity = Gravity.CENTER_VERTICAL
                row.setPadding(px(12), px(10), px(12), px(10))
                row.minimumHeight = px(56)
                val shape = GradientDrawable().apply { setColor(Color.BLACK); cornerRadius = 14 * dp }
                row.background = RippleDrawable(android.content.res.ColorStateList.valueOf(0x1F808080), null, shape)
                val a = TextView(this)
                a.text = main; a.textSize = 15f; a.typeface = Fonts.bold; a.setTextColor(getColor(R.color.texto))
                row.addView(a)
                if (sub.isNotEmpty()) {
                    val b = TextView(this)
                    b.text = sub; b.textSize = 13f; b.typeface = Fonts.medium; b.setTextColor(getColor(R.color.texto_2))
                    row.addView(b)
                }
                row.setOnClickListener { d.dismiss(); onItem?.invoke(i) }
                list.addView(row, LinearLayout.LayoutParams(match, wrap))
            }
            val sc = object : ScrollView(this) {
                override fun onMeasure(w: Int, h: Int) =
                    super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(px(360), View.MeasureSpec.AT_MOST))
            }
            sc.addView(list)
            val sl = LinearLayout.LayoutParams(match, wrap)
            sl.topMargin = px(12)
            sl.leftMargin = -px(12); sl.rightMargin = -px(12)
            box.addView(sc, sl)
        }

        val buttons = LinearLayout(this)
        buttons.orientation = LinearLayout.HORIZONTAL
        buttons.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        fun pill(label: String, bgc: Int, fg: Int, click: () -> Unit): View {
            val b = TextView(this)
            b.text = label
            b.textSize = 14f
            b.typeface = Fonts.bold
            b.setTextColor(fg)
            b.gravity = Gravity.CENTER
            b.setPadding(px(20), 0, px(20), 0)
            b.background = RippleDrawable(android.content.res.ColorStateList.valueOf(0x33808080),
                GradientDrawable().apply { setColor(bgc); cornerRadius = 999 * dp },
                GradientDrawable().apply { setColor(Color.BLACK); cornerRadius = 999 * dp })
            b.setOnClickListener { click() }
            return b
        }
        buttons.addView(pill(negative, getColor(R.color.neutro_tonal), getColor(R.color.texto)) { d.dismiss() },
            LinearLayout.LayoutParams(wrap, px(40)))
        if (positive != null) {
            val lp = LinearLayout.LayoutParams(wrap, px(40))
            lp.leftMargin = px(8)
            buttons.addView(pill(positive, getColor(R.color.primaria), getColor(R.color.sobre_primaria)) {
                d.dismiss(); onPositive?.invoke()
            }, lp)
        }
        val bl = LinearLayout.LayoutParams(match, wrap)
        bl.topMargin = px(20)
        box.addView(buttons, bl)

        d.setContentView(box)
        d.window?.let { w ->
            w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            val width = minOf(resources.displayMetrics.widthPixels - px(48), px(400))
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
            w.setDimAmount(0.4f)
            if (field != null) w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        }
        field?.setOnEditorActionListener { _, _, _ -> d.dismiss(); onPositive?.invoke(); true }
        d.show()
        field?.requestFocus()
    }

    // ---------- Escolher apps ----------

    private fun selectedSet(): Set<String> = prefs.getStringSet("selected", emptySet()).orEmpty()

    /** Liga/desliga um repo na loja sem recarregar tudo. Repos do apps.json (fixos) não mudam. */
    private fun setSelected(repo: String, on: Boolean) {
        if (repo in fixed) return
        val sel = selectedSet().toMutableSet()
        if (on) sel.add(repo) else sel.remove(repo)
        prefs.edit().putStringSet("selected", sel).apply()
        if (on) {
            if (apps.none { it.repo == repo }) {
                val e = AppEntry(repo.substringAfter('/'), repo)
                apps.add(e)
                pool.execute { fetchRelease(e) }
            }
        } else {
            apps.removeAll { it.repo == repo }
            releases.remove(repo); errors.remove(repo); errMeta.remove(repo)
            if (expanded == repo) expanded = null
        }
        adapter.notifyDataSetChanged()
    }

    /** "APK em build-19" / "sem release com APK": null = ainda não sabemos. */
    private fun apkInfo(repo: String): String? {
        if (releases.containsKey(repo)) return releases[repo]?.tag ?: ""
        return repoTag[repo]
    }

    private fun fetchRepoTag(repo: String) {
        if (!repoFetching.add(repo)) return
        pool.execute {
            val tag = try {
                val arr = JSONArray(httpText("https://api.github.com/repos/$repo/releases?per_page=10", token.ifEmpty { null }))
                var found = ""
                for (i in 0 until arr.length()) {
                    val r = arr.getJSONObject(i)
                    if (r.optBoolean("draft")) continue
                    val assets = r.getJSONArray("assets")
                    var has = false
                    for (j in 0 until assets.length()) {
                        if (assets.getJSONObject(j).getString("name").endsWith(".apk")) { has = true; break }
                    }
                    if (has) { found = r.getString("tag_name"); break }
                }
                found
            } catch (e: Exception) { "?" }
            ui.post {
                if (tag == "?") repoTagFailAt[repo] = SystemClock.uptimeMillis()
                repoTag[repo] = tag
                repoFetching.remove(repo)
                pickerAdapter?.notifyDataSetChanged()
            }
        }
    }

    /** Lista os repos dos donos em OWNERS (com token: tudo que o usuário acessa nesses donos). */
    private fun loadRepoList() {
        pickerLoading = true; pickerError = null
        pickerAdapter?.refresh()
        pool.execute {
            try {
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
                ui.post { pickerRepos = repos; pickerLoading = false; pickerAdapter?.refresh() }
            } catch (e: Exception) {
                val msg = describe(e)
                ui.post { pickerLoading = false; pickerError = msg; pickerAdapter?.refresh() }
            }
        }
    }

    /** Aceita "dono/repo" ou um endereço do GitHub. */
    private fun parseRepo(text: String): String? {
        val t = text.trim().removeSuffix("/").removeSuffix(".git")
        val url = Regex("github\\.com/([^/\\s]+)/([^/\\s?#]+)").find(t)
        if (url != null) return url.groupValues[1] + "/" + url.groupValues[2].removeSuffix(".git")
        val plain = Regex("^([^/\\s]+)/([^/\\s]+)$").find(t) ?: return null
        return plain.groupValues[1] + "/" + plain.groupValues[2]
    }

    private fun addRepoDialog() {
        val input = dialogField("dono/repo ou endereço do GitHub")
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        showDialog(
            "Adicionar repositório", "Qualquer repositório público com release que tenha um .apk.", field = input,
            positive = "Adicionar"
        ) {
            val repo = parseRepo(input.text.toString())
            if (repo == null) {
                Toast.makeText(this, "Endereço inválido", Toast.LENGTH_SHORT).show()
            } else {
                if (repo !in pickerRepos) pickerRepos = (pickerRepos + repo).sorted()
                setSelected(repo, true)
                pickerAdapter?.refresh()
            }
        }
    }

    /** Tela Escolher apps: busca, filtro por dono, grupos Na loja / Outros repositórios. */
    private fun pickApps() {
        val again = inPicker
        inPicker = true
        inSettings = false
        pickerQuery = ""
        pickerOwner = null
        applySystemBars(!isDark)
        val dp = resources.displayMetrics.density
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        fun px(v: Int) = (v * dp).toInt()
        fun col(id: Int) = getColor(id)
        fun shape(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = radius * dp }
        val tvr = TypedValue()
        val hasRipple = theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tvr, true)
        fun iconButton(glyph: Int, desc: String, onClick: () -> Unit): View {
            val b = FrameLayout(this)
            if (hasRipple) b.setBackgroundResource(tvr.resourceId)
            b.contentDescription = desc
            b.setOnClickListener { onClick() }
            b.addView(Glyph(this, glyph, col(R.color.texto)), FrameLayout.LayoutParams(px(24), px(24), Gravity.CENTER))
            return b
        }

        val page = LinearLayout(this)
        page.orientation = LinearLayout.VERTICAL
        page.setPadding(0, statusTop, 0, 0)

        // barra: voltar, título, recarregar
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.addView(iconButton(Glyph.ARROW_LEFT, "Voltar") { showMain() }, LinearLayout.LayoutParams(px(44), px(44)))
        val title = TextView(this)
        title.text = "Escolher apps"
        title.textSize = 20f
        title.typeface = Fonts.bold
        title.setTextColor(col(R.color.texto))
        val tlp = LinearLayout.LayoutParams(0, wrap, 1f)
        tlp.leftMargin = px(8)
        bar.addView(title, tlp)
        bar.addView(iconButton(Glyph.REFRESH, "Recarregar") { loadRepoList() }, LinearLayout.LayoutParams(px(44), px(44)))
        val barLp = LinearLayout.LayoutParams(match, px(44))
        barLp.leftMargin = px(16); barLp.rightMargin = px(16)
        page.addView(bar, barLp)

        // busca
        val sbox = LinearLayout(this)
        sbox.orientation = LinearLayout.HORIZONTAL
        sbox.gravity = Gravity.CENTER_VERTICAL
        sbox.setPadding(px(14), 0, px(14), 0)
        sbox.background = shape(col(R.color.superficie), 18)
        sbox.addView(Glyph(this, Glyph.SEARCH, col(R.color.texto_2)), LinearLayout.LayoutParams(px(20), px(20)))
        val edit = EditText(this)
        edit.background = null
        edit.hint = "Buscar repositório"
        edit.setHintTextColor(col(R.color.texto_2))
        edit.setTextColor(col(R.color.texto))
        edit.textSize = 16f
        edit.setSingleLine(true)
        edit.setPadding(0, 0, 0, 0)
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                pickerQuery = s?.toString().orEmpty()
                pickerEnter.begin(35L)
                pickerAdapter?.refresh()
            }
        })
        val elp = LinearLayout.LayoutParams(0, match, 1f)
        elp.leftMargin = px(10)
        sbox.addView(edit, elp)
        val slp = LinearLayout.LayoutParams(match, px(48))
        slp.leftMargin = px(16); slp.rightMargin = px(16); slp.topMargin = px(12)
        page.addView(sbox, slp)

        // filtro por dono
        val scroller = HorizontalScrollView(this)
        scroller.isHorizontalScrollBarEnabled = false
        scroller.overScrollMode = View.OVER_SCROLL_NEVER
        val chips = LinearLayout(this)
        chips.orientation = LinearLayout.HORIZONTAL
        chips.gravity = Gravity.CENTER_VERTICAL
        chips.setPadding(px(16), 0, px(8), 0)
        scroller.addView(chips, FrameLayout.LayoutParams(wrap, match))
        fun buildChips() {
            chips.removeAllViews()
            val owners: List<String?> = listOf<String?>(null) + OWNERS
            for (o in owners) {
                val sel = pickerOwner == o
                val fg = if (sel) col(R.color.sobre_primaria_suave) else col(R.color.texto)
                val c = LinearLayout(this)
                c.orientation = LinearLayout.HORIZONTAL
                c.gravity = Gravity.CENTER
                c.setPadding(px(if (sel) 10 else 14), 0, px(14), 0)
                val bg = shape(if (sel) col(R.color.primaria_suave) else col(R.color.superficie), 999)
                if (!sel) bg.setStroke(px(1), col(R.color.contorno))
                c.background = bg
                if (sel) {
                    val ilp = LinearLayout.LayoutParams(px(16), px(16))
                    ilp.rightMargin = px(6)
                    c.addView(Glyph(this, Glyph.CHECK, fg), ilp)
                }
                val label = TextView(this)
                label.text = o ?: "Todos"
                label.textSize = 13f
                label.typeface = Fonts.bold
                label.setTextColor(fg)
                c.addView(label)
                c.isClickable = true
                c.setOnClickListener {
                    pickerOwner = o
                    buildChips()
                    pickerEnter.begin()
                    pickerAdapter?.refresh()
                    pickerList?.setSelection(0)
                }
                val lp = LinearLayout.LayoutParams(wrap, px(34))
                lp.rightMargin = px(8)
                chips.addView(c, lp)
            }
        }
        buildChips()
        val clp = LinearLayout.LayoutParams(match, px(34))
        clp.topMargin = px(12)
        page.addView(scroller, clp)

        // lista
        val lv = ListView(this)
        lv.divider = null
        lv.selector = android.graphics.drawable.ColorDrawable(0)
        lv.clipToPadding = false
        lv.setPadding(0, px(4), 0, px(24))
        val pa = PickerAdapter()
        pickerAdapter = pa
        pickerList = lv
        pickerEnter.begin()
        lv.adapter = pa
        page.addView(lv, LinearLayout.LayoutParams(match, 0, 1f))

        showScreen(page, if (again) 0 else 1)
        if (pickerRepos.isEmpty()) loadRepoList() else pa.refresh()
    }

    // ---------- carregamento ----------

    private fun reload() {
        errors.clear(); errMeta.clear(); retryStart.clear(); shakeAt.clear(); revealAt.clear(); linger.clear()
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
            val fixedSet = list.map { it.repo }.toSet()
            ui.post { fixed = fixedSet; apps.clear(); apps.addAll(all); releases.clear(); listLoaded = true; mainEnter.begin(); adapter.notifyDataSetChanged() }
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
                        found = Release(
                            r.getString("tag_name"), a.getString("browser_download_url"), a.getString("url"), a.optLong("size"),
                            a.optString("name"), r.optString("published_at"), r.optString("body"), r.optString("html_url")
                        )
                        break
                    }
                }
                if (found != null) break
            }
            afterRetry(app.repo) { wasRetry ->
                releases[app.repo] = found
                loadRemoteIcon(app)
                if (found == null) {
                    fail(app.repo, "Release sem APK", "https://github.com/${app.repo}/releases", "Nenhum asset .apk nas releases")
                    if (wasRetry) shakeAt[app.repo] = SystemClock.uptimeMillis()
                } else if (wasRetry) {
                    errors.remove(app.repo)
                    revealAt[app.repo] = SystemClock.uptimeMillis()
                    if (filter == "err") {
                        linger.add(app.repo)
                        ui.postDelayed({ if (linger.remove(app.repo)) adapter.notifyDataSetChanged() }, 1500L)
                    }
                }
                adapter.notifyDataSetChanged()
            }
        } catch (e: Exception) {
            val msg = describe(e)
            val tech = "${e.javaClass.simpleName}: ${e.message}"
            afterRetry(app.repo) { wasRetry ->
                fail(app.repo, msg, "https://api.github.com/repos/${app.repo}/releases", tech)
                if (wasRetry) shakeAt[app.repo] = SystemClock.uptimeMillis()
                adapter.notifyDataSetChanged()
            }
        }
    }

    /** Entrega o resultado na UI; se veio de um Repetir, espera o ícone girar pelo menos 700 ms. */
    private fun afterRetry(repo: String, block: (Boolean) -> Unit) {
        val st = retryStart[repo]
        val wait = if (st == null) 0L else maxOf(0L, st + 700L - SystemClock.uptimeMillis())
        ui.postDelayed({ block(retryStart.remove(repo) != null) }, wait)
    }

    /** Repetir: baixa de novo se já há release; senão busca a release outra vez. */
    /**
     * Repetir: o cartão fica no lugar (continua "Com erro") e o botão vira "Buscando…" com o ícone girando até a
     * resposta. Falhou de novo → o botão balança; deu certo → o estado novo entra com fade.
     */
    private fun retry(app: AppEntry) {
        if (releases[app.repo] != null) { download(app); return }
        if (retryStart.containsKey(app.repo)) return
        retryStart[app.repo] = SystemClock.uptimeMillis()
        adapter.notifyDataSetChanged()
        pool.execute { fetchRelease(app) }
    }

    private fun fail(repo: String, msg: String, url: String, tech: String) {
        errors[repo] = msg
        errMeta[repo] = ErrMeta(url, tech, System.currentTimeMillis(), (errMeta[repo]?.tries ?: 0) + 1)
    }

    private fun openUrl(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (e: Exception) { Toast.makeText(this, "Não foi possível abrir o link", Toast.LENGTH_SHORT).show() }
    }

    private fun copyText(label: String, text: String, done: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, done, Toast.LENGTH_SHORT).show()
    }

    private fun uninstall(app: AppEntry) {
        val pkg = pkgOf(app)
        if (pkg.isNotEmpty()) startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")))
    }

    private fun parseIso(s: String): Long = try {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        f.timeZone = java.util.TimeZone.getTimeZone("UTC")
        f.parse(s)?.time ?: 0L
    } catch (e: Exception) { 0L }

    private fun fmtDate(ms: Long, pattern: String): String =
        java.text.SimpleDateFormat(pattern, Locale("pt", "BR")).format(java.util.Date(ms)).replace(".", "")

    private fun ago(ms: Long): String {
        val min = (System.currentTimeMillis() - ms) / 60000
        val day = min / (60 * 24)
        return when {
            min < 1 -> "agora"
            min < 60 -> "há $min min"
            day < 1 -> "há ${min / 60} h"
            day < 30 -> "há $day ${if (day == 1L) "dia" else "dias"}"
            day < 365 -> "há ${day / 30} ${if (day / 30 == 1L) "mês" else "meses"}"
            else -> "há ${day / 365} ${if (day / 365 == 1L) "ano" else "anos"}"
        }
    }

    /** "Hoje, 14:40" ou "10 dez, 14:40". */
    private fun errWhen(ms: Long): String {
        val day = java.text.SimpleDateFormat("yyyyMMdd", Locale.US)
        val today = day.format(java.util.Date()) == day.format(java.util.Date(ms))
        return if (today) "Hoje, " + fmtDate(ms, "HH:mm") else fmtDate(ms, "d MMM, HH:mm")
    }

    /** Mensagem curta para o usuário (catálogo do DESIGN.md). */
    private fun describe(e: Exception, pct: Int = -1): String {
        val m = e.message.orEmpty()
        return when {
            e is RateLimitException ->
                if (e.resetAt > 0L) "Limite do GitHub atingido · libera às " + fmtDate(e.resetAt * 1000L, "HH:mm")
                else "Limite do GitHub atingido"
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
                if (code !in 200..299) {
                    if ((code == 403 || code == 429) && c.getHeaderField("X-RateLimit-Remaining") == "0") {
                        throw RateLimitException(c.getHeaderField("X-RateLimit-Reset")?.toLongOrNull() ?: 0L)
                    }
                    throw RuntimeException("HTTP $code")
                }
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
                if (prefs.getBoolean("delete_after", true)) {
                    File(cacheDir, "apks/" + app.repo.replace("/", "_") + ".apk").delete()
                }
            }
        }
        val v = info.versionName.orEmpty()
        val same = v == rel.tag || v == rel.tag.removePrefix("v") || prefs.getString("tag_${app.repo}", null) == rel.tag
        return if (same) "ok" else "update"
    }

    private fun download(app: AppEntry, only: Release? = null) {
        val rel = only ?: releases[app.repo] ?: return
        if (!packageManager.canRequestPackageInstalls()) {
            Toast.makeText(this, "Permita instalar apps desta fonte e toque de novo", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        if (prefs.getBoolean("wifi_only", false)) {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            if (cm.isActiveNetworkMetered) {
                queue.clear()
                fail(app.repo, "Sem Wi-Fi · Baixar só no Wi-Fi está ligado", rel.publicUrl, "rede móvel/medida")
                adapter.notifyDataSetChanged()
                return
            }
        }
        errors.remove(app.repo); canceled.remove(app.repo)
        progress[app.repo] = Prog(-1, 0L, rel.size); adapter.notifyDataSetChanged()
        pool.execute {
            var last = -2
            try {
                val dir = File(cacheDir, "apks").apply { mkdirs(); if (prefs.getBoolean("delete_after", true)) listFiles()?.forEach { it.delete() } }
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
                val installedNow = installedInfo(pkgInfo.packageName)
                if (installedNow != null && differentSignature(out, pkgInfo.packageName)) {
                    throw RuntimeException("Assinatura diferente · desinstale antes")
                }
                if (installedNow != null && versionCodeOf(pkgInfo) < versionCodeOf(installedNow)) {
                    throw RuntimeException("Versão mais antiga · desinstale antes")
                }
                ui.post { progress.remove(app.repo); errMeta.remove(app.repo); adapter.notifyDataSetChanged(); install(app, rel, out) }
            } catch (e: Canceled) {
                ui.post { progress.remove(app.repo); canceled.remove(app.repo); adapter.notifyDataSetChanged() }
            } catch (e: Exception) {
                val msg = describe(e, last)
                val tech = "${e.javaClass.simpleName}: ${e.message}"
                ui.post {
                    // a barra achata e fica vermelha (200 ms), fica parada ~1 s e só então vira o estado Erro
                    failStart[app.repo] = SystemClock.uptimeMillis()
                    adapter.notifyDataSetChanged()
                    ui.postDelayed({
                        failStart.remove(app.repo); progress.remove(app.repo)
                        fail(app.repo, msg, rel.publicUrl, tech)
                        adapter.notifyDataSetChanged(); nextInQueue()
                    }, 1200L)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun versionCodeOf(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

    /** Primeiro asset .apk de uma release (ignora rascunhos); null se não tiver. */
    private fun releaseWithApk(r: JSONObject): Release? {
        if (r.optBoolean("draft")) return null
        val assets = r.getJSONArray("assets")
        for (j in 0 until assets.length()) {
            val a = assets.getJSONObject(j)
            if (a.getString("name").endsWith(".apk")) {
                return Release(
                    r.getString("tag_name"), a.getString("browser_download_url"), a.getString("url"), a.optLong("size"),
                    a.optString("name"), r.optString("published_at"), r.optString("body"), r.optString("html_url")
                )
            }
        }
        return null
    }

    /** Chip "Versões anteriores": lista as releases com APK e baixa a escolhida. */
    private fun showOlderVersions(app: AppEntry) {
        Toast.makeText(this, "Buscando versões…", Toast.LENGTH_SHORT).show()
        pool.execute {
            try {
                val arr = JSONArray(httpText("https://api.github.com/repos/${app.repo}/releases?per_page=30", token.ifEmpty { null }))
                val list = ArrayList<Release>()
                for (i in 0 until arr.length()) releaseWithApk(arr.getJSONObject(i))?.let { list.add(it) }
                ui.post { chooseOlder(app, list) }
            } catch (e: Exception) {
                val msg = describe(e)
                ui.post { Toast.makeText(this, "Não foi possível listar: $msg", Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun chooseOlder(app: AppEntry, list: List<Release>) {
        if (list.size <= 1) {
            Toast.makeText(this, "Só existe uma versão com APK", Toast.LENGTH_SHORT).show()
            return
        }
        val items = list.mapIndexed { i, r ->
            val d = parseIso(r.published)
            Pair(r.tag + (if (i == 0) " · mais recente" else ""),
                (if (d > 0L) fmtDate(d, "d MMM yyyy") + " · " else "") + mb(r.size))
        }
        showDialog("Versões anteriores", items = items, onItem = { confirmOlder(app, list[it]) }, negative = "Fechar")
    }

    private fun confirmOlder(app: AppEntry, rel: Release) {
        showDialog(
            "Instalar " + rel.tag + "?",
            "O Android não deixa instalar uma versão mais antiga por cima da atual. " +
                "Se o app já está instalado, desinstale antes (isso apaga os dados do app). Baixar mesmo assim?",
            positive = "Baixar"
        ) { download(app, rel) }
    }

    @Suppress("DEPRECATION")
    private fun signatures(info: PackageInfo?): Set<String> {
        if (info == null) return emptySet()
        val arr = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
        return arr?.map { it.toCharsString() }?.toSet().orEmpty()
    }

    /** true se o APK baixado e o app instalado têm assinaturas diferentes (o Android recusaria a atualização). */
    @Suppress("DEPRECATION")
    private fun differentSignature(file: File, pkg: String): Boolean {
        val flag = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val installedSigs = try { signatures(packageManager.getPackageInfo(pkg, flag)) } catch (e: Exception) { return false }
        val archiveSigs = signatures(packageManager.getPackageArchiveInfo(file.path, flag))
        return installedSigs.isNotEmpty() && archiveSigs.isNotEmpty() && installedSigs != archiveSigs
    }

    /** Ao voltar do instalador: se o app não foi atualizado, o usuário cancelou. */
    private fun checkInstalled(repo: String) {
        val app = apps.firstOrNull { it.repo == repo } ?: return
        val before = prefs.getString("pending_$repo", null)?.substringAfter('|')?.toLongOrNull() ?: return
        val info = installedInfo(pkgOf(app))
        if (info == null || info.lastUpdateTime <= before) {
            fail(repo, "Instalação cancelada", releases[repo]?.publicUrl.orEmpty(), "Instalador fechado sem atualizar o app")
        }
    }

    private fun install(app: AppEntry, rel: Release, file: File) {
        val last = installedInfo(pkgOf(app))?.lastUpdateTime ?: 0L
        prefs.edit().putString("pending_${app.repo}", "${rel.tag}|$last").apply()
        installing.add(app.repo)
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

    private inner class PickerAdapter : BaseAdapter() {
        private var items: List<PItem> = emptyList()
        private val dp get() = resources.displayMetrics.density
        private fun px(v: Int) = (v * dp).toInt()
        private fun col(id: Int) = getColor(id)
        private val medium: Typeface = Fonts.medium

        fun refresh() {
            build()
            notifyDataSetChanged()
        }

        private fun build() {
            val q = norm(pickerQuery.trim())
            val own = pickerOwner
            fun ok(r: String) = (own == null || r.startsWith("$own/")) && (q.isEmpty() || norm(r).contains(q))
            val storeSet = apps.map { it.repo }.toSet()
            val store = apps.map { it.repo }.filter { ok(it) }
            val others = pickerRepos.filter { it !in storeSet && ok(it) }.sorted()
            val out = ArrayList<PItem>()
            fun group(title: String, list: List<String>) {
                if (list.isEmpty()) return
                out.add(PItem(0, title + " · " + list.size))
                list.forEachIndexed { i, r ->
                    val pos = if (list.size == 1) 0 else if (i == 0) 1 else if (i == list.size - 1) 3 else 2
                    out.add(PItem(1, repo = r, pos = pos))
                }
            }
            group("NA LOJA", store)
            group("OUTROS REPOSITÓRIOS", others)
            val err = pickerError
            if (pickerLoading) out.add(PItem(3, "Carregando repositórios…"))
            else if (err != null) out.add(PItem(3, "Não foi possível carregar: $err"))
            else if (store.isEmpty() && others.isEmpty()) out.add(PItem(3, "Nenhum repositório encontrado"))
            out.add(PItem(2))
            items = out
        }

        override fun getCount() = items.size
        override fun getItem(i: Int): Any? = null
        override fun getItemId(i: Int) = i.toLong()
        override fun getViewTypeCount() = 4
        override fun getItemViewType(i: Int) = items[i].type

        private fun tv(t: String, size: Float, color: Int, face: Typeface): TextView {
            val v = TextView(this@MainActivity)
            v.text = t; v.textSize = size; v.setTextColor(color); v.typeface = face
            return v
        }

        private fun iconFor(repo: String): View {
            val size = px(44)
            val box = FrameLayout(this@MainActivity)
            box.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, 12 * dp) }
            }
            box.clipToOutline = true
            val entry = apps.firstOrNull { it.repo == repo }
            val real: Drawable? = try {
                if (entry != null) packageManager.getApplicationIcon(pkgOf(entry).ifEmpty { "-" }) else null
            } catch (e: Exception) { null }
            val d = real ?: icons[repo]
            if (d != null) {
                val iv = ImageView(this@MainActivity)
                iv.setImageDrawable(d)
                iv.scaleType = ImageView.ScaleType.FIT_CENTER
                box.addView(iv, FrameLayout.LayoutParams(-1, -1))
            } else {
                val name = repo.substringAfter('/')
                val hue = ((name.hashCode() % 360) + 360) % 360
                val bg = GradientDrawable()
                bg.setColor(Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.55f, 0.80f)))
                bg.cornerRadius = 12 * dp
                box.background = bg
                val letter = tv(name.firstOrNull()?.uppercase() ?: "?", 18f, Color.WHITE, Fonts.bold)
                letter.gravity = Gravity.CENTER
                box.addView(letter, FrameLayout.LayoutParams(-1, -1))
            }
            val lp = LinearLayout.LayoutParams(size, size)
            lp.rightMargin = px(12)
            box.layoutParams = lp
            return box
        }

        private fun rowBackground(pos: Int): GradientDrawable {
            val r = 20 * dp
            val bg = GradientDrawable()
            bg.setColor(col(R.color.superficie))
            val top = if (pos == 0 || pos == 1) r else 0f
            val bottom = if (pos == 0 || pos == 3) r else 0f
            bg.cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
            return bg
        }

        override fun getView(i: Int, convert: View?, parent: ViewGroup): View {
            val v = makeView(i)
            pickerEnter.apply(v, i - ((parent as? AbsListView)?.firstVisiblePosition ?: 0), dp)
            return v
        }

        private fun makeView(i: Int): View {
            val item = items[i]
            return when (item.type) {
                0 -> {
                    val h = tv(item.text, 12f, col(R.color.texto_2), Fonts.bold)
                    h.letterSpacing = 0.08f
                    h.setPadding(px(28), px(18), px(16), px(8))
                    h
                }
                1 -> repoRow(item)
                2 -> footer()
                else -> {
                    val m = tv(item.text, 14f, col(R.color.texto_2), medium)
                    m.gravity = Gravity.CENTER
                    m.setPadding(px(24), px(24), px(24), px(8))
                    m
                }
            }
        }

        private fun footer(): View {
            val b = LinearLayout(this@MainActivity)
            b.orientation = LinearLayout.HORIZONTAL
            b.gravity = Gravity.CENTER
            val bg = GradientDrawable()
            bg.setColor(0)
            bg.cornerRadius = 16 * dp
            bg.setStroke(px(2), col(R.color.primaria), 8 * dp, 5 * dp)
            b.background = bg
            b.isClickable = true
            b.setOnClickListener { addRepoDialog() }
            b.addView(Glyph(this@MainActivity, Glyph.PLUS, col(R.color.sobre_primaria_suave)), LinearLayout.LayoutParams(px(18), px(18)))
            val t = tv("Adicionar repositório por endereço", 14f, col(R.color.sobre_primaria_suave), Fonts.bold)
            val tlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            tlp.leftMargin = px(8)
            b.addView(t, tlp)
            val w = FrameLayout(this@MainActivity)
            w.setPadding(px(16), px(16), px(16), px(8))
            w.addView(b, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(52)))
            return w
        }

        private fun repoRow(item: PItem): View {
            val repo = item.repo
            val isFixed = repo in fixed
            val on = repo in selectedSet()
            val info = apkInfo(repo)
            val retryFailed = info == "?" && SystemClock.uptimeMillis() - (repoTagFailAt[repo] ?: 0L) > 30000L
            if ((info == null || retryFailed) && !isFixed) fetchRepoTag(repo)
            val status = when {
                isFixed -> "fixo (apps.json)"
                info == null -> "verificando…"
                info == "" -> "sem release com APK"
                info == "?" -> "não foi possível verificar"
                else -> "APK em $info"
            }

            val content = LinearLayout(this@MainActivity)
            content.orientation = LinearLayout.HORIZONTAL
            content.gravity = Gravity.CENTER_VERTICAL
            content.setPadding(px(16), px(12), px(16), px(12))
            content.addView(iconFor(repo))
            val texts = LinearLayout(this@MainActivity)
            texts.orientation = LinearLayout.VERTICAL
            val name = tv(repo.substringAfter('/'), 16f, col(R.color.texto), Fonts.bold)
            name.maxLines = 1
            name.ellipsize = android.text.TextUtils.TruncateAt.END
            texts.addView(name)
            val sub = tv(repo.substringBefore('/') + " · " + status, 13f, col(R.color.texto_2), medium)
            sub.setPadding(0, px(1), 0, 0)
            texts.addView(sub)
            content.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val rlp = LinearLayout.LayoutParams(px(48), px(28))
            rlp.leftMargin = px(12)
            if (isFixed) {
                val lock = FrameLayout(this@MainActivity)
                lock.addView(Glyph(this@MainActivity, Glyph.LOCK, col(R.color.texto_2)), FrameLayout.LayoutParams(px(16), px(16), Gravity.CENTER))
                content.addView(lock, rlp)
            } else {
                val sw = SwitchView(this@MainActivity, on, col(R.color.primaria), col(R.color.interruptor_off), col(R.color.sobre_primaria))
                content.addView(sw, rlp)
                content.isClickable = true
                content.setOnClickListener {
                    if (pickerBusy) return@setOnClickListener
                    pickerBusy = true
                    val target = repo !in selectedSet()
                    sw.animateTo(target)   // o knob desliza (200 ms) e a onda se espalha (300 ms); só então a linha troca de grupo
                    ui.postDelayed({
                        pickerBusy = false
                        setSelected(repo, target)
                        refresh()
                        pickerList?.let { animateListIn(it, 0f, 0.6f) }
                    }, 330L)
                }
            }

            val box = LinearLayout(this@MainActivity)
            box.orientation = LinearLayout.VERTICAL
            box.background = rowBackground(item.pos)
            box.addView(content)
            if (item.pos == 1 || item.pos == 2) {
                val div = View(this@MainActivity)
                val c = col(R.color.contorno)
                div.setBackgroundColor((c and 0x00FFFFFF) or (179 shl 24))
                val dl = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1))
                dl.leftMargin = px(16); dl.rightMargin = px(16)
                box.addView(div, dl)
            }
            val w = FrameLayout(this@MainActivity)
            w.setPadding(px(16), 0, px(16), 0)
            w.addView(box)
            return w
        }
    }


    private inner class Adapter : BaseAdapter() {
        private var shown: List<AppEntry> = emptyList()
        private var strip = false      // faixa "Atualizar tudo" no topo
        private var emptyMsg = false   // nenhum app para mostrar (busca sem resultado)

        override fun notifyDataSetChanged() {
            recompute()
            super.notifyDataSetChanged()
            updateChips()
        }

        private fun recompute() {
            if (filter != "all" && (counts()[filter] ?: 0) == 0 && !(filter == "err" && linger.isNotEmpty())) filter = "all"
            val q = norm(query.trim())
            val matching = apps.filter {
                (filter == "all" || cat(it) == filter || (filter == "err" && it.repo in linger)) &&
                    (q.isEmpty() || norm(it.name).contains(q) || norm(it.repo).contains(q))
            }
            // em "Todos": atualizações, erros, em dia, não instalados (estável dentro de cada grupo)
            shown = if (filter == "all") matching.sortedBy { rank(cat(it)) } else matching
            strip = filter == "upd" && shown.isNotEmpty()
            emptyMsg = shown.isEmpty() && apps.isNotEmpty()
        }

        override fun getCount() = if (emptyMsg) 1 else shown.size + (if (strip) 1 else 0)
        override fun getItem(i: Int): Any? = null
        override fun getItemId(i: Int) = i.toLong()
        override fun getViewTypeCount() = 3
        override fun getItemViewType(i: Int) = if (emptyMsg) 2 else if (strip && i == 0) 1 else 0

        private val dp get() = resources.displayMetrics.density
        private fun px(v: Int) = (v * dp).toInt()
        private fun col(id: Int) = getColor(id)
        private fun shape(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = radius * dp }
        private val medium: Typeface = Fonts.medium

        /** [lines] = 0 → sem limite de linhas. */
        private fun text(t: String, size: Float, color: Int, face: Typeface, lines: Int = 1): TextView {
            val v = TextView(this@MainActivity)
            v.text = t; v.textSize = size; v.setTextColor(color); v.typeface = face
            if (lines > 0) { v.maxLines = lines; v.ellipsize = android.text.TextUtils.TruncateAt.END }
            return v
        }

        private fun lineColor(alpha: Int): Int = (col(R.color.contorno) and 0x00FFFFFF) or (alpha shl 24)

        private fun divider(alpha: Int): View {
            val v = View(this@MainActivity)
            v.setBackgroundColor(lineColor(alpha))
            return v
        }

        /** Chip tonal (sem borda) dos detalhes. */
        private fun chip(label: String, glyph: Int, bg: Int, fg: Int, onClick: () -> Unit): View {
            val c = LinearLayout(this@MainActivity)
            c.orientation = LinearLayout.HORIZONTAL
            c.gravity = Gravity.CENTER
            c.setPadding(px(10), 0, px(12), 0)
            c.background = RippleDrawable(android.content.res.ColorStateList.valueOf(0x33808080), shape(bg, 999), shape(Color.BLACK, 999))
            c.isClickable = true
            c.setOnClickListener { onClick() }
            c.addView(Glyph(this@MainActivity, glyph, fg), LinearLayout.LayoutParams(px(14), px(14)))
            val tlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            tlp.leftMargin = px(6)
            c.addView(text(label, 12f, fg, medium), tlp)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(30))
            lp.rightMargin = px(8)
            c.layoutParams = lp
            return c
        }

        private fun chipRow(vararg chips: View): LinearLayout {
            val row = LinearLayout(this@MainActivity)
            row.orientation = LinearLayout.HORIZONTAL
            chips.forEach { row.addView(it) }
            return row
        }

        /** Bloco "Último erro" (fundo erro_suave, raio 14, padding 12). */
        private fun errorBlock(app: AppEntry, msg: String, meta: ErrMeta?): View {
            val b = LinearLayout(this@MainActivity)
            b.orientation = LinearLayout.VERTICAL
            b.background = shape(col(R.color.erro_suave), 14)
            b.setPadding(px(12), px(12), px(12), px(12))
            val head = LinearLayout(this@MainActivity)
            head.orientation = LinearLayout.HORIZONTAL
            head.gravity = Gravity.CENTER_VERTICAL
            head.addView(Glyph(this@MainActivity, Glyph.WARN, col(R.color.erro), col(R.color.erro_suave)), LinearLayout.LayoutParams(px(14), px(14)))
            val hl = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            hl.leftMargin = px(6)
            head.addView(text("Último erro", 12f, col(R.color.erro), Fonts.bold), hl)
            b.addView(head)
            val ml = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            ml.topMargin = px(6)
            b.addView(text(msg, 14f, col(R.color.texto), medium, 0), ml)
            if (msg.startsWith("Limite do GitHub") && token.isEmpty()) {
                val hl = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                hl.topMargin = px(4)
                b.addView(text("Dica: adicione um token em Ajustes para ter 5.000 consultas por hora.", 12f, col(R.color.texto_2), medium, 0), hl)
            }
            if (meta != null) {
                val ul = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                ul.topMargin = px(4)
                b.addView(text(meta.url.removePrefix("https://"), 12f, col(R.color.texto_2), Fonts.mono, 0), ul)
                val whenLine = errWhen(meta.at) + " · " + meta.tries + (if (meta.tries == 1) " tentativa" else " tentativas")
                val wl = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                wl.topMargin = px(4)
                b.addView(text(whenLine, 12f, col(R.color.texto_2), medium, 0), wl)
                val cl = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(30))
                cl.topMargin = px(8)
                val copy = chip("Copiar erro", Glyph.COPY, col(R.color.superficie), col(R.color.erro)) {
                    copyText("erro", msg + "\n" + meta.tech + "\n" + meta.url + "\n" + errWhen(meta.at), "Erro copiado")
                }
                copy.layoutParams = cl
                b.addView(copy)
            }
            return b
        }

        /** Detalhes de dev que aparecem abaixo do divisor quando o cartão está aberto. */
        private fun detailsView(app: AppEntry, rel: Release?, err: String?): View {
            val box = LinearLayout(this@MainActivity)
            box.orientation = LinearLayout.VERTICAL
            val match = ViewGroup.LayoutParams.MATCH_PARENT
            val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
            val dl = LinearLayout.LayoutParams(match, px(1))
            dl.topMargin = px(14)
            box.addView(divider(255), dl)

            if (err != null) {
                val el = LinearLayout.LayoutParams(match, wrap)
                el.topMargin = px(12)
                box.addView(errorBlock(app, err, errMeta[app.repo]), el)
            }

            val info = installedInfo(pkgOf(app))
            val instTag = info?.versionName.orEmpty().ifEmpty { prefs.getString("tag_${app.repo}", null).orEmpty() }
            val installedText = if (info == null) "não instalada" else instTag.ifEmpty { "?" } + " · " + ago(info.lastUpdateTime)
            val pub = rel?.let { parseIso(it.published) } ?: 0L
            val releaseText = if (rel == null) "—" else rel.tag + (if (pub > 0) " · " + fmtDate(pub, "d MMM yyyy, HH:mm") else "")
            val fileText = if (rel == null) "—" else rel.fileName.ifEmpty { "app.apk" } + " · " + mb(rel.size)
            val rows = listOf(
                "Repositório" to app.repo,
                "Pacote" to pkgOf(app).ifEmpty { "—" },
                "Instalada" to installedText,
                "Release" to releaseText,
                "Arquivo" to fileText
            )
            rows.forEachIndexed { idx, (label, value) ->
                if (idx > 0) box.addView(divider(179), LinearLayout.LayoutParams(match, px(1)))
                val row = LinearLayout(this@MainActivity)
                row.orientation = LinearLayout.HORIZONTAL
                row.setPadding(0, px(8), 0, px(8))
                row.addView(text(label, 12f, col(R.color.texto_2), medium), LinearLayout.LayoutParams(px(104), wrap))
                row.addView(text(value, 12f, col(R.color.texto), Fonts.mono, 0), LinearLayout.LayoutParams(0, wrap, 1f))
                val rl = LinearLayout.LayoutParams(match, wrap)
                if (idx == 0) rl.topMargin = px(4)
                box.addView(row, rl)
            }

            // notas da release (corpo da release, até 3 linhas)
            val notes = (rel?.notes ?: "").replace("\r", "")
                .replace(Regex("(?m)^#+\\s*"), "").replace("**", "").trim()
            val nb = LinearLayout(this@MainActivity)
            nb.orientation = LinearLayout.VERTICAL
            nb.background = shape(col(R.color.superficie_2), 14)
            nb.setPadding(px(12), px(10), px(12), px(10))
            nb.addView(text("Notas da release", 12f, col(R.color.texto_2), medium))
            val nl = LinearLayout.LayoutParams(match, wrap)
            nl.topMargin = px(4)
            nb.addView(text(notes.ifEmpty { "Sem notas nesta release." }, 14f, col(R.color.texto), medium, 3), nl)
            val nbl = LinearLayout.LayoutParams(match, wrap)
            nbl.topMargin = px(10)
            box.addView(nb, nbl)

            // chips de ação
            val page = rel?.pageUrl.orEmpty().ifEmpty { "https://github.com/${app.repo}/releases" }
            val rowsLp = LinearLayout.LayoutParams(match, wrap)
            rowsLp.topMargin = px(12)
            box.addView(chipRow(
                chip("GitHub", Glyph.EXTERNAL, col(R.color.neutro_tonal), col(R.color.texto)) { openUrl(page) },
                chip("Versões anteriores", Glyph.HISTORY, col(R.color.neutro_tonal), col(R.color.texto)) { showOlderVersions(app) }
            ), rowsLp)
            val second = ArrayList<View>()
            if (rel != null) {
                second.add(chip("Copiar link", Glyph.COPY, col(R.color.neutro_tonal), col(R.color.texto)) {
                    copyText("link do APK", rel.publicUrl, "Link copiado")
                })
            }
            if (info != null) {
                second.add(chip("Desinstalar", Glyph.TRASH, col(R.color.erro_suave), col(R.color.erro)) { uninstall(app) })
            }
            if (second.isNotEmpty()) {
                val ul = LinearLayout.LayoutParams(match, wrap)
                ul.topMargin = px(8)
                box.addView(chipRow(*second.toTypedArray()), ul)
            }
            return box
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
                    textSize = 22f; typeface = Fonts.bold; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                }, FrameLayout.LayoutParams(-1, -1))
            }
            return box
        }

        /** Gira [v] sem parar (1 volta a cada 800 ms); a fase vem do relógio, então recriar a view não reinicia. */
        private fun spin(v: View, since: Long) {
            val a = android.animation.ObjectAnimator.ofFloat(v, "rotation", 0f, 360f)
            a.duration = 800L
            a.repeatCount = ValueAnimator.INFINITE
            a.interpolator = android.view.animation.LinearInterpolator()
            a.start()
            a.currentPlayTime = (SystemClock.uptimeMillis() - since) % 800L
            v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(x: View) {}
                override fun onViewDetachedFromWindow(x: View) { a.cancel() }
            })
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
                val t = text(label, 14f, fg, Fonts.bold)
                val tlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                tlp.leftMargin = px(6)
                b.addView(t, tlp)
            }
            return b
        }

        /** Faixa "N atualizações disponíveis" + botão Atualizar tudo (Figma 4A.2: 68 dp, botão de 147 dp). */
        private fun stripView(): View {
            val n = counts()["upd"] ?: 0
            val row = LinearLayout(this@MainActivity)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.minimumHeight = px(68)
            row.setPadding(px(16), px(12), px(12), px(12))
            row.background = shape(col(R.color.primaria_suave), 20)
            val label = if (n == 1) "1 atualização disponível" else n.toString() + " atualizações disponíveis"
            row.addView(text(label, 15f, col(R.color.sobre_primaria_suave), Fonts.bold, 2), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val b = actionButton("Atualizar tudo", Glyph.UPLOAD, col(R.color.primaria), col(R.color.sobre_primaria)) { updateAll() }
            val blp = LinearLayout.LayoutParams(px(147), px(36))
            blp.leftMargin = px(10)
            b.layoutParams = blp
            row.addView(b)
            val w = FrameLayout(this@MainActivity)
            w.setPadding(px(16), px(5), px(16), px(5))
            w.addView(row)
            return w
        }

        private fun emptyView(): View {
            val box = LinearLayout(this@MainActivity)
            box.orientation = LinearLayout.VERTICAL
            box.gravity = Gravity.CENTER_HORIZONTAL
            box.setPadding(px(24), px(40), px(24), px(24))
            val title = if (query.isBlank()) "Nenhum app" else "Nenhum app para “" + query.trim() + "”"
            box.addView(text(title, 16f, col(R.color.texto), Fonts.bold))
            val sub = text("Procure outros repositórios em Escolher apps.", 13f, col(R.color.texto_2), medium, 0)
            sub.gravity = Gravity.CENTER
            sub.setPadding(0, px(4), 0, 0)
            box.addView(sub)
            val b = actionButton("Escolher apps", Glyph.SEARCH, col(R.color.primaria), col(R.color.sobre_primaria)) { pickApps() }
            val blp = LinearLayout.LayoutParams(px(132), px(36))
            blp.topMargin = px(16)
            b.layoutParams = blp
            box.addView(b)
            return box
        }

        override fun getView(i: Int, convert: View?, parent: ViewGroup): View {
            val v = makeView(i)
            mainEnter.apply(v, i - ((parent as? AbsListView)?.firstVisiblePosition ?: 0), dp)
            return v
        }

        private fun makeView(i: Int): View {
            if (emptyMsg) return emptyView()
            if (strip && i == 0) return stripView()
            val app = shown[if (strip) i - 1 else i]
            val st = state(app)
            val rel = releases[app.repo]
            val pr = progress[app.repo]
            val err = errors[app.repo]
            val loading = pr == null && err == null && !releases.containsKey(app.repo)

            val info = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            info.addView(text(app.name, 16f, col(R.color.texto), Fonts.bold))

            val second = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            }
            val exp = expanded == app.repo
            val button: View
            var chev: View? = null
            /** Seta ⌄ (girada 180° quando aberto); [visible] = false deixa escondida (Erro recolhido). */
            fun addChevron(visible: Boolean) {
                val g = Glyph(this@MainActivity, Glyph.CHEVRON_DOWN, col(R.color.texto_2))
                g.rotation = if (exp) 180f else 0f
                g.visibility = if (visible) View.VISIBLE else View.GONE
                val l = LinearLayout.LayoutParams(px(14), px(14))
                l.leftMargin = px(6)
                second.addView(g, l)
                chev = g
            }
            when {
                pr != null -> {
                    val line = if (pr.pct >= 0) "${pr.pct}% · ${mbNum(pr.done)} de ${mb(pr.total)}" else "Preparando…"
                    second.addView(text(line, 13f, col(R.color.sobre_primaria_suave), medium))
                    val cancelAction: () -> Unit = { queue.clear(); canceled.add(app.repo) }
                    val failing = (failStart[app.repo] ?: 0L) > 0L
                    button = actionButton("Cancelar", Glyph.CLOSE, col(R.color.neutro_tonal), col(R.color.texto), if (failing) null else cancelAction)
                }
                err != null -> {
                    if (rel != null) second.addView(text(mb(rel.size), 13f, col(R.color.texto_2), medium))
                    val warn = Glyph(this@MainActivity, Glyph.WARN, col(R.color.erro), col(R.color.superficie))
                    val wlp = LinearLayout.LayoutParams(px(15), px(15))
                    if (rel != null) wlp.leftMargin = px(6)
                    second.addView(warn, wlp)
                    addChevron(true)   // a seta ao lado do ⚠ mostra que o cartão abre
                    val st0 = retryStart[app.repo]
                    if (st0 != null) {
                        button = actionButton("Buscando…", Glyph.REFRESH, col(R.color.erro_suave), col(R.color.erro), null)
                        spin((button as ViewGroup).getChildAt(0), st0)
                    } else {
                        button = actionButton("Repetir", Glyph.REFRESH, col(R.color.erro_suave), col(R.color.erro)) { retry(app) }
                    }
                }
                loading -> {
                    val sk = View(this@MainActivity)
                    sk.background = shape(col(R.color.esqueleto), 5)
                    second.addView(sk, LinearLayout.LayoutParams(px(64), px(10)))
                    button = actionButton("", -1, col(R.color.esqueleto), col(R.color.esqueleto), null)
                }
                st == "install" -> {
                    second.addView(text(mb(rel?.size ?: 0L), 13f, col(R.color.texto_2), medium))
                    addChevron(true)
                    button = actionButton("Baixar", Glyph.DOWNLOAD, col(R.color.primaria), col(R.color.sobre_primaria)) { download(app) }
                }
                st == "update" -> {
                    second.addView(text(mb(rel?.size ?: 0L), 13f, col(R.color.texto_2), medium))
                    addChevron(true)
                    button = actionButton("Atualizar", Glyph.UPLOAD, col(R.color.primaria), col(R.color.sobre_primaria)) { download(app) }
                }
                else -> {
                    second.addView(text(mb(rel?.size ?: 0L), 13f, col(R.color.texto_2), medium))
                    addChevron(true)
                    button = actionButton("Atualizado", Glyph.CHECK, col(R.color.primaria_suave), col(R.color.sobre_primaria_suave), null)
                }
            }
            val slp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            slp.topMargin = px(if (loading) 6 else 4)
            info.addView(second, slp)
            if (pr != null) {
                val frac = if (pr.pct >= 0) pr.pct / 100f else 0f
                val fs = failStart[app.repo] ?: 0L
                val blp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(10))
                blp.topMargin = px(2)
                info.addView(BarView(this@MainActivity, frac, col(R.color.trilho), col(R.color.primaria), col(R.color.erro), dp, fs), blp)
                if (fs > 0L) {
                    // Cancelar desbota para 40% enquanto a barra vermelha fica parada
                    val el = SystemClock.uptimeMillis() - fs
                    button.alpha = 1f - 0.6f * (el / 200f).coerceIn(0f, 1f)
                    if (el < 200L) button.animate().alpha(0.4f).setDuration(200L - el).start()
                }
            }
            val shook = shakeAt[app.repo]
            if (err != null && shook != null) {
                // Repetir falhou de novo: o botão balança (300 ms) em vez de piscar
                val el = SystemClock.uptimeMillis() - shook
                if (el < 300L) {
                    val a = android.animation.ObjectAnimator.ofFloat(button, "translationX", 0f, -6 * dp, 6 * dp, -4 * dp, 4 * dp, -2 * dp, 0f)
                    a.duration = 300L
                    a.start()
                    a.currentPlayTime = el
                } else shakeAt.remove(app.repo)
            } else if (err == null && revealAt[app.repo] != null) {
                // Repetir deu certo: 2ª linha e botão novos entram com fade de 200 ms
                val el = SystemClock.uptimeMillis() - (revealAt[app.repo] ?: 0L)
                if (el < 200L) {
                    val a0 = el / 200f
                    second.alpha = a0; button.alpha = a0
                    second.animate().alpha(1f).setDuration(200L - el).start()
                    button.animate().alpha(1f).setDuration(200L - el).start()
                } else revealAt.remove(app.repo)
            } else if (err != null) {
                // ao virar Erro: 150 ms de fade (2ª linha e botão)
                val age = System.currentTimeMillis() - (errMeta[app.repo]?.at ?: 0L)
                if (age in 0L..149L) {
                    val a0 = age / 150f
                    second.alpha = a0; button.alpha = a0
                    second.animate().alpha(1f).setDuration(150L - age).start()
                    button.animate().alpha(1f).setDuration(150L - age).start()
                }
            }

            val bg = shape(col(R.color.superficie), 20)
            if (isDark) bg.setStroke(px(1), 0x0FFFFFFF)   // escuro: sem sombra, borda branca a 6%
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(iconView(app, loading)); addView(info); addView(button)
            }
            val card = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(14), px(14), px(14), px(14))
                background = bg
                if (!isDark) {
                    elevation = 4 * dp
                    if (Build.VERSION.SDK_INT >= 28) {
                        outlineAmbientShadowColor = 0x000D330D
                        outlineSpotShadowColor = 0x660D330D
                    }
                }
                addView(row)
            }
            var openDetails: View? = null
            if (exp && !loading) {
                val d = detailsView(app, rel, err)
                openDetails = d
                card.addView(d)
            }
            if (!loading) {
                card.isClickable = true
                card.setOnClickListener { toggleCard(app.repo) }
            }
            val item = FrameLayout(this@MainActivity)
            item.setPadding(px(16), px(5), px(16), px(5))
            item.addView(card)
            if (!loading) {
                item.tag = CardRefs(app.repo, card, chev, false, { detailsView(app, rel, err) }, openDetails)
            }
            return item
        }
    }
}

/**
 * Entrada em cascata de uma lista: cada item sobe 20 dp, cresce de 0,96 a 1 e aparece (360 ms, desacelerando),
 * [step] ms depois do anterior, como se fossem sendo pousados um a um. O tempo vem do relógio a partir de
 * [begin], então os itens recriados pelo adapter no meio da animação continuam de onde estavam.
 */
private class Stagger {
    private var start = 0L
    private var step = 60L
    private val dur = 360L
    private val ease = DecelerateInterpolator(1.6f)

    fun begin(stepMs: Long = 60L) {
        start = SystemClock.uptimeMillis()
        step = stepMs
    }

    /** [idx] = posição do item entre os visíveis (0 = primeiro na tela). */
    fun apply(v: View, idx: Int, dp: Float) {
        if (start == 0L || idx < 0 || idx > 12) return
        val now = SystemClock.uptimeMillis()
        val t0 = start + idx * step
        val end = t0 + dur
        if (now >= end) { if (now - start > 3000L) start = 0L; return }
        val p = ((now - t0).coerceAtLeast(0L)) / dur.toFloat()
        val f = ease.getInterpolation(p)
        v.animate().cancel()
        v.alpha = f
        v.translationY = (1f - f) * 20f * dp
        v.scaleX = 0.96f + 0.04f * f
        v.scaleY = v.scaleX
        v.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
            .setStartDelay(maxOf(0L, t0 - now))
            .setDuration(end - maxOf(now, t0))
            .setInterpolator(ease)
            .start()
    }
}

/**
 * Barra de download em onda: a parte baixada é uma senoide (amplitude 2 dp, comprimento 12 dp, traço 3 dp) que corre
 * para a direita (1 comprimento a cada 1,5 s); o resto é trilho reto. Em [flattenStart] (uptimeMillis) a onda achata
 * e fica vermelha em 200 ms. A fase vem do relógio, então recriar a view não reinicia a animação.
 */
private class BarView(
    ctx: Context, private val frac: Float, private val track: Int, private val fill: Int,
    private val errColor: Int, private val dp: Float, private val flattenStart: Long
) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    init {
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = 3f * dp
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val cy = height / 2f
        val half = paint.strokeWidth / 2f
        val now = SystemClock.uptimeMillis()
        val t = if (flattenStart > 0L) ((now - flattenStart) / 200f).coerceIn(0f, 1f) else 0f
        val amp = 2f * dp * (1f - t)
        val len = 12f * dp
        val end = w * frac.coerceIn(0f, 1f)

        paint.color = track
        if (end < w - half) canvas.drawLine(maxOf(end, half), cy, w - half, cy, paint)

        if (end > 0f) {
            paint.color = if (t > 0f) (ArgbEvaluator().evaluate(t, fill, errColor) as Int) else fill
            val shift = ((now % 1500L) / 1500f) * len
            val stop = maxOf(end, half + 1f)
            path.reset()
            var x = half
            path.moveTo(x, cy + amp * Math.sin(2.0 * Math.PI * ((x - shift) / len)).toFloat())
            while (x < stop) {
                x = minOf(x + 2f * dp, stop)
                path.lineTo(x, cy + amp * Math.sin(2.0 * Math.PI * ((x - shift) / len)).toFloat())
            }
            canvas.drawPath(path, paint)
        }
        if (frac > 0f && (flattenStart == 0L || t < 1f)) postInvalidateOnAnimation()
    }
}

/** Barra reta simples (limite da API nos Ajustes). */
private class FlatBar(ctx: Context, private val frac: Float, private val track: Int, private val fill: Int) : View(ctx) {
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
        const val CHEVRON_DOWN = 6
        const val CHEVRON_UP = 7
        const val EXTERNAL = 8
        const val COPY = 9
        const val TRASH = 10
        const val ARROW_LEFT = 11
        const val SEARCH = 12
        const val PLUS = 13
        const val LOCK = 14
        const val HISTORY = 15
        const val LIST = 16
        const val SETTINGS = 17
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
            HISTORY -> {
                path.moveTo(3f, 12f)
                path.arcTo(RectF(3f, 3f, 21f, 21f), 180f, -270f, false)
                path.cubicTo(9.5f, 3f, 7.1f, 4f, 5.26f, 5.74f)
                path.lineTo(3f, 8f)
                path.moveTo(3f, 3f); path.lineTo(3f, 8f); path.lineTo(8f, 8f)
                path.moveTo(12f, 7f); path.lineTo(12f, 12f); path.lineTo(16f, 14f)
            }
            PLUS -> {
                path.moveTo(12f, 5f); path.lineTo(12f, 19f)
                path.moveTo(5f, 12f); path.lineTo(19f, 12f)
            }
            LOCK -> {
                path.addRoundRect(RectF(3f, 11f, 21f, 22f), 2f, 2f, Path.Direction.CW)
                path.moveTo(7f, 11f); path.lineTo(7f, 7f)
                path.arcTo(RectF(7f, 2f, 17f, 12f), 180f, 180f, false)
                path.lineTo(17f, 11f)
            }
            SEARCH -> {
                path.addCircle(11f, 11f, 8f, Path.Direction.CW)
                path.moveTo(21f, 21f); path.lineTo(16.65f, 16.65f)
            }
            ARROW_LEFT -> {
                path.moveTo(19f, 12f); path.lineTo(5f, 12f)
                path.moveTo(12f, 19f); path.lineTo(5f, 12f); path.lineTo(12f, 5f)
            }
            CHEVRON_DOWN -> {
                path.moveTo(6f, 9f); path.lineTo(12f, 15f); path.lineTo(18f, 9f)
            }
            CHEVRON_UP -> {
                path.moveTo(18f, 15f); path.lineTo(12f, 9f); path.lineTo(6f, 15f)
            }
            EXTERNAL -> {
                path.moveTo(15f, 3f); path.lineTo(21f, 3f); path.lineTo(21f, 9f)
                path.moveTo(10f, 14f); path.lineTo(21f, 3f)
                path.moveTo(18f, 13f); path.lineTo(18f, 19f); path.quadTo(18f, 21f, 16f, 21f)
                path.lineTo(5f, 21f); path.quadTo(3f, 21f, 3f, 19f); path.lineTo(3f, 8f)
                path.quadTo(3f, 6f, 5f, 6f); path.lineTo(11f, 6f)
            }
            COPY -> {
                path.addRoundRect(RectF(8f, 8f, 22f, 22f), 2f, 2f, Path.Direction.CW)
                path.moveTo(4f, 16f); path.quadTo(2f, 16f, 2f, 14f); path.lineTo(2f, 4f)
                path.quadTo(2f, 2f, 4f, 2f); path.lineTo(14f, 2f); path.quadTo(16f, 2f, 16f, 4f)
            }
            TRASH -> {
                path.moveTo(3f, 6f); path.lineTo(21f, 6f)
                path.moveTo(19f, 6f); path.lineTo(19f, 20f); path.quadTo(19f, 22f, 17f, 22f)
                path.lineTo(7f, 22f); path.quadTo(5f, 22f, 5f, 20f); path.lineTo(5f, 6f)
                path.moveTo(8f, 6f); path.lineTo(8f, 4f); path.quadTo(8f, 2f, 10f, 2f)
                path.lineTo(14f, 2f); path.quadTo(16f, 2f, 16f, 4f); path.lineTo(16f, 6f)
            }
            LIST -> {
                for (y in floatArrayOf(6f, 12f, 18f)) {
                    path.moveTo(8f, y); path.lineTo(21f, y)
                    path.moveTo(3f, y); path.lineTo(3.01f, y)
                }
            }
            SETTINGS -> {
                // engrenagem (estilo Lucide): 8 dentes + furo central
                val n = 8
                for (i in 0 until n) {
                    val a0 = Math.toRadians(360.0 * i / n)
                    // base do dente no raio 7,2 (±22,5°) e topo no raio 9,6 (±11°)
                    val ang = doubleArrayOf(-22.5, -11.0, 11.0, 22.5)
                    val rad = doubleArrayOf(7.2, 9.6, 9.6, 7.2)
                    for (k in 0 until 4) {
                        val a = a0 + Math.toRadians(ang[k])
                        val x = (12 + rad[k] * Math.cos(a)).toFloat()
                        val y = (12 + rad[k] * Math.sin(a)).toFloat()
                        if (i == 0 && k == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                }
                path.close()
                path.addCircle(12f, 12f, 3f, Path.Direction.CW)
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

/**
 * Interruptor 48 × 28 do DESIGN.md com a ondulação do toque: ao ligar, o knob desliza (200 ms, ease-in-out) e solta uma
 * onda verde que nasce do centro dele e se espalha pelo trilho com a borda ondulada (6 ondas, amplitude 1 dp → 0),
 * deixando o trilho verde liso em 300 ms (ease-out). Ao desligar, o verde encolhe de volta para dentro do knob.
 * Só desenho; o toque é da linha.
 */
/**
 * Interruptor 48 × 28 (Figma "Interruptor · ondulação do toque"). Ao ligar, a bolinha (22 dp) desliza em 200 ms
 * (ease-in-out) e solta do centro dela uma onda verde de borda ondulada (6 ondas) que acompanha a bolinha e cobre o
 * trilho em 300 ms; ao desligar, o verde encolhe de volta para dentro da bolinha. Raio e amplitude seguem os quadros
 * do Figma (0 / 80 / 160 / 240 / 300 ms). No toque aparece um halo verde a 18% dentro da bolinha.
 */
private class SwitchView(
    ctx: Context, on: Boolean, private val trackOn: Int, private val trackOff: Int,
    private val knobOn: Int = Color.WHITE, private val knobOff: Int = Color.WHITE
) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    private val wave = Path()
    private val rect = RectF()
    private val dp = ctx.resources.displayMetrics.density
    private var knob = if (on) 1f else 0f      // posição da bolinha (0 = esquerda, 1 = direita)
    private var phase = if (on) 1f else 0f     // linha do tempo da onda (0 = desligado, 1 = trilho todo verde)
    private var halo = 0f                      // halo do toque (1 → 0 nos primeiros 80 ms)
    private var knobAnim: ValueAnimator? = null
    private var waveAnim: ValueAnimator? = null

    // quadros do Figma: tempo (fração de 300 ms) → raio da onda e amplitude da borda, em dp
    private val keyT = floatArrayOf(0f, 80f / 300f, 160f / 300f, 240f / 300f, 1f)
    private val keyR = floatArrayOf(11f, 14.5f, 25f, 30f, 40f)
    private val keyA = floatArrayOf(1.5f, 1.5f, 1.75f, 0.75f, 0f)

    private fun key(arr: FloatArray, t: Float): Float {
        if (t <= 0f) return arr[0]
        for (i in 1 until keyT.size) {
            if (t <= keyT[i]) {
                val f = (t - keyT[i - 1]) / (keyT[i] - keyT[i - 1])
                return arr[i - 1] + (arr[i] - arr[i - 1]) * f
            }
        }
        return arr[arr.size - 1]
    }

    fun animateTo(on: Boolean) {
        knobAnim?.cancel(); waveAnim?.cancel()
        val k = ValueAnimator.ofFloat(knob, if (on) 1f else 0f)
        k.duration = (200L * Math.abs((if (on) 1f else 0f) - knob)).toLong().coerceAtLeast(1L)
        k.interpolator = AccelerateDecelerateInterpolator()
        k.addUpdateListener { a -> knob = a.animatedValue as Float; invalidate() }
        // a onda anda no tempo real dos quadros (linear); ao desligar, a mesma linha do tempo de trás para frente
        val target = if (on) 1f else 0f
        val w = ValueAnimator.ofFloat(phase, target)
        w.duration = (300L * Math.abs(target - phase)).toLong().coerceAtLeast(1L)
        w.interpolator = android.view.animation.LinearInterpolator()
        w.addUpdateListener { a ->
            phase = a.animatedValue as Float
            if (on) halo = (1f - phase * 300f / 80f).coerceIn(0f, 1f)
            invalidate()
        }
        if (on) halo = 1f
        knobAnim = k; waveAnim = w
        k.start(); w.start()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = h / 2f
        val kr = r - 3f * dp                 // bolinha de 22 dp com 3 dp de folga
        val cx = r + (w - h) * knob
        rect.set(0f, 0f, w, h)
        paint.style = Paint.Style.FILL
        paint.color = trackOff
        canvas.drawRoundRect(rect, r, r, paint)
        if (phase >= 1f) {
            paint.color = trackOn
            canvas.drawRoundRect(rect, r, r, paint)
        } else if (phase > 0f) {
            clip.reset()
            clip.addRoundRect(rect, r, r, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clip)
            val radius = key(keyR, phase) * dp
            val amp = key(keyA, phase) * dp
            wave.reset()
            val steps = 96
            for (i in 0..steps) {
                val ang = 2.0 * Math.PI * i / steps
                val rr = maxOf(radius + amp * Math.sin(6.0 * ang).toFloat(), 0f)
                val x = cx + (rr * Math.cos(ang)).toFloat()
                val y = r + (rr * Math.sin(ang)).toFloat()
                if (i == 0) wave.moveTo(x, y) else wave.lineTo(x, y)
            }
            wave.close()
            paint.color = trackOn
            canvas.drawPath(wave, paint)
            canvas.restore()
        }
        paint.color = ArgbEvaluator().evaluate(knob, knobOff, knobOn) as Int
        canvas.drawCircle(cx, r, kr, paint)
        if (halo > 0f) {
            paint.color = (trackOn and 0x00FFFFFF) or ((0.18f * 255 * halo).toInt() shl 24)
            canvas.drawCircle(cx, r, 7f * dp, paint)
        }
    }
}

/** Serviço do JobScheduler: confere novas versões a cada 6 h e avisa por notificação. */
class UpdateJob : JobService() {
    private val worker = Executors.newSingleThreadExecutor()

    override fun onStartJob(params: JobParameters): Boolean {
        worker.execute {
            try { UpdateChecker.run(applicationContext) } catch (e: Exception) { /* tenta de novo no próximo ciclo */ }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true
}

/** Verificação em segundo plano (sem depender da MainActivity): lista de apps, releases e notificação. */
object UpdateChecker {
    private const val JOB_ID = 6001
    private const val CHANNEL = "updates"

    fun ensureScheduled(ctx: Context) {
        val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        if (js.getPendingJob(JOB_ID) != null) return
        val info = JobInfo.Builder(JOB_ID, ComponentName(ctx, UpdateJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(6L * 60L * 60L * 1000L)
            .setPersisted(true)
            .build()
        js.schedule(info)
    }

    fun cancel(ctx: Context) {
        (ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler).cancel(JOB_ID)
    }

    private fun get(url: String, token: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.setRequestProperty("User-Agent", "geg-store")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        if (token.isNotEmpty() && URL(url).host == "api.github.com") c.setRequestProperty("Authorization", "Bearer $token")
        try {
            if (c.responseCode !in 200..299) throw RuntimeException("HTTP " + c.responseCode)
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun parseApps(json: String): List<AppEntry> {
        val arr = JSONArray(json)
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            AppEntry(o.getString("name"), o.getString("repo"), o.optString("package"), o.optString("icon"))
        }
    }

    private fun latestTag(repo: String, token: String): String? {
        val arr = JSONArray(get("https://api.github.com/repos/$repo/releases?per_page=10", token))
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            if (r.optBoolean("draft")) continue
            val assets = r.getJSONArray("assets")
            for (j in 0 until assets.length()) {
                if (assets.getJSONObject(j).getString("name").endsWith(".apk")) return r.getString("tag_name")
            }
        }
        return null
    }

    fun run(ctx: Context) {
        val prefs = ctx.getSharedPreferences("store", Context.MODE_PRIVATE)
        val token = prefs.getString("token", "").orEmpty()
        val fixed = try {
            parseApps(get(MainActivity.APPS_URL, ""))
        } catch (e: Exception) {
            parseApps(ctx.assets.open("apps.json").bufferedReader().readText())
        }
        val chosen = prefs.getStringSet("selected", emptySet()).orEmpty()
            .filter { r -> fixed.none { it.repo == r } }.sorted()
            .map { AppEntry(it.substringAfter('/'), it) }
        val pm = ctx.packageManager
        val names = ArrayList<String>()
        val tags = HashMap<String, String>()
        for (app in fixed + chosen) {
            try {
                val pkg = app.pkg.ifEmpty { prefs.getString("pkg_" + app.repo, "").orEmpty() }
                if (pkg.isEmpty()) continue
                val info = (try { pm.getPackageInfo(pkg, 0) } catch (e: PackageManager.NameNotFoundException) { null }) ?: continue
                val tag = latestTag(app.repo, token) ?: continue
                val v = info.versionName.orEmpty()
                val same = v == tag || v == tag.removePrefix("v") || prefs.getString("tag_" + app.repo, null) == tag
                if (!same && prefs.getString("notified_" + app.repo, null) != tag) {
                    names.add(app.name)
                    tags[app.repo] = tag
                }
            } catch (e: Exception) { /* esse app falhou (rede, limite…): segue com os outros */ }
        }
        if (names.isEmpty() || !prefs.getBoolean("notify", true)) return
        if (notifyUpdates(ctx, names)) {
            val ed = prefs.edit()
            tags.forEach { (repo, tag) -> ed.putString("notified_$repo", tag) }
            ed.apply()
        }
    }

    /** Devolve true se a notificação foi mostrada (sem permissão, não marca como avisado). */
    private fun notifyUpdates(ctx: Context, names: List<String>): Boolean {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Atualizações de apps", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, CHANNEL) else Notification.Builder(ctx)
        val title = if (names.size == 1) names[0] + ": nova versão" else names.size.toString() + " atualizações disponíveis"
        val text = if (names.size == 1) "Abra a GEG Store para atualizar." else names.joinToString(", ")
        b.setSmallIcon(R.drawable.ic_stat_update)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
        nm.notify(1, b.build())
        return true
    }
}

/**
 * Cabeçalho: gradiente + padrão orgânico de 3 linhas que vai e volta na horizontal (±16 dp, ciclo de 20 s,
 * velocidades 1×, 0,7×, 1,3×). `shrink` recorta a base conforme a lista rola. Pausa fora da tela e com animações desligadas.
 */
class HeaderView(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val grad = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(context.getColor(R.color.cabecalho_inicio), context.getColor(R.color.cabecalho_fim))
    )
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.WHITE
    }
    private val path = Path()
    private val speeds = floatArrayOf(1f, 0.7f, 1.3f)

    /**
     * "Padrão orgânico" do Figma (frame de 412 × 212, barra de status de 36): pontos x0,y0 e depois trios de controle
     * de curvas cúbicas, em dp. Faixas grossas de pontas redondas em branco a 9%, 8% e 7%.
     */
    private val curves = arrayOf(
        floatArrayOf(-30f, 70f, 40f, 20f, 100f, 120f, 180f, 70f, 260f, 20f, 320f, 0f, 440f, 70f),
        floatArrayOf(200f, 186f, 260f, 126f, 320f, 226f, 440f, 146f),
        floatArrayOf(-20f, 176f, 40f, 136f, 80f, 206f, 140f, 166f)
    )
    private val widths = floatArrayOf(34f, 34f, 30f)
    private val alphas = intArrayOf(23, 20, 18)

    /** Altura real da barra de status, para alinhar o desenho (feito com 36 dp) em qualquer aparelho. */
    var topInset = 0
    private var t = 0f
    private var anim: ValueAnimator? = null
    private val clip = Rect()

    /** Multiplicador da amplitude das ondas (1 em repouso, até 1,7 ao puxar). */
    var boost = 1f
        set(v) {
            field = v
            invalidate()
        }

    /** Enquanto busca, as ondas balançam (ciclo de 1,2 s). */
    var busy = false
        set(v) {
            field = v
            invalidate()
        }

    var shrink = 0f
        set(v) {
            if (v != field) {
                field = v
                invalidate()
            }
        }

    fun startWaves() {
        if (anim != null) return
        val scale = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        if (scale == 0f) return
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 20000
            repeatCount = ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { t = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    fun stopWaves() {
        anim?.cancel()
        anim = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startWaves()
    }

    override fun onDetachedFromWindow() {
        stopWaves()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height - shrink.toInt()
        if (h <= 0) return
        canvas.save()
        clip.set(0, 0, w, h)
        canvas.clipRect(clip)
        grad.setBounds(0, 0, w, height)
        grad.draw(canvas)
        // x acompanha a largura (desenho de 412 dp); y em dp, deslocado pela barra de status real
        val sx = w / (412f * dp)
        val oy = topInset - 36f * dp
        for (i in curves.indices) {
            var dx = 16f * dp * Math.sin(2.0 * Math.PI * t * speeds[i]).toFloat()
            if (busy) dx += 8f * dp * Math.sin(2.0 * Math.PI * (System.currentTimeMillis() % 1200L) / 1200.0 + i).toFloat()
            val c = curves[i]
            // ao puxar, a curva fica mais alta (até 1,7×) em torno da linha de base e sobe um pouco
            val base = (c[1] + c[c.size - 1]) / 2f
            val lift = (boost - 1f) * 24f
            fun X(k: Int) = c[k] * dp * sx + dx
            fun Y(k: Int) = (base + (c[k] - base) * boost - lift) * dp + oy
            path.reset()
            path.moveTo(X(0), Y(1))
            var k = 2
            while (k + 5 < c.size) {
                path.cubicTo(X(k), Y(k + 1), X(k + 2), Y(k + 3), X(k + 4), Y(k + 5))
                k += 6
            }
            line.strokeWidth = widths[i] * dp
            line.alpha = alphas[i]
            canvas.drawPath(path, line)
        }
        canvas.restore()
        if (busy) postInvalidateOnAnimation()
    }
}

