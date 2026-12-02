package fr.thesdupalais.presentation.inventory

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.content.ContentResolver
import fr.thesdupalais.data.database.TeaWithCatalogData
import fr.thesdupalais.domain.quantity.formatGrams
import fr.thesdupalais.presentation.statistics.*
import java.text.SimpleDateFormat
import java.time.Clock
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import kotlin.math.max

/** Builds an A4 landscape report with Android's native vector PDF canvas. */
internal class InventoryPdfExporter(
    private val resolver: ContentResolver,
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    private val pageWidth = 842
    private val pageHeight = 595
    private val left = 38f
    private val right = 804f
    private val bodyBottom = 548f
    private val ink = 0xff26372f.toInt()
    private val green = 0xff315f4b.toInt()
    private val pale = 0xffedf2ee.toInt()
    private val muted = 0xff68756e.toInt()
    private val line = 0xffd7dfd9.toInt()
    private val palette = listOf(0xff527b5f.toInt(), 0xffb77b45.toInt(), 0xff6a86a1.toInt(), 0xff8a6e9a.toInt(), 0xffc19b3b.toInt(), 0xff529b98.toInt())

    suspend fun export(uri: Uri, teas: List<TeaWithCatalogData>) {
        val now = clock.millis()
        val stats = buildStatisticsSnapshot(teas.map(TeaWithCatalogData::toStatisticsTea), StatisticsPeriod.YEAR, clock)
        val pdf = PdfDocument()
        try {
            val pages = Pages(pdf, now)
            pages.newPage("MA COLLECTION DE THÉS")
            pages.text("MA COLLECTION DE THÉS", left, 91f, 19f, green, bold = true)
            val teaRows = teas.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.tea.name }).map { it.inventoryRow() }
            pages.table(
                listOf("Nom du thé", "Couleur", "Pays", "Note", "Statut", "Contenant", "Stock (g)", "Badges"),
                teaRows,
                floatArrayOf(.22f, .10f, .15f, .07f, .14f, .11f, .08f, .13f),
            )

            val charts = listOf(
                Chart("Dégustations par couleur · ${stats.tastingEventCount} événements sur ${stats.period.label}", stats.tastingsByColor),
                Chart("Dégustations par pays", stats.tastingsByCountry),
                Chart("Stock par couleur · grammes", stats.stockByColor, true),
                Chart("Stock par pays d’origine · grammes", stats.stockByCountry, true),
                Chart("Stock par badge · grammes", stats.stockByBadge, true),
                Chart("Les 5 thés les plus dégustés · ${stats.period.label}", stats.topFive),
            )
            pages.newPage("STATISTIQUES DE LA COLLECTION")
            pages.text("STATISTIQUES DE LA COLLECTION", left, 91f, 19f, green, true)
            pages.text("Fiches actives : ${stats.activeReferenceCount}     Stock connu : ${formatGrams(stats.knownStockMilliGrams)} g     Stocks inconnus : ${stats.unknownStockReferenceCount}     Stocks faibles (< 30 g) : ${stats.lowStockCount}     Dégustations : ${stats.tastingEventCount} · ${stats.period.label}", left, 116f, 9.5f, ink)
            charts.forEach { chart -> pages.chartPair(listOf(chart)) }
            pages.chartPair(emptyList(), monthly = stats.monthlyTastings)
            pages.text("Aide à l’achat · seuil statistique existant : moins de 30 g", left, 112f, 15f, green, true, newPage = true)
            val suggestions = stats.purchaseSuggestions.map { listOf(it.name, "${formatGrams(it.stockMilliGrams)} g", "${it.tastingCount} dégust.") }
            pages.table(listOf("Thé", "Stock", "Dégustations · période"), suggestions.ifEmpty { listOf(listOf("Aucune suggestion", "—", "—")) }, floatArrayOf(.54f, .20f, .26f), startY = 138f)

            pages.newPage("LISTE DES THÉS À ACHETER")
            val active = teas.filter { it.tea.archivedAtEpochMillis == null }
            val low = active.filter { it.status?.semanticKey.equals("TO_REBUY", true) && it.tea.stockMilliGrams != null && it.tea.stockMilliGrams < 25_000L }
                .sortedWith(compareByDescending<TeaWithCatalogData> { it.tea.tasteRating != null }.thenByDescending { it.tea.tasteRating ?: Double.NEGATIVE_INFINITY }.thenBy { it.tea.stockMilliGrams }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.tea.name })
            val enough = active.filter { it.status?.semanticKey.equals("TO_REBUY", true) && (it.tea.stockMilliGrams ?: -1L) >= 25_000L }
                .sortedWith(compareBy<TeaWithCatalogData> { it.tea.stockMilliGrams }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.tea.name })
            val toBuy = active.filter { it.status?.semanticKey.equals("TO_BUY", true) }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.tea.name })
            val common = listOf("Nom du thé", "Couleur", "Pays", "Note gustative", "Statut", "Contenant et stock")
            val widths = floatArrayOf(.25f, .10f, .18f, .10f, .16f, .21f)
            pages.text("6.1 · Thés à racheter — stocks faibles (< 25 g)", left, 100f, 12f, green, true)
            pages.table(common, low.map { it.purchaseRow() }.ifEmpty { listOf(emptyList()) }, widths, startY = 112f)
            pages.newPage("6.2 · THÉS À RACHETER — STOCKS SUFFISANTS")
            pages.table(common, enough.map { it.purchaseRow() }.ifEmpty { listOf(emptyList()) }, widths, startY = 100f)
            pages.newPage("6.3 · THÉS À ACHETER")
            pages.table(common, toBuy.map { it.purchaseRow() }.ifEmpty { listOf(emptyList()) }, widths, startY = 100f)
            pages.finish()
            (resolver.openOutputStream(uri) ?: error("Impossible d’ouvrir le fichier de destination.")).use(pdf::writeTo)
        } finally {
            pdf.close()
        }
    }

    private fun TeaWithCatalogData.inventoryRow(): List<String> {
        val countryList = countries.distinctBy { it.id }
        val country = when (countryList.size) {
            0 -> "—"
            1 -> {
                val c = countryList.single()
                val region = regions.firstOrNull { it.parentCountryId == c.id }?.label
                c.label + (region?.let { " ($it)" } ?: "")
            }
            else -> countryList.joinToString(" - ") { it.label }
        }
        return listOf(
            tea.name, category.label, country, tea.tasteRating?.let { "${formatRating(it)}/10" } ?: "—",
            status?.label ?: "—", container?.label ?: "—", tea.stockMilliGrams?.let(::formatGrams) ?: "—",
            badges.joinToString(", ") { it.label }.ifBlank { "—" },
        )
    }

    private fun TeaWithCatalogData.purchaseRow(): List<String> = listOf(
        tea.name,
        category.label,
        countries.distinctBy { it.id }.let { distinct ->
            when (distinct.size) {
                0 -> "—"
                1 -> {
                    val country = distinct.single()
                    country.label + if (distinct.size == 1) regions.firstOrNull { it.parentCountryId == country.id }?.label?.let { " ($it)" }.orEmpty() else ""
                }
                else -> distinct.joinToString(" - ") { it.label }
            }
        },
        tea.tasteRating?.let { "${formatRating(it)}/10" } ?: "—",
        status?.label ?: "—",
        listOfNotNull(container?.label, tea.stockMilliGrams?.let { "${formatGrams(it)} g" }).joinToString(" — ").ifBlank { "—" },
    )

    private fun formatRating(value: Double): String = if (value % 1.0 == 0.0) value.toInt().toString() else String.format(Locale.FRANCE, "%.1f", value)

    private data class Chart(val title: String, val values: List<StatisticsBucket>, val grams: Boolean = false)

    private inner class Pages(private val pdf: PdfDocument, private val generated: Long) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var pageNumber = 0
        private var canvas: Canvas? = null
        private var currentPage: PdfDocument.Page? = null
        var y: Float = 110f
            private set
        private val stamp = SimpleDateFormat("d MMMM yyyy", Locale.FRANCE).format(Date(generated))

        fun newPage(title: String) {
            finish()
            pageNumber++
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
            currentPage = page
            canvas = page.canvas
            val c = page.canvas
            c.drawColor(android.graphics.Color.WHITE)
            text("ThesDuPalais Version 2.10", left, 34f, 12f, green, true)
            text(stamp, right, 34f, 10f, muted, align = Paint.Align.RIGHT)
            c.drawLine(left, 48f, right, 48f, linePaint())
            c.drawLine(left, 559f, right, 559f, linePaint())
            text("Thés du Palais", left, 578f, 8.5f, muted)
            text("Page $pageNumber", right, 578f, 8.5f, muted, align = Paint.Align.RIGHT)
            text(title, left, 75f, 12f, green, true)
            y = 110f
        }

        fun text(value: String, x: Float, y: Float, size: Float, color: Int = ink, bold: Boolean = false, align: Paint.Align = Paint.Align.LEFT, newPage: Boolean = false) {
            if (newPage) newPage(value)
            paint.color = color
            paint.textSize = size
            paint.typeface = if (bold) Typeface.create("sans-serif", Typeface.BOLD) else Typeface.create("sans-serif", Typeface.NORMAL)
            paint.textAlign = align
            canvas?.drawText(value, x, y, paint)
            paint.textAlign = Paint.Align.LEFT
        }

        fun table(headers: List<String>, rows: List<List<String>>, proportions: FloatArray, startY: Float = y) {
            val totalWidth = right - left
            val widths = proportions.map { it * totalWidth }
            var top = startY
            fun header() {
                canvas?.drawRoundRect(RectF(left, top, right, top + 25f), 3f, 3f, fillPaint(pale))
                var x = left
                headers.forEachIndexed { i, header ->
                    text(header, x + 5f, top + 16f, 8.5f, green, true)
                    x += widths[i]
                }
                top += 25f
            }
            header()
            rows.forEach { row ->
                val linesPerCell = row.mapIndexed { i, value -> wrap(value, widths[i] - 10f, 8.5f).size }
                val rowHeight = max(22f, (linesPerCell.maxOrNull() ?: 1) * 11f + 9f)
                if (top + rowHeight > bodyBottom) {
                    finish()
                    newPage("Suite")
                    top = 96f
                    header()
                }
                var x = left
                row.forEachIndexed { i, value ->
                    val lines = wrap(value, widths[i] - 10f, 8.5f)
                    lines.forEachIndexed { j, lineText -> text(lineText, x + 5f, top + 14f + j * 11f, 8.5f, ink) }
                    x += widths[i]
                }
                canvas?.drawLine(left, top + rowHeight, right, top + rowHeight, linePaint())
                top += rowHeight
            }
            y = top
        }

        fun chartPair(charts: List<Chart>, startAt: Float? = null, monthly: List<MonthlyTastingCount> = emptyList()) {
            if (startAt == null) newPage(if (monthly.isNotEmpty()) "Évolution des dégustations" else "STATISTIQUES DE LA COLLECTION")
            var top = startAt ?: 86f
            charts.forEach { chart ->
                chart.values.chunked(30).ifEmpty { listOf(emptyList()) }.forEachIndexed { index, values ->
                    if (index > 0) newPage("${chart.title} · suite")
                    drawChart(if (index > 0) "${chart.title} · suite" else chart.title, values, if (index > 0) 86f else top, chart.grams)
                }
            }
            if (monthly.isNotEmpty()) drawMonthly(monthly, top)
            finish()
        }

        private fun drawChart(title: String, values: List<StatisticsBucket>, top: Float, grams: Boolean) {
            text(title, left, top + 17f, 13f, green, true)
            val rows = values.ifEmpty { listOf(StatisticsBucket("", "Aucune donnée", 0)) }
            val maxValue = (rows.maxOfOrNull { it.value } ?: 0L).coerceAtLeast(1L).toFloat()
            val rowStep = minOf(13f, (bodyBottom - top - 48f) / rows.size.coerceAtLeast(1))
            rows.forEachIndexed { index, item ->
                val rowY = top + 43f + index * rowStep
                text(item.label.take(35), left + 4f, rowY + rowStep * .76f, 8f, ink)
                val barLeft = left + 228f
                val barWidth = 390f * (item.value.toFloat() / maxValue)
                val barHeight = (rowStep * .56f).coerceAtLeast(3f)
                canvas?.drawRoundRect(RectF(barLeft, rowY + 2f, barLeft + barWidth.coerceAtLeast(if (item.value > 0) 2f else 0f), rowY + barHeight + 2f), 3f, 3f, fillPaint(palette[index % palette.size]))
                text(if (grams) "${formatGrams(item.value)} g" else item.value.toString(), right - 4f, rowY + rowStep * .76f, 8f, ink, align = Paint.Align.RIGHT)
            }
        }

        private fun drawMonthly(months: List<MonthlyTastingCount>, top: Float) {
            text("Évolution mensuelle des dégustations · 6 derniers mois", left, top + 18f, 14f, green, true)
            val maxValue = (months.maxOfOrNull { it.count } ?: 0).coerceAtLeast(1).toFloat()
            val chartLeft = left + 30f
            val chartRight = right - 20f
            val plotTop = top + 42f
            val plotBottom = minOf(bodyBottom - 22f, plotTop + 112f)
            canvas?.drawLine(chartLeft, plotBottom, chartRight, plotBottom, linePaint())
            val step = (chartRight - chartLeft) / months.size.coerceAtLeast(1)
            months.forEachIndexed { i, month ->
                val x = chartLeft + i * step + step * .22f
                val w = step * .56f
                var bottom = plotBottom
                val segments = month.segments
                val segmentTotal = segments.sumOf { it.count }.coerceAtLeast(month.count).coerceAtLeast(1).toFloat()
                segments.forEachIndexed { j, seg ->
                    val h = (plotBottom - plotTop) * (seg.count / segmentTotal)
                    canvas?.drawRect(x, bottom - h, x + w, bottom, fillPaint(palette[j % palette.size]))
                    bottom -= h
                }
                if (segments.isEmpty() && month.count > 0) canvas?.drawRect(x, plotBottom - (plotBottom - plotTop) * month.count / maxValue, x + w, plotBottom, fillPaint(green))
                text(month.label, x + w / 2f, plotBottom + 14f, 8f, ink, align = Paint.Align.CENTER)
                text(month.count.toString(), x + w / 2f, max(plotTop, bottom - 4f), 7.5f, ink, align = Paint.Align.CENTER)
            }
            val legends = months.flatMap { it.segments }.distinctBy { it.colorKey }.take(8)
            legends.forEachIndexed { i, segment ->
                val col = i % 4
                val row = i / 4
                val x = left + col * 190f
                val ly = plotBottom + 31f + row * 12f
                canvas?.drawRect(x, ly - 7f, x + 8f, ly + 1f, fillPaint(palette[i % palette.size]))
                text(segment.label.take(22), x + 12f, ly, 7.5f, muted)
            }
        }

        fun finish() { currentPage?.let(pdf::finishPage); currentPage = null; canvas = null }
        private fun wrap(value: String, width: Float, size: Float): List<String> {
            if (value.isBlank()) return listOf("—")
            paint.textSize = size
            val output = mutableListOf<String>()
            var remaining = value
            while (remaining.isNotEmpty()) {
                val count = paint.breakText(remaining, true, width, null).coerceAtLeast(1)
                var end = count
                if (count < remaining.length) {
                    val space = remaining.lastIndexOf(' ', count - 1)
                    if (space > 0) end = space
                }
                output += remaining.substring(0, end).trim()
                remaining = remaining.substring(end).trimStart()
            }
            return output
        }
        private fun fillPaint(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }
        private fun linePaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = line; strokeWidth = 0.8f }
    }
}
