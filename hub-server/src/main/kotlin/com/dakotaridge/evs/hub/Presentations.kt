package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Presentation
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.jvm.javaio.copyTo
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import org.slf4j.LoggerFactory
import java.awt.image.BufferedImage
import java.io.File
import java.security.SecureRandom
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

/**
 * Presentations for client meetings: a PDF (drawings, renderings, material boards) or a set
 * of images, uploaded on the admin page and shown a page at a time, paged from the tablet.
 * A PDF's pages are turned into images once, on upload, so a box only ever shows a picture.
 * Files live in [dir] (media/decks, served to the screens at /media/decks/...): a folder per
 * presentation, and decks.json beside them.
 */
class Presentations(private val dir: File) {
    @Serializable
    data class Deck(
        val id: String,
        val name: String,
        /** Its pages, in order: file names in the deck's folder. */
        val files: List<String>,
        val addedAt: Long,
        /** "pdf" or "images". */
        val kind: String = "images",
    ) {
        val info: Presentation get() = Presentation(id, name, files.size)
        /** Page [page] (from 1, kept in range) as the screens get it. */
        fun slide(page: Int): MediaSource.Slide {
            val p = page.coerceIn(1, files.size.coerceAtLeast(1))
            return MediaSource.Slide(id, p, files.size, "decks/$id/${files.getOrElse(p - 1) { "" }}", name)
        }
    }

    class Rejected(message: String) : Exception(message)

    private val log = LoggerFactory.getLogger("evs-decks")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val meta = File(dir, "decks.json")
    private val random = SecureRandom()
    /** Called with the new list after every change (the tablets' list follows it). */
    var onChange: ((List<Presentation>) -> Unit)? = null

    private var decks: List<Deck> = runCatching {
        json.decodeFromString(ListSerializer(Deck.serializer()), meta.readText())
    }.getOrDefault(emptyList())

    @Synchronized fun list(): List<Deck> = decks.filter { it.files.isNotEmpty() }
    @Synchronized fun get(id: String): Deck? = decks.firstOrNull { it.id == id }
    fun infos(): List<Presentation> = list().map { it.info }
    fun bytes(d: Deck): Long = File(dir, d.id).listFiles()?.sumOf { it.length() } ?: 0

    /**
     * A PDF: each page becomes an image sized for the screens. Blocking (a large set of
     * drawings takes a while): call off the main thread. Throws [Rejected].
     */
    suspend fun addPdf(fileName: String, length: Long?, body: ByteReadChannel): Deck {
        if (length != null && length > MAX_PDF_BYTES) throw Rejected("That PDF is over ${MAX_PDF_BYTES / MB} MB")
        roomFor(length)
        val id = newId()
        val folder = File(dir, id).apply { mkdirs() }
        val part = File(dir, "$id.pdf.part")
        try {
            part.outputStream().use { out -> LimitedOutput(out, MAX_PDF_BYTES).use { body.copyTo(it) } }
            if (part.length() == 0L) throw Rejected("The file is empty")
            val files = renderPdf(part, folder)
            val deck = Deck(id, VideoLibrary.titleFrom(fileName), files, System.currentTimeMillis(), "pdf")
            synchronized(this) { decks = decks + deck; save() }
            changed()
            return deck
        } catch (e: LimitedOutput.TooBig) {
            folder.deleteRecursively(); throw Rejected("That PDF is over ${MAX_PDF_BYTES / MB} MB")
        } catch (e: Rejected) {
            folder.deleteRecursively(); throw e
        } catch (e: Exception) {
            folder.deleteRecursively()
            log.warn("Couldn't read {}", fileName, e)
            throw Rejected("Couldn't read that PDF (${e.message ?: e.javaClass.simpleName})")
        } finally {
            part.delete()
        }
    }

    /** An image: a new presentation ([deckId] null) or the next page of [deckId]. */
    suspend fun addImage(deckId: String?, contentType: String, fileName: String, length: Long?, body: ByteReadChannel): Deck {
        val type = contentType.substringBefore(';').trim().lowercase()
        val ext = imageTypes[type] ?: throw Rejected("PDF, JPEG, PNG or WebP only")
        if (length != null && length > MAX_IMAGE_BYTES) throw Rejected("That image is over ${MAX_IMAGE_BYTES / MB} MB")
        roomFor(length)
        val existing = deckId?.let { get(it) ?: throw Rejected("That presentation is gone") }
        if (existing != null && existing.files.size >= MAX_PAGES) throw Rejected("A presentation can have $MAX_PAGES pages at most")
        val id = existing?.id ?: newId()
        val folder = File(dir, id).apply { mkdirs() }
        val name = "${newId()}.$ext"
        val part = File(folder, "$name.part")
        try {
            part.outputStream().use { out -> LimitedOutput(out, MAX_IMAGE_BYTES).use { body.copyTo(it) } }
            if (part.length() == 0L) throw Rejected("The file is empty")
            if (!part.renameTo(File(folder, name))) throw Rejected("Couldn't save the file")
        } catch (e: LimitedOutput.TooBig) {
            throw Rejected("That image is over ${MAX_IMAGE_BYTES / MB} MB")
        } finally {
            part.delete()
        }
        val deck = synchronized(this) {
            val now = decks.firstOrNull { it.id == id }
            val deck = now?.copy(files = now.files + name)
                ?: Deck(id, VideoLibrary.titleFrom(fileName), listOf(name), System.currentTimeMillis(), "images")
            decks = if (now == null) decks + deck else decks.map { if (it.id == id) deck else it }
            save()
            deck
        }
        changed()
        return deck
    }

    fun rename(id: String, name: String): Boolean = update(id) { it.copy(name = name.trim().take(80).ifEmpty { it.name }) }

    /** Moves a presentation up (-1) or down (+1) in the list. */
    fun move(id: String, by: Int): Boolean {
        synchronized(this) {
            val i = decks.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return false
            val j = (i + by).coerceIn(0, decks.size - 1)
            decks = decks.toMutableList().apply { add(j, removeAt(i)) }
            save()
        }
        changed(); return true
    }

    fun delete(id: String): Deck? {
        val d = synchronized(this) {
            val d = decks.firstOrNull { it.id == id } ?: return null
            File(dir, d.id).deleteRecursively()
            decks = decks - d; save()
            d
        }
        changed(); return d
    }

    private fun update(id: String, change: (Deck) -> Deck): Boolean {
        synchronized(this) {
            if (decks.none { it.id == id }) return false
            decks = decks.map { if (it.id == id) change(it) else it }
            save()
        }
        changed(); return true
    }

    /** Write decks.json (holding the lock). */
    private fun save() {
        dir.mkdirs()
        val t = File(dir, "decks.json.tmp")
        t.writeText(json.encodeToString(ListSerializer(Deck.serializer()), decks))
        t.renameTo(meta)
    }

    /** Tell the tablets (never holding the lock: the fleet looks slides up here). */
    private fun changed() { runCatching { onChange?.invoke(infos()) } }

    private fun roomFor(length: Long?) {
        dir.mkdirs()
        if (dir.usableSpace - (length ?: 0) * 3 < 2 * GB) throw Rejected("Not enough space left on the hub")
    }

    private fun newId() = ByteArray(6).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    companion object {
        private const val MB = 1024L * 1024
        private const val GB = 1024 * MB
        const val MAX_PDF_BYTES = 500 * MB
        const val MAX_IMAGE_BYTES = 50 * MB
        const val MAX_PAGES = 300
        /** Pages are drawn to fit this (a 4K screen's picture is drawn at this size anyway). */
        const val PAGE_W = 2560
        const val PAGE_H = 1440
        val imageTypes = mapOf("image/jpeg" to "jpg", "image/png" to "png", "image/webp" to "webp")

        /** Every page of [pdf] as a JPEG in [into]; returns the file names in order. */
        fun renderPdf(pdf: File, into: File): List<String> {
            System.setProperty("java.awt.headless", "true")
            val doc = try { Loader.loadPDF(pdf) } catch (e: InvalidPasswordException) {
                throw Rejected("That PDF has a password: save a copy without one")
            }
            return doc.use {
                val n = doc.numberOfPages
                if (n == 0) throw Rejected("That PDF has no pages")
                if (n > MAX_PAGES) throw Rejected("That PDF has $n pages: $MAX_PAGES at most")
                val renderer = PDFRenderer(doc)
                (0 until n).map { i ->
                    val page = doc.getPage(i)
                    val box = page.cropBox
                    val turned = page.rotation % 180 != 0
                    val w = (if (turned) box.height else box.width).coerceAtLeast(1f)
                    val h = (if (turned) box.width else box.height).coerceAtLeast(1f)
                    // Points are 1/72 inch: the DPI that makes the page fill PAGE_W x PAGE_H.
                    val dpi = (72f * minOf(PAGE_W / w, PAGE_H / h)).coerceIn(24f, 600f)
                    val image = renderer.renderImageWithDPI(i, dpi, ImageType.RGB)
                    val name = "page-${i + 1}.jpg"
                    writeJpeg(image, File(into, name))
                    name
                }
            }
        }

        private fun writeJpeg(image: BufferedImage, file: File) {
            val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
            try {
                ImageIO.createImageOutputStream(file).use { out ->
                    writer.output = out
                    val param = writer.defaultWriteParam.apply { compressionMode = ImageWriteParam.MODE_EXPLICIT; compressionQuality = 0.88f }
                    writer.write(null, IIOImage(image, null, null), param)
                }
            } finally {
                writer.dispose()
            }
        }
    }
}
