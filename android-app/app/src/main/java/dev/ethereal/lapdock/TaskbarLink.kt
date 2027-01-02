package dev.ethereal.lapdock

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import java.util.Base64

data class TaskbarLink(
    val kind: Kind,
    val label: String,
    val uri: String,
) {
    enum class Kind {
        FOLDER,
        FILE,
    }
}

object TaskbarLinkCodec {
    private const val SEP = "\t"
    private const val FALLBACK_FOLDER_LABEL = "フォルダ"
    private const val FALLBACK_FILE_LABEL = "ファイル"

    fun parse(raw: String?): List<TaskbarLink> {
        if (raw.isNullOrBlank()) return emptyList()
        val seen = LinkedHashSet<String>()
        val result = ArrayList<TaskbarLink>()
        for (line in raw.split('\n')) {
            if (line.isBlank()) continue
            val parts = line.split(SEP)
            if (parts.size != 3) continue
            val kind = runCatching { TaskbarLink.Kind.valueOf(parts[0].trim()) }.getOrNull() ?: continue
            val uri = parts[2].trim()
            if (uri.isEmpty() || !seen.add(uri)) continue
            val label = runCatching {
                String(Base64.getDecoder().decode(parts[1]), Charsets.UTF_8)
            }.getOrNull().takeUnless { it.isNullOrBlank() } ?: fallbackLabel(kind)
            result.add(TaskbarLink(kind, label, uri))
        }
        return result
    }

    fun serialize(links: List<TaskbarLink>): String =
        links.joinToString("\n") { link ->
            val encoded = Base64.getEncoder().encodeToString(link.label.toByteArray(Charsets.UTF_8))
            "${link.kind.name}$SEP$encoded$SEP${link.uri}"
        }

    fun addLink(current: List<TaskbarLink>, link: TaskbarLink): List<TaskbarLink> {
        if (current.any { it.uri == link.uri }) {
            return current.map { if (it.uri == link.uri) link else it }
        }
        return current + link
    }

    fun removeLink(current: List<TaskbarLink>, uri: String): List<TaskbarLink> =
        current.filterNot { it.uri == uri }

    private fun fallbackLabel(kind: TaskbarLink.Kind): String =
        if (kind == TaskbarLink.Kind.FOLDER) FALLBACK_FOLDER_LABEL else FALLBACK_FILE_LABEL
}

object TaskbarLinkResolver {
    fun directoryMime(): String = "vnd.android.document/directory"

    fun resolveLabel(context: Context, uri: Uri, kind: TaskbarLink.Kind): String {
        val queried = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cur ->
                if (cur.moveToFirst()) cur.getString(0) else null
            }
        }.getOrNull()?.trim()
        if (!queried.isNullOrEmpty()) return queried
        val seg = runCatching { Uri.decode(uri.lastPathSegment.orEmpty()) }.getOrDefault("")
        val afterColon = seg.substringAfterLast(':').trim()
        val candidate = afterColon.substringAfterLast('/').trim().ifEmpty {
            seg.substringAfterLast('/').trim()
        }
        return candidate.ifEmpty {
            if (kind == TaskbarLink.Kind.FOLDER) "フォルダ" else "ファイル"
        }
    }
}