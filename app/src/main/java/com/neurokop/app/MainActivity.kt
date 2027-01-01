package com.neurokop.app

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.modules.OfflineTileProvider
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.tileprovider.util.SimpleRegisterReceiver
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.GroundOverlay
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.TilesOverlay
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.File
import java.io.FileOutputStream
import kotlin.concurrent.thread
import kotlin.math.cos
import kotlin.math.sin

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

    private val satTileBase = "https://server." + "arcgisonline.com" + "/ArcGIS/rest/services/World_Imagery/MapServer/tile/"

    private val satelliteSource = object : OnlineTileSourceBase(
        "EsriSatellite", 0, 19, 256, ".jpg",
        arrayOf(satTileBase)
    ) {
        override fun getTileURLString(pMapTileIndex: Long): String {
            return baseUrl + MapTileIndex.getZoom(pMapTileIndex) + "/" +
                    MapTileIndex.getY(pMapTileIndex) + "/" + MapTileIndex.getX(pMapTileIndex)
        }
    }

    private val openMapPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { handlePickedFile(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("osmdroid", MODE_PRIVATE)
        Configuration.getInstance().load(this, prefs)
        Configuration.getInstance().userAgentValue = packageName

        val root = FrameLayout(this)

        map = MapView(this).apply {
            setTileSource(satelliteSource)
            setMultiTouchControls(true)
            controller.setZoom(14.0)
            controller.setCenter(GeoPoint(44.78, 37.70))
        }
        root.addView(map, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        setupLocationOverlay()
        setupLongPressMapEvents()
        loadSavedMarkers()

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 48, 24, 16)
            setBackgroundColor(Color.parseColor("#B3121212"))
        }

        val layerButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        layerButtons.addView(createChipButton("Спутник") { map.setTileSource(satelliteSource) })
        layerButtons.addView(createChipButton("Топо") { map.setTileSource(TileSourceFactory.OpenTopo) })
        layerButtons.addView(createChipButton("Схема") { map.setTileSource(TileSourceFactory.MAPNIK) })
        layerButtons.addView(createChipButton("+ Карта/Фото") {
            openMapPicker.launch(arrayOf("*/*"))
        })

        statusText = TextView(this).apply {
            text = "Долгое нажатие на карту — поставить метку"
            setTextColor(Color.LTGRAY)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, 10, 0, 0)
        }

        topBar.addView(layerButtons)
        topBar.addView(statusText)
        root.addView(topBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))

        val bottomContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 16, 24, 36)
            setBackgroundColor(Color.parseColor("#CC121212"))
        }

        overlayControlPanel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, 0, 0, 12)
        }
        val alphaLabel = TextView(this).apply {
            text = "Слой: "
            setTextColor(Color.WHITE)
        }
        val seekBar = SeekBar(this).apply {
            max = 100
            progress = 75
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    applyOverlayAlpha(progress / 100f)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        val closeLayerBtn = createChipButton("Убрать") { clearCustomOverlays() }
        overlayControlPanel.addView(alphaLabel)
        overlayControlPanel.addView(seekBar)
        overlayControlPanel.addView(closeLayerBtn)

        imageCalibrationPanel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, 0, 0, 12)
        }
        imageCalibrationPanel.addView(createMiniBtn("⬅") { shiftImage(0.0, -0.0015) })
        imageCalibrationPanel.addView(createMiniBtn("➡") { shiftImage(0.0, 0.0015) })
        imageCalibrationPanel.addView(createMiniBtn("⬆") { shiftImage(0.0015, 0.0) })
        imageCalibrationPanel.addView(createMiniBtn("⬇") { shiftImage(-0.0015, 0.0) })
        imageCalibrationPanel.addView(createMiniBtn("➕") { scaleImage(1.08) })
        imageCalibrationPanel.addView(createMiniBtn("➖") { scaleImage(0.92) })

        val mainActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val routeBtn = Button(this).apply {
            text = "🧭 Маршрут на день"
            setBackgroundColor(Color.parseColor("#2E7D32"))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 12
            }
            setOnClickListener { generateDailyRoute() }
        }

        val gpsBtn = Button(this).apply {
            text = "📍 Я"
            setBackgroundColor(Color.parseColor("#1565C0"))
            setTextColor(Color.WHITE)
            setOnClickListener {
                val loc = locationOverlay.myLocation
                if (loc != null) {
                    map.controller.animateTo(loc)
                    map.controller.setZoom(16.0)
                } else {
                    Toast.makeText(this@MainActivity, "Поиск спутников GPS...", Toast.LENGTH_SHORT).show()
                }
            }
        }

        mainActions.addView(routeBtn)
        mainActions.addView(gpsBtn)

        bottomContainer.addView(overlayControlPanel)
        bottomContainer.addView(imageCalibrationPanel)
        bottomContainer.addView(mainActions)

        root.addView(bottomContainer, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ))

        setContentView(root)
        requestLocationPermission()
    }

    private fun setupLocationOverlay() {
        locationOverlay = MyLocationNewOverlay(GpsMyLocationProvider(this), map)
        locationOverlay.enableMyLocation()
        map.overlays.add(locationOverlay)
    }

    private fun setupLongPressMapEvents() {
        val receiver = object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean = false
            override fun longPressHelper(p: GeoPoint?): Boolean {
                p?.let { showAddMarkerDialog(it) }
                return true
            }
        }
        map.overlays.add(MapEventsOverlay(receiver))
    }

    private fun showAddMarkerDialog(point: GeoPoint) {
        val input = EditText(this).apply {
            hint = "Например: Монета / Сигнал / Фундамент"
        }
        val coordsText = "Координаты: " + point.latitude + ", " + point.longitude
      AlertDialog.Builder(this)
        .setTitle("Сохранить точку")
        .setMessage(coordsText)
        .setView(input)
        .setPositiveButton("Сохранить") { _, _ ->
          val title = input.text.toString().ifBlank { "Точка поиска" }
          addAndPersistMarker(point, title)
        }
        .setNegativeButton("Отмена", null)
        .show()
    }
    
---

### Часть 2 (скопируйте и вставьте сразу под Частью 1)
```kotlin
    private fun addAndPersistMarker(point: GeoPoint, title: String) {
        val marker = Marker(map).apply {
            position = point
            this.title = title
            snippet = "${point.latitude}, ${point.longitude}"
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
        }
        map.overlays.add(marker)
        savedMarkers.add(marker)
        map.invalidate()
        saveMarkersToPrefs()
    }

    private fun saveMarkersToPrefs() {
        val arr = JSONArray()
        for (m in savedMarkers) {
            val obj = JSONObject().apply {
                put("lat", m.position.latitude)
                put("lon", m.position.longitude)
                put("title", m.title)
            }
            arr.put(obj)
        }
        getSharedPreferences("neurokop_data", MODE_PRIVATE)
            .edit().putString("markers", arr.toString()).apply()
    }

    private fun loadSavedMarkers() {
        val raw = getSharedPreferences("neurokop_data", MODE_PRIVATE).getString("markers", "") ?: ""
        if (raw.isBlank()) return
        val arr = JSONArray(raw)
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val pt = GeoPoint(obj.getDouble("lat"), obj.getDouble("lon"))
            val marker = Marker(map).apply {
                position = pt
                title = obj.getString("title")
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            }
            map.overlays.add(marker)
            savedMarkers.add(marker)
        }
    }

    private fun handlePickedFile(uri: Uri) {
        val name = getFileName(uri).lowercase()
        clearCustomOverlays()

        if (name.endsWith(".sqlitedb") || name.endsWith(".mbtiles")) {
            statusText.text = "Загрузка базы карты..."
            thread {
                try {
                    val dir = File(getExternalFilesDir(null), "maps").apply { mkdirs() }
                    val destFile = File(dir, name)
                    contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(destFile).use { output -> input.copyTo(output) }
                    }
                    val provider = OfflineTileProvider(SimpleRegisterReceiver(this), arrayOf(destFile))
                    val tilesOverlay = TilesOverlay(provider, this).apply {
                        loadingBackgroundColor = Color.TRANSPARENT
                        loadingLineColor = Color.TRANSPARENT
                    }
                    runOnUiThread {
                        offlineTilesOverlay = tilesOverlay
                        map.overlays.add(0, tilesOverlay)
                        applyOverlayAlpha(0.75f)
                        overlayControlPanel.visibility = View.VISIBLE
                        statusText.text = "Подключен слой: $name"
                        map.invalidate()
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        statusText.text = "Ошибка чтения файла карты"
                        Toast.makeText(this, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        } else {
            try {
                val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                if (bmp != null) {
                    val center = map.mapCenter as GeoPoint
                    val dLat = 0.015
                    val dLon = 0.022
                    val bounds = BoundingBox(
                        center.latitude + dLat, center.longitude + dLon,
                        center.latitude - dLat, center.longitude - dLon
                    )
                    imageBounds = bounds
                    val gOverlay = GroundOverlay().apply {
                        image = bmp
                        setPositionFromBounds(bounds)
                        transparency = 0.25f
                    }
                    imageGroundOverlay = gOverlay
                    map.overlays.add(0, gOverlay)
                    overlayControlPanel.visibility = View.VISIBLE
                    imageCalibrationPanel.visibility = View.VISIBLE
                    statusText.text = "Фото наложено. Подгоните стрелками"
                    map.invalidate()
                }
            } catch (e: Exception) {
                Toast.makeText(this, "Не удалось открыть изображение", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun applyOverlayAlpha(alpha: Float) {
        offlineTilesOverlay?.let {
            val cm = ColorMatrix()
            cm.setScale(1f, 1f, 1f, alpha)
            it.setColorFilter(ColorMatrixColorFilter(cm))
        }
        imageGroundOverlay?.let {
            it.transparency = 1.0f - alpha
        }
        map.invalidate()
    }

    private fun shiftImage(dLat: Double, dLon: Double) {
        val b = imageBounds ?: return
        val newBounds = BoundingBox(
            b.latNorth + dLat, b.lonEast + dLon,
            b.latSouth + dLat, b.lonWest + dLon
        )
        imageBounds = newBounds
        imageGroundOverlay?.setPositionFromBounds(newBounds)
        map.invalidate()
    }

    private fun scaleImage(factor: Double) {
        val b = imageBounds ?: return
        val cLat = (b.latNorth + b.latSouth) / 2.0
        val cLon = (b.lonEast + b.lonWest) / 2.0
        val halfLat = ((b.latNorth - b.latSouth) / 2.0) * factor
        val halfLon = ((b.lonEast - b.lonWest) / 2.0) * factor
        val newBounds = BoundingBox(cLat + halfLat, cLon + halfLon, cLat - halfLat, cLon - halfLon)
        imageBounds = newBounds
        imageGroundOverlay?.setPositionFromBounds(newBounds)
        map.invalidate()
    }

    private fun clearCustomOverlays() {
        offlineTilesOverlay?.let { map.overlays.remove(it) }
        offlineTilesOverlay = null
        imageGroundOverlay?.let { map.overlays.remove(it) }
        imageGroundOverlay = null
        overlayControlPanel.visibility = View.GONE
        imageCalibrationPanel.visibility = View.GONE
        statusText.text = "Долгое нажатие на карту — поставить метку"
        map.invalidate()
    }

    private fun generateDailyRoute() {
        val center = map.mapCenter as GeoPoint

        routePolyline?.let { map.overlays.remove(it) }
        routeMarkers.forEach { map.overlays.remove(it) }
        routeMarkers.clear()

        val hints = listOf(
            "Склон и бровка оврага",
            "Устье / изгиб ручья",
            "Пересечение старых троп",
            "Ровная поляна у воды",
            "Выход к точке старта"
        )
        val radiusDeg = 0.008
        val waypoints = mutableListOf<Pair<GeoPoint, String>>()

        for (i in 0 until 5) {
            val angle = Math.toRadians(i * 72.0)
            val lat = center.latitude + radiusDeg * cos(angle)
            val lon = center.longitude + (radiusDeg * 1.3) * sin(angle)
            waypoints.add(GeoPoint(lat, lon) to hints[i])
        }

        var totalMeters = 0.0
        for (i in 0 until waypoints.size - 1) {
            totalMeters += waypoints[i].first.distanceToAsDouble(waypoints[i + 1].first)
        }

        val line = Polyline().apply {
            outlinePaint.color = Color.parseColor("#FF9800")
            outlinePaint.strokeWidth = 8f
            setPoints(waypoints.map { it.first })
        }
        routePolyline = line
        map.overlays.add(line)

        waypoints.forEachIndexed { index, pair ->
            val m = Marker(map).apply {
                position = pair.first
                title = "Точка №${index + 1}: ${pair.second}"
                snippet = "Проверьте отсутствие памятников археологии (ОКН)"
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            }
            map.overlays.add(m)
            routeMarkers.add(m)
        }

        val km = String.format("%.1f", totalMeters / 1000.0)
        statusText.text = "Маршрут готов: ${waypoints.size} точек (~$km км)"
        map.invalidate()
    }

    private fun getFileName(uri: Uri): String {
        var result = "map_file"
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                result = cursor.getString(idx)
            }
        }
        return result
    }

    private fun createChipButton(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 11f
            setPadding(16, 4, 16, 4)
            setOnClickListener { onClick() }
        }
    }

    private fun createMiniBtn(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(110, 100)
            setOnClickListener { onClick() }
        }
    }

    private fun requestLocationPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                100
            )
        }
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
    }

    override fun onPause() {
        super.onPause()
        map.onPause()
    }
}
