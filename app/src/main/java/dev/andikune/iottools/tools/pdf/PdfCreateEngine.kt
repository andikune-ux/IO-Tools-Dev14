package dev.andikune.iottools.tools.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import dev.andikune.iottools.tools.common.MediaStoreSaver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.min

/**
 * Creates a single PDF from an ordered mixture of existing PDFs, images and plain text/CSV.
 * Unsupported formats are rejected explicitly; no network conversion is performed.
 */
object PdfCreateEngine {
    private const val MAX_INPUTS = 50
    private const val MAX_IMAGE_PIXELS = 24_000_000L
    private const val PAGE_MARGIN = 36f
    private const val LINE_HEIGHT = 14f
    private val supportedImages = setOf("jpg", "jpeg", "png", "webp", "bmp")
    private val supportedText = setOf("txt", "csv")

    internal fun supportedExtension(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext == "pdf" || ext in supportedImages || ext in supportedText
    }

    suspend fun create(context: Context, sources: List<Uri>, outputName: String): Uri =
        withContext(Dispatchers.IO) {
            require(sources.isNotEmpty()) { "Tambahkan minimal satu file." }
            require(sources.size <= MAX_INPUTS) { "Maksimal $MAX_INPUTS file dalam satu proses." }
            if (!initialized) synchronized(this@PdfCreateEngine) {
                if (!initialized) {
                    PDFBoxResourceLoader.init(context.applicationContext)
                    initialized = true
                }
            }
            val output = PDDocument(MemoryUsageSetting.setupMixed(8L * 1024L * 1024L).setTempDir(context.cacheDir))
            try {
                sources.forEachIndexed { index, uri ->
                    val name = MediaStoreSaver.displayName(context, uri) ?: uri.lastPathSegment.orEmpty()
                    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    require(supportedExtension(name)) { "Format file '$name' belum didukung." }
                    when {
                        ext == "pdf" -> importPdf(context, output, uri)
                        ext in supportedImages -> appendImage(context, output, uri, name)
                        ext in supportedText -> appendText(context, output, uri, name, ext == "csv")
                    }
                    require(output.numberOfPages <= 1000) { "PDF hasil melebihi batas 1.000 halaman." }
                }
                require(output.numberOfPages > 0) { "Tidak ada halaman yang dapat dibuat." }
                val safeName = MediaStoreSaver.sanitizeFileName(
                    if (outputName.endsWith(".pdf", true)) outputName else "$outputName.pdf",
                    "Dokumen_Baru.pdf"
                )
                val temp = File.createTempFile("pdf_create_", ".pdf", context.cacheDir)
                try {
                    FileOutputStream(temp).use { output.save(it) }
                    temp.inputStream().use { input ->
                        MediaStoreSaver.saveStream(context, safeName, "application/pdf", input, "IO Tools/PDF Tools")
                    } ?: throw IllegalStateException("Gagal menyimpan PDF ke folder Download.")
                } finally {
                    temp.delete()
                }
            } finally {
                output.close()
            }
        }

    @Volatile private var initialized = false

    private fun importPdf(context: Context, target: PDDocument, uri: Uri) {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("PDF tidak dapat dibaca.")
        input.use {
            PDDocument.load(it, MemoryUsageSetting.setupMixed(8L * 1024L * 1024L).setTempDir(context.cacheDir)).use { source ->
                require(source.numberOfPages > 0) { "PDF sumber tidak memiliki halaman." }
                for (page in source.pages) target.importPage(page)
            }
        }
    }

    private fun appendImage(context: Context, target: PDDocument, uri: Uri, name: String) {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsInput = resolver.openInputStream(uri)
            ?: throw IllegalStateException("Gambar '$name' tidak dapat dibaca.")
        boundsInput.use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Gambar '$name' rusak." }
        val pixels = bounds.outWidth.toLong() * bounds.outHeight.toLong()
        require(pixels <= MAX_IMAGE_PIXELS) { "Gambar '$name' terlalu besar untuk diproses dengan aman." }
        val sample = if (pixels > 12_000_000L) {
            kotlin.math.ceil(kotlin.math.sqrt(pixels / 12_000_000.0)).toInt().coerceAtLeast(1)
        } else 1
        val options = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.RGB_565 }
        val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IllegalStateException("Gagal memuat gambar '$name'.")
        try {
            val page = PDPage(PDRectangle.A4)
            target.addPage(page)
            val image = LosslessFactory.createFromImage(target, bitmap)
            val box = page.mediaBox
            val scale = min((box.width - PAGE_MARGIN * 2) / bitmap.width, (box.height - PAGE_MARGIN * 2) / bitmap.height)
            val width = bitmap.width * scale
            val height = bitmap.height * scale
            val x = (box.width - width) / 2f
            val y = (box.height - height) / 2f
            PDPageContentStream(target, page).use { it.drawImage(image, x, y, width, height) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun appendText(context: Context, target: PDDocument, uri: Uri, name: String, csv: Boolean) {
        val content = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: throw IllegalStateException("Dokumen '$name' tidak dapat dibaca.")
        require(content.isNotBlank()) { "Dokumen '$name' kosong." }
        require(content.length <= 2_000_000) { "Dokumen '$name' terlalu besar untuk konversi teks." }
        val normalized = content.replace("\r\n", "\n").replace('\r', '\n')
        val lines = if (csv) normalized.lines().map { it.replace(",", "  |  ") } else normalized.lines()
        val pageWidth = PDRectangle.A4.width
        val maxChars = 92
        val wrapped = lines.flatMap { line ->
            if (line.isEmpty()) listOf("") else line.chunked(maxChars)
        }
        var cursor = 0
        while (cursor < wrapped.size) {
            val page = PDPage(PDRectangle.A4)
            target.addPage(page)
            PDPageContentStream(target, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 10f)
                stream.setLeading(LINE_HEIGHT)
                stream.newLineAtOffset(PAGE_MARGIN, page.mediaBox.height - PAGE_MARGIN)
                var count = 0
                while (cursor < wrapped.size && count < ((page.mediaBox.height - PAGE_MARGIN * 2) / LINE_HEIGHT).toInt()) {
                    val safe = wrapped[cursor].map { if (it.code in 32..255) it else '?' }.joinToString("")
                    stream.showText(safe)
                    stream.newLine()
                    cursor++
                    count++
                }
                stream.endText()
            }
        }
    }
}
