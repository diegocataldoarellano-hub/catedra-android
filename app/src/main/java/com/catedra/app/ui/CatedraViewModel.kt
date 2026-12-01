package com.catedra.app.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.catedra.app.data.ai.DocenteAiEngine
import com.catedra.app.data.local.CatedraDatabase
import com.catedra.app.data.local.CompactKnowledgeStore
import com.catedra.app.data.local.SettingsStore
import com.catedra.app.data.local.WhatsAppDocsScanner
import com.catedra.app.data.local.formatCompactSize
import com.catedra.app.data.model.AppSettings
import com.catedra.app.data.model.AudioOverviewStyle
import com.catedra.app.data.model.ChatMessage
import com.catedra.app.data.model.DocSection
import com.catedra.app.data.model.DocType
import com.catedra.app.data.model.DriveFileItem
import com.catedra.app.data.model.FlashcardItem
import com.catedra.app.data.model.GlossaryTerm
import com.catedra.app.data.model.LocalDocEntry
import com.catedra.app.data.model.MessageRole
import com.catedra.app.data.model.MindMapBranch
import com.catedra.app.data.model.NoteCategory
import com.catedra.app.data.model.PaperResult
import com.catedra.app.data.model.QuizDifficulty
import com.catedra.app.data.model.QuizQuestion
import com.catedra.app.data.model.QuizSessionState
import com.catedra.app.data.model.StorageStats
import com.catedra.app.data.model.StudioArtifactType
import com.catedra.app.data.model.StudyDocument
import com.catedra.app.data.model.StudyNote
import com.catedra.app.data.parser.UniversalDocumentParser
import com.catedra.app.data.remote.AcademicPaperService
import com.catedra.app.data.remote.GoogleDriveService
import com.catedra.app.media.TtsUiState
import com.catedra.app.media.VoiceAndTtsManager
import com.catedra.app.media.VoiceInputState
import com.catedra.app.media.VoiceTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

enum class DocumentTab(val label: String) {
    DIALOGO("Diálogo"),
    LECTOR("Lector"),
    ESTUDIO("Estudio"),
    GLOSARIO("Glosario"),
    NOTAS("Notas")
}

sealed class CatedraScreen {
    object Home : CatedraScreen()
    data class Chat(val documentId: String) : CatedraScreen()
    data class Reader(val documentId: String, val initialSectionIndex: Int = 0) : CatedraScreen()
    data class Notes(val documentId: String) : CatedraScreen()
    data class Papers(val initialQuery: String = "", val contextDocId: String? = null) : CatedraScreen()
    data class Quiz(val documentId: String, val initialSubTab: String = "Quiz") : CatedraScreen()
    object Ecosystem : CatedraScreen()
    object WhatsAppDocs : CatedraScreen()
    object Drive : CatedraScreen()
    object Settings : CatedraScreen()
}

data class CatedraUiState(
    val currentScreen: CatedraScreen = CatedraScreen.Home,
    val documents: List<StudyDocument> = emptyList(),
    val selectedFolderTab: String = "Todos",
    val homeSearchQuery: String = "",
    val activeDocument: StudyDocument? = null,
    val activeSections: List<DocSection> = emptyList(),
    val activeMessages: List<ChatMessage> = emptyList(),
    val activeNotes: List<StudyNote> = emptyList(),
    val activeGlossary: List<GlossaryTerm> = emptyList(),
    val activeNoteFileBytes: Long = 0L,
    val isTeacherThinking: Boolean = false,
    val isImportingDocument: Boolean = false,
    val importStatusText: String = "",
    val continuousVoiceMode: Boolean = false,
    val settings: AppSettings = AppSettings(),
    val storageStats: StorageStats = StorageStats(0, 0, 0, 0, 0),
    val snackbarMessage: String? = null,
    // Reader state
    val readerSectionIndex: Int = 0,
    val readerVisualBitmap: Bitmap? = null,
    val isLoadingVisualPage: Boolean = false,
    val readerTranslatedText: String? = null,
    val isTranslatingSection: Boolean = false,
    // Papers state
    val paperResults: List<PaperResult> = emptyList(),
    val isSearchingPapers: Boolean = false,
    val suggestedPaperQueries: List<String> = emptyList(),
    val downloadingPaperId: String? = null,
    // Drive state
    val driveFiles: List<DriveFileItem> = emptyList(),
    val isLoadingDrive: Boolean = false,
    // NVIDIA live catalog
    val nvidiaCatalogModels: List<String> = emptyList(),
    val isLoadingNvidiaCatalog: Boolean = false,
    val isTestingConnection: Boolean = false,
    val connectionTestResult: String? = null,
    // Quiz & Google Forms
    val quizState: QuizSessionState = QuizSessionState(),
    // WhatsApp Documents (solo documentos)
    val whatsappDocs: List<LocalDocEntry> = emptyList(),
    val isLoadingWhatsAppDocs: Boolean = false
)

class CatedraViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val db = CatedraDatabase(appContext)
    private val settingsStore = SettingsStore(appContext)
    val knowledgeStore = CompactKnowledgeStore(appContext)
    private val aiEngine = DocenteAiEngine()
    private val paperService = AcademicPaperService()
    private val driveService = GoogleDriveService()
    val voiceManager = VoiceAndTtsManager(appContext)

    private val _uiState = MutableStateFlow(CatedraUiState())
    val uiState: StateFlow<CatedraUiState> = _uiState.asStateFlow()

    val ttsState: StateFlow<TtsUiState> = voiceManager.ttsState
    val voiceState: StateFlow<VoiceInputState> = voiceManager.voiceState

    private val backStack = ArrayDeque<CatedraScreen>()

    init {
        val loadedSettings = settingsStore.load()
        voiceManager.setSpeechRate(loadedSettings.speechRate)
        _uiState.update {
            it.copy(
                settings = loadedSettings,
                documents = db.getAllDocuments(),
                storageStats = knowledgeStore.getStorageStats()
            )
        }
    }

    private val autoGlossaryAttemptedIds = mutableSetOf<String>()

    /**
     * Navegación plana y minimalista entre las 5 pestañas de un documento activo
     * (Diálogo, Lector, Estudio, Glosario, Notas) sin apilar ciclos repetidos en el botón Atrás.
     */
    fun switchDocumentTab(tab: DocumentTab) {
        val doc = _uiState.value.activeDocument ?: return
        val target: CatedraScreen = when (tab) {
            DocumentTab.DIALOGO -> CatedraScreen.Chat(doc.id)
            DocumentTab.LECTOR -> CatedraScreen.Reader(doc.id, _uiState.value.readerSectionIndex)
            DocumentTab.ESTUDIO -> CatedraScreen.Quiz(doc.id, initialSubTab = "Quiz")
            DocumentTab.GLOSARIO -> CatedraScreen.Quiz(doc.id, initialSubTab = "Glosario")
            DocumentTab.NOTAS -> CatedraScreen.Notes(doc.id)
        }
        val current = _uiState.value.currentScreen
        if (current == target) return

        if (current is CatedraScreen.Chat && target !is CatedraScreen.Chat && _uiState.value.continuousVoiceMode) {
            voiceManager.stopListening()
            _uiState.update { it.copy(continuousVoiceMode = false) }
        }

        // Si veníamos de Diálogo, guardamos Diálogo una sola vez para que Atrás vuelva a Diálogo -> Home
        val isDocScreen: (CatedraScreen) -> Boolean = {
            it is CatedraScreen.Chat || it is CatedraScreen.Reader || it is CatedraScreen.Quiz || it is CatedraScreen.Notes
        }
        if (target is CatedraScreen.Chat) {
            while (backStack.lastOrNull()?.let(isDocScreen) == true) {
                backStack.removeLast()
            }
        } else if (current is CatedraScreen.Chat && backStack.lastOrNull() !is CatedraScreen.Chat) {
            backStack.addLast(current)
        }

        _uiState.update { it.copy(currentScreen = target) }
        when (target) {
            is CatedraScreen.Chat -> loadDocumentSession(doc.id)
            is CatedraScreen.Reader -> {
                loadDocumentSession(doc.id)
                jumpReaderToSection(target.initialSectionIndex)
            }
            is CatedraScreen.Notes -> loadDocumentSession(doc.id)
            is CatedraScreen.Quiz -> {
                loadDocumentSession(doc.id)
                if (target.initialSubTab == "Glosario") {
                    if (_uiState.value.activeGlossary.isEmpty() && !_uiState.value.quizState.isLoadingGlossary) {
                        generateGlossaryForActiveDocument()
                    }
                } else if (_uiState.value.quizState.documentId != doc.id || _uiState.value.quizState.questions.isEmpty()) {
                    generateQuizForActiveDocument()
                }
            }
            else -> Unit
        }
    }

    fun navigateTo(screen: CatedraScreen) {
        val current = _uiState.value.currentScreen
        if (current is CatedraScreen.Chat && screen !is CatedraScreen.Chat) {
            if (_uiState.value.continuousVoiceMode) {
                voiceManager.stopListening()
                _uiState.update { it.copy(continuousVoiceMode = false) }
            }
        }
        if (current != screen) {
            if (backStack.lastOrNull() == screen) {
                backStack.removeLast()
            } else {
                backStack.addLast(current)
                while (backStack.size > 25) backStack.removeFirst()
            }
        }
        _uiState.update { it.copy(currentScreen = screen) }
        when (screen) {
            is CatedraScreen.Chat -> loadDocumentSession(screen.documentId)
            is CatedraScreen.Reader -> {
                loadDocumentSession(screen.documentId)
                jumpReaderToSection(screen.initialSectionIndex)
            }
            is CatedraScreen.Notes -> loadDocumentSession(screen.documentId)
            is CatedraScreen.Papers -> {
                if (screen.initialQuery.isNotBlank()) {
                    searchPapers(screen.initialQuery)
                }
            }
            is CatedraScreen.Quiz -> {
                loadDocumentSession(screen.documentId)
                val q = _uiState.value.quizState
                if (screen.initialSubTab == "Glosario") {
                    if (_uiState.value.activeGlossary.isEmpty() && !q.isLoadingGlossary) {
                        generateGlossaryForActiveDocument()
                    }
                } else if (q.documentId != screen.documentId || q.questions.isEmpty()) {
                    generateQuizForActiveDocument()
                }
            }
            is CatedraScreen.Ecosystem -> {
                refreshHome()
            }
            is CatedraScreen.WhatsAppDocs -> {
                refreshWhatsAppDocs()
            }
            is CatedraScreen.Drive -> {
                if (_uiState.value.settings.hasDriveConnected() && _uiState.value.driveFiles.isEmpty()) {
                    loadDriveFiles()
                }
            }
            is CatedraScreen.Home -> refreshHome()
            is CatedraScreen.Settings -> {
                _uiState.update { it.copy(storageStats = knowledgeStore.getStorageStats()) }
            }
        }
    }

    fun navigateBack(): Boolean {
        val current = _uiState.value.currentScreen
        if (current is CatedraScreen.Chat && _uiState.value.continuousVoiceMode) {
            voiceManager.stopListening()
        }
        if (backStack.isEmpty()) {
            if (current != CatedraScreen.Home) {
                _uiState.update { it.copy(currentScreen = CatedraScreen.Home, continuousVoiceMode = false) }
                refreshHome()
                return true
            }
            return false
        }
        val prev = backStack.removeLast()
        val keepContinuous = prev is CatedraScreen.Chat && _uiState.value.continuousVoiceMode
        if (prev is CatedraScreen.Home) {
            _uiState.update { it.copy(currentScreen = prev, continuousVoiceMode = false) }
            refreshHome()
        } else {
            _uiState.update { it.copy(currentScreen = prev, continuousVoiceMode = keepContinuous) }
        }
        return true
    }

    fun refreshHome() {
        _uiState.update {
            it.copy(
                documents = db.getAllDocuments(),
                storageStats = knowledgeStore.getStorageStats()
            )
        }
    }

    fun setHomeFolderTab(tab: String) {
        _uiState.update { it.copy(selectedFolderTab = tab) }
    }

    fun setHomeSearchQuery(q: String) {
        _uiState.update { it.copy(homeSearchQuery = q) }
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun showMessage(msg: String) {
        _uiState.update { it.copy(snackbarMessage = msg) }
    }

    private fun loadDocumentSession(docId: String) {
        val doc = db.getAllDocuments().firstOrNull { it.id == docId } ?: return
        val switchingDoc = _uiState.value.activeDocument?.id != docId
        val sections = knowledgeStore.loadSections(docId)
        val messages = db.getMessages(docId)
        val notes = db.getNotes(docId)
        val cachedGlossary = knowledgeStore.loadGlossary(docId)
        val noteBytes = knowledgeStore.getNoteFileSizeBytes(doc)
        _uiState.update { state ->
            val syncedQuiz = if (state.quizState.documentId == docId) {
                state.quizState.copy(glossary = cachedGlossary.ifEmpty { state.quizState.glossary })
            } else {
                QuizSessionState(documentId = docId, documentTitle = doc.title, glossary = cachedGlossary)
            }
            state.copy(
                activeDocument = doc,
                activeSections = sections,
                activeMessages = messages,
                activeNotes = notes,
                activeGlossary = cachedGlossary,
                activeNoteFileBytes = noteBytes,
                quizState = syncedQuiz,
                readerSectionIndex = if (switchingDoc) 0 else state.readerSectionIndex,
                readerVisualBitmap = if (switchingDoc) null else state.readerVisualBitmap,
                readerTranslatedText = if (switchingDoc) null else state.readerTranslatedText,
                isTranslatingSection = if (switchingDoc) false else state.isTranslatingSection
            )
        }
        // Extracción silenciosa en segundo plano del Glosario Técnico la primera vez que se abre un documento
        val s = _uiState.value.settings
        if (cachedGlossary.isEmpty() &&
            s.autoExtractGlossary &&
            (s.hasActiveKey() || s.hasNvidiaSkillsReady()) &&
            sections.isNotEmpty() &&
            autoGlossaryAttemptedIds.add(docId)
        ) {
            viewModelScope.launch {
                aiEngine.generateDocumentGlossary(s, doc, sections, termCount = 10)
                    .onSuccess { terms ->
                        knowledgeStore.saveGlossary(docId, terms)
                        _uiState.update { st ->
                            if (st.activeDocument?.id != docId) return@update st
                            st.copy(
                                activeGlossary = terms,
                                quizState = st.quizState.copy(glossary = terms, isLoadingGlossary = false)
                            )
                        }
                    }
            }
        }
    }

    /**
     * Importa cualquier documento desde Android SAF (almacenamiento del celular o Google Drive),
     * foto de cámara, o intent externo (Abrir con / Compartir con Cátedra).
     */
    fun importDocumentFromUri(
        uri: Uri,
        forcedFileName: String? = null,
        forcedMime: String? = null,
        localCachedPath: String? = null,
        paperMeta: PaperResult? = null,
        driveFileId: String? = null
    ) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isImportingDocument = true,
                    importStatusText = "Leyendo e indexando documento..."
                )
            }
            // Conservar permiso persistente SAF si es content://
            if (uri.scheme == "content") {
                runCatching {
                    appContext.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }

            val parsedResult = runCatching {
                UniversalDocumentParser.parseUri(appContext, uri, forcedFileName, forcedMime)
            }

            parsedResult.onSuccess { parsed ->
                val docId = UUID.randomUUID().toString()
                val now = System.currentTimeMillis()
                val docType = if (paperMeta != null) DocType.PAPER else parsed.docType
                val doc = StudyDocument(
                    id = docId,
                    title = paperMeta?.title ?: parsed.title,
                    fileName = parsed.fileName,
                    docType = docType,
                    sourceUri = uri.toString(),
                    localCachedPath = localCachedPath,
                    mimeType = parsed.mimeType,
                    totalSections = parsed.sections.size,
                    totalChars = parsed.totalChars,
                    createdAt = now,
                    updatedAt = now,
                    lastMessagePreview = "Documento listo (${parsed.sections.size} secciones). Conversa con el Docente.",
                    paperDoi = paperMeta?.doi,
                    paperAuthors = paperMeta?.authors,
                    paperYear = paperMeta?.year,
                    driveFileId = driveFileId
                )

                withContext(Dispatchers.IO) {
                    knowledgeStore.saveSectionsCompressed(docId, parsed.sections)
                    db.upsertDocument(doc)
                    knowledgeStore.writeMarkdownNotesFile(doc, emptyList())
                    val compressedKb = formatCompactSize(knowledgeStore.getCompressedIndexSizeBytes(docId))
                    val welcome = buildString {
                        append("He cargado **${doc.title}** (${parsed.sections.size} secciones · índice compacto de $compressedKb).\n\n")
                        if (parsed.sections.any { it.isVisualPage }) {
                            append("Detecté contenido visual o escaneado: puedes abrir el **Lector** arriba y tocar *Analizar visualmente* para que interprete gráficos, fórmulas o apuntes.\n\n")
                        }
                        append("¿Por dónde prefieres empezar? Puedo hacerte un **resumen citado**, plantearte **preguntas de comprensión**, escuchar tu explicación para detectar errores de entendimiento, o leerte el texto completo en voz alta.")
                    }
                    db.insertMessage(
                        ChatMessage(
                            id = UUID.randomUUID().toString(),
                            documentId = docId,
                            role = MessageRole.TEACHER,
                            content = welcome,
                            timestamp = now + 1,
                            engineBadge = "Cátedra"
                        )
                    )
                }

                _uiState.update {
                    it.copy(
                        isImportingDocument = false,
                        importStatusText = "",
                        documents = db.getAllDocuments(),
                        storageStats = knowledgeStore.getStorageStats()
                    )
                }
                navigateTo(CatedraScreen.Chat(docId))
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isImportingDocument = false,
                        importStatusText = "",
                        snackbarMessage = "No se pudo abrir el documento: ${err.message}"
                    )
                }
            }
        }
    }

    /**
     * Crea una lectura rápida desde texto pegado (apuntes, artículo copiado o resumen de paper).
     */
    fun createTextStudyDocument(
        title: String,
        bodyText: String,
        paperMeta: PaperResult? = null
    ) {
        viewModelScope.launch {
            val safeTitle = title.trim().ifBlank { "Lectura rápida" }
            val safeBody = bodyText.trim()
            if (safeBody.isBlank()) {
                showMessage("Escribe o pega algún texto para estudiar.")
                return@launch
            }
            val file = File(knowledgeStore.importsDir, "txt_${System.currentTimeMillis()}.txt")
            withContext(Dispatchers.IO) {
                file.writeText(safeBody, Charsets.UTF_8)
            }
            importDocumentFromUri(
                uri = Uri.fromFile(file),
                forcedFileName = "$safeTitle.txt",
                forcedMime = "text/plain",
                localCachedPath = file.absolutePath,
                paperMeta = paperMeta
            )
        }
    }

    fun togglePinDocument(doc: StudyDocument) {
        db.togglePinDocument(doc.id, !doc.isPinned)
        refreshHome()
    }

    fun renameDocument(docId: String, newTitle: String) {
        val clean = newTitle.trim()
        if (clean.isBlank()) return
        val oldDoc = db.getAllDocuments().firstOrNull { it.id == docId }
        val oldNoteFile = oldDoc?.let { knowledgeStore.noteFileFor(it) }
        db.renameDocument(docId, clean)
        val updatedDoc = db.getAllDocuments().firstOrNull { it.id == docId }
        if (updatedDoc != null) {
            val newNoteFile = knowledgeStore.noteFileFor(updatedDoc)
            if (oldNoteFile != null && oldNoteFile != newNoteFile && oldNoteFile.exists()) {
                oldNoteFile.delete()
            }
            knowledgeStore.writeMarkdownNotesFile(updatedDoc, db.getNotes(docId))
        }
        refreshHome()
        if (_uiState.value.activeDocument?.id == docId) {
            loadDocumentSession(docId)
        }
    }

    fun deleteDocument(doc: StudyDocument) {
        voiceManager.stopSpeaking()
        knowledgeStore.deleteDocumentFiles(doc)
        db.deleteDocument(doc.id)
        if (_uiState.value.activeDocument?.id == doc.id) {
            backStack.clear()
            _uiState.update { it.copy(currentScreen = CatedraScreen.Home, activeDocument = null) }
        }
        refreshHome()
        showMessage("Lectura eliminada.")
    }

    fun sendChatMessage(
        rawText: String,
        isVoiceInput: Boolean = false,
        attachVisualSectionIndex: Int? = null
    ) {
        val doc = _uiState.value.activeDocument ?: return
        val prompt = rawText.trim()
        if (prompt.isBlank() || _uiState.value.isTeacherThinking) return

        // Comandos pedagógicos rápidos estilo Telegram / LearnLM
        val lowerCmd = prompt.lowercase()
        val forceApa7Lookup = lowerCmd == "/apa" || lowerCmd == "/fuentes" || lowerCmd == "/debate" || lowerCmd == "/critica"
        val effectivePrompt = when (lowerCmd) {
            "/resumen" -> "Hazme un resumen profundo, claro y estructurado del documento completo, citando las secciones/páginas exactas de cada idea clave y aclarando la terminología central."
            "/glosario" -> "Explica con claridad el glosario y la terminología técnica esencial de este documento: cómo usa cada término el autor [Pág. X], qué significa en la disciplina y qué confusiones debo evitar."
            "/apa", "/fuentes" -> "Contextualiza el tema y las tesis de este documento dentro de la literatura científica actual usando repositorios formales verificados en estricto formato APA 7ª edición."
            "/mapa" -> "Traza un mapa conceptual jerárquico claro de la tesis central, ejes principales y subconceptos del documento con sus citas [Pág. X]."
            "/preguntas" -> "Hazme 3 preguntas progresivas de comprensión (una literal, una inferencial y una crítica) sobre el documento para verificar si realmente lo entendí. Espera mis respuestas antes de dar las soluciones."
            "/evaluar" -> "Quiero explicarte el documento con mis propias palabras para que detectes errores de comprensión, imprecisiones terminológicas o matices que se me escapen. Indícame qué punto clave debería explicarte primero."
            "/critica", "/debate" -> "Ayúdame a hacer un análisis crítico y debate académico riguroso de este texto: tesis central, calidad de la evidencia, supuestos implícitos, posibles sesgos y contraste con fuentes formales en APA 7ª edición."
            "/conceptos" -> "Extrae los conceptos fundamentales del documento y explica cómo se relacionan entre sí, siempre citando dónde aparecen."
            else -> prompt
        }

        val userMsg = ChatMessage(
            id = UUID.randomUUID().toString(),
            documentId = doc.id,
            role = MessageRole.USER,
            content = prompt,
            timestamp = System.currentTimeMillis(),
            isVoiceInput = isVoiceInput,
            attachedSectionIndex = attachVisualSectionIndex
        )

        db.insertMessage(userMsg)
        val updatedMessages = db.getMessages(doc.id)
        _uiState.update {
            it.copy(
                activeMessages = updatedMessages,
                isTeacherThinking = true
            )
        }

        viewModelScope.launch {
            val curSettings = _uiState.value.settings
            // Preparar imagen visual si el documento es imagen o el usuario adjuntó una página visual del PDF
            val imageB64: String? = when {
                doc.docType == DocType.IMAGE -> {
                    UniversalDocumentParser.loadImageBitmap(appContext, doc.sourceUri, doc.localCachedPath)
                        ?.let { UniversalDocumentParser.bitmapToBase64Jpeg(it) }
                }
                attachVisualSectionIndex != null && (doc.docType == DocType.PDF || doc.docType == DocType.PAPER) -> {
                    UniversalDocumentParser.renderPdfPageBitmap(
                        appContext,
                        doc.sourceUri,
                        doc.localCachedPath,
                        (attachVisualSectionIndex - 1).coerceAtLeast(0),
                        targetWidthPx = 1200
                    )?.let { UniversalDocumentParser.bitmapToBase64Jpeg(it) }
                }
                else -> null
            }

            // Enriquecimiento en vivo desde repositorios formales (CrossRef/DOAJ/EuropePMC/OpenAlex) en norma APA 7ª ed.
            val shouldEnrichApa7 = forceApa7Lookup || (curSettings.enrichWithFormalApa7 && prompt.length >= 8)
            val formalSources: List<PaperResult> = if (shouldEnrichApa7) {
                withTimeoutOrNull(6500L) {
                    val academicQuery = aiEngine.buildAcademicQueryForDialogue(curSettings, doc, effectivePrompt)
                    paperService.searchFormalAcademicSourcesApa7(academicQuery, maxSources = 4)
                }.orEmpty()
            } else {
                emptyList()
            }

            val result = aiEngine.askTeacher(
                settings = curSettings,
                document = doc,
                sections = _uiState.value.activeSections,
                history = updatedMessages.dropLast(1),
                notes = _uiState.value.activeNotes,
                glossary = _uiState.value.activeGlossary,
                formalApaSources = formalSources,
                formatApa7 = paperService::formatApaCitation,
                formatInTextApa7 = paperService::formatInTextApa7,
                userPrompt = effectivePrompt,
                attachedImageBase64 = imageB64,
                focusSectionIndex = attachVisualSectionIndex
            )

            result.onSuccess { reply ->
                val teacherMsg = ChatMessage(
                    id = UUID.randomUUID().toString(),
                    documentId = doc.id,
                    role = MessageRole.TEACHER,
                    content = reply.content,
                    reasoning = reply.reasoning,
                    timestamp = System.currentTimeMillis(),
                    citedLabels = reply.citedLabels,
                    apaReferences = reply.apaReferences,
                    engineBadge = reply.engineBadge
                )
                db.insertMessage(teacherMsg)
                _uiState.update {
                    it.copy(
                        activeMessages = db.getMessages(doc.id),
                        documents = db.getAllDocuments(),
                        isTeacherThinking = false
                    )
                }

                // Lectura en voz alta automática si está activo Modo Diálogo Oral o auto-lectura
                val shouldSpeak = _uiState.value.continuousVoiceMode || _uiState.value.settings.autoReadTeacherReplies
                if (shouldSpeak) {
                    voiceManager.speakSingleMessage(reply.content) {
                        if (_uiState.value.continuousVoiceMode) {
                            startVoiceDictation(VoiceTarget.CHAT)
                        }
                    }
                }
            }.onFailure { err ->
                val errMsg = ChatMessage(
                    id = UUID.randomUUID().toString(),
                    documentId = doc.id,
                    role = MessageRole.SYSTEM,
                    content = err.message ?: "Error al consultar al Docente.",
                    timestamp = System.currentTimeMillis()
                )
                db.insertMessage(errMsg)
                _uiState.update {
                    it.copy(
                        activeMessages = db.getMessages(doc.id),
                        isTeacherThinking = false,
                        continuousVoiceMode = false
                    )
                }
            }
        }
    }

    fun toggleContinuousVoiceMode() {
        val next = !_uiState.value.continuousVoiceMode
        _uiState.update { it.copy(continuousVoiceMode = next) }
        if (next) {
            showMessage("Modo Diálogo Oral activo: habla con tu Docente.")
            startVoiceDictation(VoiceTarget.CHAT)
        } else {
            voiceManager.stopListening()
            voiceManager.stopSpeaking()
        }
    }

    fun startVoiceDictation(target: VoiceTarget, onNoteTranscribed: ((String) -> Unit)? = null) {
        voiceManager.startListening(target) { text, resolvedTarget ->
            if (resolvedTarget == VoiceTarget.CHAT) {
                sendChatMessage(text, isVoiceInput = true)
            } else {
                onNoteTranscribed?.invoke(text)
            }
        }
    }

    fun stopVoiceDictation() {
        voiceManager.stopListening()
    }

    // ---------- LECTOR VISUAL Y DE TEXTO COMPLETO ----------

    fun openReaderAtCitation(citationLabel: String) {
        val doc = _uiState.value.activeDocument ?: return
        val sections = _uiState.value.activeSections
        var targetIdx = sections.indexOfFirst { it.label.equals(citationLabel, ignoreCase = true) }
        if (targetIdx < 0) {
            val num = Regex("""(\d+)""").find(citationLabel)?.groupValues?.get(1)?.toIntOrNull()
            if (num != null) {
                targetIdx = sections.indexOfFirst { it.index == num }.coerceAtLeast(0)
            }
        }
        navigateTo(CatedraScreen.Reader(doc.id, targetIdx.coerceAtLeast(0)))
    }

    fun jumpReaderToSection(zeroBasedIndex: Int, syncTtsIfReading: Boolean = false) {
        val doc = _uiState.value.activeDocument ?: return
        val sections = _uiState.value.activeSections
        val safeIdx = zeroBasedIndex.coerceIn(0, (sections.size - 1).coerceAtLeast(0))
        _uiState.update {
            it.copy(
                readerSectionIndex = safeIdx,
                isLoadingVisualPage = true,
                readerTranslatedText = null,
                isTranslatingSection = false
            )
        }

        if (syncTtsIfReading) {
            val tts = voiceManager.ttsState.value
            if (tts.isDocumentReading && tts.documentId == doc.id && tts.currentSectionIndex != safeIdx) {
                voiceManager.jumpToSection(safeIdx)
            }
        }

        if (doc.docType == DocType.PDF || doc.docType == DocType.PAPER || doc.docType == DocType.IMAGE) {
            viewModelScope.launch {
                val bmp = if (doc.docType == DocType.IMAGE) {
                    UniversalDocumentParser.loadImageBitmap(appContext, doc.sourceUri, doc.localCachedPath)
                } else {
                    UniversalDocumentParser.renderPdfPageBitmap(appContext, doc.sourceUri, doc.localCachedPath, safeIdx)
                }
                if (_uiState.value.activeDocument?.id == doc.id && _uiState.value.readerSectionIndex == safeIdx) {
                    _uiState.update { it.copy(readerVisualBitmap = bmp, isLoadingVisualPage = false) }
                }
            }
        } else {
            _uiState.update { it.copy(readerVisualBitmap = null, isLoadingVisualPage = false) }
        }
    }

    fun startReadingActiveDocumentAloud(fromSectionZeroBased: Int = 0) {
        val doc = _uiState.value.activeDocument ?: return
        val sections = _uiState.value.activeSections
        if (sections.isEmpty()) return
        val translated = _uiState.value.readerTranslatedText
        if (!translated.isNullOrBlank() && fromSectionZeroBased == _uiState.value.readerSectionIndex) {
            voiceManager.speakSingleMessage(translated)
        } else {
            voiceManager.startReadingDocument(doc.id, doc.title, sections, fromSectionZeroBased)
        }
    }

    /**
     * Cambia simultáneamente la página visible en el Lector y la sección del reproductor de voz
     * al pulsar Anterior/Siguiente en la barra superior o en el reproductor.
     */
    fun skipTtsAndReaderSection(delta: Int) {
        val doc = _uiState.value.activeDocument ?: return
        val sections = _uiState.value.activeSections
        if (sections.isEmpty()) return
        val tts = voiceManager.ttsState.value
        val sameDocTts = tts.isDocumentReading && tts.documentId == doc.id
        val baseIdx = if (sameDocTts) tts.currentSectionIndex else _uiState.value.readerSectionIndex
        val nextIdx = (baseIdx + delta).coerceIn(0, sections.lastIndex)
        jumpReaderToSection(nextIdx, syncTtsIfReading = sameDocTts)
    }

    fun translateCurrentReaderSection() {
        val sections = _uiState.value.activeSections
        val idx = _uiState.value.readerSectionIndex.coerceIn(0, (sections.size - 1).coerceAtLeast(0))
        val sec = sections.getOrNull(idx) ?: return
        if (_uiState.value.readerTranslatedText != null) {
            _uiState.update { it.copy(readerTranslatedText = null) }
            return
        }
        if (_uiState.value.isTranslatingSection) return
        _uiState.update { it.copy(isTranslatingSection = true) }
        viewModelScope.launch {
            val res = aiEngine.translateAcademicText(_uiState.value.settings, sec.content)
            res.onSuccess { translated ->
                _uiState.update {
                    it.copy(
                        readerTranslatedText = translated,
                        isTranslatingSection = false,
                        snackbarMessage = if (_uiState.value.settings.nvidiaApiKey.isNotBlank()) {
                            "Traducido al español con NVIDIA Riva Translate 4B"
                        } else {
                            "Traducido al español"
                        }
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isTranslatingSection = false,
                        snackbarMessage = err.message ?: "No se pudo traducir la sección"
                    )
                }
            }
        }
    }

    fun askAboutCurrentReaderPage(visualAnalysis: Boolean) {
        val doc = _uiState.value.activeDocument ?: return
        val sections = _uiState.value.activeSections
        val idx = _uiState.value.readerSectionIndex.coerceIn(0, (sections.size - 1).coerceAtLeast(0))
        val sec = sections.getOrNull(idx) ?: return
        navigateTo(CatedraScreen.Chat(doc.id))
        val prompt = if (visualAnalysis) {
            "Analiza visualmente [${sec.label}] (gráficos, tablas, fórmulas, diagramas o texto escaneado) y explícame con claridad qué muestra."
        } else {
            "Explícame en detalle [${sec.label}] y dime cuál es la idea principal que no debo perder de vista."
        }
        sendChatMessage(
            rawText = prompt,
            attachVisualSectionIndex = if (visualAnalysis) sec.index else null
        )
    }

    // ---------- NOTAS COMPACTAS (.md / .txt) ----------

    fun addManualNote(
        category: NoteCategory,
        content: String,
        citationRef: String = "",
        isFromVoice: Boolean = false
    ) {
        val doc = _uiState.value.activeDocument ?: return
        val clean = content.trim()
        if (clean.isBlank()) return
        val note = StudyNote(
            id = UUID.randomUUID().toString(),
            documentId = doc.id,
            category = category,
            content = clean,
            citationRef = citationRef.trim(),
            isFromVoice = isFromVoice,
            createdAt = System.currentTimeMillis()
        )
        db.insertNote(note)
        val notes = db.getNotes(doc.id)
        val file = knowledgeStore.writeMarkdownNotesFile(doc, notes)
        _uiState.update {
            it.copy(
                activeNotes = notes,
                activeNoteFileBytes = file.length(),
                documents = db.getAllDocuments(),
                storageStats = knowledgeStore.getStorageStats(),
                snackbarMessage = "Guardado en notas compactas (${formatCompactSize(file.length())})"
            )
        }
    }

    fun saveMessageSnippetToNotes(message: ChatMessage, category: NoteCategory = NoteCategory.COMPRENDIDO) {
        val cite = message.citedLabels.firstOrNull().orEmpty()
        db.markMessageSaved(message.id)
        addManualNote(
            category = category,
            content = message.content.take(450),
            citationRef = cite,
            isFromVoice = message.isVoiceInput
        )
        _uiState.value.activeDocument?.let { doc ->
            _uiState.update { it.copy(activeMessages = db.getMessages(doc.id)) }
        }
    }

    fun deleteNote(noteId: String) {
        val doc = _uiState.value.activeDocument ?: return
        db.deleteNote(noteId)
        val notes = db.getNotes(doc.id)
        val file = knowledgeStore.writeMarkdownNotesFile(doc, notes)
        _uiState.update {
            it.copy(
                activeNotes = notes,
                activeNoteFileBytes = file.length(),
                documents = db.getAllDocuments(),
                storageStats = knowledgeStore.getStorageStats()
            )
        }
    }

    /**
     * Pide al Docente destilar la conversación reciente en conocimiento neto
     * (Comprendido, Errores corregidos, Crítica) y guardarlo en .md/.txt.
     */
    fun distillConversationIntoCompactNotes() {
        val doc = _uiState.value.activeDocument ?: return
        if (_uiState.value.isTeacherThinking) return
        _uiState.update { it.copy(isTeacherThinking = true) }

        viewModelScope.launch {
            val res = aiEngine.distillLearningsFromChat(
                settings = _uiState.value.settings,
                document = doc,
                history = _uiState.value.activeMessages,
                existingNotes = _uiState.value.activeNotes
            )
            res.onSuccess { drafts ->
                if (drafts.isEmpty()) {
                    _uiState.update {
                        it.copy(
                            isTeacherThinking = false,
                            snackbarMessage = "Aún no hay nuevos hallazgos que destilar de la charla."
                        )
                    }
                    return@onSuccess
                }
                val now = System.currentTimeMillis()
                drafts.forEachIndexed { idx, d ->
                    db.insertNote(
                        StudyNote(
                            id = UUID.randomUUID().toString(),
                            documentId = doc.id,
                            category = d.category,
                            content = d.content,
                            citationRef = d.citationRef,
                            isFromVoice = false,
                            createdAt = now + idx
                        )
                    )
                }
                val notes = db.getNotes(doc.id)
                val file = knowledgeStore.writeMarkdownNotesFile(doc, notes)
                _uiState.update {
                    it.copy(
                        activeNotes = notes,
                        activeNoteFileBytes = file.length(),
                        documents = db.getAllDocuments(),
                        storageStats = knowledgeStore.getStorageStats(),
                        isTeacherThinking = false,
                        snackbarMessage = "Se sintetizaron ${drafts.size} aprendizajes (${formatCompactSize(file.length())} en .md)"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isTeacherThinking = false,
                        snackbarMessage = err.message ?: "Error sintetizando aprendizajes"
                    )
                }
            }
        }
    }

    fun buildShareNoteIntent(asTxt: Boolean = true): Intent? {
        val doc = _uiState.value.activeDocument ?: return null
        val notes = _uiState.value.activeNotes
        val tempFile = knowledgeStore.exportNoteToTxtTempFile(doc, notes, asTxt)
        val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", tempFile)
        return Intent(Intent.ACTION_SEND).apply {
            type = if (asTxt) "text/plain" else "text/markdown"
            putExtra(Intent.EXTRA_SUBJECT, "Notas Cátedra - ${doc.title}")
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun exportActiveNoteToSafFolder(treeUri: Uri) {
        val doc = _uiState.value.activeDocument ?: return
        runCatching {
            appContext.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        val updatedSettings = _uiState.value.settings.copy(exportFolderUri = treeUri.toString())
        saveSettings(updatedSettings)
        val res = knowledgeStore.exportNoteToSafTree(treeUri.toString(), doc, _uiState.value.activeNotes)
        res.onSuccess { name -> showMessage("Guardado $name en la carpeta elegida.") }
            .onFailure { err -> showMessage("Error al guardar: ${err.message}") }
    }

    fun syncActiveNoteToGoogleDrive() {
        val doc = _uiState.value.activeDocument ?: return
        val settings = _uiState.value.settings
        if (!settings.hasDriveConnected()) {
            showMessage("Conecta tu cuenta de Google Drive en la pantalla Google Drive o en Ajustes.")
            return
        }
        viewModelScope.launch {
            val tokenRes = driveService.ensureFreshToken(settings)
            val fresh = tokenRes.getOrElse { err ->
                showMessage(err.message ?: "Error renovando sesión de Google Drive")
                return@launch
            }
            if (fresh.accessToken != settings.driveAccessToken) {
                saveSettings(settings.copy(driveAccessToken = fresh.accessToken, driveTokenExpiresAt = fresh.expiresAtMs))
            }
            val md = knowledgeStore.buildCompactMarkdown(doc, _uiState.value.activeNotes)
            val fileName = knowledgeStore.noteFileFor(doc).name
            val res = driveService.uploadMarkdownNote(
                accessToken = fresh.accessToken,
                fileName = fileName,
                markdownContent = md,
                folderId = settings.driveNotesFolderId
            )
            res.onSuccess { folderId ->
                if (folderId.isNotBlank() && folderId != settings.driveNotesFolderId) {
                    saveSettings(_uiState.value.settings.copy(driveNotesFolderId = folderId))
                }
                showMessage("Nota sincronizada en Google Drive / Catedra_Notas ($fileName)")
            }.onFailure { err ->
                showMessage(err.message ?: "Error al subir a Drive")
            }
        }
    }

    fun syncAllNotesToGoogleDrive() {
        val settings = _uiState.value.settings
        if (!settings.hasDriveConnected()) {
            showMessage("Conecta Google Drive primero.")
            return
        }
        viewModelScope.launch {
            val tokenRes = driveService.ensureFreshToken(settings)
            val fresh = tokenRes.getOrElse { err ->
                showMessage(err.message ?: "No se pudo renovar Google Drive")
                return@launch
            }
            if (fresh.accessToken != settings.driveAccessToken) {
                saveSettings(settings.copy(driveAccessToken = fresh.accessToken, driveTokenExpiresAt = fresh.expiresAtMs))
            }
            val docs = db.getAllDocuments()
            var uploaded = 0
            var folderId = settings.driveNotesFolderId
            for (d in docs) {
                val notes = db.getNotes(d.id)
                if (notes.isEmpty()) continue
                val md = knowledgeStore.buildCompactMarkdown(d, notes)
                val fileName = knowledgeStore.noteFileFor(d).name
                val res = driveService.uploadMarkdownNote(fresh.accessToken, fileName, md, folderId)
                res.onSuccess { fid ->
                    if (fid.isNotBlank()) folderId = fid
                    uploaded++
                }
            }
            if (folderId.isNotBlank() && folderId != settings.driveNotesFolderId) {
                saveSettings(_uiState.value.settings.copy(driveNotesFolderId = folderId))
            }
            showMessage(
                if (uploaded > 0) "$uploaded archivo(s) de notas .md sincronizados en Google Drive / Catedra_Notas."
                else "No hay notas escritas todavía para respaldar en Drive."
            )
        }
    }

    fun buildGoogleDriveConnectUrl(): String? {
        val bridge = _uiState.value.settings.driveBridgeUrl.trim()
        if (!bridge.startsWith("http")) return null
        return driveService.buildOAuthStartUrl(bridge)
    }

    fun handleDriveOAuthCallback(callbackUri: Uri) {
        val error = callbackUri.getQueryParameter("error")
        if (!error.isNullOrBlank()) {
            showMessage("Google Drive cancelado o con error: $error")
            return
        }
        val accessToken = callbackUri.getQueryParameter("access_token").orEmpty()
        val refreshToken = callbackUri.getQueryParameter("refresh_token").orEmpty()
        val expiresIn = callbackUri.getQueryParameter("expires_in")?.toLongOrNull() ?: 3500L
        val emailParam = callbackUri.getQueryParameter("email").orEmpty()
        if (accessToken.isBlank()) {
            showMessage("No se recibió token de Google Drive.")
            return
        }
        val cur = _uiState.value.settings
        val updated = cur.copy(
            driveAccessToken = accessToken,
            driveRefreshToken = refreshToken.ifBlank { cur.driveRefreshToken },
            driveTokenExpiresAt = System.currentTimeMillis() + expiresIn * 1000L,
            driveUserEmail = emailParam.ifBlank { cur.driveUserEmail }
        )
        saveSettings(updated)
        viewModelScope.launch {
            val resolvedEmail = emailParam.ifBlank { driveService.fetchUserEmail(accessToken) }
            if (resolvedEmail.isNotBlank()) {
                saveSettings(_uiState.value.settings.copy(driveUserEmail = resolvedEmail))
            }
            showMessage("Google Drive conectado${if (resolvedEmail.isNotBlank()) " ($resolvedEmail)" else ""}")
            navigateTo(CatedraScreen.Drive)
            loadDriveFiles()
        }
    }

    fun disconnectGoogleDrive() {
        val cur = _uiState.value.settings
        saveSettings(
            cur.copy(
                driveAccessToken = "",
                driveRefreshToken = "",
                driveTokenExpiresAt = 0L,
                driveUserEmail = "",
                driveNotesFolderId = ""
            )
        )
        _uiState.update { it.copy(driveFiles = emptyList()) }
        showMessage("Sesión de Google Drive desconectada.")
    }

    // ---------- PAPERS ACADÉMICOS ----------

    fun openRelatedPapersForActiveDocument() {
        val doc = _uiState.value.activeDocument ?: return
        val sections = _uiState.value.activeSections
        navigateTo(CatedraScreen.Papers(initialQuery = doc.title.take(80), contextDocId = doc.id))
        viewModelScope.launch {
            aiEngine.suggestRelatedPaperQueries(_uiState.value.settings, doc, sections)
                .onSuccess { queries ->
                    _uiState.update { it.copy(suggestedPaperQueries = queries) }
                }
        }
    }

    fun searchPapers(
        query: String,
        onlyOpenAccess: Boolean = false,
        sourceFilter: String = "ALL",
        sortByCitations: Boolean = false
    ) {
        if (query.isBlank()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSearchingPapers = true) }
            paperService.searchPapers(query, onlyOpenAccess, sourceFilter, sortByCitations)
                .onSuccess { results ->
                    _uiState.update { it.copy(paperResults = results, isSearchingPapers = false) }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isSearchingPapers = false,
                            snackbarMessage = err.message ?: "Error buscando papers"
                        )
                    }
                }
        }
    }

    fun importPaperPdf(paper: PaperResult) {
        viewModelScope.launch {
            _uiState.update { it.copy(downloadingPaperId = paper.id) }
            val safeId = paper.id.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(50)

            // 1. Si es libro gratuito con EPUB (Project Gutenberg / Gutendex)
            val epubUrl = paper.openAccessEpubUrl
            if (!epubUrl.isNullOrBlank()) {
                val dest = File(knowledgeStore.papersDir, "$safeId.epub")
                val res = paperService.downloadFile(epubUrl, dest)
                _uiState.update { it.copy(downloadingPaperId = null) }
                if (res.isSuccess) {
                    importDocumentFromUri(
                        uri = Uri.fromFile(dest),
                        forcedFileName = "${paper.title.take(60)}.epub",
                        forcedMime = "application/epub+zip",
                        localCachedPath = dest.absolutePath,
                        paperMeta = paper
                    )
                    return@launch
                }
            }

            // 2. Si es libro gratuito en texto plano UTF-8
            val txtUrl = paper.openAccessTxtUrl
            if (!txtUrl.isNullOrBlank()) {
                val dest = File(knowledgeStore.papersDir, "$safeId.txt")
                val res = paperService.downloadFile(txtUrl, dest)
                _uiState.update { it.copy(downloadingPaperId = null) }
                if (res.isSuccess) {
                    importDocumentFromUri(
                        uri = Uri.fromFile(dest),
                        forcedFileName = "${paper.title.take(60)}.txt",
                        forcedMime = "text/plain",
                        localCachedPath = dest.absolutePath,
                        paperMeta = paper
                    )
                    return@launch
                }
            }

            // 3. PDF abierto directo o resolución legal vía Unpaywall a partir del DOI verificado
            val resolvedPdfUrl = paper.openAccessPdfUrl?.takeIf { it.isNotBlank() }
                ?: paper.doi?.let { doi -> paperService.resolveUnpaywallPdf(doi) }

            if (resolvedPdfUrl.isNullOrBlank()) {
                _uiState.update { it.copy(downloadingPaperId = null) }
                showMessage("Sin PDF abierto en Unpaywall para este DOI; abriendo ficha corroborable para estudiar.")
                studyPaperFromAbstract(paper)
                return@launch
            }

            val dest = File(knowledgeStore.papersDir, "$safeId.pdf")
            val downloadRes = paperService.downloadFile(resolvedPdfUrl, dest)
            _uiState.update { it.copy(downloadingPaperId = null) }
            downloadRes.onSuccess { file ->
                importDocumentFromUri(
                    uri = Uri.fromFile(file),
                    forcedFileName = "${paper.title.take(60)}.pdf",
                    forcedMime = "application/pdf",
                    localCachedPath = file.absolutePath,
                    paperMeta = paper
                )
            }.onFailure { err ->
                showMessage("${err.message} Abriendo ficha corroborable desde el resumen...")
                studyPaperFromAbstract(paper)
            }
        }
    }

    fun studyPaperFromAbstract(paper: PaperResult) {
        val body = buildString {
            appendLine("# ${paper.title}")
            appendLine("Autores: ${paper.authors}")
            appendLine("Año: ${paper.year ?: "N/D"} | Fuente: ${paper.venue} (${paper.source}) | Citas: ${paper.citationCount}")
            if (paper.verificationBadge.isNotBlank()) appendLine("Verificación: ${paper.verificationBadge}")
            if (!paper.doi.isNullOrBlank()) appendLine("DOI: ${paper.doi}")
            if (!paper.isbn.isNullOrBlank()) appendLine("ISBN: ${paper.isbn}")
            if (!paper.landingPageUrl.isNullOrBlank()) appendLine("Fuente oficial: ${paper.landingPageUrl}")
            appendLine()
            appendLine("## Resumen / Descripción")
            appendLine(paper.abstractText.ifBlank { "Resumen no disponible en abierto; abre el enlace oficial DOI/fuente para consultar el texto completo." })
        }
        createTextStudyDocument(paper.title, body, paperMeta = paper)
    }

    fun comparePaperInCurrentChat(paper: PaperResult, contextDocId: String) {
        navigateTo(CatedraScreen.Chat(contextDocId))
        val comparePrompt = buildString {
            append("Compara nuestra lectura actual con este paper relacionado:\n")
            append("**${paper.title}** (${paper.authors}, ${paper.year ?: "s/f"}).\n")
            if (paper.abstractText.isNotBlank()) {
                append("Resumen del paper: ${paper.abstractText.take(900)}\n\n")
            }
            append("¿En qué coinciden, dónde se contradicen y qué aporta este otro paper a la comprensión crítica del tema?")
        }
        sendChatMessage(comparePrompt)
    }

    fun buildGoogleScholarUrl(query: String): String = paperService.buildGoogleScholarUrl(query)

    fun formatApaCitation(paper: PaperResult): String = paperService.formatApaCitation(paper)

    fun formatBibTexCitation(paper: PaperResult): String = paperService.formatBibTexCitation(paper)

    fun importPaperFromUrlOrDoi(rawInput: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isImportingDocument = true, importStatusText = "Resolviendo DOI / enlace académico...") }
            val resolved = paperService.resolvePaperUrlOrDoi(rawInput)
            _uiState.update { it.copy(isImportingDocument = false, importStatusText = "") }
            resolved.onSuccess { paper ->
                if (!paper.openAccessPdfUrl.isNullOrBlank()) {
                    importPaperPdf(paper)
                } else {
                    studyPaperFromAbstract(paper)
                }
            }.onFailure { err ->
                showMessage(err.message ?: "No se pudo importar ese enlace.")
            }
        }
    }

    // ---------- STUDIO ESTILO NOTEBOOKLM: QUIZ PROGRESIVO, TARJETAS, GUÍA Y GOOGLE FORMS ----------

    fun setQuizConfig(questionCount: Int, difficulty: QuizDifficulty) {
        _uiState.update { state ->
            state.copy(
                quizState = state.quizState.copy(
                    questionCount = questionCount.coerceIn(3, 15),
                    difficulty = difficulty
                )
            )
        }
    }

    fun generateQuizForActiveDocument(
        overrideCount: Int? = null,
        overrideDifficulty: QuizDifficulty? = null
    ) {
        val doc = _uiState.value.activeDocument ?: return
        val sections = _uiState.value.activeSections
        val cur = _uiState.value.quizState
        val count = (overrideCount ?: cur.questionCount).coerceIn(3, 15)
        val diff = overrideDifficulty ?: cur.difficulty
        val sameDoc = cur.documentId == doc.id

        _uiState.update {
            it.copy(
                quizState = if (sameDoc) {
                    cur.copy(
                        documentId = doc.id,
                        documentTitle = doc.title,
                        questionCount = count,
                        difficulty = diff,
                        isLoading = true,
                        error = null
                    )
                } else {
                    QuizSessionState(
                        documentId = doc.id,
                        documentTitle = doc.title,
                        questionCount = count,
                        difficulty = diff,
                        isLoading = true
                    )
                }
            )
        }
        viewModelScope.launch {
            val res = aiEngine.generateComprehensionQuiz(_uiState.value.settings, doc, sections, count, diff)
            res.onSuccess { questions ->
                _uiState.update { state ->
                    if (state.quizState.documentId != doc.id) return@update state
                    state.copy(
                        quizState = state.quizState.copy(
                            documentId = doc.id,
                            documentTitle = doc.title,
                            questionCount = count,
                            difficulty = diff,
                            questions = questions,
                            selectedAnswers = emptyMap(),
                            revealedHints = emptySet(),
                            isLoading = false,
                            error = null
                        )
                    )
                }
            }.onFailure { err ->
                _uiState.update { state ->
                    if (state.quizState.documentId != doc.id) return@update state
                    state.copy(
                        quizState = state.quizState.copy(
                            documentId = doc.id,
                            documentTitle = doc.title,
                            isLoading = false,
                            error = err.message ?: "No se pudo generar el cuestionario."
                        )
                    )
                }
            }
        }
    }

    fun toggleQuizHint(questionId: Int) {
        _uiState.update { state ->
            val next = state.quizState.revealedHints.toMutableSet()
            if (!next.add(questionId)) next.remove(questionId)
            state.copy(quizState = state.quizState.copy(revealedHints = next))
        }
    }

    fun askDocenteAboutQuizQuestion(q: QuizQuestion) {
        val doc = _uiState.value.activeDocument ?: return
        navigateTo(CatedraScreen.Chat(doc.id))
        val cite = if (q.citationRef.isNotBlank()) " [${q.citationRef}]" else ""
        sendChatMessage("En la mini prueba apareció esta pregunta (${q.difficultyLabel}$cite): \"${q.question}\". Explícame con calma y un ejemplo por qué la respuesta correcta es \"${q.options.getOrNull(q.correctIndex).orEmpty()}\" y cómo evitar el error de comprensión.")
    }

    fun generateFlashcardsForActiveDocument() {
        val doc = _uiState.value.activeDocument ?: return
        val sections = _uiState.value.activeSections
        val count = _uiState.value.quizState.questionCount.coerceIn(5, 12)
        _uiState.update { state ->
            val base = if (state.quizState.documentId == doc.id) state.quizState else QuizSessionState(documentId = doc.id, documentTitle = doc.title)
            state.copy(quizState = base.copy(documentId = doc.id, documentTitle = doc.title, isLoadingFlashcards = true))
        }
        viewModelScope.launch {
            val res = aiEngine.generateFlashcards(_uiState.value.settings, doc, sections, cardCount = count)
            res.onSuccess { cards ->
                _uiState.update { state ->
                    if (state.quizState.documentId != doc.id) return@update state
                    state.copy(quizState = state.quizState.copy(flashcards = cards, isLoadingFlashcards = false))
                }
            }.onFailure { err ->
                _uiState.update { state ->
                    if (state.quizState.documentId != doc.id) return@update state
                    state.copy(
                        quizState = state.quizState.copy(isLoadingFlashcards = false),
                        snackbarMessage = err.message ?: "No se pudieron generar las tarjetas"
                    )
                }
            }
        }
    }

    fun saveFlashcardMasteredToNotes(card: FlashcardItem) {
        _uiState.update { st ->
            st.copy(quizState = st.quizState.copy(masteredFlashcardIds = st.quizState.masteredFlashcardIds + card.id))
        }
        addManualNote(
            category = NoteCategory.COMPRENDIDO,
            content = "${card.front} → ${card.back}".take(420),
            citationRef = card.citationRef,
            isFromVoice = false
        )
    }

    fun toggleFlashcardMastered(cardId: Int) {
        _uiState.update { st ->
            val next = st.quizState.masteredFlashcardIds.toMutableSet()
            if (!next.add(cardId)) next.remove(cardId)
            st.copy(quizState = st.quizState.copy(masteredFlashcardIds = next))
        }
    }

    fun toggleEnrichWithFormalApa7() {
        val next = !_uiState.value.settings.enrichWithFormalApa7
        saveSettings(_uiState.value.settings.copy(enrichWithFormalApa7 = next))
        showMessage(
            if (next) "Fuentes formales APA 7 activas en el diálogo."
            else "Modo solo documento interno (sin consulta externa APA 7)."
        )
    }

    fun generateGlossaryForActiveDocument() {
        val doc = _uiState.value.activeDocument ?: return
        val sections = _uiState.value.activeSections
        _uiState.update { state ->
            val base = if (state.quizState.documentId == doc.id) state.quizState else QuizSessionState(documentId = doc.id, documentTitle = doc.title)
            state.copy(quizState = base.copy(documentId = doc.id, documentTitle = doc.title, isLoadingGlossary = true))
        }
        viewModelScope.launch {
            val res = aiEngine.generateDocumentGlossary(_uiState.value.settings, doc, sections, termCount = 12)
            res.onSuccess { terms ->
                knowledgeStore.saveGlossary(doc.id, terms)
                _uiState.update { state ->
                    if (state.activeDocument?.id != doc.id) return@update state
                    state.copy(
                        activeGlossary = terms,
                        quizState = state.quizState.copy(glossary = terms, isLoadingGlossary = false)
                    )
                }
            }.onFailure { err ->
                _uiState.update { state ->
                    if (state.quizState.documentId != doc.id) return@update state
                    state.copy(
                        quizState = state.quizState.copy(isLoadingGlossary = false),
                        snackbarMessage = err.message ?: "No se pudo extraer el glosario técnico"
                    )
                }
            }
        }
    }

    fun askDocenteAboutGlossaryTerm(term: GlossaryTerm) {
        switchDocumentTab(DocumentTab.DIALOGO)
        val cite = if (term.citationRef.isNotBlank()) " [${term.citationRef}]" else ""
        sendChatMessage(
            "Profundicemos en el término técnico **${term.term}**$cite: explícame con un ejemplo claro cómo lo emplea el documento, cómo se entiende en la disciplina y qué autores o fuentes formales en APA 7 abordan este concepto."
        )
    }

    fun saveGlossaryTermToNotes(term: GlossaryTerm) {
        val body = buildString {
            append("**${term.term}**: ${term.definitionInDoc}")
            if (term.disciplinaryContext.isNotBlank()) append(" (Disciplina: ${term.disciplinaryContext})")
        }
        addManualNote(
            category = NoteCategory.COMPRENDIDO,
            content = body.take(440),
            citationRef = term.citationRef,
            isFromVoice = false
        )
    }

    fun generateMindMapForActiveDocument() {
        val doc = _uiState.value.activeDocument ?: return
        val sections = _uiState.value.activeSections
        _uiState.update { state ->
            val base = if (state.quizState.documentId == doc.id) state.quizState else QuizSessionState(documentId = doc.id, documentTitle = doc.title)
            state.copy(quizState = base.copy(documentId = doc.id, documentTitle = doc.title, isLoadingMindMap = true))
        }
        viewModelScope.launch {
            val res = aiEngine.generateMindMap(_uiState.value.settings, doc, sections)
            res.onSuccess { map ->
                _uiState.update { state ->
                    if (state.quizState.documentId != doc.id) return@update state
                    state.copy(quizState = state.quizState.copy(mindMap = map, isLoadingMindMap = false))
                }
            }.onFailure { err ->
                _uiState.update { state ->
                    if (state.quizState.documentId != doc.id) return@update state
                    state.copy(
                        quizState = state.quizState.copy(isLoadingMindMap = false),
                        snackbarMessage = err.message ?: "No se pudo generar el Mapa Conceptual"
                    )
                }
            }
        }
    }

    fun askDocenteAboutMindMapBranch(branch: MindMapBranch) {
        switchDocumentTab(DocumentTab.DIALOGO)
        val cite = if (branch.citationRef.isNotBlank()) " [${branch.citationRef}]" else ""
        val subs = if (branch.subconcepts.isNotEmpty()) " (${branch.subconcepts.joinToString(", ")})" else ""
        sendChatMessage("Explora conmigo el eje **${branch.title}**$subs$cite del mapa conceptual: desglosa sus argumentos clave, su terminología y relaciónalo con el resto del documento.")
    }

    fun generateStudioArtifactForActiveDocument(
        artifactType: StudioArtifactType = _uiState.value.quizState.selectedArtifactType,
        forceRegenerate: Boolean = false
    ) {
        val doc = _uiState.value.activeDocument ?: return
        val sections = _uiState.value.activeSections
        val existing = _uiState.value.quizState.artifactsByType[artifactType]
        if (!forceRegenerate && !existing.isNullOrBlank() && _uiState.value.quizState.documentId == doc.id) {
            _uiState.update { st ->
                st.copy(
                    quizState = st.quizState.copy(
                        selectedArtifactType = artifactType,
                        studyGuideMarkdown = existing
                    )
                )
            }
            return
        }

        _uiState.update { state ->
            val base = if (state.quizState.documentId == doc.id) state.quizState else QuizSessionState(documentId = doc.id, documentTitle = doc.title)
            state.copy(
                quizState = base.copy(
                    documentId = doc.id,
                    documentTitle = doc.title,
                    selectedArtifactType = artifactType,
                    isLoadingStudyGuide = true
                )
            )
        }
        viewModelScope.launch {
            val apaBlock = if (artifactType == StudioArtifactType.DEBATE_CRITICO) {
                withTimeoutOrNull(6500L) {
                    val papers = paperService.searchFormalAcademicSourcesApa7(doc.title.take(80), maxSources = 4)
                    papers.joinToString("\n") { p -> "- ${paperService.formatApaCitation(p)}" }
                }.orEmpty()
            } else ""

            val res = aiEngine.generateStudioArtifact(_uiState.value.settings, doc, sections, artifactType, apaBlock)
            res.onSuccess { md ->
                _uiState.update { state ->
                    if (state.quizState.documentId != doc.id) return@update state
                    val nextMap = state.quizState.artifactsByType + (artifactType to md)
                    state.copy(
                        quizState = state.quizState.copy(
                            selectedArtifactType = artifactType,
                            artifactsByType = nextMap,
                            studyGuideMarkdown = md,
                            isLoadingStudyGuide = false
                        )
                    )
                }
            }.onFailure { err ->
                _uiState.update { state ->
                    if (state.quizState.documentId != doc.id) return@update state
                    state.copy(
                        quizState = state.quizState.copy(isLoadingStudyGuide = false),
                        snackbarMessage = err.message ?: "No se pudo generar ${artifactType.fullTitle}"
                    )
                }
            }
        }
    }

    fun generateStudyGuideForActiveDocument() {
        generateStudioArtifactForActiveDocument(
            artifactType = _uiState.value.quizState.selectedArtifactType,
            forceRegenerate = true
        )
    }

    fun saveStudyGuideToNotes() {
        val qState = _uiState.value.quizState
        val guide = qState.studyGuideMarkdown
        if (guide.isBlank()) return
        val cat = if (qState.selectedArtifactType == StudioArtifactType.DEBATE_CRITICO) {
            NoteCategory.ANALISIS_CRITICA
        } else {
            NoteCategory.COMPRENDIDO
        }
        addManualNote(
            category = cat,
            content = guide.take(1400),
            citationRef = qState.selectedArtifactType.shortLabel,
            isFromVoice = false
        )
    }

    fun selectQuizOption(questionId: Int, optionIndex: Int) {
        _uiState.update { state ->
            val updated = state.quizState.selectedAnswers.toMutableMap()
            updated[questionId] = optionIndex
            state.copy(quizState = state.quizState.copy(selectedAnswers = updated))
        }
    }

    fun saveQuizMistakesToNotes() {
        val qState = _uiState.value.quizState
        val doc = _uiState.value.activeDocument ?: return
        val mistakes = qState.questions.filter { q ->
            val sel = qState.selectedAnswers[q.id]
            sel != null && sel != q.correctIndex
        }
        if (mistakes.isEmpty()) {
            showMessage("No hubo errores que registrar.")
            return
        }
        val now = System.currentTimeMillis()
        mistakes.forEachIndexed { idx, q ->
            val chosenOpt = q.options.getOrNull(qState.selectedAnswers[q.id] ?: -1).orEmpty()
            val rightOpt = q.options.getOrNull(q.correctIndex).orEmpty()
            val noteBody = "En '${q.question}' elegí '$chosenOpt', pero lo correcto es '$rightOpt'. ${q.explanation}"
            db.insertNote(
                StudyNote(
                    id = UUID.randomUUID().toString(),
                    documentId = doc.id,
                    category = NoteCategory.ERROR_CORREGIDO,
                    content = noteBody.take(420),
                    citationRef = q.citationRef,
                    isFromVoice = false,
                    createdAt = now + idx
                )
            )
        }
        val notes = db.getNotes(doc.id)
        val file = knowledgeStore.writeMarkdownNotesFile(doc, notes)
        _uiState.update {
            it.copy(
                activeNotes = notes,
                activeNoteFileBytes = file.length(),
                documents = db.getAllDocuments(),
                storageStats = knowledgeStore.getStorageStats(),
                snackbarMessage = "${mistakes.size} error(es) de comprensión guardados en tus notas .md (${formatCompactSize(file.length())})."
            )
        }
    }

    fun buildGoogleFormsAppsScript(): String {
        val qState = _uiState.value.quizState
        return aiEngine.buildGoogleFormsAppsScript(qState.documentTitle, qState.questions)
    }

    // ---------- NOTEBOOKLM + AUDIO-RESUMEN HABLADO ----------

    fun buildNotebookLmBundle(doc: StudyDocument): String {
        val sections = knowledgeStore.loadSections(doc.id)
        val notes = db.getNotes(doc.id)
        return buildString {
            appendLine("# Fuente de Estudio para NotebookLM: ${doc.title}")
            appendLine("Archivo: ${doc.fileName} | Secciones: ${doc.totalSections}")
            if (!doc.paperAuthors.isNullOrBlank()) appendLine("Autores: ${doc.paperAuthors} (${doc.paperYear ?: ""})")
            if (!doc.paperDoi.isNullOrBlank()) appendLine("DOI: ${doc.paperDoi}")
            appendLine()
            if (notes.isNotEmpty()) {
                appendLine(knowledgeStore.buildCompactMarkdown(doc, notes))
                appendLine("---")
                appendLine()
            }
            appendLine("## Contenido Completo del Documento")
            var charCount = 0
            for (sec in sections) {
                if (charCount > 180_000) {
                    appendLine("\n[Contenido truncado a 180k caracteres para portabilidad.]")
                    break
                }
                appendLine("\n### [${sec.label}] ${sec.title}")
                appendLine(sec.content)
                charCount += sec.content.length
            }
        }
    }

    fun uploadNotebookLmBundleToDrive(doc: StudyDocument) {
        val settings = _uiState.value.settings
        if (!settings.hasDriveConnected()) {
            showMessage("Conecta Google Drive primero (Menú → Google Drive) para subir fuentes a Catedra_NotebookLM.")
            return
        }
        viewModelScope.launch {
            val fresh = driveService.ensureFreshToken(settings).getOrElse { err ->
                showMessage(err.message ?: "Error renovando Google Drive")
                return@launch
            }
            if (fresh.accessToken != settings.driveAccessToken) {
                saveSettings(settings.copy(driveAccessToken = fresh.accessToken, driveTokenExpiresAt = fresh.expiresAtMs))
            }
            val bundle = buildNotebookLmBundle(doc)
            val safeName = doc.title.lowercase().replace(Regex("[^a-z0-9áéíóúñ]+"), "_").trim('_').take(40).ifBlank { "fuente" }
            val fileName = "${safeName}_NotebookLM.md"
            val res = driveService.uploadMarkdownNote(
                accessToken = fresh.accessToken,
                fileName = fileName,
                markdownContent = bundle,
                folderId = null,
                folderName = "Catedra_NotebookLM"
            )
            res.onSuccess {
                showMessage("Subido a Drive / Catedra_NotebookLM/$fileName. En NotebookLM elige '+ Agregar fuente → Google Drive'.")
            }.onFailure { err ->
                showMessage(err.message ?: "No se pudo subir a Drive")
            }
        }
    }

    fun generateAndPlayAudioOverview(
        doc: StudyDocument,
        style: AudioOverviewStyle = AudioOverviewStyle.PROFUNDO
    ) {
        if (_uiState.value.isTeacherThinking) return
        loadDocumentSession(doc.id)
        _uiState.update {
            it.copy(
                isTeacherThinking = true,
                quizState = it.quizState.copy(selectedAudioStyle = style)
            )
        }
        viewModelScope.launch {
            val sections = knowledgeStore.loadSections(doc.id)
            val notes = db.getNotes(doc.id)
            val res = aiEngine.generateAudioOverviewScript(_uiState.value.settings, doc, sections, notes, style)
            res.onSuccess { script ->
                val msg = ChatMessage(
                    id = UUID.randomUUID().toString(),
                    documentId = doc.id,
                    role = MessageRole.TEACHER,
                    content = "**Audio-Resumen (${style.label} · NotebookLM):**\n\n$script",
                    timestamp = System.currentTimeMillis(),
                    engineBadge = "Audio · ${style.label}"
                )
                db.insertMessage(msg)
                _uiState.update {
                    it.copy(
                        activeMessages = db.getMessages(doc.id),
                        documents = db.getAllDocuments(),
                        isTeacherThinking = false,
                        snackbarMessage = "Reproduciendo Audio-Resumen (${style.label})..."
                    )
                }
                navigateTo(CatedraScreen.Chat(doc.id))
                voiceManager.speakSingleMessage(script)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isTeacherThinking = false,
                        snackbarMessage = err.message ?: "No se pudo generar el Audio-Resumen"
                    )
                }
            }
        }
    }

    // ---------- DOCUMENTOS DE WHATSAPP (SOLO DOCUMENTOS) ----------

    fun linkWhatsAppFolder(treeUri: Uri) {
        runCatching {
            appContext.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        saveSettings(_uiState.value.settings.copy(whatsappTreeUri = treeUri.toString()))
        refreshWhatsAppDocs()
    }

    fun refreshWhatsAppDocs() {
        val treeUri = _uiState.value.settings.whatsappTreeUri
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingWhatsAppDocs = true) }
            if (treeUri.isNotBlank()) {
                WhatsAppDocsScanner.listDocumentsInTree(appContext, treeUri)
                    .onSuccess { docs ->
                        _uiState.update { it.copy(whatsappDocs = docs, isLoadingWhatsAppDocs = false) }
                    }
                    .onFailure { err ->
                        _uiState.update {
                            it.copy(
                                whatsappDocs = emptyList(),
                                isLoadingWhatsAppDocs = false,
                                snackbarMessage = err.message
                            )
                        }
                    }
            } else {
                val fallback = WhatsAppDocsScanner.tryDirectScanFallback()
                _uiState.update { it.copy(whatsappDocs = fallback, isLoadingWhatsAppDocs = false) }
            }
        }
    }

    fun openWhatsAppDocument(entry: LocalDocEntry) {
        importDocumentFromUri(
            uri = Uri.parse(entry.uri),
            forcedFileName = entry.name,
            forcedMime = entry.mimeType
        )
    }

    // ---------- GOOGLE DRIVE API ----------

    fun loadDriveFiles(searchQuery: String = "") {
        val settings = _uiState.value.settings
        if (!settings.hasDriveConnected()) {
            _uiState.update { it.copy(driveFiles = emptyList(), isLoadingDrive = false) }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingDrive = true) }
            val fresh = driveService.ensureFreshToken(settings).getOrElse { err ->
                _uiState.update { it.copy(isLoadingDrive = false, snackbarMessage = err.message) }
                return@launch
            }
            if (fresh.accessToken != settings.driveAccessToken) {
                saveSettings(settings.copy(driveAccessToken = fresh.accessToken, driveTokenExpiresAt = fresh.expiresAtMs))
            }
            driveService.listStudyFiles(fresh.accessToken, searchQuery)
                .onSuccess { files ->
                    _uiState.update { it.copy(driveFiles = files, isLoadingDrive = false) }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isLoadingDrive = false,
                            snackbarMessage = err.message ?: "Error al listar Google Drive"
                        )
                    }
                }
        }
    }

    fun importDriveFile(item: DriveFileItem) {
        val settings = _uiState.value.settings
        if (!settings.hasDriveConnected()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isImportingDocument = true, importStatusText = "Descargando de Google Drive...") }
            val fresh = driveService.ensureFreshToken(settings).getOrElse { err ->
                _uiState.update {
                    it.copy(isImportingDocument = false, importStatusText = "", snackbarMessage = err.message)
                }
                return@launch
            }
            if (fresh.accessToken != settings.driveAccessToken) {
                saveSettings(settings.copy(driveAccessToken = fresh.accessToken, driveTokenExpiresAt = fresh.expiresAtMs))
            }
            val res = driveService.downloadOrExportFile(fresh.accessToken, item, knowledgeStore.importsDir)
            res.onSuccess { downloaded ->
                importDocumentFromUri(
                    uri = Uri.fromFile(downloaded.file),
                    forcedFileName = downloaded.displayName,
                    forcedMime = downloaded.mimeType,
                    localCachedPath = downloaded.file.absolutePath,
                    driveFileId = item.id
                )
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isImportingDocument = false,
                        importStatusText = "",
                        snackbarMessage = err.message ?: "Error descargando archivo de Drive"
                    )
                }
            }
        }
    }

    // ---------- AJUSTES & NVIDIA SKILLS ----------

    fun saveSettings(newSettings: AppSettings) {
        settingsStore.save(newSettings)
        voiceManager.setSpeechRate(newSettings.speechRate)
        _uiState.update { it.copy(settings = newSettings) }
    }

    fun fetchNvidiaModelCatalog() {
        val key = _uiState.value.settings.nvidiaApiKey
        if (key.isBlank()) {
            showMessage("Ingresa primero tu NVIDIA API Key (nvapi-...) arriba.")
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingNvidiaCatalog = true) }
            aiEngine.fetchNvidiaAvailableModels(key)
                .onSuccess { models ->
                    _uiState.update {
                        it.copy(
                            nvidiaCatalogModels = models,
                            isLoadingNvidiaCatalog = false,
                            snackbarMessage = "Catálogo NVIDIA cargado: ${models.size} modelos disponibles."
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isLoadingNvidiaCatalog = false,
                            snackbarMessage = err.message ?: "No se pudo consultar el catálogo NVIDIA"
                        )
                    }
                }
        }
    }

    fun testAiConnection() {
        viewModelScope.launch {
            _uiState.update { it.copy(isTestingConnection = true, connectionTestResult = null) }
            val res = aiEngine.testConnection(_uiState.value.settings)
            _uiState.update {
                it.copy(
                    isTestingConnection = false,
                    connectionTestResult = res.fold(
                        onSuccess = { msg -> "OK · $msg" },
                        onFailure = { err -> "Error · ${err.message}" }
                    )
                )
            }
        }
    }

    fun compactAllChatsKeepingNotes() {
        val removed = db.compactMessages(keepLastPerDoc = 8)
        _uiState.update {
            it.copy(
                storageStats = knowledgeStore.getStorageStats(),
                snackbarMessage = "Historial compactado ($removed mensajes antiguos borrados; tus notas .md están 100% intactas)."
            )
        }
    }

    override fun onCleared() {
        super.onCleared()
        voiceManager.release()
    }
}
