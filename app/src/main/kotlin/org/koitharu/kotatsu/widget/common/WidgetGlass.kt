package org.koitharu.kotatsu.widget.common

import android.app.WallpaperManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Apple-style liquid glass background renderer for DropSauce home screen widgets.
 * Uses blurred wallpaper crop + saturation + tint + specular sheen + refraction rim.
 */
object WidgetGlass {
	private const val PREFS = "dropsauce_widget_glass"
	const val KEY_ENABLED = "glass_enabled"
	const val KEY_OPACITY = "glass_opacity"           // 0..100
	const val KEY_BLUR = "glass_blur"                 // 0..40
	const val KEY_TINT_STRENGTH = "glass_tint_str"    // 0..100
	const val KEY_TINT_COLOR = "glass_tint_color"
	const val KEY_CORNER_DP = "glass_corner_dp"
	const val KEY_BORDER = "glass_border"
	const val KEY_CROP_X = "glass_crop_x"             // 0..100
	const val KEY_CROP_Y = "glass_crop_y"             // 0..100

	@Volatile
	private var cachedWall: Bitmap? = null
	@Volatile
	private var cachedWallTime: Long = 0L

	private fun prefs(ctx: Context): SharedPreferences =
		ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

	fun isEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ENABLED, true)
	fun getOpacity(ctx: Context): Int = prefs(ctx).getInt(KEY_OPACITY, 44)
	fun getBlur(ctx: Context): Int = prefs(ctx).getInt(KEY_BLUR, 22)
	fun getTintStrength(ctx: Context): Int = prefs(ctx).getInt(KEY_TINT_STRENGTH, 24)
	fun getTintColor(ctx: Context): Int = prefs(ctx).getInt(KEY_TINT_COLOR, Color.WHITE)
	fun getCornerDp(ctx: Context): Int = prefs(ctx).getInt(KEY_CORNER_DP, 16)
	fun isBorderEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_BORDER, false)
	fun getCropX(ctx: Context): Int = prefs(ctx).getInt(KEY_CROP_X, 50)
	fun getCropY(ctx: Context): Int = prefs(ctx).getInt(KEY_CROP_Y, 35)

	fun setEnabled(ctx: Context, v: Boolean) { prefs(ctx).edit().putBoolean(KEY_ENABLED, v).apply() }
	fun setOpacity(ctx: Context, v: Int) { prefs(ctx).edit().putInt(KEY_OPACITY, v.coerceIn(0, 100)).apply() }
	fun setBlur(ctx: Context, v: Int) { prefs(ctx).edit().putInt(KEY_BLUR, v.coerceIn(0, 40)).apply() }
	fun setTintStrength(ctx: Context, v: Int) { prefs(ctx).edit().putInt(KEY_TINT_STRENGTH, v.coerceIn(0, 100)).apply() }
	fun setTintColor(ctx: Context, v: Int) { prefs(ctx).edit().putInt(KEY_TINT_COLOR, v).apply() }
	fun setCornerDp(ctx: Context, v: Int) { prefs(ctx).edit().putInt(KEY_CORNER_DP, v.coerceIn(0, 40)).apply() }
	fun setBorderEnabled(ctx: Context, v: Boolean) { prefs(ctx).edit().putBoolean(KEY_BORDER, v).apply() }
	fun setCropY(ctx: Context, v: Int) { prefs(ctx).edit().putInt(KEY_CROP_Y, v.coerceIn(0, 100)).apply() }

	fun invalidateCache() {
		cachedWall = null
		cachedWallTime = 0L
	}

	fun render(ctx: Context, widthPx: Int = 720, heightPx: Int = 360): Bitmap {
		val w = max(64, widthPx)
		val h = max(64, heightPx)
		val density = ctx.resources.displayMetrics.density
		val opacity = getOpacity(ctx)
		val blurRadius = getBlur(ctx)
		val tintColor = getTintColor(ctx)
		val tintStrength = getTintStrength(ctx)
		// Cap corner radius at 22% of shortest edge so widgets stay rounded-rectangles, never pills/ovals
		val cornerPx = min(getCornerDp(ctx) * density, min(w, h) * 0.22f)

		val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
		val canvas = Canvas(out)
		val rect = RectF(0f, 0f, w.toFloat(), h.toFloat())
		val clip = Path().apply { addRoundRect(rect, cornerPx, cornerPx, Path.Direction.CW) }

		canvas.save()
		canvas.clipPath(clip)

		var drewBackdrop = false
		val wall = loadWallpaper(ctx)
		if (wall != null && !wall.isRecycled) {
			val cropped = cropBackdrop(ctx, wall, w, h)
			val blurred = downscaleAndBlur(cropped, max(1, blurRadius))
			val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
				alpha = (255f * (0.28f + 0.72f * (opacity / 100f))).roundToInt()
				colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(1.35f) })
			}
			canvas.drawBitmap(blurred, null, rect, p)
			if (blurred !== cropped) blurred.recycle()
			if (cropped !== wall) cropped.recycle()
			drewBackdrop = true
		}

		if (!drewBackdrop) {
			val baseAlpha = (opacity * 2.55f).roundToInt()
			val base = Paint(Paint.ANTI_ALIAS_FLAG).apply {
				shader = LinearGradient(
					0f, 0f, w.toFloat(), h.toFloat(),
					intArrayOf(
						Color.argb(min(255, (baseAlpha * 1.15f).toInt()), 255, 255, 255),
						Color.argb(max(10, (baseAlpha * 0.55f).toInt()), 220, 232, 248),
						Color.argb(min(255, (baseAlpha * 0.90f).toInt()), 200, 218, 240),
					),
					floatArrayOf(0f, 0.55f, 1f),
					Shader.TileMode.CLAMP,
				)
			}
			canvas.drawRect(rect, base)
		}

		// Tint overlay
		val tintAlpha = ((tintStrength / 100f) * (0.35f + 0.65f * (opacity / 100f)) * 210f).roundToInt()
		if (tintAlpha > 0) {
			val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
				color = Color.argb(min(255, tintAlpha), Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor))
			}
			canvas.drawRect(rect, tp)
		}

		// Specular sheen
		val sheen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
			shader = LinearGradient(
				0f, 0f, w * 0.25f, h * 0.72f,
				intArrayOf(
					Color.argb(65, 255, 255, 255),
					Color.argb(22, 255, 255, 255),
					Color.argb(0, 255, 255, 255),
				),
				floatArrayOf(0f, 0.36f, 1f),
				Shader.TileMode.CLAMP,
			)
		}
		canvas.drawRect(rect, sheen)
		canvas.restore()

		// Optional refraction rim border (OFF by default so glass blends cleanly into wallpaper)
		if (isBorderEnabled(ctx)) {
			val strokeW = max(1.2f, 1.35f * density)
			val inset = strokeW / 2f
			val rimRect = RectF(inset, inset, w - inset, h - inset)
			val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
				style = Paint.Style.STROKE
				strokeWidth = strokeW
				shader = LinearGradient(
					0f, 0f, w.toFloat(), h.toFloat(),
					intArrayOf(
						Color.argb(175, 255, 255, 255),
						Color.argb(55, 255, 255, 255),
						Color.argb(120, 255, 255, 255),
					),
					floatArrayOf(0f, 0.5f, 1f),
					Shader.TileMode.CLAMP,
				)
			}
			canvas.drawRoundRect(rimRect, max(0f, cornerPx - inset), max(0f, cornerPx - inset), rim)
		}
		return out
	}

	private fun loadWallpaper(ctx: Context): Bitmap? {
		val now = System.currentTimeMillis()
		cachedWall?.let { if (!it.isRecycled && now - cachedWallTime < 30_000L) return it }
		runCatching {
			val d = WallpaperManager.getInstance(ctx).drawable
			if (d is BitmapDrawable && d.bitmap != null) {
				cachedWall = d.bitmap
				cachedWallTime = now
				return d.bitmap
			}
		}
		runCatching {
			val b = readWallpaperViaRoot()
			if (b != null) {
				cachedWall = b
				cachedWallTime = now
				return b
			}
		}
		return null
	}

	private fun readWallpaperViaRoot(): Bitmap? {
		for (path in arrayOf("/data/system/users/0/wallpaper", "/data/system/users/0/wallpaper_orig")) {
			var p: Process? = null
			try {
				p = Runtime.getRuntime().exec(arrayOf("su", "-c", "cat $path"))
				val baos = ByteArrayOutputStream()
				val buf = ByteArray(16384)
				var total = 0
				while (total < 20 * 1024 * 1024) {
					val n = p.inputStream.read(buf)
					if (n == -1) break
					baos.write(buf, 0, n)
					total += n
				}
				p.waitFor()
				if (total > 1024) {
					val data = baos.toByteArray()
					val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
					BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
					val opts = BitmapFactory.Options().apply {
						inSampleSize = calcSampleSize(bounds.outWidth, bounds.outHeight, 1080, 2400)
					}
					val bm = BitmapFactory.decodeByteArray(data, 0, data.size, opts)
					if (bm != null) return bm
				}
			} catch (_: Throwable) {
			} finally {
				p?.destroy()
			}
		}
		return null
	}

	private fun cropBackdrop(ctx: Context, wall: Bitmap, w: Int, h: Int): Bitmap {
		val dm = ctx.resources.displayMetrics
		val sw = max(1, dm.widthPixels)
		val sh = max(1, dm.heightPixels)
		val scaled = centerCrop(wall, sw, sh)
		val cw = min(scaled.width, max(w, 64))
		val ch = min(scaled.height, max(h, 64))
		val x = (max(0, scaled.width - cw) * (getCropX(ctx) / 100f)).roundToInt()
		val y = (max(0, scaled.height - ch) * (getCropY(ctx) / 100f)).roundToInt()
		val region = Bitmap.createBitmap(scaled, x, y, cw, ch)
		if (scaled !== wall && scaled !== region) scaled.recycle()
		return region
	}

	private fun centerCrop(src: Bitmap, tw: Int, th: Int): Bitmap {
		val scale = max(tw.toFloat() / src.width, th.toFloat() / src.height)
		val sw = min(src.width, max(1, (tw / scale).roundToInt()))
		val sh = min(src.height, max(1, (th / scale).roundToInt()))
		val x = max(0, (src.width - sw) / 2)
		val y = max(0, (src.height - sh) / 2)
		return Bitmap.createBitmap(src, x, y, min(sw, src.width - x), min(sh, src.height - y))
	}

	private fun calcSampleSize(w: Int, h: Int, reqW: Int, reqH: Int): Int {
		var s = 1
		if (h > reqH || w > reqW) {
			val hh = h / 2
			val hw = w / 2
			while ((hh / s) >= reqH && (hw / s) >= reqW) s *= 2
		}
		return max(1, s)
	}

	private fun downscaleAndBlur(src: Bitmap, radius: Int): Bitmap {
		if (radius <= 0) return src
		val factor = if (radius > 16) 4 else if (radius > 8) 3 else 2
		val small = Bitmap.createScaledBitmap(src, max(16, src.width / factor), max(16, src.height / factor), true)
		val r = (radius.toFloat() / factor).roundToInt().coerceIn(1, 25)
		val blurred = fastBoxBlur(small, r, 2)
		if (blurred !== small) small.recycle()
		return blurred
	}

	private fun fastBoxBlur(src: Bitmap, radius: Int, iterations: Int): Bitmap {
		val w = src.width
		val h = src.height
		val pix = IntArray(w * h)
		val tmp = IntArray(w * h)
		src.getPixels(pix, 0, w, 0, 0, w, h)
		val div = radius * 2 + 1
		repeat(iterations) {
			for (y in 0 until h) {
				val row = y * w
				var rs = 0; var gs = 0; var bs = 0
				for (i in -radius..radius) {
					val p = pix[row + i.coerceIn(0, w - 1)]
					rs += (p shr 16) and 0xFF; gs += (p shr 8) and 0xFF; bs += p and 0xFF
				}
				for (x in 0 until w) {
					tmp[row + x] = (0xFF shl 24) or ((rs / div) shl 16) or ((gs / div) shl 8) or (bs / div)
					val po = pix[row + (x - radius).coerceIn(0, w - 1)]
					val pi = pix[row + (x + radius + 1).coerceIn(0, w - 1)]
					rs += ((pi shr 16) and 0xFF) - ((po shr 16) and 0xFF)
					gs += ((pi shr 8) and 0xFF) - ((po shr 8) and 0xFF)
					bs += (pi and 0xFF) - (po and 0xFF)
				}
			}
			for (x in 0 until w) {
				var rs = 0; var gs = 0; var bs = 0
				for (i in -radius..radius) {
					val p = tmp[i.coerceIn(0, h - 1) * w + x]
					rs += (p shr 16) and 0xFF; gs += (p shr 8) and 0xFF; bs += p and 0xFF
				}
				for (y in 0 until h) {
					pix[y * w + x] = (0xFF shl 24) or ((rs / div) shl 16) or ((gs / div) shl 8) or (bs / div)
					val po = tmp[(y - radius).coerceIn(0, h - 1) * w + x]
					val pi = tmp[(y + radius + 1).coerceIn(0, h - 1) * w + x]
					rs += ((pi shr 16) and 0xFF) - ((po shr 16) and 0xFF)
					gs += ((pi shr 8) and 0xFF) - ((po shr 8) and 0xFF)
					bs += (pi and 0xFF) - (po and 0xFF)
				}
			}
		}
		return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
			setPixels(pix, 0, w, 0, 0, w, h)
		}
	}
}
