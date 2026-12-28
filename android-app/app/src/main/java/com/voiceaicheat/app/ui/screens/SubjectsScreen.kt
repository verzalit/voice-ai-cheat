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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voiceaicheat.app.data.SubjectEntity
import com.voiceaicheat.app.data.SubjectWithSubprompts
import com.voiceaicheat.app.data.SubpromptEntity
import com.voiceaicheat.app.ui.components.GlassCard
import com.voiceaicheat.app.ui.components.GlassOutlineButton
import com.voiceaicheat.app.ui.theme.GlassColors

@Composable
fun SubjectsScreen(
    subjects: List<SubjectWithSubprompts>,
    dictatingSubjectId: Int?,
    onSaveSubject: (SubjectEntity) -> Unit,
    onDeleteSubject: (SubjectEntity) -> Unit,
    onSaveSubprompt: (SubpromptEntity) -> Unit,
    onDeleteSubprompt: (SubpromptEntity) -> Unit,
    onToggleDictateSubprompt: (subjectId: Int, subjectName: String) -> Unit
) {
    var editingSubject by remember { mutableStateOf<SubjectEntity?>(null) }
    var editingSubprompt by remember { mutableStateOf<SubpromptEntity?>(null) }
    var expandedSubjectId by remember { mutableStateOf<Int?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 12.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Предметы", color = GlassColors.TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            GlassOutlineButton(
                text = "+ Предмет",
                accent = GlassColors.Violet,
                onClick = { editingSubject = SubjectEntity(name = "", systemPrompt = "") }
            )
        }

        subjects.forEach { entry ->
            val sub = entry.subject
            val isDictating = dictatingSubjectId == sub.id
            val isExpanded = expandedSubjectId == sub.id
            GlassCard(accentGlow = GlassColors.Violet) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { expandedSubjectId = if (isExpanded) null else sub.id }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            sub.name,
                            color = GlassColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            "${entry.subprompts.size} подпр. ${if (isExpanded) "▴" else "▾"}",
                            color = GlassColors.Cyan,
                            fontSize = 12.sp
                        )
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        sub.systemPrompt,
                        color = GlassColors.TextSecondary,
                        fontSize = 12.sp,
                        maxLines = if (isExpanded) 6 else 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (isExpanded) {
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        GlassOutlineButton(
                            text = "Изм. предмет",
                            accent = GlassColors.Cyan,
                            height = 32.dp,
                            modifier = Modifier.weight(1f),
                            onClick = { editingSubject = sub }
                        )
                        GlassOutlineButton(
                            text = "Удалить",
                            accent = GlassColors.Coral,
                            height = 32.dp,
                            modifier = Modifier.weight(0.75f),
                            onClick = {
                                if (expandedSubjectId == sub.id) expandedSubjectId = null
                                onDeleteSubject(sub)
                            }
                        )
                    }
                    Spacer(Modifier.height(8.dp))

                    entry.subprompts.forEach { sp ->
                        GlassCard(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp)
                        ) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(sp.name, color = GlassColors.Cyan, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    TextButton(onClick = { editingSubprompt = sp }) {
                                        Text("Изм.", color = GlassColors.TextSecondary, fontSize = 12.sp)
                                    }
                                    TextButton(onClick = { onDeleteSubprompt(sp) }) {
                                        Text("Удал.", color = GlassColors.Coral, fontSize = 12.sp)
                                    }
                                }
                            }
                            Text(sp.instruction, color = GlassColors.TextSecondary, fontSize = 12.sp)
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassOutlineButton(
                            text = "+ Подпромпт",
                            accent = GlassColors.Cyan,
                            onClick = {
                                editingSubprompt = SubpromptEntity(subjectId = sub.id, name = "", instruction = "")
                            },
                            modifier = Modifier.weight(1f)
                        )
                        GlassOutlineButton(
                            text = if (isDictating) "Стоп запись" else "Надиктовать",
                            accent = if (isDictating) GlassColors.Coral else GlassColors.Emerald,
                            onClick = { onToggleDictateSubprompt(sub.id, sub.name) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }

    editingSubject?.let { initial ->
        var name by remember(initial) { mutableStateOf(initial.name) }
        var prompt by remember(initial) { mutableStateOf(initial.systemPrompt) }
        var glossary by remember(initial) { mutableStateOf(initial.sttGlossary) }
        AlertDialog(
            onDismissRequest = { editingSubject = null },
            containerColor = GlassColors.GlassSurfaceStrong,
            title = { Text(if (initial.id == 0) "Новый предмет" else "Изменить предмет", color = GlassColors.TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Название") }, singleLine = true)
                    OutlinedTextField(value = prompt, onValueChange = { prompt = it }, label = { Text("Системный промпт") }, minLines = 3)
                    OutlinedTextField(
                        value = glossary,
                        onValueChange = { glossary = it.take(200) },
                        label = { Text("Словарь STT (подсказка Whisper)") },
                        minLines = 2
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (name.isNotBlank()) {
                        onSaveSubject(
                            initial.copy(
                                name = name.trim(),
                                systemPrompt = prompt.trim(),
                                sttGlossary = glossary.trim()
                            )
                        )
                    }
                    editingSubject = null
                }) { Text("Сохранить", color = GlassColors.Emerald) }
            },
            dismissButton = {
                TextButton(onClick = { editingSubject = null }) { Text("Отмена", color = GlassColors.TextSecondary) }
            }
        )
    }

    editingSubprompt?.let { initial ->
        var name by remember(initial) { mutableStateOf(initial.name) }
        var instr by remember(initial) { mutableStateOf(initial.instruction) }
        AlertDialog(
            onDismissRequest = { editingSubprompt = null },
            containerColor = GlassColors.GlassSurfaceStrong,
            title = { Text(if (initial.id == 0) "Новый подпромпт" else "Изменить подпромпт", color = GlassColors.TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(18) },
                        label = { Text("Название (до 18 симв.)") },
                        singleLine = true
                    )
                    OutlinedTextField(value = instr, onValueChange = { instr = it }, label = { Text("Инструкция") }, minLines = 3)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (name.isNotBlank()) onSaveSubprompt(initial.copy(name = name.trim(), instruction = instr.trim()))
                    editingSubprompt = null
                }) { Text("Сохранить", color = GlassColors.Emerald) }
            },
            dismissButton = {
                TextButton(onClick = { editingSubprompt = null }) { Text("Отмена", color = GlassColors.TextSecondary) }
            }
        )
    }
}
