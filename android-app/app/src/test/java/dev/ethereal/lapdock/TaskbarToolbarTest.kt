package dev.ethereal.lapdock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskbarToolbarTest {

    @Test
    fun roundTrip_multipleToolbarsAndLinks() {
        val toolbars = listOf(
            TaskbarToolbar(TaskbarToolbar.Kind.FOLDER, "Documents", folderUri = "content://x/tree/primary%3ADocuments"),
            TaskbarToolbar(
                TaskbarToolbar.Kind.LINKS,
                "リンク1",
                links = listOf(
                    TaskbarLink(TaskbarLink.Kind.FILE, "ui2.xml", "content://x/document/primary%3Aui2.xml"),
                    TaskbarLink(TaskbarLink.Kind.FOLDER, "Download", "content://x/tree/primary%3ADownload"),
                ),
            ),
        )
        val round = TaskbarToolbarCodec.parse(TaskbarToolbarCodec.serialize(toolbars))
        assertEquals(toolbars, round)
    }

    @Test
    fun parse_nullOrBlank_returnsEmpty() {
        assertEquals(emptyList<TaskbarToolbar>(), TaskbarToolbarCodec.parse(null))
        assertEquals(emptyList<TaskbarToolbar>(), TaskbarToolbarCodec.parse(""))
    }

    @Test
    fun parse_skipsMalformedAndLinksWithoutParent() {
        val raw = listOf(
            "FOLDER\tAAAA\tcontent://orphan",
            "T|BOGUS|AAAA",
            "T|FOLDER|AAAA|content://x/tree/ok",
            "T|LINKS|",
            "FILE\t${java.util.Base64.getEncoder().encodeToString("a.txt".toByteArray())}\tcontent://x/doc/a",
        ).joinToString("\n")
        val parsed = TaskbarToolbarCodec.parse(raw)
        assertEquals(2, parsed.size)
        assertEquals(TaskbarToolbar.Kind.FOLDER, parsed[0].kind)
        assertEquals("content://x/tree/ok", parsed[0].folderUri)
        assertEquals(TaskbarToolbar.Kind.LINKS, parsed[1].kind)
        assertEquals("", parsed[1].title)
        assertEquals(1, parsed[1].links.size)
        assertEquals("a.txt", parsed[1].links[0].label)
    }

    @Test
    fun parse_folderWithoutUri_isSkipped() {
        val parsed = TaskbarToolbarCodec.parse("T|FOLDER|AAAA")
        assertTrue(parsed.isEmpty())
    }
}