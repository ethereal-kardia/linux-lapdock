package dev.ethereal.lapdock

import java.util.Base64

data class TaskbarToolbar(
    val kind: Kind,
    val title: String,
    val folderUri: String = "",
    val links: List<TaskbarLink> = emptyList(),
) {
    enum class Kind {
        FOLDER,
        LINKS,
    }
}

object TaskbarToolbarCodec {
    private const val PREFIX = "T|"

    fun parse(raw: String?): List<TaskbarToolbar> {
        if (raw.isNullOrBlank()) return emptyList()
        val result = ArrayList<TaskbarToolbar>()
        for (line in raw.split('\n')) {
            if (line.isBlank()) continue
            if (line.startsWith(PREFIX)) {
                val parts = line.split('|')
                if (parts.size < 2) continue
                val kind = runCatching { TaskbarToolbar.Kind.valueOf(parts[1].trim()) }.getOrNull() ?: continue
                val title = if (parts.size > 2) {
                    runCatching {
                        String(Base64.getDecoder().decode(parts[2]), Charsets.UTF_8)
                    }.getOrNull().orEmpty()
                } else {
                    ""
                }
                if (kind == TaskbarToolbar.Kind.FOLDER) {
                    val folderUri = parts.getOrNull(3)?.trim().orEmpty()
                    if (folderUri.isEmpty()) continue
                    result.add(TaskbarToolbar(kind, title, folderUri = folderUri))
                } else {
                    result.add(TaskbarToolbar(kind, title))
                }
            } else {
                val last = result.lastOrNull() ?: continue
                if (last.kind != TaskbarToolbar.Kind.LINKS) continue
                val parsed = TaskbarLinkCodec.parse(line)
                if (parsed.size == 1) {
                    result[result.size - 1] = last.copy(links = last.links + parsed[0])
                }
            }
        }
        return result
    }

    fun serialize(toolbars: List<TaskbarToolbar>): String {
        val sb = StringBuilder()
        toolbars.forEach { tb ->
            if (sb.isNotEmpty()) sb.append('\n')
            val encodedTitle = Base64.getEncoder().encodeToString(tb.title.toByteArray(Charsets.UTF_8))
            when (tb.kind) {
                TaskbarToolbar.Kind.FOLDER ->
                    sb.append("T|FOLDER|").append(encodedTitle).append('|').append(tb.folderUri)
                TaskbarToolbar.Kind.LINKS ->
                    sb.append("T|LINKS|").append(encodedTitle)
            }
            if (tb.kind == TaskbarToolbar.Kind.LINKS) {
                tb.links.forEach { link ->
                    sb.append('\n').append(TaskbarLinkCodec.serialize(listOf(link)))
                }
            }
        }
        return sb.toString()
    }
}