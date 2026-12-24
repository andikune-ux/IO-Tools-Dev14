package dev.andikune.iottools.tools.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.rendering.PDFRenderer
import dev.andikune.iottools.tools.common.MediaStoreSaver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.min

/**
 * Local PDF creator. Existing PDF pages are imported without rasterizing them.
 * Image and text sources are converted to newly generated pages.
 */
object PdfCreateEngine {
    private const val MAX_INPUTS = 50
    private const val MAX_IMAGE_PIXELS = 24_000_000L
    private const val MAX_OUTPUT_PAGES = 1000
    private const val PAGE_MARGIN_DEFAULT = 36f
    private const val LINE_HEIGHT = 14f
    private val supportedImages = setOf("jpg", "jpeg", "png", "webp", "bmp")
    private val supportedText = setOf("txt", "csv")

    internal fun supportedExtension(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext == "pdf" || ext in supportedImages || ext in supportedText
    }

    suspend fun create(
        context: Context,
        sources: List<Uri>,
        outputName: String,
        pageSize: String = "A4",
        landscape: Boolean = false,
        margin: Int = 1,
        onProgress: (Int) -> Unit = {}
    ): Uri = withContext(Dispatchers.IO) {
        require(sources.isNotEmpty()) { "Tambahkan minimal satu file." }
        require(sources.size <= MAX_INPUTS) { "Maksimal $MAX_INPUTS file dalam satu proses." }
        if (!initialized) synchronized(this@PdfCreateEngine) {
            if (!initialized) {
                PDFBoxResourceLoader.init(context.applicationContext)
                initialized = true
            }
        }
        val output = PDDocument(
            MemoryUsageSetting.setupMixed(8L * 1024L * 1024L).setTempDir(context.cacheDir)
        )
        try {
            sources.forEachIndexed { index, uri ->
                currentCoroutineContext().ensureActive()
                val name = MediaStoreSaver.displayName(context, uri) ?: uri.lastPathSegment.orEmpty()
                val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                require(supportedExtension(name)) { "Format file '$name' belum didukung." }
                when {
                    ext == "pdf" -> importPdf(context, output, uri)
                    ext in supportedImages -> appendImage(context, output, uri, name, pageSize, landscape, margin)
                    ext in supportedText -> appendText(context, output, uri, name, ext == "csv", pageSize, landscape, margin)
                }
                require(output.numberOfPages <= MAX_OUTPUT_PAGES) {
                    "PDF hasil melebihi batas $MAX_OUTPUT_PAGES halaman."
                }
                val progress = ((index + 1) * 85 / sources.size).coerceIn(1, 85)
                withContext(Dispatchers.Main) { onProgress(progress) }
            }
            require(output.numberOfPages > 0) { "Tidak ada halaman yang dapat dibuat." }
            currentCoroutineContext().ensureActive()
            val safeName = MediaStoreSaver.sanitizeFileName(
                if (outputName.endsWith(".pdf", true)) outputName else "$outputName.pdf",
                "Dokumen_Baru.pdf"
            )
            val temp = File.createTempFile("pdf_create_", ".pdf", context.cacheDir)
            try {
                FileOutputStream(temp).use { output.save(it) }
                withContext(Dispatchers.Main) { onProgress(92) }
                val saved = temp.inputStream().use { input ->
                    MediaStoreSaver.saveStream(
                        context, safeName, "application/pdf", input, "IO Tools/PDF Tools"
                    )
                } ?: throw IllegalStateException("Gagal menyimpan PDF ke folder Download/IO Tools/PDF Tools.")
                withContext(Dispatchers.Main) { onProgress(100) }
                saved
            } finally {
                temp.delete()
            }
        } finally {
            output.close()
        }
    }

    suspend fun createFromEditor(
        context: Context,
        text: String,
        images: List<Uri>,
        outputName: String,
        pageSize: String = "A4",
        landscape: Boolean = false,
        margin: Int = 1,
        onProgress: (Int) -> Unit = {}
    ): Uri = withContext(Dispatchers.IO) {
        require(text.isNotBlank() || images.isNotEmpty()) { "Tulis teks atau tambahkan minimal satu foto." }
        require(images.size <= MAX_INPUTS) { "Maksimal $MAX_INPUTS foto." }
        if (!initialized) synchronized(this@PdfCreateEngine) {
            if (!initialized) {
                PDFBoxResourceLoader.init(context.applicationContext)
                initialized = true
            }
        }
        PDDocument(MemoryUsageSetting.setupMixed(8L * 1024L * 1024L).setTempDir(context.cacheDir)).use { output ->
            if (text.isNotBlank()) appendEditorText(output, text, pageSize, landscape, margin)
            images.forEachIndexed { index, uri ->
                currentCoroutineContext().ensureActive()
                val name = MediaStoreSaver.displayName(context, uri) ?: "Foto"
                val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                require(ext in supportedImages) { "Format foto '$name' belum didukung." }
                appendImage(context, output, uri, name, pageSize, landscape, margin)
                withContext(Dispatchers.Main) {
                    onProgress(((index + 1) * 85 / images.size.coerceAtLeast(1)).coerceIn(1, 85))
                }
            }
            require(output.numberOfPages in 1..MAX_OUTPUT_PAGES) { "Jumlah halaman PDF tidak valid." }
            currentCoroutineContext().ensureActive()
            val safeName = MediaStoreSaver.sanitizeFileName(
                if (outputName.endsWith(".pdf", true)) outputName else "$outputName.pdf",
                "Dokumen_Baru.pdf"
            )
            val temp = File.createTempFile("pdf_editor_", ".pdf", context.cacheDir)
            try {
                FileOutputStream(temp).use { output.save(it) }
                withContext(Dispatchers.Main) { onProgress(92) }
                val saved = temp.inputStream().use { input ->
                    MediaStoreSaver.saveStream(context, safeName, "application/pdf", input, "IO Tools/PDF Tools")
                } ?: throw IllegalStateException("Gagal menyimpan PDF ke folder Download/IO Tools/PDF Tools.")
                withContext(Dispatchers.Main) { onProgress(100) }
                saved
            } finally {
                temp.delete()
            }
        }
    }

    private fun appendEditorText(
        target: PDDocument,
        content: String,
        pageSize: String,
        landscape: Boolean,
        marginOption: Int
    ) {
        require(content.length <= 500_000) { "Teks terlalu panjang (maksimal 500.000 karakter)." }
        val normalized = content.replace("\r\n", "\n").replace('\r', '\n')
        val pageBox = pageRectangle(pageSize, landscape)
        val margin = marginPoints(marginOption)
        val maxChars = ((pageBox.width - margin * 2) / 5.4f).toInt().coerceIn(30, 150)
        val lines = normalized.lines().flatMap { line ->
            if (line.isEmpty()) listOf("") else line.chunked(maxChars)
        }
        val perPage = ((pageBox.height - margin * 2) / LINE_HEIGHT).toInt().coerceAtLeast(1)
        var cursor = 0
        while (cursor < lines.size) {
            val page = PDPage(pageBox)
            target.addPage(page)
            PDPageContentStream(target, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 10f)
                stream.setLeading(LINE_HEIGHT)
                stream.newLineAtOffset(margin, pageBox.height - margin)
                var count = 0
                while (cursor < lines.size && count < perPage) {
                    val safe = lines[cursor].map { if (it.code in 32..255) it else '?' }.joinToString("")
                    stream.showText(safe)
                    stream.newLine()
                    cursor++
                    count++
                }
                stream.endText()
            }
        }
    }

    suspend fun renderFirstPage(context: Context, uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        val input = context.contentResolver.openInputStream(uri) ?: return@withContext null
        input.use { stream ->
            PDDocument.load(
                stream,
                MemoryUsageSetting.setupMixed(4L * 1024L * 1024L).setTempDir(context.cacheDir)
            ).use { document ->
                if (document.numberOfPages == 0) return@use null
                PDFRenderer(document).renderImage(0, 0.65f)
            }
        }
    }

    @Volatile private var initialized = false

    private fun pageRectangle(pageSize: String, landscape: Boolean): PDRectangle {
        val base = when (pageSize.uppercase(Locale.ROOT)) {
            "A5" -> PDRectangle.A5
            "LETTER" -> PDRectangle.LETTER
            "LEGAL" -> PDRectangle.LEGAL
            else -> PDRectangle.A4
        }
        return if (landscape) PDRectangle(base.height, base.width) else base
    }

    private fun marginPoints(margin: Int): Float = when (margin) {
        0 -> 0f
        2 -> 54f
        else -> PAGE_MARGIN_DEFAULT
    }

    private fun importPdf(context: Context, target: PDDocument, uri: Uri) {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("PDF tidak dapat dibaca.")
        input.use {
            PDDocument.load(
                it,
                MemoryUsageSetting.setupMixed(8L * 1024L * 1024L).setTempDir(context.cacheDir)
            ).use { source ->
                require(source.numberOfPages > 0) { "PDF sumber tidak memiliki halaman." }
                for (page in source.pages) target.importPage(page)
            }
        }
    }

    private fun appendImage(
        context: Context,
        target: PDDocument,
        uri: Uri,
        name: String,
        pageSize: String,
        landscape: Boolean,
        marginOption: Int
    ) {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsInput = resolver.openInputStream(uri)
            ?: throw IllegalStateException("Gambar '$name' tidak dapat dibaca.")
        boundsInput.use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Gambar '$name' rusak." }
        val pixels = bounds.outWidth.toLong() * bounds.outHeight.toLong()
        require(pixels <= MAX_IMAGE_PIXELS) {
            "Gambar '$name' terlalu besar untuk diproses dengan aman (maksimal 24 MP)."
        }
        val sample = if (pixels > 12_000_000L) {
            kotlin.math.ceil(kotlin.math.sqrt(pixels / 12_000_000.0)).toInt().coerceAtLeast(1)
        } else 1
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IllegalStateException("Gagal memuat gambar '$name'.")
        val bitmap = applyExifOrientation(context, uri, decoded)
        if (bitmap !== decoded) decoded.recycle()
        try {
            val page = PDPage(pageRectangle(pageSize, landscape))
            target.addPage(page)
            val image = LosslessFactory.createFromImage(target, bitmap)
            val box = page.mediaBox
            val margin = marginPoints(marginOption)
            val availableWidth = (box.width - margin * 2).coerceAtLeast(1f)
            val availableHeight = (box.height - margin * 2).coerceAtLeast(1f)
            val scale = min(availableWidth / bitmap.width, availableHeight / bitmap.height)
            val width = bitmap.width * scale
            val height = bitmap.height * scale
            val x = (box.width - width) / 2f
            val y = (box.height - height) / 2f
            PDPageContentStream(target, page).use { it.drawImage(image, x, y, width, height) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun applyExifOrientation(context: Context, uri: Uri, source: Bitmap): Bitmap {
        val orientation = runCatching {
            context.contentResolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
            ) } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { postRotate(90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_TRANSVERSE -> { postRotate(270f); postScale(-1f, 1f) }
            }
        }
        if (matrix.isIdentity) return source
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    private fun appendText(
        context: Context,
        target: PDDocument,
        uri: Uri,
        name: String,
        csv: Boolean,
        pageSize: String,
        landscape: Boolean,
        marginOption: Int
    ) {
        val content = context.contentResolver.openInputStream(uri)
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: throw IllegalStateException("Dokumen '$name' tidak dapat dibaca.")
        require(content.isNotBlank()) { "Dokumen '$name' kosong." }
        require(content.length <= 2_000_000) { "Dokumen '$name' terlalu besar untuk konversi teks." }
        val normalized = content.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val pageBox = pageRectangle(pageSize, landscape)
        val margin = marginPoints(marginOption)
        val usableWidth = pageBox.width - margin * 2
        val maxChars = (usableWidth / 5.4f).toInt().coerceIn(30, 150)
        val wrapped = normalized.lines().flatMap { line ->
            if (csv) line.replace(",", "  |  ").chunked(maxChars)
            else if (line.isEmpty()) listOf("") else line.chunked(maxChars)
        }
        var cursor = 0
        val linesPerPage = ((pageBox.height - margin * 2) / LINE_HEIGHT).toInt().coerceAtLeast(1)
        while (cursor < wrapped.size) {
            val page = PDPage(pageBox)
            target.addPage(page)
            PDPageContentStream(target, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 10f)
                stream.setLeading(LINE_HEIGHT)
                stream.newLineAtOffset(margin, pageBox.height - margin)
                var count = 0
                while (cursor < wrapped.size && count < linesPerPage) {
                    val safe = wrapped[cursor].map {
                        if (it.code in 32..255) it else '?'
                    }.joinToString("")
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
