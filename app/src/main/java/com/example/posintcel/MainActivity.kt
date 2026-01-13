package com.example.posintcel

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

import org.json.JSONObject
import java.io.InputStream
class MainActivity : AppCompatActivity() {

    private lateinit var wifiManager: WifiManager
    private lateinit var wifiScanReceiver: BroadcastReceiver
    private lateinit var tvWiFiValues: TextView
    private lateinit var tvWiFiUbi: TextView
    private lateinit var btnScanWiFi: Button

    private val LOCATION_PERMISSION_REQUEST_CODE = 1
    private val scanInterval: Long = 10000 // Intervalo de 10 segundos
    private val handler = Handler(Looper.getMainLooper())

    // Almacenamiento de múltiples mediciones RSSI
    private val rssiMeasurements: MutableMap<String, MutableList<Int>> = mutableMapOf()

    private lateinit var referenceModel: MutableMap<Int, MutableMap<String, Double>>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val json = loadJsonFromAssets(this, "datos_rssi.json")
        referenceModel = buildReferenceModel(json)

        // Inicializar los componentes de la UI
        btnScanWiFi = findViewById(R.id.btnScanWiFi)
        tvWiFiValues = findViewById(R.id.tvWiFiValues)
        tvWiFiUbi = findViewById(R.id.tvWiFiUbi)

        // Inicializar el WifiManager
        wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

        // Configurar el BroadcastReceiver para recibir los resultados del escaneo WiFi
        wifiScanReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (ActivityCompat.checkSelfPermission(
                        this@MainActivity, Manifest.permission.ACCESS_FINE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED) {
                    val results = wifiManager.scanResults
                    Log.d("WiFiResults", "Se recibieron los resultados del escaneo")
                    saveAndDisplayWiFiResults(results)
                    // Obtener las señales actuales y predecir la celda
                    val currentRssi = saveCurrentWiFiScanResults(results)
                    val predictedCeldaId = knnPredict(currentRssi, referenceModel, k = 3)
                    tvWiFiUbi.text = "Te encuentras en la celda: $predictedCeldaId"



                } else {
                    tvWiFiValues.text = "Permiso de ubicación no concedido."
                }
            }
        }

        // Registrar el BroadcastReceiver
        registerReceiver(wifiScanReceiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION))

        // Iniciar el escaneo WiFi cuando se presione el botón
        btnScanWiFi.setOnClickListener {
            if (checkPermissions()) {
                startWiFiScan()
            } else {
                requestPermissions()
            }
        }
    }

    // Verificar permisos
    private fun checkPermissions(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    // Solicitar permisos
    private fun requestPermissions() {
        ActivityCompat.requestPermissions(
            this,
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION),
            LOCATION_PERMISSION_REQUEST_CODE
        )
    }

    // Iniciar el escaneo de WiFi
    private fun startWiFiScan() {
        try {
            if (checkPermissions()) {
                wifiManager.startScan()
                tvWiFiValues.text = "Escaneando WiFi..."
            } else {
                tvWiFiValues.text = "Permisos no concedidos."
            }
        } catch (e: SecurityException) {
            tvWiFiValues.text = "Error de seguridad: no se puede escanear."
        }
    }

    // Guardar las mediciones y mostrarlas
    private fun saveAndDisplayWiFiResults(results: List<ScanResult>) {
        val stringBuilder = StringBuilder()
        for (result in results) {
            val bssid = result.BSSID
            val ssid = result.SSID
            val frequency = result.frequency
            val rssi = result.level

            if (rssiMeasurements.containsKey(bssid)) {
                rssiMeasurements[bssid]?.add(rssi)
            } else {
                rssiMeasurements[bssid] = mutableListOf(rssi)
            }

            stringBuilder.append("BSSID: $bssid, SSID: $ssid, Frecuencia: $frequency MHz\n")
            stringBuilder.append("Mediciones de RSSI: ${rssiMeasurements[bssid]?.joinToString(", ")}\n\n")
        }

        tvWiFiValues.text = stringBuilder.toString()

        // Iniciar el escaneo con un intervalo para evitar limitaciones
        startWiFiScanWithInterval()
    }

    private fun startWiFiScanWithInterval() {
        handler.postDelayed({
            startWiFiScan()
        }, scanInterval)
    }

    // Manejar la respuesta de los permisos solicitados
    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        // Asegúrate de que la implementación de la clase base sea llamada
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        // Manejar la respuesta de los permisos solicitados
        if (requestCode == LOCATION_PERMISSION_REQUEST_CODE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                // Si el permiso fue concedido, inicia el escaneo WiFi
                startWiFiScan()
            } else {
                // Si el permiso fue denegado, muestra un mensaje
                tvWiFiValues.text = "Permisos denegados."
            }
        }
    }

    // Desregistrar el BroadcastReceiver cuando se destruya la actividad
    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(wifiScanReceiver)
    }


    // Función para cargar el archivo JSON desde la carpeta assets
    fun loadJsonFromAssets(context: Context, fileName: String): JSONObject {
        val inputStream: InputStream = context.assets.open(fileName)
        val json = inputStream.bufferedReader().use { it.readText() }
        return JSONObject(json)
    }
    fun buildReferenceModel(json: JSONObject): MutableMap<Int, MutableMap<String, Double>> {
        val referenceModel = mutableMapOf<Int, MutableMap<String, Double>>()

        // Recorrer cada celda en el JSON
        for (key in json.keys()) {
            val celdaId = key.toInt()  // Convertir el ID de la celda a entero
            val cellData = json.getJSONArray(key)  // Obtener la lista de BSSIDs en la celda

            // Crear un mapa para almacenar los BSSID y sus promedios de RSSI en esta celda
            val bssidRssiMap = mutableMapOf<String, Double>()

            // Para cada punto de acceso (BSSID) en la celda
            for (i in 0 until cellData.length()) {
                val bssidObject = cellData.getJSONObject(i)
                val bssid = bssidObject.getString("BSSID")
                val rssiValues = bssidObject.getJSONArray("RSSI")

                // Calcular el promedio del RSSI para este BSSID en esta celda
                val averageRssi = (0 until rssiValues.length()).map { rssiValues.getDouble(it) }.average()
                bssidRssiMap[bssid] = averageRssi
            }

            // Almacenar el mapa de BSSID-RSSI promedio en el modelo de referencia
            referenceModel[celdaId] = bssidRssiMap
        }

        return referenceModel
    }
    private fun saveCurrentWiFiScanResults(results: List<ScanResult>): Map<String, Double> {
        val currentRssiMap = mutableMapOf<String, Double>()

        for (result in results) {
            val bssid = result.BSSID
            val rssi = result.level.toDouble()  // Convertir el nivel de señal a Double

            // Almacenar la señal actual para este BSSID
            currentRssiMap[bssid] = rssi
        }

        return currentRssiMap
    }
    fun knnPredict(currentRssi: Map<String, Double>, referenceModel: MutableMap<Int, MutableMap<String, Double>>, k: Int): Int {
        val distances = mutableListOf<Pair<Int, Double>>()

        // Calcular la distancia Euclidiana entre las señales actuales y el modelo de referencia
        for ((celdaId, storedRssiMap) in referenceModel) {
            var distance = 0.0

            // Comparar las señales de cada BSSID que se encuentran en ambas listas
            for ((bssid, storedRssi) in storedRssiMap) {
                val currentRssiValue = currentRssi[bssid] ?: continue
                distance += Math.pow(currentRssiValue - storedRssi, 2.0)
            }

            distances.add(Pair(celdaId, Math.sqrt(distance)))  // Almacenar la distancia calculada
        }

        // Ordenar las celdas por las más cercanas
        distances.sortBy { it.second }

        // Tomar las K celdas más cercanas y determinar la celda más frecuente
        return distances.take(k).groupingBy { it.first }.eachCount().maxByOrNull { it.value }?.key ?: -1
    }
}



