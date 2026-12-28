package com.voiceaicheat.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.voiceaicheat.app.data.SubjectWithSubprompts
import com.voiceaicheat.app.protocol.ProtocolCodec
import com.voiceaicheat.app.ui.theme.GlassColors
import kotlin.math.roundToInt

/**
 * Full-featured Drag & Drop 4-row OLED keyboard editor + 3-button remapper (KeyboardConfig v3).
 * Long-press any key tile and drag to reorder within a row, move across rows, or drop into trash.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeyboardEditorCard(
    subjects: List<SubjectWithSubprompts>,
    config: ProtocolCodec.KeyboardConfig,
    isBoardReady: Boolean,
    onApplyConfig: (ProtocolCodec.KeyboardConfig) -> Unit
) {
    var draft by remember(config) { mutableStateOf(ProtocolCodec.sanitizeKeyboardConfig(config)) }
    var activeLayoutTab by remember { mutableIntStateOf(0) } // 0 = Text, 1 = Math
    var showAddKeyDialog by remember { mutableStateOf(false) }
    var speedExpanded by remember { mutableStateOf(false) }

    // Drag & Drop state (root coordinates)
    var containerOriginInRoot by remember { mutableStateOf(Offset.Zero) }
    val keyRects = remember(activeLayoutTab) { mutableStateMapOf<Pair<Int, Int>, Rect>() }
    val rowRects = remember(activeLayoutTab) { mutableStateMapOf<Int, Rect>() }
    var trashRect by remember { mutableStateOf(Rect.Zero) }

    var dragSource by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var dragToken by remember { mutableStateOf("") }
    var dragPointerRoot by remember { mutableStateOf(Offset.Zero) }
    var hoverKey by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var hoverRow by remember { mutableStateOf<Int?>(null) }
    var hoverTrash by remember { mutableStateOf(false) }

    val rows = if (activeLayoutTab == 0) draft.textRows else draft.mathRows
    val isDragging = dragSource != null
    val dragProtected = isDragging && isProtectedToken(dragToken)

    fun updateActiveRows(updated: List<List<String>>) {
        val cleaned = updated.filter { it.isNotEmpty() }.take(6)
        if (cleaned.isEmpty()) return
        draft = if (activeLayoutTab == 0) {
            draft.copy(textRows = cleaned)
        } else {
            draft.copy(mathRows = cleaned)
        }
    }

    fun assignButtonRole(role: String, btn: Int) {
        var r = draft.btnRow
        var c = draft.btnCol
        var s = draft.btnSelect
        when (role) {
            "row" -> {
                if (c == btn) c = r
                else if (s == btn) s = r
                r = btn
            }
            "col" -> {
                if (r == btn) r = c
                else if (s == btn) s = c
                c = btn
            }
            "sel" -> {
                if (r == btn) r = s
                else if (c == btn) c = s
                s = btn
            }
        }
        draft = draft.copy(btnRow = r, btnCol = c, btnSelect = s)
    }

    fun handleDrop() {
        val src = dragSource ?: return
        val srcRow = src.first
        val srcCol = src.second
        val targetKey = hoverKey
        val targetRow = hoverRow
        val dropTrash = hoverTrash

        dragSource = null
        dragToken = ""
        hoverKey = null
        hoverRow = null
        hoverTrash = false

        val totalKeys = rows.sumOf { it.size }
        if (srcRow !in rows.indices || srcCol !in rows[srcRow].indices) return
        val movedToken = rows[srcRow][srcCol]

        val mutable = rows.map { it.toMutableList() }.toMutableList()

        // 1) Drop on Trash
        if (dropTrash && !isProtectedToken(movedToken) && totalKeys > 1) {
            mutable[srcRow].removeAt(srcCol)
            if (mutable[srcRow].isEmpty() && mutable.size > 1) {
                mutable.removeAt(srcRow)
            }
            updateActiveRows(mutable)
            return
        }

        // 2) Drop onto another key (reorder within same row or move to target row)
        if (targetKey != null && targetKey != src) {
            val tRow = targetKey.first
            val tCol = targetKey.second
            if (tRow in mutable.indices && tCol in 0..mutable[tRow].size) {
                if (srcRow != tRow && mutable[tRow].size >= 20) return
                mutable[srcRow].removeAt(srcCol)
                val insertAt = if (srcRow == tRow && srcCol < tCol) {
                    tCol.coerceAtMost(mutable[tRow].size)
                } else {
                    tCol.coerceAtMost(mutable[tRow].size)
                }
                mutable[tRow].add(insertAt, movedToken)
                if (mutable[srcRow].isEmpty() && mutable.size > 1) {
                    mutable.removeAt(srcRow)
                }
                updateActiveRows(mutable)
                return
            }
        }

        // 3) Drop onto empty space in a row -> append to end of that row
        if (targetRow != null && targetRow in mutable.indices && targetRow != srcRow) {
            if (mutable[targetRow].size < 20) {
                mutable[srcRow].removeAt(srcCol)
                mutable[targetRow].add(movedToken)
                if (mutable[srcRow].isEmpty() && mutable.size > 1) {
                    mutable.removeAt(srcRow)
                }
                updateActiveRows(mutable)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { containerOriginInRoot = it.positionInRoot() }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // 1) Compact button remapper & navigation mode card
            GlassCard(accentGlow = GlassColors.Cyan) {
                Text(
                    "Управление кнопками",
                    color = GlassColors.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp
                )
                Spacer(Modifier.height(8.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassChip(
                        label = "По рядам",
                        selected = draft.navMode == ProtocolCodec.KB_NAV_ROWS,
                        accent = GlassColors.Cyan,
                        onClick = { draft = draft.copy(navMode = ProtocolCodec.KB_NAV_ROWS) },
                        modifier = Modifier.weight(1f)
                    )
                    GlassChip(
                        label = "Линейно",
                        selected = draft.navMode == ProtocolCodec.KB_NAV_LINEAR,
                        accent = GlassColors.Cyan,
                        onClick = { draft = draft.copy(navMode = ProtocolCodec.KB_NAV_LINEAR) },
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassChip(
                        label = "Мелкий (4 ряда)",
                        selected = draft.rowSize == ProtocolCodec.KB_ROW_SIZE_COMPACT,
                        accent = GlassColors.Emerald,
                        onClick = { draft = draft.copy(rowSize = ProtocolCodec.KB_ROW_SIZE_COMPACT) },
                        modifier = Modifier.weight(1f)
                    )
                    GlassChip(
                        label = "Крупный (3 ряда)",
                        selected = draft.rowSize == ProtocolCodec.KB_ROW_SIZE_LARGE,
                        accent = GlassColors.Emerald,
                        onClick = { draft = draft.copy(rowSize = ProtocolCodec.KB_ROW_SIZE_LARGE) },
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(10.dp))

                val isRows = draft.navMode == ProtocolCodec.KB_NAV_ROWS
                ButtonRoleRow(
                    label = if (isRows) "Ряд" else "Назад",
                    selectedBtn = draft.btnRow,
                    accent = GlassColors.Violet,
                    onPick = { assignButtonRole("row", it) }
                )
                Spacer(Modifier.height(6.dp))
                ButtonRoleRow(
                    label = if (isRows) "Символ" else "Вперёд",
                    selectedBtn = draft.btnCol,
                    accent = GlassColors.Cyan,
                    onPick = { assignButtonRole("col", it) }
                )
                Spacer(Modifier.height(6.dp))
                ButtonRoleRow(
                    label = "Ввод",
                    selectedBtn = draft.btnSelect,
                    accent = GlassColors.Emerald,
                    onPick = { assignButtonRole("sel", it) }
                )

                if (isRows) {
                    Spacer(Modifier.height(10.dp))
                    Text("Долгое «Ряд»:", color = GlassColors.TextSecondary, fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            ProtocolCodec.KB_LONG_PREV_ROW to "Пред. ряд",
                            ProtocolCodec.KB_LONG_BS to "⌫",
                            ProtocolCodec.KB_LONG_SWITCH to "Язык",
                            ProtocolCodec.KB_LONG_CANCEL to "Отмена"
                        ).forEach { (id, label) ->
                            GlassChip(
                                label = label,
                                selected = draft.longRowAction == id,
                                accent = GlassColors.Amber,
                                onClick = { draft = draft.copy(longRowAction = id) }
                            )
                        }
                    }
                }
            }

            // 2) Collapsible speed & subject math binding card
            GlassCard(accentGlow = GlassColors.Violet) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Скорость и предметы",
                        color = GlassColors.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { speedExpanded = !speedExpanded }) {
                        Text(
                            if (speedExpanded) "Скрыть" else "Настроить",
                            color = GlassColors.Cyan,
                            fontSize = 12.sp,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                if (speedExpanded) {
                    Text(
                        "Математическая раскладка открывается по умолчанию для:",
                        color = GlassColors.TextSecondary,
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        subjects.forEach { entry ->
                            val sid = entry.subject.id
                            val bound = sid in draft.mathSubjectIds
                            GlassChip(
                                label = entry.subject.name,
                                selected = bound,
                                accent = GlassColors.Emerald,
                                onClick = {
                                    val next = draft.mathSubjectIds.toMutableList()
                                    if (bound) next.remove(sid)
                                    else if (next.size < 12) next.add(sid)
                                    draft = draft.copy(mathSubjectIds = next)
                                }
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("Интервал прокрутки: ${draft.repeatMs} мс", color = GlassColors.TextSecondary, fontSize = 12.sp)
                    Slider(
                        value = draft.repeatMs.toFloat(),
                        onValueChange = { draft = draft.copy(repeatMs = it.roundToInt().coerceIn(60, 400)) },
                        valueRange = 60f..400f,
                        colors = SliderDefaults.colors(thumbColor = GlassColors.Emerald, activeTrackColor = GlassColors.Emerald)
                    )
                    Text("Задержка старта: ${draft.holdDelayMs} мс", color = GlassColors.TextSecondary, fontSize = 12.sp)
                    Slider(
                        value = draft.holdDelayMs.toFloat(),
                        onValueChange = { draft = draft.copy(holdDelayMs = it.roundToInt().coerceIn(180, 600)) },
                        valueRange = 180f..600f,
                        colors = SliderDefaults.colors(thumbColor = GlassColors.Cyan, activeTrackColor = GlassColors.Cyan)
                    )
                }
            }

            // 3) Interactive Drag & Drop 4-row grid card (OLED-styled)
            GlassCard(accentGlow = GlassColors.Emerald) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassChip(
                        label = "Текст А–Я",
                        selected = activeLayoutTab == 0,
                        accent = GlassColors.Cyan,
                        onClick = { activeLayoutTab = 0 },
                        modifier = Modifier.weight(1f)
                    )
                    GlassChip(
                        label = "Математика",
                        selected = activeLayoutTab == 1,
                        accent = GlassColors.Emerald,
                        onClick = { activeLayoutTab = 1 },
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Зажмите клавишу, чтобы перенести её или удалить в корзину",
                    color = GlassColors.TextMuted,
                    fontSize = 11.sp
                )
                Spacer(Modifier.height(8.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.Black)
                        .border(1.dp, GlassColors.Cyan.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    rows.forEachIndexed { rIdx, rowKeys ->
                        val isRowHover = hoverRow == rIdx && hoverKey == null && isDragging
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .border(
                                    width = if (isRowHover) 1.dp else 0.dp,
                                    color = if (isRowHover) GlassColors.Emerald else Color.Transparent,
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .onGloballyPositioned {
                                    rowRects[rIdx] = Rect(
                                        it.positionInRoot(),
                                        Size(it.size.width.toFloat(), it.size.height.toFloat())
                                    )
                                }
                                .horizontalScroll(rememberScrollState())
                                .padding(vertical = 2.dp, horizontal = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "${rIdx + 1}",
                                color = GlassColors.TextMuted,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(end = 2.dp)
                            )
                            rowKeys.forEachIndexed { cIdx, tok ->
                                val isSrc = dragSource == (rIdx to cIdx)
                                val isTarget = hoverKey == (rIdx to cIdx) && !isSrc
                                val protected = isProtectedToken(tok)
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .onGloballyPositioned {
                                            keyRects[rIdx to cIdx] = Rect(
                                                it.positionInRoot(),
                                                Size(it.size.width.toFloat(), it.size.height.toFloat())
                                            )
                                        }
                                        .alpha(if (isSrc) 0.25f else 1f)
                                        .widthIn(min = 28.dp)
                                        .height(30.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(
                                            when {
                                                isTarget -> GlassColors.Emerald.copy(alpha = 0.30f)
                                                protected -> GlassColors.Amber.copy(alpha = 0.16f)
                                                else -> Color.White.copy(alpha = 0.10f)
                                            }
                                        )
                                        .border(
                                            width = if (isTarget) 1.5.dp else 0.75.dp,
                                            color = when {
                                                isTarget -> GlassColors.Emerald
                                                protected -> GlassColors.Amber.copy(alpha = 0.6f)
                                                else -> Color.White.copy(alpha = 0.25f)
                                            },
                                            shape = RoundedCornerShape(6.dp)
                                        )
                                        .pointerInput(activeLayoutTab, rows, rIdx, cIdx) {
                                            detectDragGesturesAfterLongPress(
                                                onDragStart = {
                                                    val r = keyRects[rIdx to cIdx]
                                                    dragSource = rIdx to cIdx
                                                    dragToken = tok
                                                    dragPointerRoot = r?.center ?: containerOriginInRoot
                                                    hoverKey = null
                                                    hoverRow = null
                                                    hoverTrash = false
                                                },
                                                onDrag = { change, dragAmount ->
                                                    change.consume()
                                                    dragPointerRoot += dragAmount
                                                    val p = dragPointerRoot
                                                    hoverTrash = !isProtectedToken(dragToken) && trashRect.contains(p)
                                                    if (hoverTrash) {
                                                        hoverKey = null
                                                        hoverRow = null
                                                    } else {
                                                        val hitKey = keyRects.entries.firstOrNull { (k, rect) ->
                                                            k.first in rows.indices && k.second in rows[k.first].indices && rect.contains(p)
                                                        }?.key
                                                        hoverKey = hitKey
                                                        hoverRow = hitKey?.first ?: rowRects.entries.firstOrNull { (r, rect) ->
                                                            r in rows.indices && rect.contains(p)
                                                        }?.key
                                                    }
                                                },
                                                onDragCancel = {
                                                    dragSource = null
                                                    dragToken = ""
                                                    hoverKey = null
                                                    hoverRow = null
                                                    hoverTrash = false
                                                },
                                                onDragEnd = { handleDrop() }
                                            )
                                        }
                                        .padding(horizontal = 7.dp)
                                ) {
                                    Text(
                                        text = formatKeyDisplay(tok, activeLayoutTab),
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                        }
                    }
                }

                // Animated Trash Drop Zone shown while dragging a removable key
                AnimatedVisibility(
                    visible = isDragging && !dragProtected,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                            .height(44.dp)
                            .onGloballyPositioned {
                                trashRect = Rect(
                                    it.positionInRoot(),
                                    Size(it.size.width.toFloat(), it.size.height.toFloat())
                                )
                            }
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (hoverTrash) GlassColors.Coral.copy(alpha = 0.35f)
                                else GlassColors.Coral.copy(alpha = 0.14f)
                            )
                            .border(
                                width = if (hoverTrash) 2.dp else 1.dp,
                                color = if (hoverTrash) GlassColors.Coral else GlassColors.Coral.copy(alpha = 0.6f),
                                shape = RoundedCornerShape(10.dp)
                            )
                    ) {
                        Text(
                            if (hoverTrash) "Отпустите, чтобы удалить" else "🗑 Перетащите сюда для удаления",
                            color = if (hoverTrash) Color.White else GlassColors.Coral,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassOutlineButton(
                        text = "+ Клавиша",
                        accent = GlassColors.Cyan,
                        height = 36.dp,
                        modifier = Modifier.weight(1f),
                        onClick = { showAddKeyDialog = true }
                    )
                    GlassOutlineButton(
                        text = "+ Ряд",
                        accent = GlassColors.Violet,
                        enabled = rows.size < 6,
                        height = 36.dp,
                        modifier = Modifier.weight(0.75f),
                        onClick = {
                            if (rows.size < 6) {
                                updateActiveRows(rows + listOf(listOf(ProtocolCodec.KB_TOK_SPACE)))
                            }
                        }
                    )
                }

                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassOutlineButton(
                        text = "Сброс",
                        accent = GlassColors.Coral,
                        height = 38.dp,
                        modifier = Modifier.weight(0.45f),
                        onClick = {
                            draft = ProtocolCodec.KeyboardConfig(
                                mathSubjectIds = draft.mathSubjectIds
                            )
                        }
                    )
                    GlassOutlineButton(
                        text = "Применить к плате",
                        accent = GlassColors.Emerald,
                        enabled = isBoardReady,
                        height = 38.dp,
                        modifier = Modifier.weight(1f),
                        onClick = { onApplyConfig(ProtocolCodec.sanitizeKeyboardConfig(draft)) }
                    )
                }
            }
        }

        // Floating dragged key preview following finger
        if (isDragging) {
            val localPos = dragPointerRoot - containerOriginInRoot
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .zIndex(20f)
                    .offset {
                        IntOffset(
                            (localPos.x - 28f).roundToInt(),
                            (localPos.y - 44f).roundToInt()
                        )
                    }
                    .widthIn(min = 38.dp)
                    .height(34.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0A141A))
                    .border(1.5.dp, if (hoverTrash) GlassColors.Coral else GlassColors.Cyan, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp)
            ) {
                Text(
                    text = formatKeyDisplay(dragToken, activeLayoutTab),
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }
        }
    }

    if (showAddKeyDialog) {
        var newTok by remember { mutableStateOf("") }
        var targetRow by remember { mutableIntStateOf(rows.lastIndex.coerceAtLeast(0)) }

        AlertDialog(
            onDismissRequest = { showAddKeyDialog = false },
            title = { Text("Добавить клавишу") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newTok,
                        onValueChange = { s ->
                            if (s.toByteArray(Charsets.UTF_8).size <= 8) newTok = s
                        },
                        label = { Text("Текст (до 8 байт UTF-8)") },
                        placeholder = { Text("Напр. tg(, ^2, ?") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Спецсимволы:", color = GlassColors.TextSecondary, fontSize = 12.sp)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            ProtocolCodec.KB_TOK_SPACE to "␣",
                            ProtocolCodec.KB_TOK_BS to "⌫",
                            ProtocolCodec.KB_TOK_LEFT to "←",
                            ProtocolCodec.KB_TOK_RIGHT to "→",
                            ProtocolCodec.KB_TOK_FRAC to "a/b",
                            "sqrt(" to "√",
                            "<=" to "≤",
                            ">=" to "≥",
                            "pi" to "π"
                        ).forEach { (tok, lbl) ->
                            GlassChip(
                                label = lbl,
                                selected = newTok == tok,
                                accent = GlassColors.Cyan,
                                onClick = { newTok = tok }
                            )
                        }
                    }
                    Text("Ряд:", color = GlassColors.TextSecondary, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        rows.indices.forEach { r ->
                            GlassChip(
                                label = "${r + 1}",
                                selected = targetRow == r,
                                accent = GlassColors.Emerald,
                                onClick = { targetRow = r }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = newTok.isNotEmpty() && rows[targetRow].size < 20,
                    onClick = {
                        val trimmed = ProtocolCodec.trimUtf8(newTok, 8)
                        if (trimmed.isNotEmpty()) {
                            val tok = String(trimmed, Charsets.UTF_8)
                            val m = rows.map { it.toMutableList() }.toMutableList()
                            m[targetRow].add(tok)
                            updateActiveRows(m)
                        }
                        showAddKeyDialog = false
                    }
                ) { Text("Добавить") }
            },
            dismissButton = {
                TextButton(onClick = { showAddKeyDialog = false }) { Text("Отмена") }
            }
        )
    }
}

@Composable
private fun ButtonRoleRow(
    label: String,
    selectedBtn: Int,
    accent: Color,
    onPick: (Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            label,
            color = GlassColors.TextSecondary,
            fontSize = 12.sp,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.weight(0.75f)
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.weight(1.85f)
        ) {
            listOf(
                ProtocolCodec.KB_BTN_UP to "Вверх",
                ProtocolCodec.KB_BTN_OK to "Центр",
                ProtocolCodec.KB_BTN_DOWN to "Вниз"
            ).forEach { (id, btnLabel) ->
                val selected = selectedBtn == id
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(50))
                        .background(if (selected) accent.copy(alpha = 0.24f) else GlassColors.GlassSurface)
                        .border(
                            width = if (selected) 1.dp else 0.75.dp,
                            color = if (selected) accent.copy(alpha = 0.85f) else GlassColors.HighlightMid,
                            shape = RoundedCornerShape(50)
                        )
                        .clickable { onPick(id) }
                        .padding(horizontal = 4.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = btnLabel,
                        color = if (selected) Color.White else GlassColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

private fun isProtectedToken(tok: String): Boolean {
    return tok == ProtocolCodec.KB_TOK_SWITCH || tok == ProtocolCodec.KB_TOK_CANCEL
}

private fun formatKeyDisplay(tok: String, layoutTab: Int): String = when (tok) {
    ProtocolCodec.KB_TOK_SPACE -> "␣"
    ProtocolCodec.KB_TOK_BS -> "⌫"
    ProtocolCodec.KB_TOK_LEFT -> "←"
    ProtocolCodec.KB_TOK_RIGHT -> "→"
    ProtocolCodec.KB_TOK_FRAC -> "a/b"
    ProtocolCodec.KB_TOK_SWITCH -> if (layoutTab == 0) "123" else "АБВ"
    ProtocolCodec.KB_TOK_CANCEL -> "✕"
    "sqrt(" -> "√"
    "<=" -> "≤"
    ">=" -> "≥"
    "pi" -> "π"
    else -> tok
}
