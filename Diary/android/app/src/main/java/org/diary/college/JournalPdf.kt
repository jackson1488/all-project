package org.diary.college

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.TextUtils
import android.text.TextPaint
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.OutputStream

@Composable
internal fun JournalPdfExportButton(
    model: DiaryModel,
    fileName: String,
    title: String,
    subtitle: String,
    headers: List<String>,
    rows: List<List<String>>,
    enabled: Boolean
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val output = context.contentResolver.openOutputStream(uri)
                            ?: throw IOException("Could not open the selected PDF destination")
                        output.use {
                            JournalPdf.write(it, title, subtitle, headers, rows) { page ->
                                context.getString(R.string.pdf_page, page)
                            }
                        }
                    }
                    model.notices.tryEmit(R.string.export_complete)
                } catch (_: IOException) {
                    model.notices.tryEmit(R.string.export_failed)
                }
            }
        }
    }
    val safeName = fileName.map { if (it.isLetterOrDigit() || it in "._-") it else '_' }
        .joinToString("").trim('_').take(90).ifBlank { "journal" }
    TextButton(onClick = { launcher.launch("$safeName.pdf") }, enabled = enabled) {
        Text(stringResource(R.string.export_pdf))
    }
}

private object JournalPdf {
    private const val PAGE_WIDTH = 842
    private const val PAGE_HEIGHT = 595
    private const val MARGIN = 32f
    private const val FIRST_COLUMN_WIDTH = 184f
    private const val COLUMNS_PER_PAGE = 8
    private const val ROWS_PER_PAGE = 17
    private const val HEADER_HEIGHT = 30f
    private const val ROW_HEIGHT = 23f
    private const val TABLE_TOP = 96f

    fun write(
        output: OutputStream,
        title: String,
        subtitle: String,
        headers: List<String>,
        rows: List<List<String>>,
        pageLabel: (Int) -> String
    ) {
        require(headers.isNotEmpty())
        require(rows.all { it.size == headers.size })

        val columnPages = if (headers.size > 1) {
            (1 until headers.size).toList().chunked(COLUMNS_PER_PAGE)
        } else {
            listOf(emptyList())
        }
        val rowPages = if (rows.isEmpty()) listOf(emptyList()) else rows.chunked(ROWS_PER_PAGE)
        val document = PdfDocument()
        try {
            val pageCount = columnPages.size * rowPages.size
            var pageNumber = 0
            columnPages.forEach { extraColumns ->
                val visibleColumns = listOf(0) + extraColumns
                val selectedHeaders = visibleColumns.map(headers::get)
                val contentWidth = PAGE_WIDTH - MARGIN * 2
                val dataColumnWidth = if (selectedHeaders.size == 1) 0f
                else (contentWidth - FIRST_COLUMN_WIDTH) / (selectedHeaders.size - 1)

                rowPages.forEach { selectedRows ->
                    pageNumber++
                    val page = document.startPage(
                        PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
                    )
                    drawPage(
                        page.canvas, title, subtitle, selectedHeaders,
                        selectedRows.map { row -> visibleColumns.map(row::get) },
                        dataColumnWidth, pageLabel(pageNumber), pageNumber, pageCount
                    )
                    document.finishPage(page)
                }
            }
            document.writeTo(output)
        } finally {
            document.close()
        }
    }

    private fun drawPage(
        canvas: Canvas,
        title: String,
        subtitle: String,
        headers: List<String>,
        rows: List<List<String>>,
        dataColumnWidth: Float,
        pageLabel: String,
        pageNumber: Int,
        pageCount: Int
    ) {
        val center = PAGE_WIDTH / 2f
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF20231F.toInt()
            textSize = 20f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        canvas.drawText(title, center, 39f, titlePaint)

        val detailPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF55584F.toInt()
            textSize = 11f
            textAlign = Paint.Align.CENTER
        }
        val clippedSubtitle = TextUtils.ellipsize(
            subtitle, detailPaint, PAGE_WIDTH - MARGIN * 2, TextUtils.TruncateAt.END
        ).toString()
        canvas.drawText(clippedSubtitle, center, 62f, detailPaint)

        var x = MARGIN
        headers.forEachIndexed { index, header ->
            val width = if (index == 0) PAGE_WIDTH - MARGIN * 2 -
                dataColumnWidth * (headers.size - 1) else dataColumnWidth
            drawCell(canvas, header, x, TABLE_TOP, width, HEADER_HEIGHT, header = true)
            x += width
        }

        rows.forEachIndexed { rowIndex, row ->
            x = MARGIN
            val y = TABLE_TOP + HEADER_HEIGHT + rowIndex * ROW_HEIGHT
            row.forEachIndexed { columnIndex, value ->
                val width = if (columnIndex == 0) PAGE_WIDTH - MARGIN * 2 -
                    dataColumnWidth * (headers.size - 1) else dataColumnWidth
                drawCell(canvas, value, x, y, width, ROW_HEIGHT, header = false, alternate = rowIndex % 2 == 1)
                x += width
            }
        }

        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF66665D.toInt()
            textSize = 9f
            textAlign = Paint.Align.RIGHT
        }
        canvas.drawText("$pageLabel · $pageNumber/$pageCount", PAGE_WIDTH - MARGIN, PAGE_HEIGHT - 18f, footerPaint)
    }

    private fun drawCell(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        header: Boolean,
        alternate: Boolean = false
    ) {
        val background = when {
            header -> 0xFFE5E9E1.toInt()
            alternate -> 0xFFF4F3EE.toInt()
            else -> 0xFFFFFFFF.toInt()
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = background
            style = Paint.Style.FILL
        }
        canvas.drawRect(RectF(x, y, x + width, y + height), fill)
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFD4D5CE.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 0.6f
        }
        canvas.drawRect(RectF(x, y, x + width, y + height), border)

        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF252620.toInt()
            textSize = if (header) 9f else 10f
            typeface = Typeface.create(
                Typeface.SANS_SERIF,
                if (header) Typeface.BOLD else Typeface.NORMAL
            )
        }
        val clipped = TextUtils.ellipsize(text, textPaint, (width - 12f).coerceAtLeast(1f),
            TextUtils.TruncateAt.END).toString()
        val baseline = y + height / 2f - (textPaint.ascent() + textPaint.descent()) / 2f
        canvas.save()
        canvas.clipRect(x + 6f, y, x + width - 6f, y + height)
        canvas.drawText(clipped, x + 6f, baseline, textPaint)
        canvas.restore()
    }
}
