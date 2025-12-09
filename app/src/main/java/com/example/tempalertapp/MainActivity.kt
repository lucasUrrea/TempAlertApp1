package com.example.tempalertapp

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.android.volley.Request
import com.android.volley.toolbox.StringRequest
import com.android.volley.toolbox.Volley
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.*

// --- MODELO DE DATOS Y ESTADO ---
data class SensorData(val temp: String = "--", val humidity: String = "--", val light: String = "--")

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

// --- VIEWMODEL: Contiene toda la lógica de la aplicación ---
class BluetoothViewModel : ViewModel() {

    // --- Configuración ---
    private val deviceAddress = "00:23:09:01:5E:72"
    private val myUUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private val writeApiKey = "04CBV2OBTS92WYFT"

    // --- Estado de la UI (observado por Compose) ---
    private val _sensorData = MutableStateFlow(SensorData())
    val sensorData: StateFlow<SensorData> = _sensorData.asStateFlow()

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    // --- Lógica de Bluetooth ---
    private var btSocket: BluetoothSocket? = null

    fun connect(adapter: BluetoothAdapter?) {
        if (adapter == null || !adapter.isEnabled) {
            _errorMessage.value = "Bluetooth no está activado."
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                _connectionState.value = ConnectionState.CONNECTING
                val device = adapter.getRemoteDevice(deviceAddress)
                // ** LA LÍNEA CLAVE CAMBIADA **
                // Usar createInsecureRfcommSocketToServiceRecord para mayor compatibilidad
                btSocket = device.createInsecureRfcommSocketToServiceRecord(myUUID)
                btSocket?.connect()

                withContext(Dispatchers.Main) {
                    _connectionState.value = ConnectionState.CONNECTED
                }

                listenForData()

            } catch (e: Exception) {
                Log.e("BluetoothVM", "Error en la conexión", e)
                val message = if (e is SecurityException) "Error de permisos de Bluetooth." else "No se pudo conectar. Verifique la MAC y que el dispositivo esté encendido."
                _connectionState.value = ConnectionState.ERROR
                _errorMessage.value = message
            }
        }
    }

    private fun listenForData() {
        val reader = btSocket?.inputStream?.bufferedReader()
        if (reader == null) {
            _connectionState.value = ConnectionState.ERROR
            _errorMessage.value = "No se pudo obtener el stream de datos."
            return
        }

        while (_connectionState.value == ConnectionState.CONNECTED) {
            try {
                val line = reader.readLine()
                if (line == null) {
                    Log.d("BluetoothVM", "Stream cerrado, desconectando.")
                    break
                }

                val parts = line.trim().split(",")
                if (parts.size >= 3) {
                    _sensorData.value = SensorData(temp = parts[0], humidity = parts[1], light = parts[2])
                } else {
                    Log.w("BluetoothVM", "Línea recibida con formato incorrecto: $line")
                }

            } catch (e: IOException) {
                Log.e("BluetoothVM", "Error leyendo datos, desconectando.", e)
                break
            }
        }
        disconnect()
    }

    fun disconnect() {
        try {
            btSocket?.close()
        } catch (e: IOException) {
            Log.e("BluetoothVM", "Error al cerrar socket", e)
        }
        btSocket = null
        _connectionState.value = ConnectionState.DISCONNECTED
        _sensorData.value = SensorData() // Resetea los datos al desconectar
    }

    fun sendToCloud(context: Context, data: SensorData) {
        val url = "https://api.thingspeak.com/update?api_key=$writeApiKey&field1=${data.temp}&field2=${data.humidity}&field3=${data.light}"
        val queue = Volley.newRequestQueue(context)
        val stringRequest = StringRequest(Request.Method.GET, url,
            { response -> Log.d("Cloud", "Dato subido: $response") },
            { error -> Log.e("Cloud", "Error subiendo: ${error.message}") }
        )
        queue.add(stringRequest)
    }
}

// --- ACTIVITY: Punto de entrada de la app ---
class MainActivity : ComponentActivity() {

    private val bluetoothViewModel: BluetoothViewModel by viewModels()
    private val bluetoothManager by lazy { getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager }
    private val bluetoothAdapter by lazy { bluetoothManager.adapter }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        if (permissions.values.all { it }) {
            bluetoothViewModel.connect(bluetoothAdapter)
        } else {
            // Aquí podrías mostrar un mensaje al usuario explicando por qué necesitas los permisos
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                MainScreen(
                    viewModel = bluetoothViewModel,
                    onConnectClick = { requestPermissionsAndConnect() },
                    onDisconnectClick = { bluetoothViewModel.disconnect() }
                )
            }
        }
    }

    private fun requestPermissionsAndConnect() {
        val requiredPermissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION) // Necesario para escanear en versiones antiguas
        }

        val missingPermissions = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missingPermissions.isEmpty()) {
            bluetoothViewModel.connect(bluetoothAdapter)
        } else {
            requestPermissionLauncher.launch(missingPermissions.toTypedArray())
        }
    }
}

// --- UI: Componentes de Compose ---
@Composable
fun MainScreen(viewModel: BluetoothViewModel, onConnectClick: () -> Unit, onDisconnectClick: () -> Unit) {
    val connectionState by viewModel.connectionState.collectAsState()
    val sensorData by viewModel.sensorData.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()
    val context = LocalContext.current

    var lastCloudUpdateTimestamp by remember { mutableStateOf(0L) }
    val CLOUD_UPDATE_INTERVAL_MS = 20000L // 20 segundos

    // Efecto para subir a la nube cuando los datos cambian
    LaunchedEffect(sensorData) {
        // Solo subir si hay datos reales y ha pasado el intervalo de tiempo
        if (sensorData.temp != "--") {
            val currentTime = System.currentTimeMillis()
            if (currentTime - lastCloudUpdateTimestamp > CLOUD_UPDATE_INTERVAL_MS) {
                viewModel.sendToCloud(context, sensorData)
                lastCloudUpdateTimestamp = currentTime
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {

        StatusSection(connectionState)
        Spacer(Modifier.height(30.dp))
        ConnectionButton(connectionState, onConnectClick, onDisconnectClick)
        Spacer(Modifier.height(40.dp))

        SensorDisplay(sensorData)

        errorMessage?.let {
            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 16.dp))
        }
    }
}

@Composable
fun StatusSection(connectionState: ConnectionState) {
    val (text, color) = when (connectionState) {
        ConnectionState.DISCONNECTED -> "Estado: Desconectado" to MaterialTheme.colorScheme.onSurface
        ConnectionState.CONNECTING -> "Estado: Conectando..." to Color.Blue
        ConnectionState.CONNECTED -> "Estado: CONECTADO" to Color(0xFF4CAF50)
        ConnectionState.ERROR -> "Estado: Error" to MaterialTheme.colorScheme.error
    }
    Text(text = text, fontSize = 20.sp, color = color, fontWeight = FontWeight.Bold)
}

@Composable
fun ConnectionButton(connectionState: ConnectionState, onConnect: () -> Unit, onDisconnect: () -> Unit) {
    Button(
        onClick = if (connectionState == ConnectionState.CONNECTED) onDisconnect else onConnect,
        enabled = connectionState != ConnectionState.CONNECTING // Deshabilitar mientras se conecta
    ) {
        val buttonText = if (connectionState == ConnectionState.CONNECTED) "Desconectar" else "Conectar"
        Text(buttonText)
    }
}

@Composable
fun SensorDisplay(data: SensorData) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        SensorValue(label = "TEMPERATURA", value = "${data.temp} °C", color = Color(0xFFD32F2F))
        Spacer(Modifier.height(24.dp))
        SensorValue(label = "HUMEDAD", value = "${data.humidity} %", color = Color(0xFF03A9F4))
        Spacer(Modifier.height(24.dp))
        SensorValue(label = "NIVEL DE LUZ", value = data.light, color = Color(0xFFFFC107))
    }
}

@Composable
fun SensorValue(label: String, value: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = label, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Text(text = value, fontSize = 48.sp, color = color, fontWeight = FontWeight.Light)
    }
}

@Preview(showBackground = true)
@Composable
fun DefaultPreview() {
    MaterialTheme {
        val mockViewModel = BluetoothViewModel()
        MainScreen(viewModel = mockViewModel, onConnectClick = {}, onDisconnectClick = {})
    }
}