package com.catedra.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Quiz
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.catedra.app.data.model.FlashcardItem
import com.catedra.app.data.model.GlossaryTerm
import com.catedra.app.data.model.MindMapBranch
import com.catedra.app.data.model.MindMapData
import com.catedra.app.data.model.QuizDifficulty
import com.catedra.app.data.model.QuizQuestion
import com.catedra.app.data.model.QuizSessionState
import com.catedra.app.data.model.StudioArtifactType
import com.catedra.app.ui.DocumentTab
import com.catedra.app.ui.components.DocumentWorkspaceTabs
import com.catedra.app.ui.components.FormattedStudyText
import com.catedra.app.ui.components.MinimalTabItem
import com.catedra.app.ui.components.MinimalistTabBar
import com.catedra.app.ui.theme.LocalCatedraColors

/**
 * Espacio minimalista unificado de Estudio Activo (NotebookLM + Gemini LearnLM) y Glosario Técnico:
 * - Pestaña Estudio: Quiz progresivo con pistas, Tarjetas con filtro de dominio, Mapa Conceptual interactivo y 5 formatos de Síntesis (Guía, Briefing, FAQ, Secuencia, Debate APA 7).
 * - Pestaña Glosario: Terminología técnica según el documento vs. disciplina académica + advertencias de confusión.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuizScreen(
    quizState: QuizSessionState,
    initialSubTab: String = "Quiz",
    noteCount: Int = 0,
    onBack: () -> Unit,
    onSwitchTab: (DocumentTab) -> Unit,
    onUpdateConfigAndGenerate: (count: Int, difficulty: QuizDifficulty) -> Unit,
    onSelectOption: (questionId: Int, optionIndex: Int) -> Unit,
    onToggleHint: (questionId: Int) -> Unit,
    onAskDocenteAboutQuestion: (QuizQuestion) -> Unit,
    onCitationClick: (String) -> Unit,
    onSaveMistakesToNotes: () -> Unit,
    onGenerateFlashcards: () -> Unit,
    onToggleFlashcardMastered: (Int) -> Unit,
    onSaveFlashcardMastered: (FlashcardItem) -> Unit,
    onGenerateGlossary: () -> Unit,
    onAskDocenteAboutTerm: (GlossaryTerm) -> Unit,
    onSaveTermToNotes: (GlossaryTerm) -> Unit,
    onGenerateMindMap: () -> Unit,
    onAskDocenteAboutBranch: (MindMapBranch) -> Unit,
    onSelectAndGenerateArtifact: (StudioArtifactType, Boolean) -> Unit,
    onSpeakStudyGuide: (String) -> Unit,
    onSaveStudyGuideToNotes: () -> Unit,
    onBuildFormsAppsScript: () -> String,
    onOpenUrlInBrowser: (String) -> Unit,
    onShowMessage: (String) -> Unit
) {
    val colors = LocalCatedraColors.current
    val context = LocalContext.current

    var activeTab by remember(quizState.documentId, initialSubTab) { mutableStateOf(initialSubTab) }
    var selectedCount by remember(quizState.documentId, quizState.questionCount) { mutableIntStateOf(quizState.questionCount) }
    var selectedDifficulty by remember(quizState.documentId, quizState.difficulty) { mutableStateOf(quizState.difficulty) }
    var showQuizConfigExpanded by remember { mutableStateOf(false) }
    var showFormsSheet by remember { mutableStateOf(false) }

    val isGlossaryWorkspace = activeTab == "Glosario"
    val answeredCount = quizState.selectedAnswers.size
    val correctCount = quizState.questions.count { q -> quizState.selectedAnswers[q.id] == q.correctIndex }
    val mistakesCount = quizState.questions.count { q ->
        val sel = quizState.selectedAnswers[q.id]
        sel != null && sel != q.correctIndex
    }

    val isBusy = quizState.isLoading || quizState.isLoadingFlashcards ||
        quizState.isLoadingGlossary || quizState.isLoadingMindMap || quizState.isLoadingStudyGuide

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
    ) {
        // Top Bar minimalista
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.topBar)
                .statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Volver", tint = colors.textPrimary)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = quizState.documentTitle.ifBlank { "Estudio y Glosario" },
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (isGlossaryWorkspace) {
                        "Terminología y glosario (${quizState.glossary.size} términos)"
                    } else {
                        "Estudio activo · $correctCount/${quizState.questions.size} aciertos"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!isGlossaryWorkspace && activeTab == "Quiz" && quizState.questions.isNotEmpty()) {
                IconButton(onClick = { showFormsSheet = true }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Rounded.Description, contentDescription = "Exportar a Google Forms", tint = colors.accent, modifier = Modifier.size(20.dp))
                }
            }
            IconButton(
                onClick = {
                    when (activeTab) {
                        "Glosario" -> onGenerateGlossary()
                        "Quiz" -> onUpdateConfigAndGenerate(selectedCount, selectedDifficulty)
                        "Tarjetas" -> onGenerateFlashcards()
                        "Mapa" -> onGenerateMindMap()
                        else -> onSelectAndGenerateArtifact(quizState.selectedArtifactType, true)
                    }
                },
                enabled = !isBusy,
                modifier = Modifier.size(36.dp)
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Regenerar", tint = colors.textSecondary, modifier = Modifier.size(20.dp))
            }
        }

        // Pestañas superiores unificadas del documento (Diálogo · Lector · Estudio · Glosario · Notas)
        DocumentWorkspaceTabs(
            activeTab = if (isGlossaryWorkspace) DocumentTab.GLOSARIO else DocumentTab.ESTUDIO,
            glossaryCount = quizState.glossary.size,
            noteCount = noteCount,
            onSelectTab = { tab ->
                when (tab) {
                    DocumentTab.GLOSARIO -> {
                        activeTab = "Glosario"
                        if (quizState.glossary.isEmpty() && !quizState.isLoadingGlossary) onGenerateGlossary()
                    }
                    DocumentTab.ESTUDIO -> {
                        if (isGlossaryWorkspace) activeTab = "Quiz"
                        if (quizState.questions.isEmpty() && !quizState.isLoading) {
                            onUpdateConfigAndGenerate(selectedCount, selectedDifficulty)
                        }
                    }
                    else -> onSwitchTab(tab)
                }
            }
        )

        if (isGlossaryWorkspace) {
            GlossaryStudioPane(
                terms = quizState.glossary,
                isLoading = quizState.isLoadingGlossary,
                onGenerate = onGenerateGlossary,
                onCitationClick = onCitationClick,
                onAskDocente = onAskDocenteAboutTerm,
                onSaveToNotes = onSaveTermToNotes
            )
        } else {
            // Sub-pestañas minimalistas de Estudio (NotebookLM Studio completo)
            val studioSubTabs = remember(quizState.flashcards.size) {
                listOf(
                    MinimalTabItem("Quiz", "Quiz"),
                    MinimalTabItem("Tarjetas", "Tarjetas", quizState.flashcards.size),
                    MinimalTabItem("Mapa", "Mapa"),
                    MinimalTabItem("Síntesis", "Síntesis")
                )
            }
            MinimalistTabBar(
                items = studioSubTabs,
                selectedId = activeTab,
                containerColor = colors.background,
                onSelect = { sub ->
                    activeTab = sub
                    when (sub) {
                        "Tarjetas" -> if (quizState.flashcards.isEmpty() && !quizState.isLoadingFlashcards) onGenerateFlashcards()
                        "Mapa" -> if (quizState.mindMap == null && !quizState.isLoadingMindMap) onGenerateMindMap()
                        "Síntesis" -> if (quizState.studyGuideMarkdown.isBlank() && !quizState.isLoadingStudyGuide) {
                            onSelectAndGenerateArtifact(quizState.selectedArtifactType, false)
                        }
                    }
                }
            )

            when (activeTab) {
                "Quiz" -> {
                    // Resumen minimalista de 1 sola línea (se despliega solo si el usuario toca Ajustar)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.surface)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showQuizConfigExpanded = !showQuizConfigExpanded }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "$selectedCount preguntas · ${selectedDifficulty.label}",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.textSecondary
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Tune, contentDescription = null, tint = colors.accent, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = if (showQuizConfigExpanded) "Cerrar" else "Ajustar",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.accent,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        if (showQuizConfigExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.surfaceElevated)
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text("Cantidad:", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
                                    listOf(5, 8, 10, 15).forEach { cnt ->
                                        StudioChoiceChip("$cnt", selectedCount == cnt) { selectedCount = cnt }
                                    }
                                }
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text("Nivel:", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
                                    QuizDifficulty.entries.forEach { diff ->
                                        StudioChoiceChip(diff.label, selectedDifficulty == diff) { selectedDifficulty = diff }
                                    }
                                    Spacer(Modifier.width(4.dp))
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(colors.accent)
                                            .clickable(enabled = !quizState.isLoading) {
                                                showQuizConfigExpanded = false
                                                onUpdateConfigAndGenerate(selectedCount, selectedDifficulty)
                                            }
                                            .padding(horizontal = 12.dp, vertical = 5.dp)
                                    ) {
                                        Text("Aplicar", style = MaterialTheme.typography.labelSmall, color = Color.White, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }

                    if (quizState.questions.isNotEmpty()) {
                        val progress = (answeredCount.toFloat() / quizState.questions.size).coerceIn(0f, 1f)
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth().height(2.dp),
                            color = colors.accent,
                            trackColor = colors.divider
                        )
                    } else {
                        HorizontalDivider(thickness = 0.5.dp, color = colors.divider)
                    }

                    when {
                        quizState.isLoading -> {
                            StudioLoadingBox("Creando $selectedCount preguntas (${selectedDifficulty.label}) con pistas...")
                        }
                        quizState.error != null -> {
                            Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text(quizState.error, style = MaterialTheme.typography.bodyMedium, color = colors.danger)
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(18.dp))
                                            .background(colors.accent)
                                            .clickable { onUpdateConfigAndGenerate(selectedCount, selectedDifficulty) }
                                            .padding(horizontal = 18.dp, vertical = 10.dp)
                                    ) {
                                        Text("Reintentar", color = Color.White, style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }
                        else -> {
                            LazyColumn(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                item { Spacer(Modifier.height(4.dp)) }
                                items(quizState.questions, key = { it.id }) { q ->
                                    QuizQuestionCard(
                                        q = q,
                                        selectedIndex = quizState.selectedAnswers[q.id],
                                        hintRevealed = q.id in quizState.revealedHints,
                                        onSelect = { idx -> onSelectOption(q.id, idx) },
                                        onToggleHint = { onToggleHint(q.id) },
                                        onAskDocente = { onAskDocenteAboutQuestion(q) },
                                        onCitationClick = onCitationClick
                                    )
                                }
                                item { Spacer(Modifier.height(16.dp)) }
                            }

                            HorizontalDivider(thickness = 0.5.dp, color = colors.divider)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.surface)
                                    .navigationBarsPadding()
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (mistakesCount > 0) {
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(colors.accentSoft)
                                            .clickable(onClick = onSaveMistakesToNotes)
                                            .padding(horizontal = 12.dp, vertical = 9.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Rounded.BookmarkAdd, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Guardar $mistakesCount error(es) en .md", style = MaterialTheme.typography.labelMedium, color = colors.accent)
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(colors.surfaceElevated)
                                            .padding(horizontal = 12.dp, vertical = 9.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Rounded.Quiz, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Respondidas: $answeredCount / ${quizState.questions.size}", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
                                    }
                                }

                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(colors.accent)
                                        .clickable { showFormsSheet = true }
                                        .padding(horizontal = 14.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Rounded.Description, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Forms", style = MaterialTheme.typography.labelMedium, color = Color.White)
                                }
                            }
                        }
                    }
                }

                "Tarjetas" -> {
                    FlashcardsStudioPane(
                        cards = quizState.flashcards,
                        masteredIds = quizState.masteredFlashcardIds,
                        isLoading = quizState.isLoadingFlashcards,
                        onGenerate = onGenerateFlashcards,
                        onCitationClick = onCitationClick,
                        onToggleMastered = onToggleFlashcardMastered,
                        onSaveMastered = onSaveFlashcardMastered
                    )
                }

                "Mapa" -> {
                    MindMapStudioPane(
                        mindMap = quizState.mindMap,
                        isLoading = quizState.isLoadingMindMap,
                        onGenerate = onGenerateMindMap,
                        onCitationClick = onCitationClick,
                        onExploreWithDocente = onAskDocenteAboutBranch
                    )
                }

                else -> {
                    StudyGuideStudioPane(
                        selectedType = quizState.selectedArtifactType,
                        markdown = quizState.studyGuideMarkdown,
                        isLoading = quizState.isLoadingStudyGuide,
                        onSelectType = { t -> onSelectAndGenerateArtifact(t, false) },
                        onRegenerate = { onSelectAndGenerateArtifact(quizState.selectedArtifactType, true) },
                        onSpeak = { onSpeakStudyGuide(quizState.studyGuideMarkdown) },
                        onSaveToNotes = onSaveStudyGuideToNotes
                    )
                }
            }
        }
    }

    if (showFormsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showFormsSheet = false },
            containerColor = colors.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Exportar cuestionario a Google Forms", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                Text(
                    text = "Exporta las ${quizState.questions.size} preguntas (${quizState.difficulty.label}) como Google Form autocalificable con puntaje y retroalimentación.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.accentSoft)
                        .clickable {
                            val script = onBuildFormsAppsScript()
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Catedra Google Forms Script", script))
                            showFormsSheet = false
                            onShowMessage("Script copiado. En script.new pégalo y toca Ejecutar para crear tu Google Form.")
                            onOpenUrlInBrowser("https://script.new")
                        }
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Code, contentDescription = null, tint = colors.accent, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Crear Google Form automático (Apps Script)", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                        Text("Copia el generador y abre script.new para crear el formulario con puntaje y feedback.", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.surfaceElevated)
                        .clickable {
                            val plain = buildString {
                                appendLine("Cuestionario Cátedra: ${quizState.documentTitle}")
                                appendLine()
                                quizState.questions.forEach { q ->
                                    appendLine("${q.id}. [${q.difficultyLabel}] ${q.question} [${q.citationRef}]")
                                    if (q.hint.isNotBlank()) appendLine("   Pista: ${q.hint}")
                                    q.options.forEachIndexed { idx, opt ->
                                        val mark = if (idx == q.correctIndex) " (Correcta)" else ""
                                        appendLine("   ${('A' + idx)}) $opt$mark")
                                    }
                                    appendLine("   Explicación: ${q.explanation}")
                                    appendLine()
                                }
                            }
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Cuestionario Cátedra", plain))
                            showFormsSheet = false
                            onShowMessage("Preguntas copiadas. Abriendo Google Forms...")
                            onOpenUrlInBrowser("https://forms.new")
                        }
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, tint = colors.accent, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Copiar preguntas + Abrir forms.new", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                        Text("Copia el cuestionario en texto limpio y abre un formulario nuevo de Google.", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun StudioLoadingBox(label: String) {
    val colors = LocalCatedraColors.current
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = colors.accent)
            Spacer(Modifier.height(12.dp))
            Text(label, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GlossaryStudioPane(
    terms: List<GlossaryTerm>,
    isLoading: Boolean,
    onGenerate: () -> Unit,
    onCitationClick: (String) -> Unit,
    onAskDocente: (GlossaryTerm) -> Unit,
    onSaveToNotes: (GlossaryTerm) -> Unit
) {
    val colors = LocalCatedraColors.current
    var query by remember { mutableStateOf("") }

    val filtered = remember(terms, query) {
        val q = query.trim()
        if (q.isBlank()) terms
        else terms.filter {
            it.term.contains(q, ignoreCase = true) ||
                it.definitionInDoc.contains(q, ignoreCase = true) ||
                it.disciplinaryContext.contains(q, ignoreCase = true)
        }
    }

    when {
        isLoading -> StudioLoadingBox("Extrayendo glosario técnico y terminología del documento...")
        terms.isEmpty() -> {
            Box(modifier = Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.MenuBook, contentDescription = null, tint = colors.accent, modifier = Modifier.size(34.dp))
                    Text("Glosario técnico y precisión terminológica", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                    Text(
                        text = "Define cada término clave según el autor en el texto, su significado en la disciplina y con qué conceptos no debe confundirse.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(colors.accent)
                            .clickable(onClick = onGenerate)
                            .padding(horizontal = 18.dp, vertical = 10.dp)
                    ) {
                        Text("Construir Glosario", color = Color.White, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        else -> {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Search, contentDescription = null, tint = colors.textMuted, modifier = Modifier.size(18.dp))
                    TextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("Filtrar término o concepto...", color = colors.textMuted) },
                        singleLine = true,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            focusedTextColor = colors.textPrimary,
                            unfocusedTextColor = colors.textPrimary
                        ),
                        modifier = Modifier.weight(1f)
                    )
                }
                HorizontalDivider(thickness = 0.5.dp, color = colors.divider)
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item { Spacer(Modifier.height(4.dp)) }
                    items(filtered, key = { it.term }) { item ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(colors.surface)
                                .border(0.6.dp, colors.divider, RoundedCornerShape(14.dp))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = item.term,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.textPrimary,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f)
                                )
                                if (item.citationRef.isNotBlank()) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(colors.citationBg)
                                            .clickable { onCitationClick(item.citationRef) }
                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        Text("↗ ${item.citationRef}", style = MaterialTheme.typography.labelSmall, color = colors.citationText, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                            Text(
                                text = item.definitionInDoc,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textPrimary
                            )
                            if (item.disciplinaryContext.isNotBlank()) {
                                Text(
                                    text = "En la disciplina: ${item.disciplinaryContext}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textSecondary
                                )
                            }
                            if (item.confusionWarning.isNotBlank()) {
                                Text(
                                    text = "Precaución terminológica: ${item.confusionWarning}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.warning
                                )
                            }
                            if (item.relatedTerms.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    item.relatedTerms.forEach { rel ->
                                        Text(
                                            text = "#$rel",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.textMuted
                                        )
                                    }
                                }
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.padding(top = 2.dp)
                            ) {
                                Text(
                                    text = "Dialogar con Docente",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.accent,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.clickable { onAskDocente(item) }
                                )
                                Text(
                                    text = "Guardar en .md",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary,
                                    modifier = Modifier.clickable { onSaveToNotes(item) }
                                )
                            }
                        }
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MindMapStudioPane(
    mindMap: MindMapData?,
    isLoading: Boolean,
    onGenerate: () -> Unit,
    onCitationClick: (String) -> Unit,
    onExploreWithDocente: (MindMapBranch) -> Unit
) {
    val colors = LocalCatedraColors.current
    when {
        isLoading -> StudioLoadingBox("Construyendo Mapa Conceptual jerárquico...")
        mindMap == null -> {
            Box(modifier = Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.AccountTree, contentDescription = null, tint = colors.accent, modifier = Modifier.size(34.dp))
                    Text("Mapa Conceptual Interactivo (Mind Map)", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                    Text(
                        text = "Visualiza la tesis central, ejes argumentales y subconceptos. Toca cualquier nodo para explorarlo a fondo con el Docente.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(colors.accent)
                            .clickable(onClick = onGenerate)
                            .padding(horizontal = 18.dp, vertical = 10.dp)
                    ) {
                        Text("Generar Mapa Conceptual", color = Color.White, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        else -> {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    Spacer(Modifier.height(6.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.accentSoft)
                            .border(0.8.dp, colors.accent.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text("NÚCLEO CENTRAL", style = MaterialTheme.typography.labelSmall, color = colors.accent, fontWeight = FontWeight.Bold)
                        Text(mindMap.centralTopic, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                        if (mindMap.centralThesis.isNotBlank()) {
                            Text(mindMap.centralThesis, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                        }
                    }
                }
                items(mindMap.branches, key = { it.id }) { branch ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.surface)
                            .border(0.6.dp, colors.divider, RoundedCornerShape(14.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "├─ ${branch.title}",
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.textPrimary,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            if (branch.citationRef.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(colors.citationBg)
                                        .clickable { onCitationClick(branch.citationRef) }
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text("↗ ${branch.citationRef}", style = MaterialTheme.typography.labelSmall, color = colors.citationText, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        if (branch.summary.isNotBlank()) {
                            Text(branch.summary, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                        }
                        if (branch.subconcepts.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                branch.subconcepts.forEach { sub ->
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(colors.surfaceElevated)
                                            .padding(horizontal = 9.dp, vertical = 4.dp)
                                    ) {
                                        Text(sub, style = MaterialTheme.typography.labelSmall, color = colors.textPrimary)
                                    }
                                }
                            }
                        }
                        Text(
                            text = "↗ Explorar esta rama con el Docente",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.accent,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .clickable { onExploreWithDocente(branch) }
                        )
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun StudioChoiceChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalCatedraColors.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) colors.accentSoft else colors.surface)
            .border(0.6.dp, if (selected) colors.accent else colors.divider, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) colors.accent else colors.textSecondary,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
        )
    }
}

@Composable
private fun DifficultyBadge(level: String) {
    val colors = LocalCatedraColors.current
    val low = level.lowercase()
    val tint = when {
        low.contains("fácil") || low.contains("facil") -> colors.success
        low.contains("difícil") || low.contains("dificil") -> Color(0xFF9C54B8)
        else -> colors.warning
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(tint.copy(alpha = 0.14f))
            .padding(horizontal = 7.dp, vertical = 2.dp)
    ) {
        Text(
            text = level.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            fontWeight = FontWeight.Bold,
            fontSize = 10.sp
        )
    }
}

@Composable
private fun QuizQuestionCard(
    q: QuizQuestion,
    selectedIndex: Int?,
    hintRevealed: Boolean,
    onSelect: (Int) -> Unit,
    onToggleHint: () -> Unit,
    onAskDocente: () -> Unit,
    onCitationClick: (String) -> Unit
) {
    val colors = LocalCatedraColors.current
    val answered = selectedIndex != null

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surface)
            .border(0.6.dp, colors.divider, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "PREGUNTA ${q.id}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.accent,
                    fontWeight = FontWeight.Bold
                )
                DifficultyBadge(q.difficultyLabel)
            }
            if (q.citationRef.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.citationBg)
                        .clickable { onCitationClick(q.citationRef) }
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text("↗ ${q.citationRef}", style = MaterialTheme.typography.labelSmall, color = colors.citationText, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Text(text = q.question, style = MaterialTheme.typography.titleSmall, color = colors.textPrimary, lineHeight = 20.sp)

        if (q.hint.isNotBlank()) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.warning.copy(alpha = 0.12f))
                    .clickable(onClick = onToggleHint)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.Lightbulb, contentDescription = null, tint = colors.warning, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(5.dp))
                Text(
                    text = if (hintRevealed) "Ocultar pista" else "Ver pista",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.warning,
                    fontWeight = FontWeight.SemiBold
                )
            }
            if (hintRevealed) {
                Text(
                    text = q.hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceElevated)
                        .padding(10.dp)
                )
            }
        }

        q.options.forEachIndexed { idx, opt ->
            val isChosen = selectedIndex == idx
            val isCorrect = idx == q.correctIndex
            val bg = when {
                !answered -> colors.surfaceElevated
                isCorrect -> colors.success.copy(alpha = 0.16f)
                isChosen && !isCorrect -> colors.danger.copy(alpha = 0.15f)
                else -> colors.surfaceElevated.copy(alpha = 0.5f)
            }
            val border = when {
                !answered -> colors.divider
                isCorrect -> colors.success
                isChosen && !isCorrect -> colors.danger
                else -> Color.Transparent
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(bg)
                    .border(0.8.dp, border, RoundedCornerShape(10.dp))
                    .clickable(enabled = !answered) { onSelect(idx) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${('A' + idx)}.",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textSecondary,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.width(22.dp)
                )
                Text(
                    text = opt,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                if (answered && isCorrect) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = colors.success, modifier = Modifier.size(18.dp))
                } else if (answered && isChosen) {
                    Icon(Icons.Rounded.Close, contentDescription = null, tint = colors.danger, modifier = Modifier.size(18.dp))
                }
            }
        }

        if (answered) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.surfaceElevated)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("Sustento en el texto:", style = MaterialTheme.typography.labelSmall, color = colors.success, fontWeight = FontWeight.Bold)
                Text(q.explanation, style = MaterialTheme.typography.bodySmall, color = colors.textPrimary)
                if (q.commonMisconception.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text("Error frecuente:", style = MaterialTheme.typography.labelSmall, color = colors.warning, fontWeight = FontWeight.Bold)
                    Text(q.commonMisconception, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                }
                Row(
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .clickable(onClick = onAskDocente),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Chat, contentDescription = null, tint = colors.accent, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Conversar esta duda con el Docente", style = MaterialTheme.typography.labelSmall, color = colors.accent, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun FlashcardsStudioPane(
    cards: List<FlashcardItem>,
    masteredIds: Set<Int>,
    isLoading: Boolean,
    onGenerate: () -> Unit,
    onCitationClick: (String) -> Unit,
    onToggleMastered: (Int) -> Unit,
    onSaveMastered: (FlashcardItem) -> Unit
) {
    val colors = LocalCatedraColors.current
    var filterMode by remember { mutableStateOf("Todas") } // "Todas", "Repasar", "Dominadas"
    val visibleCards = remember(cards, masteredIds, filterMode) {
        when (filterMode) {
            "Repasar" -> cards.filter { it.id !in masteredIds }
            "Dominadas" -> cards.filter { it.id in masteredIds }
            else -> cards
        }
    }
    var cardIndex by remember(visibleCards.size, filterMode) { mutableIntStateOf(0) }
    var flipped by remember(cardIndex, visibleCards.size) { mutableStateOf(false) }
    var showHint by remember(cardIndex, visibleCards.size) { mutableStateOf(false) }

    when {
        isLoading -> StudioLoadingBox("Generando tarjetas de recuerdo activo...")
        cards.isEmpty() -> {
            Box(modifier = Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.Style, contentDescription = null, tint = colors.accent, modifier = Modifier.size(36.dp))
                    Text("Tarjetas de recuerdo activo (de fácil a complejo)", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(colors.accent)
                            .clickable(onClick = onGenerate)
                            .padding(horizontal = 18.dp, vertical = 10.dp)
                    ) {
                        Text("Generar Tarjetas", color = Color.White, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        else -> {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
            ) {
                // Filtro minimalista estilo NotebookLM (Todas / Por repasar / Dominadas)
                MinimalistTabBar(
                    items = listOf(
                        MinimalTabItem("Todas", "Todas", cards.size),
                        MinimalTabItem("Repasar", "Por repasar", cards.size - masteredIds.size),
                        MinimalTabItem("Dominadas", "Dominadas", masteredIds.size)
                    ),
                    selectedId = filterMode,
                    onSelect = { filterMode = it },
                    containerColor = colors.background
                )

                if (visibleCards.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = if (filterMode == "Repasar") "¡Excelente! Ya marcaste todas las tarjetas como dominadas."
                            else "Aún no has marcado tarjetas como dominadas.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary
                        )
                    }
                } else {
                    val safeIdx = cardIndex.coerceIn(0, visibleCards.lastIndex)
                    val card = visibleCards[safeIdx]
                    val isMastered = card.id in masteredIds

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(18.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Tarjeta ${safeIdx + 1} de ${visibleCards.size}", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
                                DifficultyBadge(card.difficultyLabel)
                            }
                            if (card.citationRef.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(colors.citationBg)
                                        .clickable { onCitationClick(card.citationRef) }
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                ) {
                                    Text("↗ ${card.citationRef}", style = MaterialTheme.typography.labelSmall, color = colors.citationText, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .padding(vertical = 16.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(if (flipped) colors.accentSoft else colors.surfaceElevated)
                                .border(1.dp, if (flipped) colors.accent else colors.divider, RoundedCornerShape(20.dp))
                                .clickable { flipped = !flipped }
                                .padding(22.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = if (flipped) "RESPUESTA" else "CONCEPTO / PREGUNTA",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.accent,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(14.dp))
                            Text(
                                text = if (flipped) card.back else card.front,
                                style = MaterialTheme.typography.titleMedium.copy(lineHeight = 24.sp),
                                color = colors.textPrimary
                            )
                            if (!flipped && card.hint.isNotBlank()) {
                                Spacer(Modifier.height(16.dp))
                                if (showHint) {
                                    Text("Pista: ${card.hint}", style = MaterialTheme.typography.bodySmall, color = colors.warning)
                                } else {
                                    Text(
                                        text = "Ver pista",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.warning,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.clickable { showHint = true }
                                    )
                                }
                            }
                            Spacer(Modifier.height(20.dp))
                            Text(
                                text = if (flipped) "Toca para voltear" else "Toca la tarjeta para revelar",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textMuted
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = { if (safeIdx > 0) cardIndex = safeIdx - 1 }, enabled = safeIdx > 0) {
                                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = "Anterior", tint = if (safeIdx > 0) colors.textPrimary else colors.textMuted)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(if (isMastered) colors.success.copy(alpha = 0.16f) else colors.surfaceElevated)
                                        .clickable {
                                            if (!isMastered) onSaveMastered(card) else onToggleMastered(card.id)
                                            if (safeIdx < visibleCards.lastIndex) cardIndex = safeIdx + 1
                                        }
                                        .padding(horizontal = 13.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = if (isMastered) colors.success else colors.textSecondary, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        text = if (isMastered) "Dominada" else "Lo domino (.md)",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (isMastered) colors.success else colors.textPrimary
                                    )
                                }
                            }
                            IconButton(onClick = { if (safeIdx < visibleCards.lastIndex) cardIndex = safeIdx + 1 }, enabled = safeIdx < visibleCards.lastIndex) {
                                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = "Siguiente", tint = if (safeIdx < visibleCards.lastIndex) colors.textPrimary else colors.textMuted)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StudyGuideStudioPane(
    selectedType: StudioArtifactType,
    markdown: String,
    isLoading: Boolean,
    onSelectType: (StudioArtifactType) -> Unit,
    onRegenerate: () -> Unit,
    onSpeak: () -> Unit,
    onSaveToNotes: () -> Unit
) {
    val colors = LocalCatedraColors.current

    Column(modifier = Modifier.fillMaxSize()) {
        // Selector minimalista de los 5 artefactos de síntesis de NotebookLM
        MinimalistTabBar(
            items = StudioArtifactType.entries.map { MinimalTabItem(it, it.shortLabel) },
            selectedId = selectedType,
            onSelect = onSelectType,
            containerColor = colors.background
        )

        when {
            isLoading -> StudioLoadingBox("Elaborando ${selectedType.fullTitle}...")
            markdown.isBlank() -> {
                Box(modifier = Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = colors.accent, modifier = Modifier.size(34.dp))
                        Text(selectedType.fullTitle, style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .background(colors.accent)
                                .clickable(onClick = onRegenerate)
                                .padding(horizontal = 18.dp, vertical = 10.dp)
                        ) {
                            Text("Generar ${selectedType.shortLabel}", color = Color.White, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            else -> {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(18.dp)
                ) {
                    FormattedStudyText(text = markdown, color = colors.textPrimary)
                }
                HorizontalDivider(thickness = 0.5.dp, color = colors.divider)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface)
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.surfaceElevated)
                            .clickable(onClick = onSpeak)
                            .padding(vertical = 9.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null, tint = colors.accent, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Escuchar", style = MaterialTheme.typography.labelMedium, color = colors.textPrimary)
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.accent)
                            .clickable(onClick = onSaveToNotes)
                            .padding(vertical = 9.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.BookmarkAdd, contentDescription = null, tint = Color.White, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Guardar en .md", style = MaterialTheme.typography.labelMedium, color = Color.White)
                    }
                }
            }
        }
    }
}
