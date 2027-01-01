package com.neurokop.app
import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.graphics.*
import android.graphics.drawable.*
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.*
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.MapTileProviderArray
import org.osmdroid.tileprovider.modules.MapTileModuleProviderBase
import org.osmdroid.tileprovider.tilesource.*
import org.osmdroid.tileprovider.util.SimpleRegisterReceiver
import org.osmdroid.util.*
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.*
import org.osmdroid.views.overlay.mylocation.*
import java.io.*
import java.net.*
import kotlin.concurrent.thread
import kotlin.math.*
class MainActivity : AppCompatActivity() {
private lateinit var mapView: MapView
private lateinit var gpsLayer: MyLocationNewOverlay
private var sqlOverlay: TilesOverlay? = null
private var sqlConn: SQLiteDatabase? = null
    private var picOverlay: GroundOverlay? = null
private var picBitmap: Bitmap? = null
private var picBox: BoundingBox? = null
private var picAngle = 0f
private var pathLine: Polyline? = null
private val pathPins = mutableListOf<Market>()
private val userDots = mutableListOf<GeoPoint>()
private val findPins = mutableListOf<Marker>()
private var drawMode = false
private var stepCalib = 0
private var ptImg1 = Pair(0.25, 0.25)
private var ptImg2 = Pair(0.75, 0.75)
private var ptGeo1: GeoPoint? = null
private lateinit var alphaPanel: LinearLayout
private lateinit var calibPanel: LinearLayout
private lateinit var hintLabel: TextView
private lateinit var btnDraw: Button
private var activeMapName = "Спутник Esri"
        private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let { onFileSelected(it) } }

    private fun makeTileSrc(name: String, base: String, ext: String = ".png", zxy: Boolean = false) = object : OnlineTileSourceBase(name, 0, 19, 256, ext, arrayOf(base)) {
        override fun getTileURLString(idx: Long): String {
            val z = MapTileIndex.getZoom(idx); val x = MapTileIndex.getX(idx); val y = MapTileIndex.getY(idx)
            return if (zxy) "$baseUrl$z/$x/$y$ext" else "$baseUrl$z/$y/$x$ext"
        }
    }
    private fun getBuiltinSources(): List<Pair<String, ITileSource>> {
        val h = "https://"
        val sat = makeTileSrc("EsriSat", "${h}https://arcgisonline.com", "")
        val rel = makeTileSrc("EsriRelief", "${h}https://arcgisonline.com", "")
        val topo2 = makeTileSrc("EsriTopo", "${h}https://arcgisonline.com", "")
        val cyc = makeTileSrc("CyclOSM", "${h}a.tile-cyclosm.openstreetmap.fr/cyclosm/", ".png", true)
        return listOf("🛰 Спутник Esri" to sat, "🏔 Рельеф с тенями (овраги)" to rel, "🗺 Топо Esri" to topo2, "🥾 Тропы (CyclOSM)" to cyc, "⛰ Топо (OpenTopo)" to TileSourceFactory.OpenTopo, "🏙 Схема (OSM)" to TileSourceFactory.MAPNIK)
    }
override fun onCreate(savedInstanceState: Bundle?) {
super.onCreate(savedInstanceState)
Configuration.getInstance().load(this, getSharedPreferences("osmdroid", MODE_PRIVATE))
Configuration.getInstance().userAgentValue = packageName
val root = FrameLayout(this)
mapView = MapView(this).apply {
setTileSource(getBuiltinSources()[0].second)
setMultiTouchControls(true)
controller.setZoom(14.0)
controller.setCenter(GeoPoint(44.78, 37.70))
}
root.addView(mapView, FrameLayout.LayoutParams(-1, -1))
gpsLayer = MyLocationNewOverlay(GpsMyLocationProvider(this), mapView).apply { enableMyLocation() }
mapView.overlays.add(gpsLayer)
mapView.overlays.add(MapEventsOverlay(object : MapEventsReceiver {
override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean {
if (p == null) return false
if (stepCalib > 0) { onCalibTap(p); return true }
if (drawMode) { userDots.add(p); buildManualPath(); return true }
return false
}
override fun longPressHelper(p: GeoPoint?): Boolean { p?.let { askAddPin(it) }; return true }
}))
restorePins()
val glassBg = { c: String, r: Float -> GradientDrawable().apply { setColor(Color.parseColor(c)); cornerRadius = r } }
val topPill = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = glassBg("#CC181A20", 36f); setPadding(28, 16, 28, 16) }
hintLabel = TextView(this).apply { text = "🛰 Спутник Esri • Долгое нажатие — метка"; setTextColor(Color.WHITE); textSize = 12f; gravity = Gravity.CENTER }
topPill.addView(hintLabel)
val topLp = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { setMargins(24, 56, 24, 0) }
root.addView(topPill, topLp)
val sideBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
val makeFab = { t: String, bg: String, fn: () -> Unit -> Button(this).apply { text = t; textSize = 15f; setTextColor(Color.WHITE); background = glassBg(bg, 45f); layoutParams = LinearLayout.LayoutParams(115, 115).apply { bottomMargin = 16 }; setOnClickListener { fn() } } }
sideBox.addView(makeFab("🗺", "#1E88E5") { showLayersMenu() })
sideBox.addView(makeFab("📍", "#00897B") { gpsLayer.myLocation?.let { mapView.controller.animateTo(it); mapView.controller.setZoom(16.0) } ?: Toast.makeText(this, "Поиск GPS...", Toast.LENGTH_SHORT).show() })
sideBox.addView(makeFab("+", "#CC181A20") { mapView.controller.zoomIn() })
sideBox.addView(makeFab("−", "#CC181A20") { mapView.controller.zoomOut() })
val sideLp = FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = 20 }
root.addView(sideBox, sideLp)
val bottomCard = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = glassBg("#DD181A20", 42f); setPadding(24, 20, 24, 24) }
alphaPanel = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE; setPadding(0, 0, 0, 12) }
val slider = SeekBar(this).apply { max = 100; progress = 80; layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
alphaPanel.addView(TextView(this).apply { text = "Слой: "; setTextColor(Color.WHITE); textSize = 12f })
alphaPanel.addView(slider)
alphaPanel.addView(Button(this).apply { text = "Скрыть"; textSize = 11f; setTextColor(Color.WHITE); background = glassBg("#455A64", 20f); setOnClickListener { removeCustomLayers() } })
slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { setLayerAlpha(p / 100f) }
override fun onStartTrackingTouch(s: SeekBar?) {}
override fun onStopTrackingTouch(s: SeekBar?) {}
})
calibPanel = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; visibility = View.GONE; setPadding(0, 0, 0, 12) }
calibPanel.addView(Button(this).apply { text = "🎯 Привязать по 2 точкам"; textSize = 12f; background = glassBg("#7B1FA2", 24f); setTextColor(Color.WHITE); setPadding(32, 12, 32, 12); setOnClickListener { beginCalib() } })
val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
val bAuto = Button(this).apply { text = "🧠 Авто"; textSize = 12f; background = glassBg("#2E7D32", 24f); setTextColor(Color.WHITE); layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 10 }; setOnClickListener { drawMode = false; stepCalib = 0; syncDrawBtn(); buildAutoPath() } }
row.addView(bAuto)
btnDraw = Button(this).apply { text = "✏ Ручной"; textSize = 12f; background = glassBg("#37474F", 24f); setTextColor(Color.WHITE); layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 10 } }
row.addView(btnDraw)
btnDraw.setOnClickListener { stepCalib = 0; drawMode = !drawMode; syncDrawBtn(); if (drawMode) { userDots.clear(); wipePath(); hintLabel.text = "Нажимайте на карту для точек маршрута" } }
val bClear = Button(this).apply { text = "🗑"; textSize = 12f; background = glassBg("#546E7A", 24f); setTextColor(Color.WHITE); layoutParams = LinearLayout.LayoutParams(120, -2); setOnClickListener { userDots.clear(); wipePath(); hintLabel.text = "Маршрут очищен" } }
row.addView(bClear)
bottomCard.addView(alphaPanel); bottomCard.addView(calibPanel); bottomCard.addView(row)
val botLp = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(20, 0, 20, 32) }
root.addView(bottomCard, botLp)
setContentView(root)
if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 100)
}
}
private fun syncDrawBtn() { btnDraw.background = GradientDrawable().apply { setColor(Color.parseColor(if (drawMode) "#EF6C00" else "#37474F")); cornerRadius = 24f } }
private fun showLayersMenu() {
val builtins = getBuiltinSources()
val saved = File(getExternalFilesDir(null), "maps").listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()
val titles = builtins.map { it.first } + saved.map { "📂 ${it.name}" } + listOf("➕ Загрузить новую карту...")
AlertDialog.Builder(this).setTitle("Выбор карты и слоёв").setItems(titles.toTypedArray()) { _, idx ->
if (idx < builtins.size) { activeMapName = builtins[idx].first; mapView.setTileSource(builtins[idx].second); hintLabel.text = activeMapName }
else if (idx < builtins.size + saved.size) { loadSavedFile(saved[idx - builtins.size]) }
else { filePicker.launch(arrayOf("/")) }
}.show()
}
private fun onFileSelected(uri: Uri) {
var name = "map_${System.currentTimeMillis()}"
contentResolver.query(uri, null, null, null, null)?.use { c -> val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (i >= 0 && c.moveToFirst()) name = c.getString(i) }
val dest = File(File(getExternalFilesDir(null), "maps").apply { mkdirs() }, name)
contentResolver.openInputStream(uri)?.use { inp -> FileOutputStream(dest).use { out -> inp.copyTo(out) } }
loadSavedFile(dest)
}
private fun loadSavedFile(file: File) {
removeCustomLayers()
if (file.name.lowercase().endsWith(".sqlitedb") || file.name.lowercase().endsWith(".mbtiles")) {
hintLabel.text = "Открытие ${file.name}..."
thread {
try {
val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
sqlConn = db
val centerInfo = findDbCenter(db)
val src = XYTileSource("CustomSql", 1, 20, 256, ".png", arrayOf())
val mod = object : MapTileModuleProviderBase(2, 40) {
override fun getUsesDataConnection() = false
override fun getName() = "SqlReader"
override fun getThreadGroupName() = "sql_tiles"
override fun getMinimumZoomLevel() = 1
override fun getMaximumZoomLevel() = 20
override fun setTileSource(tileSource: ITileSource?) {}
override fun getTileLoader() = object : TileLoader() {
override fun loadTile(idx: Long): Drawable? {
val b = readTileBlob(db, MapTileIndex.getX(idx), MapTileIndex.getY(idx), MapTileIndex.getZoom(idx)) ?: return null
return BitmapDrawable(resources, BitmapFactory.decodeByteArray(b, 0, b.size) ?: return null)
} } }
val prov = MapTileProviderArray(src, SimpleRegisterReceiver(this), arrayOf(mod))
val ov = TilesOverlay(prov, this).apply { loadingBackgroundColor = Color.TRANSPARENT; loadingLineColor = Color.TRANSPARENT }
runOnUiThread {
sqlOverlay = ov; mapView.overlays.add(0, ov); setLayerAlpha(0.80f); alphaPanel.visibility = View.VISIBLE
centerInfo?.let { (pt, z) -> mapView.controller.setZoom(z); mapView.controller.animateTo(pt) }
hintLabel.text = "Слой: ${file.name}"; mapView.invalidate()
}
} catch (e: Exception) { runOnUiThread { hintLabel.text = "Ошибка БД: ${e.message}" } }
}
} else {
val bmp = BitmapFactory.decodeFile(file.path) ?: return
picBitmap = bmp
val c = mapView.mapCenter as GeoPoint
val b = BoundingBox(c.latitude + 0.015, c.longitude + 0.022, c.latitude - 0.015, c.longitude - 0.022)
picBox = b; picAngle = 0f
val g = GroundOverlay().apply { image = bmp; transparency = 0.25f; setPosition(GeoPoint(b.latNorth, b.lonWest), GeoPoint(b.latSouth, b.lonEast)) }
picOverlay = g; mapView.overlays.add(0, g); alphaPanel.visibility = View.VISIBLE; calibPanel.visibility = View.VISIBLE
hintLabel.text = "Нажмите «Привязать по 2 точкам»"; mapView.invalidate()
} }
private fun readTileBlob(db: SQLiteDatabase, x: Int, y: Int, z: Int): ByteArray? {
try {
db.rawQuery("SELECT image FROM tiles WHERE x=? AND y=? AND z=? LIMIT 1", arrayOf("$x", "\(y", "\){17 - z}")).use { if (it.moveToFirst()) return it.getBlob(0) }
db.rawQuery("SELECT image FROM tiles WHERE x=? AND y=? AND z=? LIMIT 1", arrayOf("$x", "\(y", "\)z")).use { if (it.moveToFirst()) return it.getBlob(0) }
} catch (_: Exception) {}
try {
val tmsY = (1 shl z) - 1 - y
db.rawQuery("SELECT tile_data FROM tiles WHERE tile_column=? AND tile_row=? AND zoom_level=? LIMIT 1", arrayOf("$x", "\(tmsY", "\)z")).use { if (it.moveToFirst()) return it.getBlob(0) }
} catch (_: Exception) {}
return null }
private fun findDbCenter(db: SQLiteDatabase): Pair<GeoPoint, Double>? {
try {
db.rawQuery("SELECT x, y, z FROM tiles LIMIT 1", null).use { if (it.moveToFirst()) { val z = if (it.getInt(2) < 9) 17 - it.getInt(2) else it.getInt(2); return tileToGeo(it.getInt(0), it.getInt(1), z) to z.toDouble().coerceIn(11.0, 16.0) } }
} catch (: Exception) {}
try {
db.rawQuery("SELECT tile_column, tile_row, zoom_level FROM tiles LIMIT 1", null).use { if (it.moveToFirst()) { val z = it.getInt(2); return tileToGeo(it.getInt(0), (1 shl z) - 1 - it.getInt(1), z) to z.toDouble().coerceIn(11.0, 16.0) } }
} catch (: Exception) {}
return null }
private fun tileToGeo(x: Int, y: Int, z: Int): GeoPoint { val n = 2.0.pow(z); return GeoPoint(Math.toDegrees(atan(sinh(PI * (1 - 2 * y / n)))), x / n * 360.0 - 180.0) }
private fun setLayerAlpha(a: Float) {
sqlOverlay?.setColorFilter(ColorMatrixColorFilter(ColorMatrix().apply { setScale(1f, 1f, 1f, a) }))
picOverlay?.transparency = 1.0f - a; mapView.invalidate()
}
private fun removeCustomLayers() {
sqlOverlay?.let { mapView.overlays.remove(it) }; sqlOverlay = null; sqlConn?.close(); sqlConn = null
picOverlay?.let { mapView.overlays.remove(it) }; picOverlay = null; picBitmap = null; picBox = null; stepCalib = 0
alphaPanel.visibility = View.GONE; calibPanel.visibility = View.GONE; hintLabel.text = activeMapName; mapView.invalidate()
}
private fun beginCalib() {
if (picBox == null || picBitmap == null) return
drawMode = false; syncDrawBtn(); stepCalib = 1; picOverlay?.transparency = 0.15f; mapView.invalidate()
hintLabel.text = "Шаг 1/4: Нажмите на ОРИЕНТИР №1 на картинке"
}
private fun onCalibTap(p: GeoPoint) {
val b = picBox ?: return
val u = ((p.longitude - b.lonWest) / (b.lonEast - b.lonWest)).coerceIn(0.01, 0.99)
val v = ((b.latNorth - p.latitude) / (b.latNorth - b.latSouth)).coerceIn(0.01, 0.99)
when (stepCalib) {
1 -> { ptImg1 = Pair(u, v); picOverlay?.transparency = 0.75f; stepCalib = 2; hintLabel.text = "Шаг 2/4: Нажмите ЭТО ЖЕ МЕСТО на карте" }
2 -> { ptGeo1 = p; picOverlay?.transparency = 0.15f; stepCalib = 3; hintLabel.text = "Шаг 3/4: Нажмите ОРИЕНТИР №2 на картинке" }
3 -> { ptImg2 = Pair(u, v); picOverlay?.transparency = 0.75f; stepCalib = 4; hintLabel.text = "Шаг 4/4: Нажмите ОРИЕНТИР №2 на карте" }
4 -> { ptGeo1?.let { fitPic(it, p) }; stepCalib = 0; picOverlay?.transparency = 0.25f; hintLabel.text = "Карта привязана!" }
}
mapView.invalidate() }
private fun fitPic(g1: GeoPoint, g2: GeoPoint) {
val bmp = picBitmap ?: return; val ov = picOverlay ?: return; val w = bmp.width.toDouble(); val h = bmp.height.toDouble(); val cl = cos(Math.toRadians(g1.latitude))
val dxG = (g2.longitude - g1.longitude) * cl * 111320.0; val dyG = (g2.latitude - g1.latitude) * 111320.0
val dxI = (ptImg2.first - ptImg1.first) * w; val dyI = -(ptImg2.second - ptImg1.second) * h
if (hypot(dxI, dyI) < 5.0 || hypot(dxG, dyG) < 10.0) return
val sc = hypot(dxG, dyG) / hypot(dxI, dyI); val th = atan2(dxG, dyG) - atan2(dxI, dyI); picAngle = Math.toDegrees(th).toFloat()
val ox = (0.5 - ptImg1.first) * w * sc; val oy = -(0.5 - ptImg1.second) * h * sc
val cLat = g1.latitude + (-ox * sin(th) + oy * cos(th)) / 111320.0; val cLon = g1.longitude + (ox * cos(th) + oy * sin(th)) / (111320.0 * cl)
val dL = (0.5 * h * sc) / 111320.0; val dG = (0.5 * w * sc) / (111320.0 * cos(Math.toRadians(cLat)))
val nb = BoundingBox(cLat + dL, cLon + dG, cLat - dL, cLon - dG); picBox = nb
ov.setPosition(GeoPoint(nb.latNorth, nb.lonWest), GeoPoint(nb.latSouth, nb.lonEast)); ov.bearing = picAngle }
private fun askAddPin(pt: GeoPoint) { val ed = EditText(this); AlertDialog.Builder(this).setTitle("Метка").setView(ed).setPositiveButton("ОК") { _, _ -> savePin(pt, ed.text.toString()) }.show() }
private fun savePin(pt: GeoPoint, t: String) { val m = Marker(mapView).apply { position = pt; title = t }; mapView.overlays.add(m); findPins.add(m); val a = JSONArray(); findPins.forEach { a.put(JSONObject().put("lat", it.position.latitude).put("lon", it.position.longitude).put("t", it.title)) }; getSharedPreferences("nk", 0).edit().putString("p", a.toString()).apply(); mapView.invalidate() }
private fun restorePins() { val s = getSharedPreferences("nk", 0).getString("p", "") ?: ""; if (s.isEmpty()) return; val a = JSONArray(s); for (i in 0 until a.length()) { val o = a.getJSONObject(i); val m = Marker(mapView).apply { position = GeoPoint(o.getDouble("lat"), o.getDouble("lon")); title = o.getString("t") }; mapView.overlays.add(m); findPins.add(m) } }
private fun wipePath() { pathLine?.let { mapView.overlays.remove(it) }; pathLine = null; pathPins.forEach { mapView.overlays.remove(it) }; pathPins.clear(); mapView.invalidate() }
private fun buildAutoPath() {
val c = mapView.mapCenter as GeoPoint; hintLabel.text = "Поиск ручьёв и троп..."
thread {
val pts = mutableListOf<Pair<GeoPoint, String>>()
try {
val d = 0.015; val q = "[out:json][timeout:6];(way[waterway](${c.latitude - d},${c.longitude - d},${c.latitude + d},${c.longitude + d});way[highway=track](${c.latitude - d},${c.longitude - d},${c.latitude + d},${c.longitude + d}););out center 12;"
val arr = JSONObject(URL("https://" + "overpass-api.de/api/interpreter?data=" + URLEncoder.encode(q, "UTF-8")).readText()).getJSONArray("elements")
for (i in 0 until arr.length()) { val el = arr.getJSONObject(i); if (el.has("center")) { val p = el.getJSONObject("center"); pts.add(GeoPoint(p.getDouble("lat"), p.getDouble("lon")) to "Точка #${i + 1}") } }
} catch (_: Exception) {}
if (pts.size < 3) for (i in 0..3) pts.add(GeoPoint(c.latitude + 0.007 * cos(i * 1.5), c.longitude + 0.009 * sin(i * 1.5)) to "Точка #${i + 1}")
runOnUiThread { renderPath(pts.take(5)) } } }
private fun buildManualPath() { if (userDots.isNotEmpty()) renderPath(userDots.mapIndexed { i, p -> p to "Точка #${i + 1}" }) }
private fun renderPath(list: List<Pair<GeoPoint, String>>) { wipePath(); pathLine = Polyline().apply { outlinePaint.color = Color.parseColor("#FF9800"); setPoints(list.map { it.first }) }; mapView.overlays.add(pathLine); list.forEach { p -> val m = Marker(mapView).apply { position = p.first; title = p.second }; mapView.overlays.add(m); pathPins.add(m) }; hintLabel.text = "Маршрут: ${list.size} т."; mapView.invalidate() }
override fun onResume() { super.onResume(); mapView.onResume() }
override fun onPause() { super.onPause(); mapView.onPause() } }
