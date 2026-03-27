package com.malltest.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.malltest.app.ui.theme.MallTestTheme
import kotlinx.coroutines.*
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

// ─── Data Class ───────────────────────────────────────────────────────────────

// ─── Helper: قراءة الـ JSON من assets ────────────────────────────────────────
fun loadPlacesFromAssets(context: Context): List<Place> {
    return try {
        val jsonString = context.assets.open("places.json")
            .bufferedReader()
            .use { it.readText() }
        val type = object : TypeToken<List<Place>>() {}.type
        Gson().fromJson(jsonString, type)
    } catch (e: Exception) {
        android.util.Log.e("Places", "❌ Failed to load places.json: ${e.message}")
        emptyList()
    }
}

// ─── MainActivity ─────────────────────────────────────────────────────────────
class MainActivity : ComponentActivity() {

    private lateinit var cameraExecutor: ExecutorService
    private var shopDetector: ShopDetector? = null
    private var detectorReady = false

    private val requestPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermission.launch(Manifest.permission.CAMERA)
            return
        }

        cameraExecutor = Executors.newSingleThreadExecutor()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                shopDetector = ShopDetector(this@MainActivity)
                detectorReady = true
                android.util.Log.d("MainActivity", "✅ Detector ready!")
            } catch (e: Exception) {
                android.util.Log.e("MainActivity", "❌ Detector error: ${e.message}")
            }
        }

        setContent {
            MallTestTheme {
                CameraScreen(cameraExecutor) { detectorReady && shopDetector != null }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::cameraExecutor.isInitialized) cameraExecutor.shutdown()
        shopDetector?.close()
    }

    fun getDetector(): ShopDetector? = shopDetector
}

// ─── UI ───────────────────────────────────────────────────────────────────────
@Composable
fun CameraScreen(
    cameraExecutor: ExecutorService,
    isReady: () -> Boolean
) {
    var detectedShop by remember { mutableStateOf("Loading model...") }
    var confidence    by remember { mutableStateOf(0f) }
    var locationX     by remember { mutableStateOf<Int?>(null) }
    var locationY     by remember { mutableStateOf<Int?>(null) }
    var placeFound    by remember { mutableStateOf(false) }

    val scope       = rememberCoroutineScope()
    var isProcessing by remember { mutableStateOf(false) }
    val context     = androidx.compose.ui.platform.LocalContext.current

    // تحميل الـ places مرة واحدة
    val places = remember { loadPlacesFromAssets(context) }
    var lastConfirmedShop by remember { mutableStateOf("") }

    Box(modifier = Modifier.fillMaxSize()) {

        // ── Camera Preview ──────────────────────────────────────────────────
        AndroidView(
            factory = { ctx ->
                val previewView = PreviewView(ctx)
                val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)

                cameraProviderFuture.addListener({
                    val cameraProvider = cameraProviderFuture.get()

                    val preview = Preview.Builder().build().also {
                        it.setSurfaceProvider(previewView.surfaceProvider)
                    }

                    val imageAnalyzer = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .build()
                        .also { analysis ->
                            analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                                if (!isProcessing && isReady()) {
                                    isProcessing = true
                                    val bitmap = imageProxy.toBitmap()
                                    imageProxy.close()

                                    scope.launch(Dispatchers.IO) {
                                        // 1. Add these 'remember' states at the top of CameraScreen to track history


// ... inside the analyzer scope.launch(Dispatchers.IO) block:

                                        try {
                                            val detector = (context as MainActivity).getDetector()
                                            val result = detector?.detectShop(bitmap)

                                            if (result != null) {
                                                // Only update if confidence is high (e.g., > 70%)
                                                if (result.confidence >= 0.72f) {

                                                    // Only trigger a UI update if the shop name actually changed
                                                    if (result.shopName != lastConfirmedShop) {
                                                        val matched = places.find {
                                                            it.Brand.equals(
                                                                result.shopName,
                                                                ignoreCase = true
                                                            )
                                                        }

                                                        withContext(Dispatchers.Main) {
                                                            detectedShop = result.shopName
                                                            confidence = result.confidence
                                                            locationX = matched?.X
                                                            locationY = matched?.Y
                                                            placeFound = matched != null
                                                            lastConfirmedShop =
                                                                result.shopName // Remember this shop
                                                        }
                                                    } else {
                                                        // If it's the same shop, just update the confidence bar smoothly
                                                        withContext(Dispatchers.Main) {
                                                            confidence = result.confidence
                                                        }
                                                    }
                                                }
                                                // OPTIONAL: Reset if confidence drops extremely low (pointing at floor/wall)
                                                else if (result.confidence < 0.20f && lastConfirmedShop != "") {
                                                    withContext(Dispatchers.Main) {
                                                        detectedShop = "Scanning..."
                                                        confidence = 0f
                                                        placeFound = false
                                                        lastConfirmedShop = ""
                                                    }
                                                }
                                            }
                                        } catch (e: Exception) {
                                            // Handle error
                                        }

// 2. Reduce the delay! 2000ms is too slow for "switching" shops.
// Try 500ms or 800ms for a snappier feel.
                                        delay(1200)
                                        isProcessing = false
                                    }
                                } else {
                                    if (!isReady()) {
                                        scope.launch(Dispatchers.Main) {
                                            detectedShop = "Loading model..."
                                        }
                                    }
                                    imageProxy.close()
                                }
                            }
                        }

                    try {
                        cameraProvider.unbindAll()
                        cameraProvider.bindToLifecycle(
                            ctx as androidx.lifecycle.LifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            imageAnalyzer
                        )
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }

                }, ContextCompat.getMainExecutor(ctx))

                previewView
            },
            modifier = Modifier.fillMaxSize()
        )

        // ── Bottom Card ──────────────────────────────────────────────────────
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(16.dp)
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = Color.Black.copy(alpha = 0.7f)
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {

                    // ── اسم المكان ──────────────────────────────────────────
                    Text(
                        text = detectedShop,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )

                    // ── Confidence ──────────────────────────────────────────
                    if (confidence > 0f) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Confidence: ${"%.1f".format(confidence * 100)}%",
                            fontSize = 16.sp,
                            color = Color(0xFF00E5FF)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { confidence },
                            modifier = Modifier.fillMaxWidth(),
                            color = Color(0xFF00E5FF)
                        )
                    }

                    // ── X و Y ───────────────────────────────────────────────
                    if (placeFound && locationX != null && locationY != null) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Divider(color = Color.White.copy(alpha = 0.3f))
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = "X",
                                    fontSize = 13.sp,
                                    color = Color.Gray
                                )
                                Text(
                                    text = "${locationX}",
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF00E5FF)
                                )
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = "Y",
                                    fontSize = 13.sp,
                                    color = Color.Gray
                                )
                                Text(
                                    text = "${locationY}",
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF00E5FF)
                                )
                            }
                        }
                    } else if (confidence > 0f && !placeFound) {
                        // الموديل شاف حاجة بس مش موجودة في الـ JSON
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "📍 Location not in database",
                            fontSize = 14.sp,
                            color = Color(0xFFFF6B6B)
                        )
                    }
                }
            }
        }
    }
}