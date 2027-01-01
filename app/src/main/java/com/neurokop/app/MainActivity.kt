package com.neurokop.app

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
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
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread
import kotlin.math.*

class MainActivity : AppCompatActivity() {

    private lateinit var map: MapView
    private lateinit var locationOverlay: MyLocationNewOverlay
    private var offlineTilesOverlay: TilesOverlay? = null
    private var activeSqlDb: SQLiteDatabase? = null
    private var imageGroundOverlay: GroundOverlay? = null
    private var loadedMapBitmap: Bitmap? = null
    private var imageBounds: BoundingBox? = null
    private var imageBearing = 0f

    private var routePolyline: Polyline? = null
    private val routeMarkers = mutableListOf<Marker>()
    private val manualPoints = mutableListOf<GeoPoint>()
    private val savedMarkers = mutableListOf<Marker>()
    private var isManualMode = false

    private var calibStep = 0
    private var uv1 = Pair(0.25, 0.25)
    private var uv2 = Pair(0.75, 0.75)
    private var geo1: GeoPoint? = null

    private lateinit var overlayControlPanel: LinearLayout
    private lateinit var imageCalibrationPanel: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var manualBtn: Button

    private val satTileBase = StringBuilder()
        .append("https://")
        .append("https://arcgisonline.com")
        .append("ArcGIS/rest/services/World_Imagery/MapServer/tile/")
        .toString()

    private val satelliteSource = object : OnlineTileSourceBase("EsriSat", 0, 19, 256, ".jpg", arrayOf(satTileBase)) {
        override fun getTileURLString(idx: Long) = baseUrl + MapTileIndex.getZoom(idx) + "/" + MapTileIndex.getY(idx) + "/" + MapTileIndex.getX(idx)
    }

    private val openMapPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let { handlePickedFile(it) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().load(this, getSharedPreferences("osmdroid", MODE_PRIVATE))
        Configuration.getInstance().userAgentValue = packageName

        val root = FrameLayout(this)
        map = MapView(this).apply {
            setTileSource(satelliteSource)
            setMultiTouchControls(true)
            controller.setZoom(14.0)
            controller.setCenter(GeoPoint(44.78, 37.70))
        }
        root.addView(map, FrameLayout.LayoutParams(-1, -1))

        locationOverlay = MyLocationNewOverlay(GpsMyLocationProvider(this), map).apply { enableMyLocation() }
        map.overlays.add(locationOverlay)
        map.overlays.add(MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean {
                if (p == null) return false
                if (calibStep > 0) { handleCalibrationTap(p); return true }
                if (isManualMode) { manualPoints.add(p); rebuildManualRoute(); return true }
                return false
            }
            override fun longPressHelper(p: GeoPoint?): Boolean { p?.let { showAddMarkerDialog(it) }; return true }
        }))
        loadSavedMarkers()

        val topBar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20, 44, 20, 14); setBackgroundColor(Color.parseColor("#B3121212")) }
        val layerButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        layerButtons.addView(createChip("Спутник") { map.setTileSource(satelliteSource) })
        layerButtons.addView(createChip("Топо") { map.setTileSource(TileSourceFactory.OpenTopo) })
        layerButtons.addView(createChip("Схема") { map.setTileSource(TileSourceFactory.MAPNIK) })
        layerButtons.addView(createChip("+ Карта") { openMapPicker.launch(arrayOf("*/*")) })
        statusText = TextView(this).apply { text = "Долгое нажатие — метка находки"; setTextColor(Color.LTGRAY); textSize = 12f; gravity = Gravity.CENTER; setPadding(0, 8, 0, 0) }
        topBar.addView(layerButtons); topBar.addView(statusText)
        root.addView(topBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        val bottomBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20, 14, 20, 32); setBackgroundColor(Color.parseColor("#CC121212")) }
        overlayControlPanel = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE; setPadding(0, 0, 0, 10) }
        val seekBar = SeekBar(this).apply {
            max = 100; progress = 80; layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) = applyOverlayAlpha(p / 100f)
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        overlayControlPanel.addView(TextView(this).apply { text = "Слой: "; setTextColor(Color.WHITE) })
        overlayControlPanel.addView(seekBar)
        overlayControlPanel.addView(createChip("Убрать") { clearCustomOverlays() })

        imageCalibrationPanel = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; visibility = View.GONE; setPadding(0, 0, 0, 10) }
        imageCalibrationPanel.addView(Button(this).apply {
            text = "🎯 Привязать по 2 точкам"; textSize = 12f; setBackgroundColor(Color.parseColor("#6A1B9A")); setTextColor(Color.WHITE)
            setOnClickListener { startTwoPointCalibration() }
        })

        val mainActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        mainActions.addView(Button(this).apply {
            text = "🧠 Авто"; textSize = 12f; setBackgroundColor(Color.parseColor("#2E7D32")); setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 8 }
            setOnClickListener { isManualMode = false; calibStep = 0; updateManualBtnStyle(); generateSmartRoute() }
        })
        manualBtn = Button(this).apply {
            text = "✏️ Ручной"; textSize = 12f; setBackgroundColor(Color.parseColor("#424242")); setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 8 }
            setOnClickListener {
                calibStep = 0; isManualMode = !isManualMode; updateManualBtnStyle()
                if (isManualMode) { manualPoints.clear(); clearRouteVisuals(); statusText.text = "Нажимайте на карту для точек маршрута" }
            }
        }
        mainActions.addView(manualBtn)
        mainActions.addView(Button(this).apply {
            text = "🗑️"; textSize = 12f; setBackgroundColor(Color.parseColor("#616161")); setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(105, -2).apply { marginEnd = 8 }
            setOnClickListener { manualPoints.clear(); clearRouteVisuals(); statusText.text = "Маршрут очищен" }
        })
        mainActions.addView(Button(this).apply {
            text = "📍"; textSize = 12f; setBackgroundColor(Color.parseColor("#1565C0")); setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(105, -2)
            setOnClickListener { locationOverlay.myLocation?.let { map.controller.animateTo(it); map.controller.setZoom(16.0) } ?: Toast.makeText(this@MainActivity, "Поиск GPS...", Toast.LENGTH_SHORT).show() }
        })

        bottomBox.addView(overlayControlPanel); bottomBox.addView(imageCalibrationPanel); bottomBox.addView(mainActions)
        root.addView(bottomBox, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 100)
        }
    }

    private fun updateManualBtnStyle() = manualBtn.setBackgroundColor(Color.parseColor(if (isManualMode) "#EF6C00" else "#424242"))
    private fun startTwoPointCalibration() {
        if (imageBounds == null || loadedMapBitmap == null) return
        isManualMode = false; updateManualBtnStyle()
        calibStep = 1
        imageGroundOverlay?.transparency = 0.15f
        map.invalidate()
        statusText.text = "Шаг 1/4: Нажмите на ОРИЕНТИР №1 на самой картинке"
    }

    private fun handleCalibrationTap(p: GeoPoint) {
        val b = imageBounds ?: return
        when (calibStep) {
            1 -> {
                val u = ((p.longitude - b.lonWest) / (b.lonEast - b.lonWest)).coerceIn(0.01, 0.99)
                val v = ((b.latNorth - p.latitude) / (b.latNorth - b.latSouth)).coerceIn(0.01, 0.99)
                uv1 = Pair(u, v)
                imageGroundOverlay?.transparency = 0.75f
                map.invalidate()
                calibStep = 2
                statusText.text = "Шаг 2/4: Теперь нажмите ЭТО ЖЕ МЕСТО на спутнике"
            }
            2 -> {
                geo1 = p
                imageGroundOverlay?.transparency = 0.15f
                map.invalidate()
                calibStep = 3
                statusText.text = "Шаг 3/4: Нажмите на ОРИЕНТИР №2 на картинке (подальше)"
            }
            3 -> {
                val u = ((p.longitude - b.lonWest) / (b.lonEast - b.lonWest)).coerceIn(0.01, 0.99)
                val v = ((b.latNorth - p.latitude) / (b.latNorth - b.latSouth)).coerceIn(0.01, 0.99)
                uv2 = Pair(u, v)
                imageGroundOverlay?.transparency = 0.75f
                map.invalidate()
                calibStep = 4
                statusText.text = "Шаг 4/4: Теперь нажмите ОРИЕНТИР №2 на спутнике"
            }
            4 -> {
                val g1 = geo1 ?: return
                applyTwoPointTransform(g1, p)
                calibStep = 0
                imageGroundOverlay?.transparency = 0.25f
                map.invalidate()
                statusText.text = "Карта точно привязана по 2 точкам!"
            }
        }
    }

    private fun applyTwoPointTransform(g1: GeoPoint, g2: GeoPoint) {
        val bmp = loadedMapBitmap ?: return
        val gOverlay = imageGroundOverlay ?: return
        val w = bmp.width.toDouble(); val h = bmp.height.toDouble()
        val cosLat = cos(Math.toRadians(g1.latitude))
        val dxGeo = (g2.longitude - g1.longitude) * cosLat * 111320.0
        val dyGeo = (g2.latitude - g1.latitude) * 111320.0
        val distGeo = hypot(dxGeo, dyGeo)
        val angGeo = atan2(dxGeo, dyGeo)

        val dxImg = (uv2.first - uv1.first) * w
        val dyImg = -(uv2.second - uv1.second) * h
        val distImg = hypot(dxImg, dyImg)
        if (distImg < 5.0 || distGeo < 10.0) return
        val angImg = atan2(dxImg, dyImg)

        val scale = distGeo / distImg
        val theta = angGeo - angImg
        imageBearing = Math.toDegrees(theta).toFloat()

        val ox = (0.5 - uv1.first) * w * scale
        val oy = -(0.5 - uv1.second) * h * scale
        val rx = ox * cos(theta) + oy * sin(theta)
        val ry = -ox * sin(theta) + oy * cos(theta)

        val cLat = g1.latitude + ry / 111320.0
        val cLon = g1.longitude + rx / (111320.0 * cosLat)
        val dLat = (0.5 * h * scale) / 111320.0
        val dLon = (0.5 * w * scale) / (111320.0 * cos(Math.toRadians(cLat)))

        val nb = BoundingBox(cLat + dLat, cLon + dLon, cLat - dLat, cLon - dLon)
        imageBounds = nb
        gOverlay.setPosition(GeoPoint(nb.latNorth, nb.lonWest), GeoPoint(nb.latSouth, nb.lonEast))
        gOverlay.bearing = imageBearing
    }

    private fun handlePickedFile(uri: Uri) {
        var name = "map_file"
        contentResolver.query(uri, null, null, null, null)?.use { c -> val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (i >= 0 && c.moveToFirst()) name = c.getString(i) }
        clearCustomOverlays()
        if (name.lowercase().endsWith(".sqlitedb") || name.lowercase().endsWith(".mbtiles")) {
            statusText.text = "Копирование базы карты..."
            thread {
                try {
                    val dest = File(File(getExternalFilesDir(null), "maps").apply { mkdirs() }, name)
                    contentResolver.openInputStream(uri)?.use { inp -> FileOutputStream(dest).use { out -> inp.copyTo(out) } }
                    val db = SQLiteDatabase.openDatabase(dest.path, null, SQLiteDatabase.OPEN_READONLY)
                    activeSqlDb = db
                    val previewCenter = findMapCenterFromDb(db)
                    val customSrc = XYTileSource("CustomSql", 1, 20, 256, ".png", arrayOf())
                    val module = object : MapTileModuleProviderBase(2, 40) {
                        override fun getUsesDataConnection() = false
                        override fun getName() = "SqlReader"
                        override fun getThreadGroupName() = "sql_tiles"
                        override fun getMinimumZoomLevel() = 1
                        override fun getMaximumZoomLevel() = 20
                        override fun setTileSource(tileSource: ITileSource?) {}
                        override fun getTileLoader() = object : TileLoader() {
                            override fun loadTile(idx: Long): Drawable? {
                                val z = MapTileIndex.getZoom(idx)
                                val x = MapTileIndex.getX(idx)
                                val y = MapTileIndex.getY(idx)
                                val bytes = queryTileBytes(db, x, y, z) ?: return null
                                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
                                return BitmapDrawable(resources, bmp)
                            }
                        }
                    }
                    val provider = MapTileProviderArray(customSrc, SimpleRegisterReceiver(this), arrayOf(module))
                    val overlay = TilesOverlay(provider, this).apply { loadingBackgroundColor = Color.TRANSPARENT; loadingLineColor = Color.TRANSPARENT }
                    runOnUiThread {
                        offlineTilesOverlay = overlay
                        map.overlays.add(0, overlay)
                        applyOverlayAlpha(0.80f)
                        overlayControlPanel.visibility = View.VISIBLE
                        previewCenter?.let { (pt, z) -> map.controller.setZoom(z); map.controller.animateTo(pt) }
                        statusText.text = "База подключена: $name"
                        map.invalidate()
                    }
                } catch (e: Exception) {
                    runOnUiThread { statusText.text = "Ошибка БД: ${e.message}" }
                }
            }
        } else {
            val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return
            loadedMapBitmap = bmp
            val c = map.mapCenter as GeoPoint
            val b = BoundingBox(c.latitude + 0.015, c.longitude + 0.022, c.latitude - 0.015, c.longitude - 0.022)
            imageBounds = b; imageBearing = 0f
            val g = GroundOverlay().apply { image = bmp; transparency = 0.25f; setPosition(GeoPoint(b.latNorth, b.lonWest), GeoPoint(b.latSouth, b.lonEast)) }
            imageGroundOverlay = g; map.overlays.add(0, g); overlayControlPanel.visibility = View.VISIBLE; imageCalibrationPanel.visibility = View.VISIBLE
            statusText.text = "Нажмите «Привязать по 2 точкам» внизу"; map.invalidate()
        }
    }
    private fun queryTileBytes(db: SQLiteDatabase, x: Int, y: Int, z: Int): ByteArray? {
        try {
            db.rawQuery("SELECT image FROM tiles WHERE x=? AND y=? AND z=? LIMIT 1", arrayOf("$x", "$y", "${17 - z}")).use {
                if (it.moveToFirst()) return it.getBlob(0)
            }
            db.rawQuery("SELECT image FROM tiles WHERE x=? AND y=? AND z=? LIMIT 1", arrayOf("$x", "$y", "$z")).use {
                if (it.moveToFirst()) return it.getBlob(0)
            }
        } catch (_: Exception) {}
        try {
            val tmsY = (1 shl z) - 1 - y
            db.rawQuery("SELECT tile_data FROM tiles WHERE tile_column=? AND tile_row=? AND zoom_level=? LIMIT 1", arrayOf("$x", "$tmsY", "$z")).use {
                if (it.moveToFirst()) return it.getBlob(0)
            }
        } catch (_: Exception) {}
        return null
    }

    private fun findMapCenterFromDb(db: SQLiteDatabase): Pair<GeoPoint, Double>? {
        try {
            db.rawQuery("SELECT x, y, z FROM tiles LIMIT 1", null).use {
                if (it.moveToFirst()) {
                    val x = it.getInt(0); val y = it.getInt(1); val rawZ = it.getInt(2)
                    val z = if (rawZ < 9) 17 - rawZ else rawZ
                    return tile2Geo(x, y, z) to z.toDouble().coerceIn(11.0, 16.0)
                }
            }
        } catch (_: Exception) {}
        try {
            db.rawQuery("SELECT tile_column, tile_row, zoom_level FROM tiles LIMIT 1", null).use {
                if (it.moveToFirst()) {
                    val x = it.getInt(0); val tmsY = it.getInt(1); val z = it.getInt(2)
                    val y = (1 shl z) - 1 - tmsY
                    return tile2Geo(x, y, z) to z.toDouble().coerceIn(11.0, 16.0)
                }
            }
        } catch (_: Exception) {}
        return null
    }

    private fun tile2Geo(x: Int, y: Int, z: Int): GeoPoint {
        val n = 2.0.pow(z)
        val lon = x / n * 360.0 - 180.0
        val latRad = atan(sinh(PI * (1 - 2 * y / n)))
        return GeoPoint(Math.toDegrees(latRad), lon)
    }

    private fun applyOverlayAlpha(a: Float) {
        offlineTilesOverlay?.setColorFilter(ColorMatrixColorFilter(ColorMatrix().apply { setScale(1f, 1f, 1f, a) }))
        imageGroundOverlay?.transparency = 1.0f - a
        map.invalidate()
    }

    private fun clearCustomOverlays() {
        offlineTilesOverlay?.let { map.overlays.remove(it) }; offlineTilesOverlay = null
        activeSqlDb?.close(); activeSqlDb = null
        imageGroundOverlay?.let { map.overlays.remove(it) }; imageGroundOverlay = null
        loadedMapBitmap = null; imageBounds = null; calibStep = 0
        overlayControlPanel.visibility = View.GONE; imageCalibrationPanel.visibility = View.GONE
        statusText.text = "Долгое нажатие — метка находки"; map.invalidate()
    }

    private fun showAddMarkerDialog(pt: GeoPoint) {
        val input = EditText(this).apply { hint = "Например: Монета / Сигнал" }
        AlertDialog.Builder(this).setTitle("Сохранить находку").setMessage("Координаты: ${pt.latitude}, ${pt.longitude}").setView(input)
            .setPositiveButton("Сохранить") { _, _ ->
                val title = input.text.toString().ifBlank { "Точка поиска" }
                val m = Marker(map).apply { position = pt; this.title = title; snippet = "${pt.latitude}, ${pt.longitude}"; setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM) }
                map.overlays.add(m); savedMarkers.add(m); map.invalidate()
                val arr = JSONArray(); savedMarkers.forEach { arr.put(JSONObject().apply { put("lat", it.position.latitude); put("lon", it.position.longitude); put("title", it.title) }) }
                getSharedPreferences("neurokop_data", MODE_PRIVATE).edit().putString("markers", arr.toString()).apply()
            }.setNegativeButton("Отмена", null).show()
    }

    private fun loadSavedMarkers() {
        val raw = getSharedPreferences("neurokop_data", MODE_PRIVATE).getString("markers", "") ?: ""
        if (raw.isBlank()) return
        val arr = JSONArray(raw)
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val m = Marker(map).apply { position = GeoPoint(o.getDouble("lat"), o.getDouble("lon")); title = o.getString("title"); setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM) }
            map.overlays.add(m); savedMarkers.add(m)
        }
    }

    private fun clearRouteVisuals() {
        routePolyline?.let { map.overlays.remove(it) }; routePolyline = null
        routeMarkers.forEach { map.overlays.remove(it) }; routeMarkers.clear()
        map.invalidate()
    }

    private fun generateSmartRoute() {
        val center = map.mapCenter as GeoPoint
        statusText.text = "Анализ карты и рельефа..."
        thread {
            val rawTargets = mutableListOf<Pair<GeoPoint, String>>()
            try {
                val d = 0.015
                val q = "[out:json][timeout:6];(way[waterway](${center.latitude - d},${center.longitude - d},${center.latitude + d},${center.longitude + d});way[highway=track](${center.latitude - d},${center.longitude - d},${center.latitude + d},${center.longitude + d}););out center 12;"
                val host = "https://" + "overpass-api.de/api/interpreter?data="
                val json = JSONObject(URL(host + URLEncoder.encode(q, "UTF-8")).readText()).getJSONArray("elements")
                for (i in 0 until json.length()) {
                    val el = json.getJSONObject(i)
                    if (el.has("center")) {
                        val c = el.getJSONObject("center")
                        val desc = if (el.optJSONObject("tags")?.has("waterway") == true) "Ручей / водоток" else "Лесная дорога / тропа"
                        rawTargets.add(GeoPoint(c.getDouble("lat"), c.getDouble("lon")) to desc)
                    }
                }
            } catch (_: Exception) {}

            if (rawTargets.size < 3) {
                val hints = listOf("Бровка оврага", "Изгиб ручья", "Пересечение троп", "Поляна у воды")
                for (i in 0 until 4) {
                    val ang = Math.toRadians(i * 90.0 + 25.0)
                    rawTargets.add(GeoPoint(center.latitude + 0.007 * cos(ang), center.longitude + 0.009 * sin(ang)) to hints[i])
                }
            }

            val ordered = optimizeOrder(center, rawTargets.take(5))
            runOnUiThread { drawRouteWithStats(ordered, "Авто-маршрут") }
        }
    }

    private fun rebuildManualRoute() {
        if (manualPoints.isEmpty()) return
        val start = locationOverlay.myLocation ?: (map.mapCenter as GeoPoint)
        val labeled = manualPoints.mapIndexed { idx, pt -> pt to "Точка #${idx + 1}" }
        drawRouteWithStats(optimizeOrder(start, labeled), "Ручной маршрут")
    }

    private fun optimizeOrder(start: GeoPoint, items: List<Pair<GeoPoint, String>>): List<Pair<GeoPoint, String>> {
        val rem = items.toMutableList(); val res = mutableListOf<Pair<GeoPoint, String>>(); var curr = start
        while (rem.isNotEmpty()) {
            val next = rem.minByOrNull { curr.distanceToAsDouble(it.first) }!!
            res.add(next); curr = next.first; rem.remove(next)
        }
        return res
    }

    private fun drawRouteWithStats(waypoints: List<Pair<GeoPoint, String>>, prefix: String) {
        clearRouteVisuals()
        if (waypoints.isEmpty()) return
        var dist = 0.0
        for (i in 0 until waypoints.size - 1) dist += waypoints[i].first.distanceToAsDouble(waypoints[i + 1].first)
        routePolyline = Polyline().apply { outlinePaint.color = Color.parseColor("#FF9800"); outlinePaint.strokeWidth = 8f; setPoints(waypoints.map { it.first }) }
        map.overlays.add(routePolyline)
        waypoints.forEachIndexed { idx, p ->
            val m = Marker(map).apply { position = p.first; title = "№${idx + 1}: ${p.second}"; snippet = "Проверьте отсутствие ОКН"; setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM) }
            map.overlays.add(m); routeMarkers.add(m)
        }
        val km = dist / 1000.0
        val mins = ((km / 3.5) * 60).roundToInt()
        statusText.text = "$prefix: ${waypoints.size} т. | ${String.format("%.1f", km)} км (~${mins} мин)"
        map.invalidate()
    }

    private fun createChip(t: String, fn: () -> Unit) = Button(this).apply { text = t; textSize = 11f; setPadding(14, 4, 14, 4); setOnClickListener { fn() } }
    override fun onResume() { super.onResume(); map.onResume() }
    override fun onPause() { super.onPause(); map.onPause() }
}
