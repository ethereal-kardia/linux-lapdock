package dev.ethereal.lapdock

import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class DesktopTask(
    val taskId: Int,
    val packageName: String,
    val activity: String,
    val bounds: WorkAreaRect,
    val windowingMode: Int,
    val focused: Boolean,
    val visible: Boolean,
)

data class DesktopState(
    val displayId: Int,
    val displayWidth: Int,
    val displayHeight: Int,
    val workArea: WorkAreaRect,
    val titleBarHeightPx: Int,
    val focusedTaskId: Int,
    val tasks: List<DesktopTask>,
)

class LapdockWindowMgrClient(
    private val baseUrl: String = "http://127.0.0.1:27190",
    private val hostBaseUrl: String = "http://127.0.0.1:27191",
) {
    companion object {
        const val ACTION_ETH_WINDOW_SNAP = "jp.kirin.ethereal.window.ACTION_SNAP_TASK"
    }

    fun fetchState(displayId: Int = -1): DesktopState? = runCatching {
        val path = if (displayId > 0) "/state?displayId=$displayId" else "/state"
        val body = request("GET", path, null) ?: return null
        val json = JSONObject(body)
        if (!json.optBoolean("ok", false)) return null
        val dw = json.optInt("displayWidth", 3840)
        val dh = json.optInt("displayHeight", 2400)
        val wa = json.optJSONObject("workArea")
        val workArea = if (wa != null) {
            WorkAreaRect(
                wa.optInt("left", 0),
                wa.optInt("top", 0),
                wa.optInt("right", dw),
                wa.optInt("bottom", dh),
            )
        } else {
            WorkAreaRect(0, 0, dw, dh)
        }
        val tasks = mutableListOf<DesktopTask>()
        val arr = json.optJSONArray("tasks")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val t = arr.optJSONObject(i) ?: continue
                val b = t.optJSONObject("bounds") ?: continue
                tasks.add(
                    DesktopTask(
                        taskId = t.optInt("taskId", -1),
                        packageName = t.optString("packageName", ""),
                        activity = t.optString("activity", ""),
                        bounds = WorkAreaRect(
                            b.optInt("left", 0),
                            b.optInt("top", 0),
                            b.optInt("right", 0),
                            b.optInt("bottom", 0),
                        ),
                        windowingMode = t.optInt("windowingMode", 0),
                        focused = t.optBoolean("focused", false),
                        visible = t.optBoolean("visible", false),
                    )
                )
            }
        }
        DesktopState(
            displayId = json.optInt("displayId", -1),
            displayWidth = dw,
            displayHeight = dh,
            workArea = workArea,
            titleBarHeightPx = json.optInt("titleBarHeightPx", 48),
            focusedTaskId = json.optInt("focusedTaskId", -1),
            tasks = tasks,
        )
    }.getOrNull()

    fun postWorkArea(displayId: Int, workArea: WorkAreaRect, titleBarHeightPx: Int): Boolean = runCatching {
        val payload = JSONObject()
            .put("displayId", displayId)
            .put("left", workArea.left)
            .put("top", workArea.top)
            .put("right", workArea.right)
            .put("bottom", workArea.bottom)
            .put("titleBarHeightPx", titleBarHeightPx)
            .toString()
        val body = request("POST", "/workarea", payload) ?: return false
        JSONObject(body).optBoolean("ok", false)
    }.getOrDefault(false)

    fun setAllowOverlayOnSettings(enabled: Boolean): Boolean = runCatching {
        val payload = JSONObject().put("enabled", enabled).toString()
        val body = request("POST", "/settings/overlay-on-settings", payload) ?: return false
        JSONObject(body).optBoolean("ok", false)
    }.getOrDefault(false)

    fun setHostNaturalScroll(enabled: Boolean): Boolean = runCatching {
        val payload = JSONObject().put("naturalScroll", enabled).toString()
        val body = requestUrl("POST", "$hostBaseUrl/host/settings", payload) ?: return false
        JSONObject(body).optBoolean("ok", false)
    }.getOrDefault(false)

    fun resizeTask(taskId: Int, bounds: WorkAreaRect): Boolean = runCatching {
        val payload = JSONObject()
            .put("taskId", taskId)
            .put("left", bounds.left)
            .put("top", bounds.top)
            .put("right", bounds.right)
            .put("bottom", bounds.bottom)
            .toString()
        val body = request("POST", "/task/resize", payload) ?: return false
        JSONObject(body).optBoolean("ok", false)
    }.getOrDefault(false)

    fun focusTask(taskId: Int): Boolean = postTaskId("/task/focus", taskId)

    fun minimizeTask(taskId: Int, homePackage: String? = null): Boolean = runCatching {
        val payload = JSONObject().put("taskId", taskId)
        if (!homePackage.isNullOrBlank()) {
            payload.put("homePackage", homePackage)
        }
        val body = request("POST", "/task/minimize", payload.toString()) ?: return false
        JSONObject(body).optBoolean("ok", false)
    }.getOrDefault(false)

    fun closeTask(taskId: Int): Boolean = postTaskId("/task/close", taskId)

    fun launchApp(packageName: String, displayId: Int, windowingMode: Int = 5): Boolean = runCatching {
        val payload = JSONObject()
            .put("packageName", packageName)
            .put("displayId", displayId)
            .put("windowingMode", windowingMode)
            .toString()
        val body = request("POST", "/task/launch", payload) ?: return false
        JSONObject(body).optBoolean("ok", false)
    }.getOrDefault(false)

    fun requestSnapViaEtherealWindow(
        context: Context,
        displayId: Int,
        taskId: Int,
        action: String,
    ) {
        val intent = Intent(ACTION_ETH_WINDOW_SNAP).apply {
            setPackage("jp.kirin.ethereal.window")
            putExtra("display_id", displayId)
            putExtra("task_id", taskId)
            putExtra("action", action)
        }
        context.sendBroadcast(intent)
    }

    private fun postTaskId(path: String, taskId: Int): Boolean = runCatching {
        val payload = JSONObject().put("taskId", taskId).toString()
        val body = request("POST", path, payload) ?: return false
        JSONObject(body).optBoolean("ok", false)
    }.getOrDefault(false)

    private fun request(method: String, path: String, jsonBody: String?): String? =
        requestUrl(method, baseUrl + path, jsonBody)

    private fun requestUrl(method: String, fullUrl: String, jsonBody: String?): String? {
        val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 400
            readTimeout = 800
            useCaches = false
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        return try {
            if (jsonBody != null) {
                conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            }
            if (conn.responseCode !in 200..299) return null
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}