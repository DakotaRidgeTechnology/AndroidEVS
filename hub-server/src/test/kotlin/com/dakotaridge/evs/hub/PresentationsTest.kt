package com.dakotaridge.evs.hub

import com.dakotaridge.evs.protocol.MediaSource
import com.dakotaridge.evs.protocol.Message
import com.dakotaridge.evs.protocol.PlaybackState
import com.dakotaridge.evs.protocol.Target
import com.dakotaridge.evs.protocol.TvHello
import com.dakotaridge.evs.protocol.Welcome
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.runBlocking
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PresentationsTest {
    private val media = Files.createTempDirectory("media").toFile()
    private val decks = Presentations(File(media, "decks"))

    /** A drawing set: an A3 landscape sheet, a letter portrait page, a page turned 90°. */
    private fun pdf(): ByteArray {
        val out = ByteArrayOutputStream()
        PDDocument().use { doc ->
            val a3 = PDRectangle(PDRectangle.A3.height, PDRectangle.A3.width)
            for (size in listOf(a3, PDRectangle.LETTER, PDRectangle.LETTER)) {
                val page = PDPage(size)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { c -> c.addRect(20f, 20f, size.width - 40, size.height - 40); c.stroke() }
            }
            doc.getPage(2).rotation = 90
            doc.save(out)
        }
        return out.toByteArray()
    }

    private fun Presentations.Deck.page(n: Int) = ImageIO.read(File(media, "decks/$id/${files[n - 1]}"))

    @Test
    fun aPdfBecomesOnePictureAPageSizedForTheScreens() = runBlocking {
        val bytes = pdf()
        val d = decks.addPdf("Lake_house-drawings.pdf", bytes.size.toLong(), ByteReadChannel(bytes))
        assertEquals("Lake house drawings", d.name)
        assertEquals(3, d.files.size)
        val sheet = d.page(1)
        assertTrue(sheet.width in 1990..Presentations.PAGE_W && sheet.height <= Presentations.PAGE_H, "A3 landscape fills the width: ${sheet.width}x${sheet.height}")
        val portrait = d.page(2)
        assertTrue(portrait.height in 1430..Presentations.PAGE_H && portrait.width < portrait.height, "letter fills the height: ${portrait.width}x${portrait.height}")
        val turned = d.page(3)
        assertTrue(turned.width > turned.height, "a turned page is drawn turned")
        assertEquals(listOf(3), decks.infos().map { it.pages })
    }

    @Test
    fun imagesMakeAPresentationAPageAtATime() = runBlocking {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)
        val d = decks.addImage(null, "image/jpeg", "Kitchen render.jpg", 5, ByteReadChannel(jpeg))
        val d2 = decks.addImage(d.id, "image/png", "Bath.png", 5, ByteReadChannel(jpeg))
        assertEquals(d.id, d2.id)
        assertEquals(2, decks.get(d.id)!!.files.size)
        assertFailsWith<Presentations.Rejected> { decks.addImage(null, "image/gif", "x.gif", 5, ByteReadChannel(jpeg)) }
        assertFailsWith<Presentations.Rejected> {
            val notPdf = "hello".toByteArray()
            decks.addPdf("broken.pdf", notPdf.size.toLong(), ByteReadChannel(notPdf))
        }
        assertEquals(1, decks.list().size, "a bad upload leaves nothing behind")
        assertEquals(listOf(d.id), File(media, "decks").listFiles()!!.filter { it.isDirectory }.map { it.name })
    }

    @Test
    fun theTabletSaysWhichPageAndTheHubSaysWhereItIs() = runBlocking {
        val bytes = pdf()
        val d = decks.addPdf("Set.pdf", bytes.size.toLong(), ByteReadChannel(bytes))
        val fleet = Fleet().also { it.decks = decks }
        val got = mutableListOf<Message>()
        fleet.tvConnected(TvHello("t1", "onn", "1"), object : Peer { override fun send(message: Message) { got += message } })
        assertNull(fleet.handleControl(Message.SendContent(Target.All, MediaSource.Slide(d.id, 9), synced = false)))
        val slide = got.filterIsInstance<Message.Play>().last().source as MediaSource.Slide
        assertEquals(3, slide.page, "kept in range")
        assertEquals(3, slide.pages)
        assertEquals("decks/${d.id}/page-3.jpg", slide.path)
        assertTrue(File(media, slide.path).exists())
        assertTrue(fleet.handleControl(Message.SendContent(Target.All, MediaSource.Slide("nope", 1)))!!.contains("gone"))
    }
}

class WelcomesTest {
    private var now = 1_000_000L
    private val fleet = Fleet()
    private val got = HashMap<String, MutableList<Message>>()
    private val welcomes = Welcomes(Files.createTempFile("w", ".json").toFile().also { it.delete() }, fleet) { now }

    init {
        for (id in listOf("front", "conf")) {
            fleet.tvConnected(TvHello(id, "onn", "1"), object : Peer { override fun send(message: Message) { got.getOrPut(id) { mutableListOf() } += message } })
            fleet.statusReport(id, PlaybackState())
        }
    }

    private fun shown(id: String) = got[id].orEmpty().filterIsInstance<Message.ShowWelcome>().lastOrNull()

    @Test
    fun aWelcomeGoesUpOnTimeAndComesDown() {
        val w = welcomes.save(Welcome(text = " Welcome, the Johnson family ", subtitle = "", target = Target.Tv("front"),
            startAtMs = now + 60_000, endAtMs = now + 3_600_000))
        assertEquals("Welcome, the Johnson family", w.text)
        assertNull(w.subtitle)
        assertNull(shown("front"), "not yet")
        now += 60_000; welcomes.tick()
        assertEquals("Welcome, the Johnson family", shown("front")!!.text)
        assertNull(shown("conf"))
        val count = got["front"]!!.size
        welcomes.tick()
        assertEquals(count, got["front"]!!.size, "said once")
        // A screen that reconnects gets it again.
        fleet.tvConnected(TvHello("front", "onn", "1"), object : Peer { override fun send(message: Message) { got["front"]!! += message } })
        assertEquals("Welcome, the Johnson family", shown("front")!!.text)
        now += 3_600_000; welcomes.tick()
        assertNull(shown("front")!!.text, "taken down")
        assertTrue(welcomes.list().isEmpty(), "and forgotten")
    }

    @Test
    fun takenDownEarlyAndCheckedOnTheWayIn() {
        val w = welcomes.save(Welcome(text = "Hello", target = Target.All, endAtMs = now + 60_000))
        assertEquals("Hello", shown("conf")!!.text)
        welcomes.delete(w.id)
        assertNull(shown("conf")!!.text)
        assertFailsWith<IllegalArgumentException> { welcomes.save(Welcome(text = " ", target = Target.All, endAtMs = now + 1)) }
        assertFailsWith<IllegalArgumentException> { welcomes.save(Welcome(text = "Late", target = Target.All, endAtMs = now - 1)) }
        assertFailsWith<IllegalArgumentException> { welcomes.save(Welcome(text = "Long", target = Target.All, endAtMs = now + 25 * 3_600_000L)) }
    }
}
