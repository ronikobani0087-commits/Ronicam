package com.example.filtercam.gl

import android.graphics.Bitmap
import android.graphics.Color

/** A look = a color grade baked into a 16x16x16 LUT + sharpen + vignette. */
class FilterPreset(
    val name: String,
    val sharpen: Float,
    val vignette: Float,
    val grade: (FloatArray) -> Unit // modifies rgb (0..1) in place
) {
    /** Strip layout: width = N*N, height = N; pixel x = b*N + r, y = g. */
    fun buildLutBitmap(): Bitmap {
        val n = FilterPresets.LUT_SIZE
        val w = n * n
        val px = IntArray(w * n)
        val rgb = FloatArray(3)
        for (g in 0 until n) for (b in 0 until n) for (r in 0 until n) {
            rgb[0] = r / (n - 1f); rgb[1] = g / (n - 1f); rgb[2] = b / (n - 1f)
            grade(rgb)
            px[g * w + b * n + r] = Color.rgb(to8(rgb[0]), to8(rgb[1]), to8(rgb[2]))
        }
        val bmp = Bitmap.createBitmap(w, n, Bitmap.Config.ARGB_8888)
        bmp.setPixels(px, 0, w, 0, 0, w, n)
        return bmp
    }

    private fun to8(v: Float) = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
}

object FilterPresets {
    const val LUT_SIZE = 16

    private fun luma(v: FloatArray) = 0.299f * v[0] + 0.587f * v[1] + 0.114f * v[2]

    private fun saturate(v: FloatArray, s: Float) {
        val l = luma(v)
        for (i in 0..2) v[i] = l + (v[i] - l) * s
    }

    private fun curve(v: FloatArray, amount: Float) {
        for (i in 0..2) {
            val x = v[i].coerceIn(0f, 1f)
            val s = x * x * (3f - 2f * x)
            v[i] = x + (s - x) * amount
        }
    }

    val all: List<FilterPreset> = listOf(
        FilterPreset("Original", 0.15f, 0f) { },

        FilterPreset("Cinematic", 0.35f, 0.35f) { v ->
            val l = luma(v)
            val sh = (1f - l) * (1f - l)
            val hi = l * l
            v[0] += hi * 0.07f - sh * 0.05f
            v[1] += hi * 0.02f + sh * 0.01f
            v[2] += sh * 0.08f - hi * 0.06f
            saturate(v, 0.9f)
            curve(v, 0.55f)
        },

        FilterPreset("Warm Film", 0.25f, 0.25f) { v ->
            v[0] *= 1.07f; v[1] *= 1.02f; v[2] *= 0.90f
            saturate(v, 1.05f)
            curve(v, 0.35f)
        },

        FilterPreset("Cool Blue", 0.25f, 0.2f) { v ->
            v[0] *= 0.93f; v[2] *= 1.08f
            saturate(v, 0.95f)
            curve(v, 0.35f)
        },

        FilterPreset("Noir", 0.40f, 0.45f) { v ->
            val l = luma(v)
            v[0] = l; v[1] = l; v[2] = l
            curve(v, 0.8f)
        },

        FilterPreset("Vivid", 0.45f, 0.1f) { v ->
            saturate(v, 1.35f)
            curve(v, 0.5f)
        },

        FilterPreset("Faded", 0.15f, 0.15f) { v ->
            for (i in 0..2) v[i] = v[i] * 0.88f + 0.07f
            saturate(v, 0.85f)
        }
    )
}
