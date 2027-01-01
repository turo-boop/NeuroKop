package com.neurokop.app

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.*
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
import org.osmdroid.tileprovider.modules.OfflineTileProvider
import org.osmdroid.tileprovider.tilesource.*
import org.osmdroid.tileprovider.util.SimpleRegisterReceiver
import org.osmdroid.util.*
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.*
import org.osmdroid.views.overlay.mylocation.*
import java.io.*
import kotlin.concurrent.thread
import kotlin.math.*

class MainActivity : AppCompatActivity() {

    private lateinit var map: MapView
    private lateinit var locationOverlay: MyLocationNewOverlay
    private var offlineTilesOverlay: TilesOverlay? = null
    private var imageGroundOverlay: GroundOverlay? = null
    private var imageBounds: BoundingBox? = null
    private var routePolyline: Polyline? = null
    private val routeMarkers = mutableListOf<Marker>()
    private val savedMarkers = mutableListOf<Marker>()
    private lateinit var overlayControlPanel: LinearLayout
    private lateinit var imageCalibrationPanel: LinearLayout
    private lateinit var statusText: TextView

    private val satTileBase = "https://server." + "https://arcgisonline.com"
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
            override fun singleTapConfirmedHelper(p: GeoPoint?) = false
            override fun longPressHelper(p: GeoPoint?): Boolean { p?.let { showAddMarkerDialog(it) }; return true }
        }))
        loadSavedMarkers()

        val topBar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 48, 24, 16); setBackgroundColor(Color.parseColor("#B3121212")) }
        val layerButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        layerButtons.addView(createChip("Спутник") { map.setTileSource(satelliteSource) })
        layerButtons.addView(createChip("Топо") { map.setTileSource(TileSourceFactory.OpenTopo) })
        layerButtons.addView(createChip("Схема") { map.setTileSource(TileSourceFactory.MAPNIK) })
        layerButtons.addView(createChip("+ Карта/Фото") { openMapPicker.launch(arrayOf("*/*")) })
        statusText = TextView(this).apply { text = "Долгое нажатие на карту — поставить метку"; setTextColor(Color.LTGRAY); textSize = 12f; gravity = Gravity.CENTER; setPadding(0, 10, 0, 0) }
        topBar.addView(layerButtons); topBar.addView(statusText)
        root.addView(topBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        val bottomBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 16, 24, 36); setBackgroundColor(Color.parseColor("#CC121212")) }
        overlayControlPanel = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE; setPadding(0, 0, 0, 12) }
        val seekBar = SeekBar(this).apply {
            max = 100; progress = 75; layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) = applyOverlayAlpha(p / 100f)
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        overlayControlPanel.addView(TextView(this).apply { text = "Слой: "; setTextColor(Color.WHITE) })
        overlayControlPanel.addView(seekBar)
        overlayControlPanel.addView(createChip("Убрать") { clearCustomOverlays() })

        imageCalibrationPanel = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; visibility = View.GONE; setPadding(0, 0, 0, 12) }
        imageCalibrationPanel.addView(createMini("⬅") { shiftImage(0.0, -0.0015) })
        imageCalibrationPanel.addView(createMini("➡") { shiftImage(0.0, 0.0015) })
        imageCalibrationPanel.addView(createMini("⬆") { shiftImage(0.0015, 0.0) })
        imageCalibrationPanel.addView(createMini("⬇") { shiftImage(-0.0015, 0.0) })
        imageCalibrationPanel.addView(createMini("➕") { scaleImage(1.08) })
        imageCalibrationPanel.addView(createMini("➖") { scaleImage(0.92) })

        val mainActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        mainActions.addView(Button(this).apply {
            text = "🧭 Маршрут на день"; setBackgroundColor(Color.parseColor("#2E7D32")); setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 12 }
            setOnClickListener { generateDailyRoute() }
        })
        mainActions.addView(Button(this).apply {
            text = "📍 Я"; setBackgroundColor(Color.parseColor("#1565C0")); setTextColor(Color.WHITE)
            setOnClickListener { locationOverlay.myLocation?.let { map.controller.animateTo(it); map.controller.setZoom(16.0) } ?: Toast.makeText(this@MainActivity, "Поиск GPS...", Toast.LENGTH_SHORT).show() }
        })

        bottomBox.addView(overlayControlPanel); bottomBox.addView(imageCalibrationPanel); bottomBox.addView(mainActions)
        root.addView(bottomBox, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 100)
        }
    }
    private fun showAddMarkerDialog(pt: GeoPoint) {
        val input = EditText(this).apply { hint = "Например: Монета / Сигнал" }
        AlertDialog.Builder(this).setTitle("Сохранить точку").setMessage("Координаты: ${pt.latitude}, ${pt.longitude}").setView(input)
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

    private fun handlePickedFile(uri: Uri) {
        var name = "map_file"
        contentResolver.query(uri, null, null, null, null)?.use { c -> val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (i >= 0 && c.moveToFirst()) name = c.getString(i) }
        clearCustomOverlays()
        if (name.lowercase().endsWith(".sqlitedb") || name.lowercase().endsWith(".mbtiles")) {
            statusText.text = "Загрузка базы карты..."
            thread {
                try {
                    val dest = File(File(getExternalFilesDir(null), "maps").apply { mkdirs() }, name)
                    contentResolver.openInputStream(uri)?.use { inp -> FileOutputStream(dest).use { out -> inp.copyTo(out) } }
                    val overlay = TilesOverlay(OfflineTileProvider(SimpleRegisterReceiver(this), arrayOf(dest)), this).apply { loadingBackgroundColor = Color.TRANSPARENT; loadingLineColor = Color.TRANSPARENT }
                    runOnUiThread { offlineTilesOverlay = overlay; map.overlays.add(0, overlay); applyOverlayAlpha(0.75f); overlayControlPanel.visibility = View.VISIBLE; statusText.text = "Слой: $name"; map.invalidate() }
                } catch (e: Exception) { runOnUiThread { statusText.text = "Ошибка карты: ${e.message}" } }
            }
        } else {
            val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return
            val c = map.mapCenter as GeoPoint
            val b = BoundingBox(c.latitude + 0.015, c.longitude + 0.022, c.latitude - 0.015, c.longitude - 0.022)
            imageBounds = b
            val g = GroundOverlay().apply { image = bmp; transparency = 0.25f; setPosition(GeoPoint(b.latNorth, b.lonWest), GeoPoint(b.latSouth, b.lonEast)) }
            imageGroundOverlay = g; map.overlays.add(0, g); overlayControlPanel.visibility = View.VISIBLE; imageCalibrationPanel.visibility = View.VISIBLE; statusText.text = "Подгоните фото стрелками"; map.invalidate()
        }
    }

    private fun applyOverlayAlpha(a: Float) {
        offlineTilesOverlay?.setColorFilter(ColorMatrixColorFilter(ColorMatrix().apply { setScale(1f, 1f, 1f, a) }))
        imageGroundOverlay?.transparency = 1.0f - a
        map.invalidate()
    }

    private fun shiftImage(dLat: Double, dLon: Double) {
        val b = imageBounds ?: return; val g = imageGroundOverlay ?: return
        val nb = BoundingBox(b.latNorth + dLat, b.lonEast + dLon, b.latSouth + dLat, b.lonWest + dLon)
        imageBounds = nb; g.setPosition(GeoPoint(nb.latNorth, nb.lonWest), GeoPoint(nb.latSouth, nb.lonEast)); map.invalidate()
    }

    private fun scaleImage(f: Double) {
        val b = imageBounds ?: return; val g = imageGroundOverlay ?: return
        val cLat = (b.latNorth + b.latSouth) / 2.0; val cLon = (b.lonEast + b.lonWest) / 2.0
        val hLat = ((b.latNorth - b.latSouth) / 2.0) * f; val hLon = ((b.lonEast - b.lonWest) / 2.0) * f
        val nb = BoundingBox(cLat + hLat, cLon + hLon, cLat - hLat, cLon - hLon)
        imageBounds = nb; g.setPosition(GeoPoint(nb.latNorth, nb.lonWest), GeoPoint(nb.latSouth, nb.lonEast)); map.invalidate()
    }

    private fun clearCustomOverlays() {
        offlineTilesOverlay?.let { map.overlays.remove(it) }; offlineTilesOverlay = null
        imageGroundOverlay?.let { map.overlays.remove(it) }; imageGroundOverlay = null
        overlayControlPanel.visibility = View.GONE; imageCalibrationPanel.visibility = View.GONE
        statusText.text = "Долгое нажатие на карту — поставить метку"; map.invalidate()
    }

    private fun generateDailyRoute() {
        val c = map.mapCenter as GeoPoint
        routePolyline?.let { map.overlays.remove(it) }; routeMarkers.forEach { map.overlays.remove(it) }; routeMarkers.clear()
        val hints = listOf("Бровка оврага", "Изгиб ручья", "Пересечение троп", "Поляна у воды", "Выход к старту")
        val pts = (0 until 5).map { i ->
            val ang = Math.toRadians(i * 72.0)
            GeoPoint(c.latitude + 0.008 * cos(ang), c.longitude + 0.0104 * sin(ang)) to hints[i]
        }
        var dist = 0.0; for (i in 0 until pts.size - 1) dist += pts[i].first.distanceToAsDouble(pts[i + 1].first)
        routePolyline = Polyline().apply { outlinePaint.color = Color.parseColor("#FF9800"); outlinePaint.strokeWidth = 8f; setPoints(pts.map { it.first }) }
        map.overlays.add(routePolyline)
        pts.forEachIndexed { idx, p ->
            val m = Marker(map).apply { position = p.first; title = "Точка №${idx + 1}: ${p.second}"; snippet = "Проверьте отсутствие ОКН"; setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM) }
            map.overlays.add(m); routeMarkers.add(m)
        }
        statusText.text = "Маршрут: 5 точек (~${String.format("%.1f", dist / 1000.0)} км)"; map.invalidate()
    }

    private fun createChip(t: String, fn: () -> Unit) = Button(this).apply { text = t; textSize = 11f; setPadding(16, 4, 16, 4); setOnClickListener { fn() } }
    private fun createMini(t: String, fn: () -> Unit) = Button(this).apply { text = t; textSize = 14f; layoutParams = LinearLayout.LayoutParams(110, 100); setOnClickListener { fn() } }
    override fun onResume() { super.onResume(); map.onResume() }
    override fun onPause() { super.onPause(); map.onPause() }
}
