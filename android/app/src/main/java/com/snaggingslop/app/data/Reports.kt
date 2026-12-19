package com.snaggingslop.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** What to put in a report. Empty sets mean "all". */
data class ExportRequest(
    val format: Format,
    val statuses: Set<String> = emptySet(),
    val roomIds: Set<Int> = emptySet(),
    /** Snag #numbers, e.g. a single-snag PDF. */
    val numbers: Set<Int> = emptySet(),
    val includePhotos: Boolean = true,
) {
    enum class Format { PDF, CSV }

    fun matches(s: SnagEntity) =
        (statuses.isEmpty() || s.status in statuses) &&
            (roomIds.isEmpty() || s.roomId in roomIds) &&
            (numbers.isEmpty() || s.serverId in numbers)

    /** The same report from the server's export endpoint. */
    fun serverPath(): String {
        val params = buildList {
            if (statuses.isNotEmpty()) add("status=" + statuses.joinToString(","))
            if (roomIds.isNotEmpty()) add("room=" + roomIds.joinToString(","))
            if (numbers.isNotEmpty()) add("ids=" + numbers.joinToString(","))
            if (format == Format.PDF && !includePhotos) add("photos=0")
        }
        return "/api/export/" + (if (format == Format.PDF) "pdf" else "csv") + "?" + params.joinToString("&")
    }
}

/** Report order (same as the server's): room, status, priority, then number. */
fun sortedForReport(snags: List<SnagWithPhotos>, rooms: List<RoomEntity>): List<SnagWithPhotos> {
    val roomOrder = rooms.withIndex().associate { (i, r) -> r.id to i }
    return snags.sortedWith(
        compareBy<SnagWithPhotos>(
            { roomOrder[it.snag.roomId] ?: Int.MAX_VALUE },
            { Status.of(it.snag.status).ordinal },
            { 2 - Priority.of(it.snag.priority).ordinal },
            { it.snag.serverId ?: Int.MAX_VALUE },
            { it.snag.createdAt },
        )
    )
}

/** PDF and CSV reports made on the phone, for local mode (no server to make them). */
class LocalReports(private val context: Context) {
    suspend fun write(
        request: ExportRequest,
        snags: List<SnagWithPhotos>,
        rooms: List<RoomEntity>,
        settings: Map<String, String>,
        dir: File,
    ): File = withContext(Dispatchers.IO) {
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
        val stamp = LocalDate.now().toString()
        if (request.format == ExportRequest.Format.CSV) {
            File(dir, "snags-$stamp.csv").apply { writeText(csv(snags, rooms)) }
        } else {
            val single = request.numbers.size == 1 && snags.size == 1
            val file = File(dir, if (single) "snag-${snags[0].snag.serverId}-$stamp.pdf" else "snag-report-$stamp.pdf")
            val report = PdfReport(snags, rooms, settings, request, single)
            val pages = report.render(MeasureSink, totalPages = 0) // first pass: count pages for the footer
            val doc = PdfDocument()
            try {
                report.render(PdfSink(doc), totalPages = pages)
                file.outputStream().use { doc.writeTo(it) }
            } finally {
                doc.close()
            }
            file
        }
    }

    companion object {
        fun csv(snags: List<SnagWithPhotos>, rooms: List<RoomEntity>): String {
            val names = rooms.associate { it.id to it.name }
            fun cell(v: Any?): String {
                val s = v?.toString() ?: ""
                val safe = if (s.isNotEmpty() && s[0] in "=+-@\t\r") "'$s" else s // no spreadsheet formulas
                return "\"" + safe.replace("\"", "\"\"") + "\""
            }
            fun date(iso: String?) = if (iso == null) "" else formatDate(iso)
            val header = listOf(
                "ID", "Room", "Title", "Location", "Category", "Priority", "Status", "Builder ref",
                "Description", "Raised", "Reported", "Fixed", "Closed", "Photos",
            )
            val rows = snags.map { (s, photos) ->
                listOf(
                    s.serverId, names[s.roomId], s.title, s.location, s.category, s.priority, Status.of(s.status).label,
                    s.builderRef, s.description, date(s.createdAt), date(s.reportedAt), date(s.fixedAt), date(s.closedAt), photos.size,
                ).joinToString(",") { cell(it) }
            }
            return "\uFEFF" + (listOf(header.joinToString(",") { cell(it) }) + rows).joinToString("\r\n")
        }
    }
}

/** Where pages are drawn. A PDF, nothing (measuring), or bitmaps in tests. */
interface PageSink {
    /** Returns the canvas to draw on, or null when only measuring. */
    fun startPage(number: Int): Canvas?
    fun finishPage()
}

object MeasureSink : PageSink {
    override fun startPage(number: Int): Canvas? = null
    override fun finishPage() {}
}

class PdfSink(private val doc: PdfDocument) : PageSink {
    private var page: PdfDocument.Page? = null
    override fun startPage(number: Int): Canvas {
        page = doc.startPage(PdfDocument.PageInfo.Builder(PdfReport.PAGE_W, PdfReport.PAGE_H, number).create())
        return page!!.canvas
    }

    override fun finishPage() {
        page?.let { doc.finishPage(it) }
        page = null
    }
}

/** Lays out the report on A4 pages, in points. Mirrors the server's PDF (src/server/export.ts). */
class PdfReport(
    private val snags: List<SnagWithPhotos>,
    private val rooms: List<RoomEntity>,
    private val settings: Map<String, String>,
    private val request: ExportRequest,
    private val single: Boolean,
) {
    companion object {
        const val PAGE_W = 595
        const val PAGE_H = 842
        private const val MARGIN = 40f
        private const val BOTTOM = PAGE_H - 50f
        private const val WIDTH = PAGE_W - 2 * MARGIN
        private const val GAP = 10f
        private const val PHOTO_H = 190f
        private val INK = Color.rgb(16, 24, 40)
        private val GREY = Color.rgb(71, 84, 103)
        private val LIGHT = Color.rgb(102, 112, 133)
        private val RULE = Color.rgb(234, 236, 240)
        private val BAR = Color.rgb(242, 244, 247)
        fun statusColor(s: Status) = when (s) {
            Status.OPEN -> Color.rgb(217, 45, 32)
            Status.REPORTED -> Color.rgb(220, 104, 3)
            Status.FIXED -> Color.rgb(21, 112, 239)
            Status.CLOSED -> Color.rgb(7, 148, 85)
        }
    }

    private lateinit var sink: PageSink
    private var canvas: Canvas? = null
    private var page = 0
    private var total = 0
    private var y = MARGIN
    private val roomNames = rooms.associate { it.id to it.name }
    private val property = settings["propertyName"]?.takeIf { it.isNotBlank() } ?: "My New Build"

    private fun paint(size: Float, color: Int = INK, bold: Boolean = false) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        this.color = color
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    private fun layout(text: CharSequence, p: TextPaint, width: Float, maxLines: Int = Int.MAX_VALUE, align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL) =
        StaticLayout.Builder.obtain(text, 0, text.length, p, width.toInt())
            .setAlignment(align)
            .setMaxLines(maxLines)
            .apply { if (maxLines != Int.MAX_VALUE) setEllipsize(TextUtils.TruncateAt.END) }
            .build()

    /** Draws text at (x, top) and returns its height. */
    private fun text(t: CharSequence, p: TextPaint, x: Float, top: Float, width: Float, maxLines: Int = Int.MAX_VALUE, align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL): Float {
        val l = layout(t, p, width, maxLines, align)
        canvas?.let { c ->
            c.save(); c.translate(x, top); l.draw(c); c.restore()
        }
        return l.height.toFloat()
    }

    private fun para(t: CharSequence, p: TextPaint, gapAfter: Float = 2f) {
        y += text(t, p, MARGIN, y, WIDTH) + gapAfter
    }

    private fun newPage() {
        if (page > 0) finishPage()
        page++
        canvas = sink.startPage(page)
        canvas?.drawColor(Color.WHITE)
        y = MARGIN
    }

    private fun finishPage() {
        val footer = "$property  ·  Snagging report  ·  Page $page of ${if (total > 0) total else page}"
        text(footer, paint(8f, Color.rgb(152, 162, 179)), MARGIN, PAGE_H - 30f, WIDTH, 1, Layout.Alignment.ALIGN_CENTER)
        sink.finishPage()
        canvas = null
    }

    private fun ensure(h: Float) {
        if (y + h > BOTTOM) newPage()
    }

    /** Renders every page into [sink]; returns the number of pages. */
    fun render(sink: PageSink, totalPages: Int): Int {
        this.sink = sink
        total = totalPages
        page = 0
        newPage()
        cover()
        var currentRoom: Int? = null
        for (s in snags) {
            if (s.snag.roomId != currentRoom) {
                currentRoom = s.snag.roomId
                if (!single) {
                    if (s === snags.first()) newPage() else ensure(min(60f + measure(s), BOTTOM - MARGIN))
                    if (y > MARGIN + 1) y += 14f
                    para(roomNames[currentRoom] ?: "Room", paint(18f, bold = true))
                    val n = snags.count { it.snag.roomId == currentRoom }
                    para("$n snag${if (n == 1) "" else "s"}", paint(10f, LIGHT), 10f)
                } else {
                    y += 8f
                }
            }
            snag(s)
        }
        finishPage()
        return page
    }

    private fun cover() {
        para(if (single) "Snag Report" else "Snagging Report", paint(24f, bold = true), 6f)
        para(property, paint(14f, Color.rgb(52, 64, 84), bold = true), 2f)
        val small = paint(10f, GREY)
        settings["address"]?.takeIf { it.isNotBlank() }?.let { para(it, small) }
        y += 6f
        para("Generated: " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("d MMMM yyyy 'at' HH:mm", Locale.UK)), small)
        settings["builder"]?.takeIf { it.isNotBlank() }?.let { para("Builder / developer: $it", small) }
        settings["preparedBy"]?.takeIf { it.isNotBlank() }?.let { para("Prepared by: $it", small) }
        para("Filter: " + describeFilter(), small)
        para("Snags in this report: ${snags.size}", small)
        y += 14f
        if (!single && snags.isNotEmpty()) summary()
        if (snags.isEmpty()) para("No snags match this filter.", paint(12f, LIGHT))
    }

    private fun describeFilter(): String {
        val parts = buildList {
            if (request.numbers.isNotEmpty()) add("snag #" + request.numbers.joinToString(", #"))
            if (request.roomIds.isNotEmpty()) add(rooms.filter { it.id in request.roomIds }.joinToString(", ") { it.name })
            if (request.statuses.isNotEmpty()) add(Status.entries.filter { it.key in request.statuses }.joinToString(" / ") { it.label })
        }
        return if (parts.isEmpty()) "All rooms, all statuses" else parts.joinToString(" — ")
    }

    private fun summary() {
        para("Summary", paint(12f, bold = true), 6f)
        val colW = 62f
        val firstW = WIDTH - 5 * colW
        val rowH = 20f
        fun row(cells: List<String>, bold: Boolean, fill: Int?) {
            ensure(rowH)
            val c = canvas
            if (fill != null) c?.drawRect(MARGIN, y, MARGIN + WIDTH, y + rowH, Paint().apply { color = fill })
            val p = paint(9.5f, bold = bold)
            cells.forEachIndexed { i, t ->
                val x = if (i == 0) MARGIN + 6 else MARGIN + firstW + (i - 1) * colW
                val w = if (i == 0) firstW - 12 else colW
                text(t, p, x, y + 5, w, 1, if (i == 0) Layout.Alignment.ALIGN_NORMAL else Layout.Alignment.ALIGN_CENTER)
            }
            c?.drawLine(MARGIN, y + rowH, MARGIN + WIDTH, y + rowH, Paint().apply { color = RULE; strokeWidth = 0.5f })
            y += rowH
        }
        row(listOf("Room") + Status.entries.map { it.label } + "Total", true, BAR)
        val byRoom = LinkedHashMap<Int, MutableList<SnagEntity>>()
        snags.forEach { byRoom.getOrPut(it.snag.roomId) { mutableListOf() }.add(it.snag) }
        byRoom.forEach { (roomId, list) ->
            row(
                listOf(roomNames[roomId] ?: "Room") +
                    Status.entries.map { st -> list.count { it.status == st.key }.let { n -> if (n == 0) "–" else "$n" } } +
                    "${list.size}",
                false, null,
            )
        }
        row(listOf("Total") + Status.entries.map { st -> "${snags.count { it.snag.status == st.key }}" } + "${snags.size}", true, Color.rgb(249, 250, 251))
    }

    private fun metaLine(s: SnagEntity) = listOfNotNull(
        "Room: ${roomNames[s.roomId] ?: ""}",
        s.location.takeIf { it.isNotBlank() }?.let { "Location: $it" },
        "Category: ${s.category.capitalised()}",
        "Priority: ${Priority.of(s.priority).label}",
        s.builderRef.takeIf { it.isNotBlank() }?.let { "Builder ref: $it" },
    ).joinToString("    ")

    private fun dateLine(s: SnagEntity) = listOfNotNull(
        "Raised ${formatDate(s.createdAt)}",
        s.reportedAt?.let { "Reported ${formatDate(it)}" },
        s.fixedAt?.let { "Fixed ${formatDate(it)}" },
        s.closedAt?.let { "Closed ${formatDate(it)}" },
    ).joinToString("    ")

    private fun photosOf(s: SnagWithPhotos) =
        if (request.includePhotos) s.sortedPhotos.filter { it.localPath != null && File(it.localPath).exists() } else emptyList()

    private fun headerHeight(s: SnagEntity, pillW: Float) =
        max(26f, layout("#${s.serverId ?: ""}  ${s.title}", paint(12f, bold = true), WIDTH - pillW - 30).height + 12f)

    private fun pillWidth(s: SnagEntity) = paint(8.5f, bold = true).measureText(Status.of(s.status).label.uppercase()) + 16f

    /** Height of header + text + first photo row, kept together on one page where possible. */
    private fun measure(s: SnagWithPhotos): Float {
        val snag = s.snag
        val meta = layout(metaLine(snag), paint(9f, GREY), WIDTH).height + layout(dateLine(snag), paint(9f, GREY), WIDTH).height + 8f
        val desc = if (snag.description.isNotBlank()) layout(snag.description, paint(10.5f), WIDTH).height + 8f else 0f
        val photoRow = if (photosOf(s).isNotEmpty()) PHOTO_H + 22f else 0f
        return headerHeight(snag, pillWidth(snag)) + 6f + meta + desc + photoRow + 16f
    }

    private fun snag(s: SnagWithPhotos) {
        val snag = s.snag
        val status = Status.of(snag.status)
        val block = measure(s)
        ensure(if (block < BOTTOM - MARGIN) block else 120f)

        // Header bar with the status pill
        val pillW = pillWidth(snag)
        val headerH = headerHeight(snag, pillW)
        canvas?.let { c ->
            c.drawRoundRect(RectF(MARGIN, y, MARGIN + WIDTH, y + headerH), 4f, 4f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BAR })
            val px = MARGIN + WIDTH - pillW - 6
            c.drawRoundRect(RectF(px, y + 6, px + pillW, y + 20), 7f, 7f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = statusColor(status) })
        }
        text(status.label.uppercase(), paint(8.5f, Color.WHITE, bold = true), MARGIN + WIDTH - pillW - 6, y + 8, pillW, 1, Layout.Alignment.ALIGN_CENTER)
        text("#${snag.serverId ?: ""}  ${snag.title}", paint(12f, bold = true), MARGIN + 10, y + 6, WIDTH - pillW - 30)
        y += headerH + 6f

        para(metaLine(snag), paint(9f, GREY), 0f)
        para(dateLine(snag), paint(9f, GREY), 6f)
        if (snag.description.isNotBlank()) para(snag.description, paint(10.5f), 6f)

        // Photos, two per row
        val cellW = (WIDTH - GAP) / 2
        photosOf(s).chunked(2).forEach { pair ->
            if (y + PHOTO_H + 18 > BOTTOM) newPage()
            pair.forEachIndexed { j, p ->
                val x = MARGIN + j * (cellW + GAP)
                canvas?.let { c ->
                    c.drawRect(x, y, x + cellW, y + PHOTO_H, Paint().apply { color = Color.rgb(249, 250, 251) })
                    drawPhoto(c, File(p.localPath!!), RectF(x, y, x + cellW, y + PHOTO_H))
                }
                text(PhotoKind.of(p.kind).label + (if (p.caption.isNotBlank()) " – ${p.caption}" else ""), paint(8f, LIGHT), x, y + PHOTO_H + 3, cellW, 1)
            }
            y += PHOTO_H + 18f
        }

        y += 8f
        if (y < BOTTOM) canvas?.drawLine(MARGIN, y, MARGIN + WIDTH, y, Paint().apply { color = RULE; strokeWidth = 0.5f })
        y += 14f
    }

    /** Draws a photo scaled to fit [box], decoded small enough to keep the PDF a sensible size. */
    private fun drawPhoto(c: Canvas, file: File, box: RectF) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0) return
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 800) sample *= 2
        val bmp: Bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return
        val scale = min(box.width() / bmp.width, box.height() / bmp.height)
        val w = bmp.width * scale
        val h = bmp.height * scale
        val dest = RectF(box.centerX() - w / 2, box.centerY() - h / 2, box.centerX() + w / 2, box.centerY() + h / 2)
        c.drawBitmap(bmp, null, dest, Paint(Paint.FILTER_BITMAP_FLAG))
        bmp.recycle()
    }
}
