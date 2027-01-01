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

    private val satTileBase = StringBuilder()
        .append("https://")
        .append("https://arcgisonline.com")
        .append("ArcGIS/rest/services/World_Imagery/MapServer/tile/")
        .toString()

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
