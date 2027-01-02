package dev.ethereal.lapdock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskbarLinkTest {

    @Test
    fun roundTrip_preservesKindLabelAndUri() {
        val links = listOf(
            TaskbarLink(
                TaskbarLink.Kind.FOLDER,
                "Download",
                "content://com.android.externalstorage.documents/tree/primary%3ADownload",
            ),
            TaskbarLink(
                TaskbarLink.Kind.FILE,
                "レポート 2027\t改行\nあり.pdf",
                "content://com.android.externalstorage.documents/document/primary%3ADocuments%2Freport.pdf",
            ),
        )
        val encoded = TaskbarLinkCodec.serialize(links)
        assertEquals(links, TaskbarLinkCodec.parse(encoded))
    }

    @Test
    fun parse_nullOrBlank_returnsEmpty() {
        assertEquals(emptyList<TaskbarLink>(), TaskbarLinkCodec.parse(null))
        assertEquals(emptyList<TaskbarLink>(), TaskbarLinkCodec.parse(""))
        assertEquals(emptyList<TaskbarLink>(), TaskbarLinkCodec.parse("  \n \n"))
    }

    @Test
    fun parse_skipsMalformedAndDuplicateUris() {
        val pics = java.util.Base64.getEncoder().encodeToString("Pictures".toByteArray())
        val dup = java.util.Base64.getEncoder().encodeToString("dup".toByteArray())
        val encoded = listOf(
            "FOLDER\t$pics\tcontent://x/tree/a",
            "BOGUS\tAAAA\tcontent://x/tree/b",
            "FILE\tonly-two-parts",
            "FOLDER\tbad-base64!!!\tcontent://x/tree/c",
            "FILE\t$dup\tcontent://x/tree/a",
        ).joinToString("\n")
        val parsed = TaskbarLinkCodec.parse(encoded)
        assertEquals(2, parsed.size)
        assertEquals("Pictures", parsed[0].label)
        assertEquals(TaskbarLink.Kind.FOLDER, parsed[0].kind)
        assertEquals("content://x/tree/a", parsed[0].uri)
        assertEquals("フォルダ", parsed[1].label)
        assertEquals("content://x/tree/c", parsed[1].uri)
    }

    @Test
    fun addLink_appendsNewAndReplacesExistingInPlace() {
        val a = TaskbarLink(TaskbarLink.Kind.FOLDER, "A", "content://x/a")
        val b = TaskbarLink(TaskbarLink.Kind.FILE, "B", "content://x/b")
        assertEquals(listOf(a, b), TaskbarLinkCodec.addLink(listOf(a), b))
        val renamed = a.copy(label = "A2")
        assertEquals(listOf(renamed, b), TaskbarLinkCodec.addLink(listOf(a, b), renamed))
    }

    @Test
    fun removeLink_removesOnlyMatchingUri() {
        val a = TaskbarLink(TaskbarLink.Kind.FOLDER, "A", "content://x/a")
        val b = TaskbarLink(TaskbarLink.Kind.FILE, "B", "content://x/b")
        assertEquals(listOf(b), TaskbarLinkCodec.removeLink(listOf(a, b), "content://x/a"))
        assertTrue(TaskbarLinkCodec.removeLink(listOf(a), "content://nope").contains(a))
    }

    @Test
    fun serialize_emptyList_returnsEmptyString() {
        assertEquals("", TaskbarLinkCodec.serialize(emptyList()))
        assertEquals(emptyList<TaskbarLink>(), TaskbarLinkCodec.parse(""))
    }
}