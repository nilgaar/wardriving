package com.example.wardrive

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.core.content.FileProvider
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.wardrive.ui.theme.WardriveTheme
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import java.io.File
import java.io.FileWriter

private fun ScanResult.is24GHz(): Boolean = frequency in 2401..2495

private val CSV_HEADER = "bssid,frequency_mhz,rssi_dbm,latitude,longitude,accuracy_m\n"

fun appendToCsv(
    context: Context,
    networks: List<ScanResult>,
    lat: Double,
    lon: Double,
    accuracy: Float
): List<String> {
    val dir = context.getExternalFilesDir(null) ?: context.filesDir
    val file = File(dir, "wardrive.csv")
    val isNew = !file.exists()
    val newLines = mutableListOf<String>()
    FileWriter(file, true).use { writer ->
        if (isNew) writer.write(CSV_HEADER)
        for (n in networks) {
            val bssid = n.BSSID ?: ""
            val line = "$bssid,${n.frequency},${n.level},$lat,$lon,${"%.1f".format(accuracy)}"
            writer.write("$line\n")
            newLines += line
        }
    }
    return newLines
}

fun shareCsv(context: Context) {
    val dir = context.getExternalFilesDir(null) ?: context.filesDir
    val file = File(dir, "wardrive.csv")
    if (!file.exists()) return
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/csv"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Export wardrive.csv"))
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            WardriveTheme {
                MainScreen()
            }
        }
    }
}

@SuppressLint("MissingPermission")
@Composable
fun MainScreen() {
    val context = LocalContext.current
    val latitude = remember { mutableStateOf<Double?>(null) }
    val longitude = remember { mutableStateOf<Double?>(null) }
    val accuracy = remember { mutableStateOf<Float?>(null) }
    var permissionGranted by remember { mutableStateOf(false) }
    var networks by remember { mutableStateOf<List<ScanResult>>(emptyList()) }
    var rowsWritten by remember { mutableIntStateOf(0) }
    var lastWriteLogged by remember { mutableStateOf(false) }
    var tailLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var selectedTab by remember { mutableIntStateOf(0) }

    val requiredPermissions = arrayOf(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.NEARBY_WIFI_DEVICES
    )

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        permissionGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
    }

    if (permissionGranted) {
        DisposableEffect(Unit) {
            context.startForegroundService(Intent(context, WardriveForegroundService::class.java))
            onDispose { context.stopService(Intent(context, WardriveForegroundService::class.java)) }
        }

        val fusedLocationClient =
            remember { LocationServices.getFusedLocationProviderClient(context) }
        val locationRequest = remember {
            LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 2000L)
                .setMinUpdateIntervalMillis(1000L)
                .build()
        }
        val locationCallback = remember {
            object : LocationCallback() {
                override fun onLocationResult(result: LocationResult) {
                    val loc = result.lastLocation ?: return
                    latitude.value = loc.latitude
                    longitude.value = loc.longitude
                    accuracy.value = loc.accuracy
                }
            }
        }
        DisposableEffect(Unit) {
            fusedLocationClient.requestLocationUpdates(
                locationRequest,
                locationCallback,
                Looper.getMainLooper()
            )
            onDispose { fusedLocationClient.removeLocationUpdates(locationCallback) }
        }

        val wifiManager = remember {
            context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        }
        DisposableEffect(Unit) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    val results = wifiManager.scanResults.filter { it.is24GHz() }
                    networks = results.sortedByDescending { it.level }

                    val lat = latitude.value
                    val lon = longitude.value
                    val acc = accuracy.value
                    if (lat != null && lon != null && acc != null && acc < 30f && results.isNotEmpty()) {
                        val written = appendToCsv(context, results, lat, lon, acc)
                        rowsWritten += written.size
                        lastWriteLogged = true
                        tailLines = (tailLines + written).takeLast(200)
                    } else {
                        lastWriteLogged = false
                    }
                }
            }
            context.registerReceiver(
                receiver,
                IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
            )
            wifiManager.startScan()
            onDispose { context.unregisterReceiver(receiver) }
        }
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.LocationOn, contentDescription = null) },
                    label = { Text("Scan") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.List, contentDescription = null) },
                    label = { Text("Log") }
                )
            }
        }
    ) { innerPadding ->
        if (!permissionGranted) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(text = "Location permission required")
                Spacer(modifier = Modifier.height(16.dp))
                Button(onClick = { permissionLauncher.launch(requiredPermissions) }) {
                    Text("Grant Permission")
                }
            }
        } else when (selectedTab) {
            0 -> ScanTab(
                modifier = Modifier.padding(innerPadding),
                latitude = latitude.value,
                longitude = longitude.value,
                accuracy = accuracy.value,
                networks = networks,
                rowsWritten = rowsWritten,
                lastWriteLogged = lastWriteLogged
            )

            1 -> LogTab(
                modifier = Modifier.padding(innerPadding),
                lines = tailLines,
                onExport = { shareCsv(context) },
                onClear = {
                    val dir = context.getExternalFilesDir(null) ?: context.filesDir
                    File(dir, "wardrive.csv").delete()
                    tailLines = emptyList()
                    rowsWritten = 0
                }
            )
        }
    }
}

@Composable
fun ScanTab(
    modifier: Modifier = Modifier,
    latitude: Double?,
    longitude: Double?,
    accuracy: Float?,
    networks: List<ScanResult>,
    rowsWritten: Int,
    lastWriteLogged: Boolean
) {
    Column(modifier = modifier.fillMaxSize()) {
        // GPS header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Text(text = "GPS Location", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(4.dp))
            if (latitude == null || accuracy == null) {
                Text(text = "Acquiring location…", style = MaterialTheme.typography.bodyMedium)
            } else {
                Text(
                    text = "Lat: %.6f   Lon: %.6f".format(latitude, longitude),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodyMedium
                )
                val accColor = if (accuracy < 30f) Color(0xFF2E7D32) else Color(0xFFE65100)
                Text(
                    text = "Accuracy: ±%.1f m".format(accuracy),
                    style = MaterialTheme.typography.bodySmall,
                    color = accColor
                )
            }
        }

        HorizontalDivider()

        // CSV status row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "CSV: wardrive.csv",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.outline
            )
            val statusText = if (lastWriteLogged) "● $rowsWritten rows" else "○ waiting fix"
            val statusColor = if (lastWriteLogged) Color(0xFF2E7D32) else Color(0xFFE65100)
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = statusColor
            )
        }

        HorizontalDivider()

        // Networks list header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "2.4 GHz Networks",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "${networks.size} found",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline
            )
        }

        if (networks.isEmpty()) {
            Text(
                text = "Scanning…",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                items(networks) { network ->
                    NetworkRow(network)
                    HorizontalDivider(modifier = Modifier.padding(start = 16.dp))
                }
            }
        }
    }
}

@Composable
fun LogTab(modifier: Modifier = Modifier, lines: List<String>, onExport: () -> Unit, onClear: () -> Unit) {
    val listState = rememberLazyListState()
    var showClearDialog by remember { mutableStateOf(false) }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Clear CSV?") },
            text = { Text("This will permanently delete wardrive.csv and all recorded data. This cannot be undone.") },
            confirmButton = {
                TextButton(
                    onClick = { showClearDialog = false; onClear() },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) { Text("Cancel") }
            }
        )
    }

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.size - 1)
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "CSV Log",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "${lines.size} rows",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline
            )
            Spacer(modifier = Modifier.padding(horizontal = 8.dp))
            OutlinedButton(
                onClick = { showClearDialog = true },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) {
                Icon(Icons.Default.Delete, contentDescription = null)
                Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                Text("Clear", style = MaterialTheme.typography.labelMedium)
            }
            Spacer(modifier = Modifier.padding(horizontal = 4.dp))
            Button(onClick = onExport, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                Icon(Icons.Default.Share, contentDescription = null)
                Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                Text("Export", style = MaterialTheme.typography.labelMedium)
            }
        }

        HorizontalDivider()

        if (lines.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "No data written yet.\nWaiting for GPS fix < 30 m…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
            ) {
                items(lines) { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(vertical = 2.dp)
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

@Composable
fun NetworkRow(network: ScanResult) {
    val rssi = network.level
    val signalBars = when {
        rssi >= -55 -> "████"
        rssi >= -65 -> "███░"
        rssi >= -75 -> "██░░"
        rssi >= -85 -> "█░░░"
        else -> "░░░░"
    }
    val signalColor = when {
        rssi >= -55 -> Color(0xFF2E7D32)
        rssi >= -65 -> Color(0xFF558B2F)
        rssi >= -75 -> Color(0xFFF9A825)
        rssi >= -85 -> Color(0xFFE65100)
        else -> Color(0xFFB71C1C)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = network.BSSID ?: "",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace
            )
            Text(
                text = "${network.frequency} MHz",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
                fontFamily = FontFamily.Monospace
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = signalBars,
                fontFamily = FontFamily.Monospace,
                color = signalColor,
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = "$rssi dBm",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.outline
            )
        }
    }
}
