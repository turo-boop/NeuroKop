package com.neurokop.app

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.*
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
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
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.tileprovider.util.SimpleRegisterReceiver
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.*
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.File
import java.io.FileOutputStream
import java.net.URL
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

    private val satUrl = listOf(
        "https://",
        "https://arcgisonline.com",
        "ArcGIS/rest/services/World_Imagery/MapServer/tile/"
    ).joinToString("")

    private val satelliteSource = object : OnlineTileSourceBase(
        "EsriSatellite", 0, 19, 256, ".jpg",
        arrayOf(satUrl)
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
        AlertDialog.Builder(this)
            .setTitle("Сохранить точку")
            .setMessage("Координаты: ${"%.5f".format(point.latitude)}, ${"%.5f".format(point.longitude)}")
            .setView(input)
            .setPositiveButton("Сохранить") { _, _ ->
                val title = input.text.toString().ifBlank { "Точка поиска" }
                addAndPersistMarker(point, title)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun addAndPersistMarker(point: GeoPoint, title: String) {
        val marker = Marker(map).apply {
