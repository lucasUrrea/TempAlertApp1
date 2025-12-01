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
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import com.android.volley.Request
import com.android.volley.toolbox.StringRequest
import com.android.volley.toolbox.Volley
import java.io.IOException
import java.io.InputStream
import java.util.*

class MainActivity : AppCompatActivity() {

    // --- CONFIGURACIÓN ---
    private val deviceAddress = "98:D3:31:F5:28:44" // ¡REEMPLAZA ESTO!
    private val myUUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private val writeApiKey = "04CBV2OBTS92WYFT"

    // --- Variables de interfaz ---
    private lateinit var txtStatus: TextView
    private lateinit var txtTemp: TextView
    private lateinit var txtLuz: TextView
    private lateinit var btnConnect: Button

    // --- Variables Bluetooth ---
    private var btSocket: BluetoothSocket? = null
    private var isConnected = false
    private val bluetoothAdapter: BluetoothAdapter? by lazy {
        val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothManager.adapter
    }
    
    // --- Constantes ---
    companion object {
        private const val PERMISSION_REQUEST_CODE = 101
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        txtStatus = findViewById(R.id.txtStatus)
        txtTemp = findViewById(R.id.txtTemp)
        txtLuz = findViewById(R.id.txtLuz)
        btnConnect = findViewById(R.id.btnConnect)

        btnConnect.setOnClickListener {
            if (isConnected) {
                disconnectBluetooth()
            } else {
                checkPermissionsAndConnect()
            }
        }
    }

    private fun checkPermissionsAndConnect() {
        if (bluetoothAdapter == null) {
            Toast.makeText(this, "Bluetooth no disponible en este dispositivo", Toast.LENGTH_SHORT).show()
            return
        }

        val requiredPermissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        val missingPermissions = requiredPermissions.filter {
            ActivityCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missingPermissions.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missingPermissions.toTypedArray(), PERMISSION_REQUEST_CODE)
        } else {
            startBluetoothConnection()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST_CODE) {
            if (grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                startBluetoothConnection()
            } else {
                Toast.makeText(this, "Se requieren permisos de Bluetooth para conectar", Toast.LENGTH_LONG).show()
            }
        }
    }
    
    private fun startBluetoothConnection() {
        // This check is required by the linter, even though we check before calling this function.
        val hasPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
            ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        } else {
            ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }

        if (!hasPermission) {
             Toast.makeText(this, "Permisos insuficientes", Toast.LENGTH_SHORT).show()
            return
        }

        if (!bluetoothAdapter!!.isEnabled) {
            Toast.makeText(this, "Por favor, activa el Bluetooth", Toast.LENGTH_SHORT).show()
            // Here you could also request to enable Bluetooth using an Intent
            return
        }

        txtStatus.text = "Estado: Conectando..."

        Thread {
            try {
                val device = bluetoothAdapter!!.getRemoteDevice(deviceAddress)
                btSocket = device.createRfcommSocketToServiceRecord(myUUID)
                btSocket?.connect() // This call requires BLUETOOTH_CONNECT permission
                isConnected = true

                runOnUiThread {
                    txtStatus.text = "Estado: CONECTADO"
                    btnConnect.text = "Desconectar"
                    Toast.makeText(this, "Conexión exitosa", Toast.LENGTH_SHORT).show()
                }
                
                leerDatos()

            } catch (e: IOException) {
                isConnected = false
                e.printStackTrace()
                runOnUiThread {
                    txtStatus.text = "Estado: Error de conexión"
                    Toast.makeText(this, "No se pudo conectar. Revisa la MAC y enciende el HC-05", Toast.LENGTH_LONG).show()
                }
            } catch (e: SecurityException) {
                isConnected = false
                e.printStackTrace()
                runOnUiThread {
                    txtStatus.text = "Estado: Error de permisos"
                    Toast.makeText(this, "Error de permisos de Bluetooth. Revisa la configuración.", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun leerDatos() {
        val inputStream: InputStream? = btSocket?.inputStream
        val buffer = ByteArray(1024)
        var bytes: Int

        // Loop while connected
        while (isConnected) {
            try {
                if (inputStream!!.available() > 0) {
                    bytes = inputStream.read(buffer)
                    val mensaje = String(buffer, 0, bytes)
                    val mensajeLimpio = mensaje.trim()

                    if (mensajeLimpio.contains(",")) {
                        val partes = mensajeLimpio.split(",")
                        if (partes.size >= 2) {
                            val temp = partes[0]
                            val luz = partes[1]

                            runOnUiThread {
                                txtTemp.text = "$temp °C"
                                txtLuz.text = luz
                                enviarAThingSpeak(temp, luz)
                            }
                        }
                    }
                } else {
                    // Small delay to prevent busy-waiting
                    Thread.sleep(100) 
                }
            } catch (e: IOException) {
                e.printStackTrace()
                disconnectBluetooth()
                break
            }
        }
    }
    
    private fun disconnectBluetooth() {
        try {
            btSocket?.close()
            isConnected = false
            runOnUiThread {
                txtStatus.text = "Estado: Desconectado"
                btnConnect.text = "Conectar al HC-05"
                txtTemp.text = "-- °C"
                txtLuz.text = "--"
                Toast.makeText(this, "Desconectado", Toast.LENGTH_SHORT).show()
            }
        } catch (e: IOException) {
            e.printStackTrace()
        }
    }

    private fun enviarAThingSpeak(temp: String, luz: String) {
        val url = "https://api.thingspeak.com/update?api_key=$writeApiKey&field1=$temp&field2=$luz"
        val queue = Volley.newRequestQueue(this)
        val stringRequest = StringRequest(Request.Method.GET, url,
            { response ->
                Log.d("Cloud", "Datos subidos: $response")
            },
            { error ->
                Log.e("Cloud", "Error subiendo: ${error.message}")
            }
        )
        queue.add(stringRequest)
    }
}
