package com.example.filtercam

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.filtercam.gl.CameraRenderer
import com.example.filtercam.gl.FilterPresets
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var glView: GLSurfaceView
    private lateinit var renderer: CameraRenderer
    private lateinit var recBtn: Button
    private var provider: ProcessCameraProvider? = null
    private var front = true
    private var recording = false

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
            if (r[Manifest.permission.CAMERA] == true) startCamera()
            else Toast.makeText(this, "الكاميرا مطلوبة لتشغيل التطبيق", Toast.LENGTH_LONG).show()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        glView = GLSurfaceView(this).apply { setEGLContextClientVersion(2) }
        renderer = CameraRenderer(glView)
        glView.setRenderer(renderer)
        glView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY

        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val root = FrameLayout(this)
        root.addView(glView, FrameLayout.LayoutParams(match, match))

        val bottom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), 0, dp(12), 0)
        }
        FilterPresets.all.forEach { p ->
            chips.addView(Button(this).apply {
                text = p.name
                isAllCaps = false
                setOnClickListener { renderer.setPreset(p) }
            })
        }
        bottom.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
        })

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }
        recBtn = Button(this).apply {
            text = "●"
            textSize = 26f
            setOnClickListener { toggleRecord() }
        }
        val flipBtn = Button(this).apply {
            text = "قلب"
            setOnClickListener { front = !front; bindCamera() }
        }
        row.addView(recBtn, LinearLayout.LayoutParams(dp(84), dp(84)))
        row.addView(flipBtn, LinearLayout.LayoutParams(wrap, wrap).apply { marginStart = dp(24) })
        bottom.addView(row)

        root.addView(bottom, FrameLayout.LayoutParams(match, wrap, Gravity.BOTTOM))
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            bottom.setPadding(0, 0, 0, b.bottom + dp(12))
            insets
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
            startCamera()
        else
            permLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
    }

    private fun startCamera() {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({ provider = f.get(); bindCamera() }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera() {
        val p = provider ?: return
        p.unbindAll()
        val preview = Preview.Builder().build()
        preview.setSurfaceProvider(ContextCompat.getMainExecutor(this)) { req ->
            renderer.provideSurface(req, front)
        }
        val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        p.bindToLifecycle(this, selector, preview)
    }

    private fun toggleRecord() {
        if (!recording) {
            val dir = getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir
            val file = File(dir, "VID_${System.currentTimeMillis()}.mp4")
            renderer.startRecording(file) { e ->
                runOnUiThread {
                    recording = false
                    recBtn.text = "●"
                    Toast.makeText(this, "فشل بدء التسجيل: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
            recording = true
            recBtn.text = "■"
        } else {
            recording = false
            recBtn.text = "●"
            renderer.stopRecording { file -> saveToGallery(file) }
        }
    }

    private fun saveToGallery(file: File) {
        Thread {
            var msg = "تم الحفظ: ${file.absolutePath}"
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    val v = ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
                        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                        put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/FilterCam")
                    }
                    val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v)
                    if (uri != null) {
                        contentResolver.openOutputStream(uri)?.use { out ->
                            file.inputStream().use { it.copyTo(out) }
                        }
                        file.delete()
                        msg = "تم الحفظ في المعرض (Movies/FilterCam)"
                    }
                }
            } catch (e: Exception) {
                msg = "تعذر النسخ للمعرض: ${e.message}"
            }
            runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        glView.onResume()
    }

    override fun onPause() {
        if (recording) toggleRecord()
        glView.onPause()
        super.onPause()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
