package com.tntlikely.beecount.payment

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.caverock.androidsvg.SVG
import java.io.File

/**
 * 原生快记浮层的分类图标加载器。
 *
 * 蜜蜂记账的分类图标有三种来源：
 * 1. icon_type=custom 且 custom_icon_path 指向用户上传的图片；
 * 2. 旧版 Material 图标名，经 [PaymentCategoryIcons] 映射到包内 SVG；
 * 3. 新分类直接保存 SVG 名，或 emoji 文本。
 */
object PaymentCategoryIconRenderer {
    private const val RENDER_SIZE = 96
    private const val ASSET_PREFIX = "flutter_assets/packages/beecount_ui/assets/icons/"

    private val bitmapCache = LruCache<String, Bitmap>(240)
    private val missingCache = HashSet<String>()

    fun create(
        context: Context,
        category: QuickCategory?,
        sizePx: Int,
        tintColor: Int,
    ): View {
        val icon = category?.icon?.trim().orEmpty()
        val customPath = category?.customIconPath?.trim().orEmpty()
        val isCustom = category?.iconType.equals("custom", ignoreCase = true) ||
            customPath.isNotEmpty()

        if (isCustom) {
            loadCustomBitmap(context, customPath)?.let { bitmap ->
                return ImageView(context).apply {
                    setImageBitmap(bitmap)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = android.widget.LinearLayout.LayoutParams(sizePx, sizePx)
                }
            }
        }

        if (icon.isNotEmpty() && isEmoji(icon)) {
            return TextView(context).apply {
                text = icon
                gravity = android.view.Gravity.CENTER
                textSize = sizePx * 0.52f / context.resources.displayMetrics.scaledDensity
                layoutParams = android.widget.LinearLayout.LayoutParams(sizePx, sizePx)
            }
        }

        val svgName = PaymentCategoryIcons.svgName(icon)
            ?: if (icon.isNotEmpty() && icon.first().isUpperCase()) icon else null
        if (svgName != null) {
            loadSvgBitmap(context, svgName)?.let { bitmap ->
                return ImageView(context).apply {
                    setImageBitmap(bitmap)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    colorFilter = PorterDuffColorFilter(tintColor, PorterDuff.Mode.SRC_IN)
                    layoutParams = android.widget.LinearLayout.LayoutParams(sizePx, sizePx)
                }
            }
        }

        // 最后兜底：分类名首字，避免图标位空白。
        return TextView(context).apply {
            text = category?.name?.trim()?.firstOrNull()?.toString() ?: "类"
            gravity = android.view.Gravity.CENTER
            setTextColor(tintColor)
            textSize = sizePx * 0.42f / context.resources.displayMetrics.scaledDensity
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            layoutParams = android.widget.LinearLayout.LayoutParams(sizePx, sizePx)
        }
    }

    private fun loadSvgBitmap(context: Context, svgName: String): Bitmap? {
        val cacheKey = "svg:$svgName"
        bitmapCache.get(cacheKey)?.let { return it }
        if (cacheKey in missingCache) return null
        return try {
            context.assets.open("$ASSET_PREFIX$svgName.svg").use { input ->
                val svg = SVG.getFromInputStream(input)
                val picture = svg.renderToPicture()
                val bitmap = Bitmap.createBitmap(RENDER_SIZE, RENDER_SIZE, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                val sourceWidth = picture.width.toFloat().takeIf { it > 0f } ?: 24f
                val sourceHeight = picture.height.toFloat().takeIf { it > 0f } ?: 24f
                canvas.scale(
                    RENDER_SIZE / sourceWidth,
                    RENDER_SIZE / sourceHeight,
                )
                canvas.drawPicture(picture)
                bitmapCache.put(cacheKey, bitmap)
                bitmap
            }
        } catch (_: Exception) {
            missingCache += cacheKey
            null
        }
    }

    private fun loadCustomBitmap(context: Context, path: String): Bitmap? {
        if (path.isBlank()) return null
        val cacheKey = "custom:$path"
        bitmapCache.get(cacheKey)?.let { return it }
        if (cacheKey in missingCache) return null

        val direct = File(path)
        val candidates = linkedSetOf<File>()
        if (direct.isFile) candidates += direct

        val fileName = File(path).name
        val appContext = context.applicationContext
        listOf(
            File(appContext.getDir("flutter", Context.MODE_PRIVATE), "custom_icons"),
            File(appContext.filesDir, "custom_icons"),
            File(appContext.filesDir, "app_flutter/custom_icons"),
            File(appContext.getExternalFilesDir(null), "custom_icons"),
        ).forEach { dir ->
            candidates += File(dir, fileName)
        }

        if (candidates.none { it.isFile }) {
            try {
                File(appContext.applicationInfo.dataDir)
                    .walkTopDown()
                    .maxDepth(5)
                    .filter { it.isFile && it.name == fileName }
                    .forEach { candidates += it }
            } catch (_: Exception) {
            }
        }

        val file = candidates.firstOrNull { it.isFile } ?: run {
            missingCache += cacheKey
            return null
        }
        return try {
            val options = BitmapFactory.Options().apply { inSampleSize = 1 }
            val bitmap = BitmapFactory.decodeFile(file.absolutePath, options)
            if (bitmap == null) {
                missingCache += cacheKey
                null
            } else {
                bitmapCache.put(cacheKey, bitmap)
                bitmap
            }
        } catch (_: Exception) {
            missingCache += cacheKey
            null
        }
    }

    private fun isEmoji(value: String): Boolean {
        val codePoints = value.codePoints().toArray()
        return codePoints.any { cp ->
            cp in 0x1F000..0x1FAFF ||
                cp in 0x2600..0x27BF ||
                cp in 0x2190..0x21FF ||
                cp in 0x2B00..0x2BFF
        }
    }
}
