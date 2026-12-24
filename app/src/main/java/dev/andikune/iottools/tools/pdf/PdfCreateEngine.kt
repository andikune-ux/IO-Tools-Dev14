package dev.andikune.iottools.tools.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.Xml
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
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipInputStream
import org.xmlpull.v1.XmlPullParser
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
    private val supportedText = setOf("txt", "csv", "rtf", "docx", "xlsx", "pptx")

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
                    ext in supportedText -> appendText(context, output, uri, name, ext, pageSize, landscape, margin)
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


    private fun extractRtfText(context: Context, uri: Uri, name: String): String {
        val raw = context.contentResolver.openInputStream(uri)
            ?.bufferedReader(Charsets.ISO_8859_1)?.use { it.readText() }
            ?: throw IllegalStateException("Dokumen '$name' tidak dapat dibaca.")
        require(raw.length <= 20_000_000) { "Dokumen '$name' terlalu besar." }
        val unicode = Regex("\\\\u(-?\\d+)\\??").replace(raw) { match ->
            match.groupValues[1].toIntOrNull()?.let { it.toChar().toString() } ?: ""
        }
        return unicode
            .replace(Regex("\\\\'[0-9a-fA-F]{2}")) { it.value.substring(2).toInt(16).toChar().toString() }
            .replace(Regex("\\\\(par|line)\\b ?"), "\n")
            .replace(Regex("\\\\tab\\b ?"), "\t")
            .replace(Regex("\\\\[a-zA-Z]+-?\\d* ?"), "")
            .replace(Regex("\\\\([{}\\\\])"), "$1")
            .replace("{", "")
            .replace("}", "")
            .trim()
    }

    private fun extractOfficeText(context: Context, uri: Uri, extension: String, name: String): String {
        val entries = linkedMapOf<String, ByteArray>()
        var totalBytes = 0L
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Dokumen '$name' tidak dapat dibaca.")
        input.use { source ->
            ZipInputStream(source).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val relevant = when (extension) {
                        "docx" -> entry.name == "word/document.xml"
                        "xlsx" -> entry.name == "xl/sharedStrings.xml" ||
                            Regex("xl/worksheets/sheet\\d+\\.xml").matches(entry.name)
                        "pptx" -> Regex("ppt/slides/slide\\d+\\.xml").matches(entry.name)
                        else -> false
                    }
                    if (relevant && !entry.isDirectory) {
                        val bytes = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = zip.read(buffer)
                            if (count < 0) break
                            totalBytes += count
                            require(totalBytes <= 20L * 1024L * 1024L) {
                                "Konten dokumen '$name' terlalu besar untuk diproses."
                            }
                            bytes.write(buffer, 0, count)
                        }
                        entries[entry.name] = bytes.toByteArray()
                    }
                    zip.closeEntry()
                }
            }
        }
        require(entries.isNotEmpty()) { "Struktur dokumen '$name' tidak valid atau tidak didukung." }
        return when (extension) {
            "docx" -> xmlText(entries["word/document.xml"]!!)
            "pptx" -> entries.entries
                .filter { it.key.startsWith("ppt/slides/") }
                .sortedBy { it.key.substringAfterLast("slide").substringBefore(".").toIntOrNull() ?: Int.MAX_VALUE }
                .mapIndexed { index, entry -> "Slide " + (index + 1) + "\n" + xmlText(entry.value) }
                .joinToString("\n\n")
            "xlsx" -> extractXlsxText(entries)
            else -> ""
        }
    }

    private fun xmlText(bytes: ByteArray): String {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(bytes.inputStream(), StandardCharsets.UTF_8.name())
        val result = StringBuilder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "t") {
                val value = parser.nextText()
                if (value.isNotBlank()) {
                    if (result.isNotEmpty()) result.append(' ')
                    result.append(value)
                }
            } else if (event == XmlPullParser.END_TAG && parser.name == "p") {
                result.append('\n')
            }
            event = parser.next()
        }
        return result.toString().trim()
    }

    private fun extractXlsxText(entries: Map<String, ByteArray>): String {
        val shared = entries["xl/sharedStrings.xml"]?.let { bytes ->
            val values = mutableListOf<String>()
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            parser.setInput(bytes.inputStream(), StandardCharsets.UTF_8.name())
            var inString = false
            var current = StringBuilder()
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "si") {
                    inString = true
                    current = StringBuilder()
                } else if (event == XmlPullParser.START_TAG && parser.name == "t" && inString) {
                    current.append(parser.nextText())
                } else if (event == XmlPullParser.END_TAG && parser.name == "si") {
                    values.add(current.toString())
                    inString = false
                }
                event = parser.next()
            }
            values
        } ?: emptyList()
        val sheets = entries.entries
            .filter { it.key.startsWith("xl/worksheets/") }
            .sortedBy { it.key.substringAfterLast("sheet").substringBefore(".").toIntOrNull() ?: Int.MAX_VALUE }
        return sheets.mapIndexed { sheetIndex, entry ->
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            parser.setInput(entry.value.inputStream(), StandardCharsets.UTF_8.name())
            val rows = mutableListOf<String>()
            var row = mutableListOf<String>()
            var cellType = ""
            var cellValue = ""
            var inValue = false
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "row" -> row = mutableListOf()
                        "c" -> {
                            cellType = parser.getAttributeValue(null, "t").orEmpty()
                            cellValue = ""
                        }
                        "v", "t" -> if (cellType == "inlineStr" || parser.name == "v") inValue = true
                    }
                    XmlPullParser.TEXT -> if (inValue) cellValue += parser.text
                    XmlPullParser.END_TAG -> when (parser.name) {
                        "v", "t" -> inValue = false
                        "c" -> {
                            val value = if (cellType == "s") shared.getOrNull(cellValue.toIntOrNull() ?: -1).orEmpty() else cellValue
                            row.add(value)
                            cellType = ""
                            cellValue = ""
                        }
                        "row" -> if (row.any { it.isNotBlank() }) rows.add(row.joinToString("\t"))
                    }
                }
                event = parser.next()
            }
            if (rows.isEmpty()) "" else "Sheet " + (sheetIndex + 1) + "\n" + rows.joinToString("\n")
        }.filter { it.isNotBlank() }.joinToString("\n\n")
    }

    private fun appendText(
        context: Context,
        target: PDDocument,
        uri: Uri,
        name: String,
        extension: String,
        pageSize: String,
        landscape: Boolean,
        marginOption: Int
    ) {
        val content = when (extension) {
            "docx", "xlsx", "pptx" -> extractOfficeText(context, uri, extension, name)
            "rtf" -> extractRtfText(context, uri, name)
            else -> context.contentResolver.openInputStream(uri)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: throw IllegalStateException("Dokumen '$name' tidak dapat dibaca.")
        }
        require(content.isNotBlank()) { "Dokumen '$name' kosong atau tidak memiliki teks yang dapat diekstrak." }
        require(content.length <= 2_000_000) { "Dokumen '$name' terlalu besar untuk konversi teks." }
        val normalized = content.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val pageBox = pageRectangle(pageSize, landscape)
        val margin = marginPoints(marginOption)
        val usableWidth = pageBox.width - margin * 2
        val maxChars = (usableWidth / 5.4f).toInt().coerceIn(30, 150)
        val wrapped = normalized.lines().flatMap { line ->
            val displayLine = if (extension == "csv" || extension == "xlsx") line.replace("\t", "  |  ") else line
            if (displayLine.isEmpty()) listOf("") else displayLine.chunked(maxChars)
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
