package com.malltest.app

import android.content.Context
import android.graphics.Bitmap
import android.util.JsonReader
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import org.tensorflow.lite.Interpreter
import kotlin.math.sqrt

data class DetectionResult(
    val shopName: String,
    val confidence: Float,
    val allResults: List<ShopScore>
)

data class ShopScore(
    val shopName: String,
    val similarity: Float
)

class ShopDetector(private val context: Context) {

    private val IMG_SIZE = 224
    private lateinit var tflite: Interpreter
    private val shopDatabase = mutableMapOf<String, List<FloatArray>>()

    init {
        loadModel()
        loadDatabase()
    }

    private fun loadModelFile(): MappedByteBuffer {
        val fileDescriptor = context.assets.openFd("mobilenet_embedding.tflite")
        val inputStream = FileInputStream(fileDescriptor.fileDescriptor)
        val fileChannel = inputStream.channel
        return fileChannel.map(
            FileChannel.MapMode.READ_ONLY,
            fileDescriptor.startOffset,
            fileDescriptor.declaredLength
        )
    }

    private fun loadModel() {
        val options = Interpreter.Options()
        tflite = Interpreter(loadModelFile(), options)

        val inputShape = tflite.getInputTensor(0).shape()
        val outputShape = tflite.getOutputTensor(0).shape()
        android.util.Log.d("TFLite", "Input shape: ${inputShape.toList()}")
        android.util.Log.d("TFLite", "Output shape: ${outputShape.toList()}")
    }

    private fun loadDatabase() {
        val inputStream = context.assets.open("embeddings_database.json")
        val reader = JsonReader(inputStream.bufferedReader())

        reader.beginObject()
        while (reader.hasNext()) {
            val shopName = reader.nextName()
            val shopEmbeddings = mutableListOf<FloatArray>()

            reader.beginArray()
            while (reader.hasNext()) {
                val vector = mutableListOf<Float>()
                reader.beginArray()
                while (reader.hasNext()) {
                    vector.add(reader.nextDouble().toFloat())
                }
                reader.endArray()
                shopEmbeddings.add(vector.toFloatArray())
            }
            reader.endArray()

            shopDatabase[shopName] = shopEmbeddings
        }
        reader.endObject()
        reader.close()
    }

    fun detectShop(bitmap: Bitmap): DetectionResult {
        val inputBuffer = preprocessImage(bitmap)
        val queryVector = extractEmbedding(inputBuffer)
        val scores = compareWithDatabase(queryVector)
        val best = scores.first()

        val detectedName =
            if (best.similarity > 0.5f)
                best.shopName
            else
                "No shop detected"

        return DetectionResult(
            shopName = detectedName,
            confidence = best.similarity,
            allResults = scores
        )
    }

    private fun preprocessImage(bitmap: Bitmap): ByteBuffer {
        val resized = Bitmap.createScaledBitmap(bitmap, IMG_SIZE, IMG_SIZE, true)
        val byteBuffer = ByteBuffer.allocateDirect(1 * IMG_SIZE * IMG_SIZE * 3 * 4)
        byteBuffer.order(ByteOrder.nativeOrder())
        byteBuffer.rewind()
        val pixels = IntArray(IMG_SIZE * IMG_SIZE)
        resized.getPixels(pixels, 0, IMG_SIZE, 0, 0, IMG_SIZE, IMG_SIZE)
        for (pixel in pixels) {
            byteBuffer.putFloat((((pixel shr 16) and 0xFF).toFloat() / 127.5f) - 1.0f)
            byteBuffer.putFloat((((pixel shr 8)  and 0xFF).toFloat() / 127.5f) - 1.0f)
            byteBuffer.putFloat(((pixel           and 0xFF).toFloat() / 127.5f) - 1.0f)
        }
        byteBuffer.rewind()
        return byteBuffer
    }

    private fun extractEmbedding(inputBuffer: ByteBuffer): FloatArray {
        val outputShape = tflite.getOutputTensor(0).shape()
        val vectorSize = outputShape[1]
        val output = Array(1) { FloatArray(vectorSize) }
        tflite.run(inputBuffer, output)
        return output[0]
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        var dot = 0f; var normA = 0f; var normB = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            normA += a[i] * a[i]
            normB += b[i] * b[i]
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom == 0f) 0f else dot / denom
    }

    private fun compareWithDatabase(queryVector: FloatArray): List<ShopScore> {
        val scores = mutableListOf<ShopScore>()
        for ((shopName, embeddings) in shopDatabase) {
            val sims = embeddings.map { cosineSimilarity(queryVector, it) }
            val avgSim = sims.sortedDescending().take(3).average().toFloat()
            scores.add(ShopScore(shopName, avgSim))
        }
        return scores.sortedByDescending { it.similarity }
    }

    fun close() { tflite.close() }
}