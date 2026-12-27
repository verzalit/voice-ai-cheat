package com.voiceaicheat.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.voiceaicheat.app.render.HybridStreamDispatcher
import com.voiceaicheat.app.ui.components.HybridFeedContent
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voiceaicheat.app.data.ChatSessionEntity
import com.voiceaicheat.app.data.ChatTurnEntity
import com.voiceaicheat.app.data.OfflineNoteEntity
import com.voiceaicheat.app.protocol.ProtocolCodec
import com.voiceaicheat.app.ui.components.GlassCard
import com.voiceaicheat.app.ui.components.GlassChip
import com.voiceaicheat.app.ui.components.GlassOutlineButton
import com.voiceaicheat.app.ui.theme.GlassColors
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun MemoryScreen(
    chats: List<ChatSessionEntity>,
    notes: List<OfflineNoteEntity>,
    activeChatId: Int?,
    cacheLimitKb: Int,
    isBoardReady: Boolean,
    observeChatTurns: (Int) -> Flow<List<ChatTurnEntity>>,
    onOpenChatOnOled: (Int) -> Unit,
    onTogglePinChat: (Int) -> Unit,
    onDeleteChat: (Int) -> Unit,
    onApplyCacheLimitKb: (Int) -> Unit,
    onSaveNote: (OfflineNoteEntity) -> Unit,
    onDeleteNote: (OfflineNoteEntity) -> Unit,
    onSyncAllNotes: () -> Unit
) {
    var subTab by remember { mutableIntStateOf(0) } // 0 = History, 1 = Notes
    var searchQuery by remember { mutableStateOf("") }
    var expandedChatId by remember { mutableStateOf<Int?>(null) }
    var sliderLimitKb by remember(cacheLimitKb) { mutableFloatStateOf(cacheLimitKb.toFloat()) }
    var editingNote by remember { mutableStateOf<OfflineNoteEntity?>(null) }
    val dateFmt = remember { SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 12.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Память", color = GlassColors.TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassChip(
                label = "История чатов",
                selected = subTab == 0,
                accent = GlassColors.Cyan,
                onClick = { subTab = 0 }
            )
            GlassChip(
                label = "Оффлайн-заметки",
                selected = subTab == 1,
                accent = GlassColors.Emerald,
                onClick = { subTab = 1 }
            )
        }

        if (subTab == 0) {
            // Cache limit card
            val snappedKb = ((sliderLimitKb / 64f).roundToInt() * 64)
                .coerceIn(ProtocolCodec.CACHE_LIMIT_MIN_KB, ProtocolCodec.CACHE_LIMIT_MAX_KB)

            GlassCard(accentGlow = GlassColors.Cyan) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Кэш чатов на плате", color = GlassColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text("$snappedKb КБ", color = GlassColors.Cyan, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
                Slider(
                    value = sliderLimitKb,
                    onValueChange = { sliderLimitKb = it },
                    valueRange = 64f..2048f,
                    steps = 30,
                    colors = SliderDefaults.colors(
                        thumbColor = GlassColors.Cyan,
                        activeTrackColor = GlassColors.Cyan
                    )
                )
                GlassOutlineButton(
                    text = "Применить лимит",
                    accent = GlassColors.Cyan,
                    enabled = isBoardReady || snappedKb != cacheLimitKb,
                    height = 36.dp,
                    onClick = { onApplyCacheLimitKb(snappedKb) }
                )
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text("Поиск по заголовку") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            val filtered = remember(chats, searchQuery) {
                val q = searchQuery.trim()
                if (q.isEmpty()) chats
                else chats.filter {
                    it.title.contains(q, ignoreCase = true) ||
                        it.subjectName.contains(q, ignoreCase = true)
                }
            }

            if (filtered.isEmpty()) {
                GlassCard {
                    Text("Чаты не найдены", color = GlassColors.TextSecondary, fontSize = 13.sp)
                }
            } else {
                filtered.forEach { chat ->
                    val isExpanded = expandedChatId == chat.id
                    val isActive = activeChatId == chat.id
                    val turnsFlow = remember(chat.id, isExpanded) {
                        if (isExpanded) observeChatTurns(chat.id) else emptyFlow()
                    }
                    val turns by turnsFlow.collectAsState(initial = emptyList())

                    GlassCard(
                        accentGlow = when {
                            chat.pinned -> GlassColors.Amber
                            isActive -> GlassColors.Emerald
                            else -> GlassColors.Cyan
                        }
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { expandedChatId = if (isExpanded) null else chat.id }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = (if (chat.pinned) "📌 " else "") + chat.title,
                                    color = GlassColors.TextPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = dateFmt.format(Date(chat.updatedAt)),
                                    color = GlassColors.TextMuted,
                                    fontSize = 11.sp
                                )
                            }
                            if (chat.subjectName.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(chat.subjectName, color = GlassColors.Cyan, fontSize = 11.sp)
                            }
                        }

                        if (isExpanded && turns.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                turns.forEach { turn ->
                                    val isUser = turn.role == "user"
                                    if (isUser) {
                                        Text(
                                            text = "Вы: ${turn.text}",
                                            color = GlassColors.Cyan,
                                            fontSize = 12.sp
                                        )
                                    } else {
                                        val rendered by produceState<List<HybridFeedItem>?>(
                                            initialValue = null,
                                            key1 = turn.id,
                                            key2 = turn.text
                                        ) {
                                            value = withContext(Dispatchers.Default) {
                                                HybridStreamDispatcher.renderFullTextToFeedItems(turn.text)
                                            }
                                        }
                                        val items = rendered
                                        if (items != null && items.isNotEmpty()) {
                                            HybridFeedContent(feedItems = items)
                                        } else {
                                            Text(
                                                text = turn.text,
                                                color = GlassColors.TextSecondary,
                                                fontSize = 12.sp
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            GlassOutlineButton(
                                text = if (chat.pinned) "Открепить" else "📌 Закр.",
                                accent = GlassColors.Amber,
                                height = 32.dp,
                                modifier = Modifier.weight(1f),
                                onClick = { onTogglePinChat(chat.id) }
                            )
                            GlassOutlineButton(
                                text = "На OLED",
                                accent = GlassColors.Emerald,
                                enabled = isBoardReady,
                                height = 32.dp,
                                modifier = Modifier.weight(1f),
                                onClick = { onOpenChatOnOled(chat.id) }
                            )
                            GlassOutlineButton(
                                text = "Удал.",
                                accent = GlassColors.Coral,
                                height = 32.dp,
                                modifier = Modifier.weight(0.75f),
                                onClick = {
                                    if (expandedChatId == chat.id) expandedChatId = null
                                    onDeleteChat(chat.id)
                                }
                            )
                        }
                    }
                }
            }
        } else {
            // Offline Notes tab
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassOutlineButton(
                    text = "+ Заметка",
                    accent = GlassColors.Emerald,
                    height = 38.dp,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        editingNote = OfflineNoteEntity(title = "", content = "", updatedAt = System.currentTimeMillis())
                    }
                )
                GlassOutlineButton(
                    text = "Синхр. на плату",
                    accent = GlassColors.Cyan,
                    enabled = isBoardReady,
                    height = 38.dp,
                    modifier = Modifier.weight(1f),
                    onClick = onSyncAllNotes
                )
            }

            if (notes.isEmpty()) {
                GlassCard {
                    Text(
                        "Оффлайн-заметок пока нет. Добавьте шпаргалку — она автоматически сохранится на ESP32.",
                        color = GlassColors.TextSecondary,
                        fontSize = 13.sp
                    )
                }
            } else {
                notes.forEach { note ->
                    GlassCard(accentGlow = GlassColors.Emerald) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = note.title,
                                color = GlassColors.TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = dateFmt.format(Date(note.updatedAt)),
                                color = GlassColors.TextMuted,
                                fontSize = 11.sp
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = note.content,
                            color = GlassColors.TextSecondary,
                            fontSize = 12.sp,
                            maxLines = 4
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassOutlineButton(
                                text = "Изменить",
                                accent = GlassColors.Cyan,
                                height = 32.dp,
                                modifier = Modifier.weight(1f),
                                onClick = { editingNote = note }
                            )
                            GlassOutlineButton(
                                text = "Удалить",
                                accent = GlassColors.Coral,
                                height = 32.dp,
                                modifier = Modifier.weight(0.75f),
                                onClick = { onDeleteNote(note) }
                            )
                        }
                    }
                }
            }
        }
    }

    editingNote?.let { draft ->
        var title by remember(draft.id, draft.updatedAt) { mutableStateOf(draft.title) }
        var content by remember(draft.id, draft.updatedAt) { mutableStateOf(draft.content) }

        AlertDialog(
            onDismissRequest = { editingNote = null },
            title = { Text(if (draft.id == 0) "Новая заметка" else "Редактировать заметку") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Заголовок (до 32 байт)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = content,
                        onValueChange = { content = it },
                        label = { Text("Текст заметки (UTF-8)") },
                        minLines = 4,
                        maxLines = 10,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val safeTitle = title.trim().ifBlank { "Заметка" }
                        onSaveNote(
                            draft.copy(
                                title = safeTitle,
                                content = content.trim(),
                                updatedAt = System.currentTimeMillis()
                            )
                        )
                        editingNote = null
                    }
                ) {
                    Text("Сохранить")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingNote = null }) {
                    Text("Отмена")
                }
            }
        )
    }
}
