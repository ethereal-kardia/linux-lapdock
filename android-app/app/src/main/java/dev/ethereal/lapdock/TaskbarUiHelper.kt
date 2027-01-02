package dev.ethereal.lapdock

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import kotlin.math.abs

object TaskbarUiHelper {

    fun resolveAppLabel(
        pm: PackageManager,
        pkg: String,
        cache: MutableMap<String, String>,
    ): String {
        cache[pkg]?.let { return it }
        val resolved = runCatching {
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString().trim()
        }.getOrNull().takeUnless { it.isNullOrEmpty() }
            ?: pkg.substringAfterLast('.')
        cache[pkg] = resolved
        return resolved
    }

    fun estimateItemLengthPx(
        showLabel: Boolean,
        isHorizontal: Boolean,
        dpToPx: (Int) -> Int,
    ): Int = if (isHorizontal) {
        dpToPx(if (showLabel) 130 else 44)
    } else {
        dpToPx(44)
    }

    fun createTaskbarItemView(
        ctx: Context,
        pm: PackageManager,
        pkg: String,
        label: String,
        task: DesktopTask?,
        pos: TaskbarPosition,
        showLabel: Boolean,
        isToolbarItem: Boolean,
        dpToPx: (Int) -> Int,
        pillDrawable: (Int, Int) -> GradientDrawable,
    ): FrameLayout {
        val isHorizontal = pos != TaskbarPosition.LEFT
        val itemHeightPx = dpToPx(38)
        val itemWidthPx = when {
            isHorizontal && showLabel -> dpToPx(if (isToolbarItem) 124 else 148)
            isHorizontal -> dpToPx(38)
            showLabel -> ViewGroup.LayoutParams.MATCH_PARENT
            else -> dpToPx(38)
        }
        val item = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(itemWidthPx, itemHeightPx).apply {
                if (isHorizontal) {
                    leftMargin = dpToPx(3)
                    rightMargin = dpToPx(3)
                } else {
                    topMargin = dpToPx(3)
                    bottomMargin = dpToPx(3)
                }
            }
            val bgColor = when {
                !isToolbarItem && task?.focused == true -> Color.parseColor("#355060")
                !isToolbarItem && task != null -> Color.parseColor("#24303B")
                isToolbarItem && task != null -> Color.parseColor("#1E2A34")
                else -> Color.TRANSPARENT
            }
            background = pillDrawable(bgColor, dpToPx(8))
        }

        val contentRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (showLabel) Gravity.CENTER_VERTICAL else Gravity.CENTER
            val hPad = dpToPx(if (showLabel) 8 else 0)
            setPadding(hPad, 0, hPad, 0)
        }

        val iconSizePx = dpToPx(if (showLabel) 22 else 26)
        val iconView = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(iconSizePx, iconSizePx)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val drawable = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
            if (drawable != null) {
                setImageDrawable(drawable)
            }
        }
        contentRow.addView(iconView)

        if (showLabel) {
            val textView = TextView(ctx).apply {
                text = label
                textSize = 12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(
                    if (!isToolbarItem && task?.focused == true) {
                        Color.WHITE
                    } else {
                        Color.parseColor("#CBD5DF")
                    },
                )
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f,
                ).apply {
                    leftMargin = dpToPx(6)
                }
            }
            contentRow.addView(textView)
        }

        item.addView(
            contentRow,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        if (!isToolbarItem && task != null) {
            val indicator = View(ctx).apply {
                setBackgroundColor(
                    if (task.focused) Color.parseColor("#3FB8C9") else Color.parseColor("#8A97A3"),
                )
            }
            val indParams = when (pos) {
                TaskbarPosition.BOTTOM ->
                    FrameLayout.LayoutParams(dpToPx(16), dpToPx(3), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                TaskbarPosition.TOP ->
                    FrameLayout.LayoutParams(dpToPx(16), dpToPx(3), Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                TaskbarPosition.LEFT ->
                    FrameLayout.LayoutParams(dpToPx(3), dpToPx(16), Gravity.START or Gravity.CENTER_VERTICAL)
            }
            item.addView(indicator, indParams)
        }

        return item
    }

    fun createOverflowButtonView(
        ctx: Context,
        isHorizontal: Boolean,
        overflowCount: Int,
        dpToPx: (Int) -> Int,
        pillDrawable: (Int, Int) -> GradientDrawable,
        onClick: (View) -> Unit,
    ): TextView = TextView(ctx).apply {
        text = if (isHorizontal) "»" else "⌄"
        contentDescription = "溢れたツールバー項目 ($overflowCount)"
        textSize = 16f
        setTextColor(Color.parseColor("#3FB8C9"))
        gravity = Gravity.CENTER
        val w = if (isHorizontal) dpToPx(28) else dpToPx(38)
        val h = if (isHorizontal) dpToPx(38) else dpToPx(28)
        layoutParams = LinearLayout.LayoutParams(w, h).apply {
            if (isHorizontal) {
                leftMargin = dpToPx(2)
                rightMargin = dpToPx(2)
            } else {
                topMargin = dpToPx(2)
                bottomMargin = dpToPx(2)
            }
        }
        background = pillDrawable(Color.parseColor("#24303B"), dpToPx(6))
        setOnClickListener { onClick(it) }
    }

    fun showOverflowPopupMenu(
        ctx: Context,
        anchor: View,
        overflowPackages: List<String>,
        labelResolver: (String) -> String,
        onLaunch: (String) -> Unit,
    ) {
        PopupMenu(ctx, anchor).apply {
            overflowPackages.forEachIndexed { idx, pkg ->
                menu.add(0, idx + 1, idx, labelResolver(pkg))
            }
            setOnMenuItemClickListener { item ->
                val target = overflowPackages.getOrNull(item.itemId - 1) ?: return@setOnMenuItemClickListener false
                onLaunch(target)
                true
            }
            show()
        }
    }

    fun createSeparatorView(
        ctx: Context,
        isHorizontal: Boolean,
        locked: Boolean,
        dpToPx: (Int) -> Int,
    ): TextView = TextView(ctx).apply {
        text = if (isHorizontal) "⋮" else "⋯"
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor(if (locked) "#475563" else "#7D93A6"))
        val w = if (isHorizontal) dpToPx(16) else ViewGroup.LayoutParams.MATCH_PARENT
        val h = if (isHorizontal) ViewGroup.LayoutParams.MATCH_PARENT else dpToPx(16)
        layoutParams = LinearLayout.LayoutParams(w, h).apply {
            if (isHorizontal) {
                leftMargin = dpToPx(2)
                rightMargin = dpToPx(4)
            } else {
                topMargin = dpToPx(2)
                bottomMargin = dpToPx(4)
            }
        }
    }

    fun attachItemInteractionListener(
        itemView: View,
        container: LinearLayout,
        itemIndex: Int,
        itemCount: Int,
        isHorizontal: Boolean,
        isLocked: () -> Boolean,
        onClick: () -> Unit,
        onContextMenu: (View) -> Unit,
        onDragStateChanged: (Boolean) -> Unit,
        onReorderDrop: (fromIndex: Int, toIndex: Int) -> Unit,
        reorderable: Boolean = true,
    ) {
        val handler = Handler(Looper.getMainLooper())
        val touchSlop = ViewConfiguration.get(itemView.context).scaledTouchSlop.coerceAtLeast(8)
        val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        var startRawX = 0f
        var startRawY = 0f
        var dragging = false
        var longPressed = false

        val longPressRunnable = Runnable {
            if (!dragging) {
                longPressed = true
                onContextMenu(itemView)
            }
        }

        itemView.setOnGenericMotionListener { v, event ->
            if (event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS &&
                event.actionButton == MotionEvent.BUTTON_SECONDARY
            ) {
                handler.removeCallbacks(longPressRunnable)
                onContextMenu(v)
                true
            } else {
                false
            }
        }

        itemView.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (event.buttonState and MotionEvent.BUTTON_SECONDARY != 0) {
                        onContextMenu(v)
                        return@setOnTouchListener true
                    }
                    startRawX = event.rawX
                    startRawY = event.rawY
                    dragging = false
                    longPressed = false
                    handler.removeCallbacks(longPressRunnable)
                    handler.postDelayed(longPressRunnable, longPressTimeout)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (longPressed) return@setOnTouchListener true
                    val dx = event.rawX - startRawX
                    val dy = event.rawY - startRawY
                    val primaryDelta = if (isHorizontal) dx else dy
                    if (!dragging && !isLocked() && reorderable && itemCount > 1 &&
                        (abs(dx) > touchSlop || abs(dy) > touchSlop)
                    ) {
                        handler.removeCallbacks(longPressRunnable)
                        dragging = true
                        onDragStateChanged(true)
                        v.alpha = 0.55f
                        v.elevation = 8f
                    }
                    if (dragging) {
                        if (isHorizontal) {
                            v.translationX = primaryDelta
                        } else {
                            v.translationY = primaryDelta
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPressRunnable)
                    if (dragging) {
                        dragging = false
                        v.alpha = 1f
                        v.elevation = 0f
                        v.translationX = 0f
                        v.translationY = 0f
                        val centers = ArrayList<Int>(itemCount)
                        val loc = IntArray(2)
                        val limit = minOf(itemCount, container.childCount)
                        for (i in 0 until limit) {
                            val child = container.getChildAt(i)
                            child.getLocationOnScreen(loc)
                            val center = if (isHorizontal) {
                                loc[0] + child.width / 2
                            } else {
                                loc[1] + child.height / 2
                            }
                            centers.add(center)
                        }
                        val pointerCoord = if (isHorizontal) event.rawX.toInt() else event.rawY.toInt()
                        val targetIdx = TaskbarLayoutModel.computeDropIndex(pointerCoord, centers)
                        onDragStateChanged(false)
                        if (targetIdx != itemIndex) {
                            onReorderDrop(itemIndex, targetIdx)
                        }
                    } else if (!longPressed) {
                        onClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPressRunnable)
                    if (dragging) {
                        dragging = false
                        v.alpha = 1f
                        v.elevation = 0f
                        v.translationX = 0f
                        v.translationY = 0f
                        onDragStateChanged(false)
                    }
                    true
                }
                else -> false
            }
        }
    }

    fun createTaskbarLinkView(
        ctx: Context,
        link: TaskbarLink,
        pos: TaskbarPosition,
        showLabel: Boolean,
        dpToPx: (Int) -> Int,
        pillDrawable: (Int, Int) -> GradientDrawable,
    ): FrameLayout {
        val isHorizontal = pos != TaskbarPosition.LEFT
        val itemHeightPx = dpToPx(38)
        val itemWidthPx = when {
            isHorizontal && showLabel -> dpToPx(124)
            isHorizontal -> dpToPx(38)
            showLabel -> ViewGroup.LayoutParams.MATCH_PARENT
            else -> dpToPx(38)
        }
        val item = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(itemWidthPx, itemHeightPx).apply {
                if (isHorizontal) {
                    leftMargin = dpToPx(3)
                    rightMargin = dpToPx(3)
                } else {
                    topMargin = dpToPx(3)
                    bottomMargin = dpToPx(3)
                }
            }
            background = pillDrawable(Color.TRANSPARENT, dpToPx(8))
            contentDescription = "リンク: ${link.label}"
        }
        val contentRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (showLabel) Gravity.CENTER_VERTICAL else Gravity.CENTER
            val hPad = dpToPx(if (showLabel) 8 else 0)
            setPadding(hPad, 0, hPad, 0)
        }
        val glyphSizePx = dpToPx(if (showLabel) 22 else 26)
        val glyphView = TextView(ctx).apply {
            text = if (link.kind == TaskbarLink.Kind.FOLDER) "📁" else "📄"
            textSize = 18f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(glyphSizePx, glyphSizePx)
        }
        contentRow.addView(glyphView)
        if (showLabel) {
            val labelView = TextView(ctx).apply {
                text = link.label
                textSize = 12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(Color.parseColor("#CBD5DF"))
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f,
                ).apply {
                    leftMargin = dpToPx(6)
                }
            }
            contentRow.addView(labelView)
        }
        item.addView(
            contentRow,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        return item
    }

    fun showOverflowItemMenu(
        ctx: Context,
        anchor: View,
        labels: List<String>,
        onSelect: (Int) -> Unit,
    ) {
        PopupMenu(ctx, anchor).apply {
            labels.forEachIndexed { idx, label -> menu.add(0, idx + 1, idx, label) }
            setOnMenuItemClickListener { item ->
                val idx = item.itemId - 1
                if (idx !in labels.indices) return@setOnMenuItemClickListener false
                onSelect(idx)
                true
            }
            show()
        }
    }

    fun createTaskbarFolderToolbarView(
        ctx: Context,
        title: String,
        pos: TaskbarPosition,
        showLabel: Boolean,
        dpToPx: (Int) -> Int,
        pillDrawable: (Int, Int) -> GradientDrawable,
    ): FrameLayout {
        val isHorizontal = pos != TaskbarPosition.LEFT
        val itemHeightPx = dpToPx(38)
        val itemWidthPx = when {
            isHorizontal && showLabel -> dpToPx(144)
            isHorizontal -> dpToPx(38)
            showLabel -> ViewGroup.LayoutParams.MATCH_PARENT
            else -> dpToPx(38)
        }
        val item = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(itemWidthPx, itemHeightPx).apply {
                if (isHorizontal) {
                    leftMargin = dpToPx(3)
                    rightMargin = dpToPx(3)
                } else {
                    topMargin = dpToPx(3)
                    bottomMargin = dpToPx(3)
                }
            }
            background = pillDrawable(Color.parseColor("#1E2A34"), dpToPx(8))
            contentDescription = "ツールバー: $title"
        }
        val contentRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (showLabel) Gravity.CENTER_VERTICAL else Gravity.CENTER
            val hPad = dpToPx(if (showLabel) 8 else 0)
            setPadding(hPad, 0, hPad, 0)
        }
        val glyphSizePx = dpToPx(if (showLabel) 22 else 26)
        val glyphView = TextView(ctx).apply {
            text = "📁"
            textSize = 18f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(glyphSizePx, glyphSizePx)
        }
        contentRow.addView(glyphView)
        if (showLabel) {
            val labelView = TextView(ctx).apply {
                text = title
                textSize = 12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(Color.parseColor("#CBD5DF"))
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f,
                ).apply {
                    leftMargin = dpToPx(6)
                }
            }
            contentRow.addView(labelView)
        }
        item.addView(
            contentRow,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        return item
    }
}