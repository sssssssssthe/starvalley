package com.starvalley.albumstudio

import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.starvalley.albumstudio.ui.GateScreen
import com.starvalley.albumstudio.ui.HomeScreen
import com.starvalley.albumstudio.ui.theme.StarValleyTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val prefs = getSharedPreferences("svapp", MODE_PRIVATE)
        setContent {
            StarValleyTheme {
                var unlocked by remember { mutableStateOf(prefs.getBoolean("gate_passed", false)) }
                if (unlocked) {
                    HomeScreen()
                } else {
                    GateScreen(
                        onPass = {
                            prefs.edit().putBoolean("gate_passed", true).apply()
                            unlocked = true
                        },
                    )
                }
            }
        }
        runDebugAutoApplyIfRequested()
    }

    /**
     * 调试入口（内部使用）：
     *   am start ... --es sv_test_image /path/to.jpg [--es sv_test_mode cover]
     *   am start ... --ez sv_test_pattern true [--es sv_test_mode cover]
     */
    private fun runDebugAutoApplyIfRequested() {
        val testPath = intent?.getStringExtra("sv_test_image")
        val testPattern = intent?.getBooleanExtra("sv_test_pattern", false) == true
        if (testPath == null && !testPattern) return
        val mode = if (intent?.getStringExtra("sv_test_mode") == "cover") {
            ImagePipeline.FitMode.COVER_FILL
        } else {
            ImagePipeline.FitMode.BLUR_EDGE
        }
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                val bmp = if (testPattern) {
                    makeTestPattern()
                } else {
                    BitmapFactory.decodeFile(testPath) ?: return@runCatching
                }
                val dir = File(cacheDir, "payload")
                val payloads = ImagePipeline.buildPayloads(bmp, mode, dir)
                val meta = ImagePipeline.buildMaster(bmp, mode, dir)
                PatchManager.apply(this@MainActivity, payloads, meta, false)
            }
        }
    }

    private fun makeTestPattern(): android.graphics.Bitmap {
        val w = 800
        val h = 420
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val gradient = android.graphics.LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(0xFFE91E63.toInt(), 0xFF3F51B5.toInt(), 0xFF00BCD4.toInt()),
            null,
            android.graphics.Shader.TileMode.CLAMP,
        )
        paint.shader = gradient
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
        paint.color = 0xFFFFFFFF.toInt()
        paint.textSize = 72f
        paint.textAlign = android.graphics.Paint.Align.CENTER
        canvas.drawText("TEST PATTERN", w / 2f, h / 2f, paint)
        paint.textSize = 40f
        canvas.drawText("StarValley", w / 2f, h / 2f + 70f, paint)
        return bmp
    }
}
