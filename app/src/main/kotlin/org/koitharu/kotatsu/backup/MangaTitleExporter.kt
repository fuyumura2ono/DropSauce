package org.koitharu.kotatsu.backup

import android.content.Context
import android.net.Uri
import dagger.Reusable
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.db.MangaDatabase
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedHashMap
import java.util.Locale
import javax.inject.Inject

/**
 * Exports all non-deleted favourite manga titles as a clean plain-text file grouped by category.
 */
@Reusable
class MangaTitleExporter @Inject constructor(
	@ApplicationContext private val context: Context,
	private val db: MangaDatabase,
) {

	suspend fun export(uri: Uri): Int = withContext(Dispatchers.IO) {
		val categories = db.getFavouriteCategoriesDao().findAll()
		val categoryNameById = categories.associate { it.categoryId.toLong() to it.title }
		val grouped = LinkedHashMap<String, MutableList<String>>()
		val uniqueTitles = LinkedHashSet<String>()

		db.getFavouritesDao().dump().collect { entry ->
			if (entry.favourite.deletedAt != 0L) return@collect
			val title = entry.manga.title.trim()
			if (title.isEmpty()) return@collect
			uniqueTitles.add(title)
			val catName = categoryNameById[entry.favourite.categoryId] ?: "Uncategorized"
			grouped.getOrPut(catName) { mutableListOf() }.add(title)
		}

		val output = context.contentResolver.openOutputStream(uri)
			?: throw IOException("Cannot open $uri")
		output.bufferedWriter(Charsets.UTF_8).use { writer ->
			writer.appendLine("# DropSauce Manga Titles (${uniqueTitles.size} unique)")
			writer.appendLine()
			for ((category, titles) in grouped) {
				val sorted = titles.distinct().sortedWith(String.CASE_INSENSITIVE_ORDER)
				writer.appendLine("[$category] (${sorted.size})")
				for (t in sorted) {
					writer.appendLine(t)
				}
				writer.appendLine()
			}
		}
		uniqueTitles.size
	}

	companion object {
		const val MIME_TYPE = "text/plain"

		fun generateFileName(): String {
			val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
			return "dropsauce_manga_titles_$stamp.txt"
		}
	}
}
