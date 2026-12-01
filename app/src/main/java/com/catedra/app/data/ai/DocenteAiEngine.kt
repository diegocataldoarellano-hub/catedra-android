package com.catedra.app.data.ai

import com.catedra.app.data.model.AiProvider
import com.catedra.app.data.model.AppSettings
import com.catedra.app.data.model.AudioOverviewStyle
import com.catedra.app.data.model.ChatMessage
import com.catedra.app.data.model.DocSection
import com.catedra.app.data.model.FlashcardItem
import com.catedra.app.data.model.GlossaryTerm
import com.catedra.app.data.model.MessageRole
import com.catedra.app.data.model.MindMapBranch
import com.catedra.app.data.model.MindMapData
import com.catedra.app.data.model.NoteCategory
import com.catedra.app.data.model.PaperResult
import com.catedra.app.data.model.QuizDifficulty
import com.catedra.app.data.model.QuizQuestion
import com.catedra.app.data.model.StudioArtifactType
import com.catedra.app.data.model.StudyDocument
import com.catedra.app.data.model.StudyNote
import com.catedra.app.data.model.TeacherTone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.ln
import kotlin.math.min

data class TeacherReply(
    val content: String,
    val reasoning: String? = null,
    val citedLabels: List<String> = emptyList(),
    val apaReferences: List<String> = emptyList(),
    val engineBadge: String
)

data class DistilledNoteDraft(
    val category: NoteCategory,
    val content: String,
    val citationRef: String
)

/**
 * Motor Docente Conversacional con soporte completo para:
 * - NVIDIA NIM (Nemotron Super/Ultra, DeepSeek-R1, Llama 3.3, Visión VLM y NeMo Retriever Rerank)
 * - Google Gemini API (1M tokens de contexto + visión nativa)
 * - OpenAI / OpenRouter / Compatible
 */
class DocenteAiEngine {

    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    companion object {
        const val NVIDIA_BASE_URL = "https://integrate.api.nvidia.com/v1"
        const val NVIDIA_EMBED_MODEL = "nvidia/nemotron-3.5-embed-8b"
        const val NVIDIA_EMBED_FALLBACK_MODEL = "nvidia/nemotron-3.5-embed-1b"
        const val NVIDIA_TRANSLATE_MODEL = "nvidia/riva-translate-4b-instruct-v2"
        const val NVIDIA_FAST_MODEL = "nvidia/nemotron-3.5-bolt-e4b"
        const val NVIDIA_LIGHTNING_MODEL = "nvidia/nemotron-3.5-lightning-30b-a3b"
        const val NVIDIA_OMNI_REASONING_MODEL = "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning"
        const val NVIDIA_ULTRA_CRITIQUE_MODEL = "nvidia/nemotron-3-ultra-550b-a55b"

        val CURATED_NVIDIA_CHAT_MODELS = listOf(
            "nvidia/nemotron-3.5-super-vl-120b-a12b",
            "nvidia/nemotron-3-ultra-550b-a55b",
            "nvidia/nemotron-3.5-lightning-30b-a3b",
            "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning",
            "nvidia/nemotron-3.5-bolt-e4b"
        )

        val CURATED_NVIDIA_VISION_MODELS = listOf(
            "nvidia/nemotron-3.5-super-vl-120b-a12b"
        )

        val CURATED_GEMINI_MODELS = listOf(
            "gemini-2.5-flash",
            "gemini-2.5-pro",
            "gemini-2.0-flash"
        )
    }

    suspend fun askTeacher(
        settings: AppSettings,
        document: StudyDocument,
        sections: List<DocSection>,
        history: List<ChatMessage>,
        notes: List<StudyNote>,
        glossary: List<GlossaryTerm> = emptyList(),
        formalApaSources: List<PaperResult> = emptyList(),
        formatApa7: ((PaperResult) -> String)? = null,
        formatInTextApa7: ((PaperResult) -> String)? = null,
        userPrompt: String,
        attachedImageBase64: String? = null,
        focusSectionIndex: Int? = null
    ): Result<TeacherReply> = withContext(Dispatchers.IO) {
        runCatching {
            val activeProvider = resolveEffectiveProvider(settings)
            val useRerank = settings.useNvidiaRerank &&
                settings.nvidiaApiKey.isNotBlank() &&
                sections.size > 4

            // 1. Selección inteligente de pasajes del documento (Full-text en Gemini o BM25 + NVIDIA NeMo Rerank)
            val contextBuild = buildDocumentContext(
                provider = activeProvider,
                settings = settings,
                document = document,
                sections = sections,
                userPrompt = userPrompt,
                focusSectionIndex = focusSectionIndex,
                useNvidiaRerank = useRerank
            )

            // 2. Si hay imagen/página visual y el usuario tiene NVIDIA Vision Skill activa, o si usa Gemini Vision
            val useNvidiaVision = attachedImageBase64 != null &&
                (activeProvider == AiProvider.NVIDIA_NIM ||
                    (settings.useNvidiaVisionSkill && settings.nvidiaApiKey.isNotBlank() && activeProvider != AiProvider.GEMINI))

            val formattedApaList = if (formalApaSources.isNotEmpty() && formatApa7 != null) {
                formalApaSources.map { formatApa7(it) }
            } else {
                emptyList()
            }

            val formalSourcesPromptBlock = if (formalApaSources.isNotEmpty() && formatApa7 != null) {
                formalApaSources.mapIndexed { i, p ->
                    val inText = formatInTextApa7?.invoke(p) ?: "(${p.authors.substringBefore(',')}, ${p.year ?: "s. f."})"
                    val fullApa = formattedApaList[i]
                    val abs = p.abstractText.take(360).ifBlank { "Fuente académica arbitrada (${p.source})." }
                    "${i + 1}. Cita en texto: $inText\n   Referencia APA 7: $fullApa\n   Síntesis verificada: $abs"
                }.joinToString("\n\n")
            } else {
                ""
            }

            val systemPrompt = buildDocenteSystemPrompt(
                document = document,
                tone = settings.teacherTone,
                documentContext = contextBuild.contextText,
                notes = notes,
                glossary = glossary,
                formalApaContext = formalSourcesPromptBlock
            )

            val recentHistory = history
                .filter { it.role != MessageRole.SYSTEM }
                .takeLast(14)

            val rawResponse: Pair<String, String?>
            val badge: String

            when {
                useNvidiaVision -> {
                    val primaryVlm = settings.nvidiaVisionModel
                        .takeIf { it.isNotBlank() && !it.contains("gemma-4") && !it.contains("gemma-3") }
                        ?: CURATED_NVIDIA_VISION_MODELS.first()
                    rawResponse = callOpenAiCompatible(
                        baseUrl = NVIDIA_BASE_URL,
                        apiKey = settings.nvidiaApiKey,
                        model = primaryVlm,
                        systemPrompt = systemPrompt,
                        history = recentHistory,
                        userPrompt = userPrompt,
                        imageBase64 = attachedImageBase64
                    )
                    badge = buildBadge("NVIDIA VLM", contextBuild.usedNvidiaRerank, formattedApaList.isNotEmpty())
                }

                activeProvider == AiProvider.NVIDIA_NIM -> {
                    val configured = settings.nvidiaModel
                        .takeIf { it.isNotBlank() && !it.contains("gemma") && !it.contains("kimi") }
                        ?: CURATED_NVIDIA_CHAT_MODELS.first()
                    // Ruteo pedagógico inteligente: usa Ultra 550B para defensa de examen o crítica epistémica profunda cuando el usuario dejó el modelo estándar
                    val wantsDeepCritique = settings.teacherTone == TeacherTone.EXAMEN_RIGUROSO ||
                        userPrompt.contains("crítica rigurosa", true) ||
                        userPrompt.contains("debate académico", true)
                    val primaryModel = if (wantsDeepCritique && configured == CURATED_NVIDIA_CHAT_MODELS.first() && attachedImageBase64 == null) {
                        NVIDIA_ULTRA_CRITIQUE_MODEL
                    } else {
                        configured
                    }
                    val fallbackModel = if (primaryModel == NVIDIA_ULTRA_CRITIQUE_MODEL) {
                        CURATED_NVIDIA_CHAT_MODELS.first()
                    } else {
                        NVIDIA_LIGHTNING_MODEL
                    }
                    rawResponse = runCatching {
                        callOpenAiCompatible(
                            baseUrl = NVIDIA_BASE_URL,
                            apiKey = settings.nvidiaApiKey,
                            model = primaryModel,
                            systemPrompt = systemPrompt,
                            history = recentHistory,
                            userPrompt = userPrompt,
                            imageBase64 = attachedImageBase64
                        )
                    }.getOrElse {
                        callOpenAiCompatible(
                            baseUrl = NVIDIA_BASE_URL,
                            apiKey = settings.nvidiaApiKey,
                            model = fallbackModel,
                            systemPrompt = systemPrompt,
                            history = recentHistory,
                            userPrompt = userPrompt,
                            imageBase64 = attachedImageBase64
                        )
                    }
                    val shortModel = primaryModel.substringAfterLast('/').take(24)
                    badge = buildBadge("NVIDIA $shortModel", contextBuild.usedNvidiaRerank, formattedApaList.isNotEmpty())
                }

                activeProvider == AiProvider.GEMINI -> {
                    val model = settings.geminiModel.ifBlank { "gemini-2.5-flash" }
                    rawResponse = callGemini(
                        apiKey = settings.geminiApiKey,
                        model = model,
                        systemPrompt = systemPrompt,
                        history = recentHistory,
                        userPrompt = userPrompt,
                        imageBase64 = attachedImageBase64
                    )
                    badge = buildBadge(model, contextBuild.usedNvidiaRerank, formattedApaList.isNotEmpty())
                }

                else -> {
                    val base = if (activeProvider == AiProvider.OPENROUTER && settings.openAiBaseUrl.contains("openai.com")) {
                        "https://openrouter.ai/api/v1"
                    } else {
                        settings.openAiBaseUrl.ifBlank { "https://api.openai.com/v1" }
                    }
                    rawResponse = callOpenAiCompatible(
                        baseUrl = base,
                        apiKey = settings.openAiApiKey,
                        model = settings.openAiModel.ifBlank { "gpt-4o-mini" },
                        systemPrompt = systemPrompt,
                        history = recentHistory,
                        userPrompt = userPrompt,
                        imageBase64 = attachedImageBase64
                    )
                    badge = buildBadge(settings.openAiModel, contextBuild.usedNvidiaRerank, formattedApaList.isNotEmpty())
                }
            }

            val citations = extractCitationLabels(rawResponse.first, sections)
            TeacherReply(
                content = rawResponse.first.trim(),
                reasoning = rawResponse.second?.trim()?.takeIf { it.isNotBlank() },
                citedLabels = citations,
                apaReferences = formattedApaList,
                engineBadge = badge
            )
        }
    }

    /**
     * Extrae de la conversación ÚNICAMENTE lo que el estudiante comprendió, los errores
     * que se corrigieron, el análisis crítico y citas clave, para guardarlo en .md/.txt ultraligero.
     */
    suspend fun distillLearningsFromChat(
        settings: AppSettings,
        document: StudyDocument,
        history: List<ChatMessage>,
        existingNotes: List<StudyNote>
    ): Result<List<DistilledNoteDraft>> = withContext(Dispatchers.IO) {
        runCatching {
            val activeProvider = resolveEffectiveProvider(settings)
            val transcript = history
                .filter { it.role != MessageRole.SYSTEM }
                .takeLast(18)
                .joinToString("\n") { msg ->
                    val speaker = if (msg.role == MessageRole.USER) "ESTUDIANTE" else "DOCENTE"
                    "$speaker: ${msg.content.take(900)}"
                }
            if (transcript.isBlank()) error("No hay conversación suficiente para sintetizar aún.")

            val alreadySaved = existingNotes.take(12).joinToString("\n") { "- [${it.category.name}] ${it.content}" }

            val sys = """
                Eres un sintetizador pedagógico ultra-compacto. Analiza el diálogo de estudio sobre "${document.title}"
                y extrae SOLO hallazgos nuevos que valga la pena guardar a largo plazo en un archivo .txt/.md liviano:
                - COMPRENDIDO: conceptos que el estudiante realmente entendió o consolidó.
                - ERROR_CORREGIDO: confusiones o errores de interpretación que se aclararon ("Antes pensaba X -> En realidad Y").
                - ANALISIS_CRITICA: reflexiones críticas, cuestionamientos metodológicos, comparaciones o posturas propias.
                - CITA: citas textuales o datos clave con su referencia exacta.
                - DUDA: preguntas profundas que quedaron abiertas.

                NO repitas lo que ya está guardado:
                $alreadySaved

                Responde ÚNICAMENTE con un JSON válido (sin texto adicional ni bloques markdown):
                [{"category":"COMPRENDIDO|ERROR_CORREGIDO|ANALISIS_CRITICA|CITA|DUDA","citation":"Pág. X o vacío","content":"síntesis breve, clara y densa en conocimiento (máx 240 caracteres)"}]
            """.trimIndent()

            val raw = callSimpleCompletion(activeProvider, settings, sys, "Diálogo reciente:\n$transcript", maxTokens = 4096)
            parseDistilledJson(raw)
        }
    }

    /**
     * Sugiere 3 consultas académicas precisas para buscar papers relacionados en OpenAlex / arXiv.
     */
    suspend fun suggestRelatedPaperQueries(
        settings: AppSettings,
        document: StudyDocument,
        sections: List<DocSection>
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val sample = sections.take(3).joinToString("\n") { it.content.take(700) }
            if (!settings.hasActiveKey() && !settings.hasNvidiaSkillsReady()) {
                return@runCatching listOf(document.title)
            }
            val activeProvider = resolveEffectiveProvider(settings)
            val sys = """
                A partir del título y fragmento de un documento de estudio, devuelve exactamente 3 consultas académicas breves
                (preferiblemente en inglés para máxima cobertura en OpenAlex/arXiv, o español si es tema local) separadas por salto de línea, sin numeración ni explicaciones.
            """.trimIndent()
            val raw = if (settings.nvidiaApiKey.isNotBlank()) {
                runCatching {
                    callOpenAiCompatible(
                        baseUrl = NVIDIA_BASE_URL,
                        apiKey = settings.nvidiaApiKey,
                        model = NVIDIA_FAST_MODEL,
                        systemPrompt = sys,
                        history = emptyList(),
                        userPrompt = "Título: ${document.title}\nExtracto:\n$sample",
                        imageBase64 = null
                    ).first
                }.getOrElse {
                    callSimpleCompletion(activeProvider, settings, sys, "Título: ${document.title}\nExtracto:\n$sample")
                }
            } else {
                callSimpleCompletion(activeProvider, settings, sys, "Título: ${document.title}\nExtracto:\n$sample")
            }
            raw.lines()
                .map { it.trim().removePrefix("-").removePrefix("*").replace(Regex("^\\d+[.)]\\s*"), "").trim('"', ' ') }
                .filter { it.length > 3 }
                .take(3)
                .ifEmpty { listOf(document.title) }
        }
    }

    /**
     * NVIDIA Skill: Consulta el catálogo en vivo de modelos disponibles en NVIDIA NIM (build.nvidia.com).
     */
    suspend fun fetchNvidiaAvailableModels(nvidiaApiKey: String): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            require(nvidiaApiKey.isNotBlank()) { "Ingresa primero tu NVIDIA API Key (nvapi-...)" }
            val req = Request.Builder()
                .url("$NVIDIA_BASE_URL/models")
                .header("Authorization", "Bearer ${nvidiaApiKey.trim()}")
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("NVIDIA NIM respondió HTTP ${resp.code}: ${body.take(180)}")
                val arr = JSONObject(body).optJSONArray("data") ?: JSONArray()
                val ids = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val id = arr.getJSONObject(i).optString("id")
                    if (id.isNotBlank()) ids.add(id)
                }
                ids.sortedWith(
                    compareByDescending<String> { it.contains("nemotron", true) }
                        .thenByDescending { it.contains("deepseek", true) || it.contains("llama-3.3", true) }
                        .thenBy { it }
                )
            }
        }
    }

    /**
     * Skill NVIDIA Riva Translate (`nvidia/riva-translate-4b-instruct-v2`):
     * Traduce pasajes o páginas de papers académicos en inglés u otros idiomas al español natural
     * manteniendo rigor terminológico. Si no hay clave NVIDIA, usa el proveedor activo.
     */
    suspend fun translateAcademicText(
        settings: AppSettings,
        sourceText: String,
        targetLanguage: String = "español académico claro y natural"
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = sourceText.trim().take(6000)
            require(clean.isNotBlank()) { "No hay texto para traducir en esta sección." }
            if (settings.nvidiaApiKey.isNotBlank()) {
                val prompt = "Translate the following academic study text faithfully into natural Spanish, preserving technical terms (with key original terms in parentheses when helpful for precision) and structure:\n\n$clean"
                val rivaResult = runCatching {
                    callOpenAiCompatible(
                        baseUrl = NVIDIA_BASE_URL,
                        apiKey = settings.nvidiaApiKey,
                        model = NVIDIA_TRANSLATE_MODEL,
                        systemPrompt = "",
                        history = emptyList(),
                        userPrompt = prompt,
                        imageBase64 = null
                    ).first
                }.getOrNull()
                if (!rivaResult.isNullOrBlank()) return@runCatching rivaResult
            }
            val active = resolveEffectiveProvider(settings)
            callSimpleCompletion(
                active,
                settings,
                "Traduce fielmente el siguiente texto de estudio a $targetLanguage sin omitir detalles ni agregar comentarios externos.",
                clean
            )
        }
    }

    /**
     * Genera un cuestionario estilo NotebookLM: cantidad configurable (5/8/10/15),
     * progresión de Fácil a Complejo, pista pedagógica antes de responder, diagnóstico
     * de errores frecuentes y citas exactas del documento (listo para exportar a Google Forms).
     */
    suspend fun generateComprehensionQuiz(
        settings: AppSettings,
        document: StudyDocument,
        sections: List<DocSection>,
        questionCount: Int = 5,
        difficulty: QuizDifficulty = QuizDifficulty.PROGRESIVO
    ): Result<List<QuizQuestion>> = withContext(Dispatchers.IO) {
        runCatching {
            val active = resolveEffectiveProvider(settings)
            val count = questionCount.coerceIn(3, 15)
            val ctx = buildDocumentContext(
                provider = active,
                settings = settings,
                document = document,
                sections = sections,
                userPrompt = "ideas centrales, tesis, conceptos clave, distinciones, evidencia, ejemplos y conclusiones",
                focusSectionIndex = null,
                useNvidiaRerank = false
            ).contextText.take(40_000)

            val sys = """
                Eres un docente universitario diseñando una evaluación diagnóstica estilo NotebookLM sobre "${document.title}".
                Crea exactamente $count preguntas de opción múltiple (4 opciones cada una) que evalúen comprensión real
                y detecten errores frecuentes de interpretación.
                ${difficulty.promptInstruction}

                REGLAS OBLIGATORIAS:
                - Incluye SIEMPRE una "hint" (pista útil que oriente hacia la parte relevante del documento o el concepto clave SIN regalar directamente la opción correcta).
                - Incluye "difficulty" con valor exacto: "Fácil", "Medio" o "Difícil".
                - Incluye "citation" con la etiqueta exacta donde se respalda (ej. "Pág. 4", "Cap. 2", "Sección 3").

                Responde ÚNICAMENTE con un JSON array válido sin texto adicional:
                [
                  {
                    "difficulty": "Fácil|Medio|Difícil",
                    "question": "Pregunta clara y precisa",
                    "hint": "Pista breve que ayuda a pensar sin revelar la respuesta",
                    "options": ["Opción A", "Opción B", "Opción C", "Opción D"],
                    "correctIndex": 0,
                    "citation": "Pág. X",
                    "explanation": "Por qué la respuesta correcta se sostiene en el texto",
                    "misconception": "Error típico de comprensión que lleva a elegir los distractores"
                  }
                ]
            """.trimIndent()

            val raw = callSimpleCompletion(active, settings, sys, "Contenido del documento:\n$ctx", maxTokens = 8192)
            val parsed = parseQuizJson(raw)
            if (parsed.isEmpty()) error("No se pudo estructurar el cuestionario. Intenta nuevamente.")
            parsed
        }
    }

    /**
     * Genera Tarjetas de Estudio (Flashcards) interactivas estilo NotebookLM con pista, respuesta concisa y cita.
     */
    suspend fun generateFlashcards(
        settings: AppSettings,
        document: StudyDocument,
        sections: List<DocSection>,
        cardCount: Int = 8
    ): Result<List<FlashcardItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val active = resolveEffectiveProvider(settings)
            val count = cardCount.coerceIn(4, 15)
            val ctx = buildDocumentContext(
                provider = active,
                settings = settings,
                document = document,
                sections = sections,
                userPrompt = "conceptos fundamentales, definiciones, tesis, diferencias clave y ejemplos",
                focusSectionIndex = null,
                useNvidiaRerank = false
            ).contextText.take(36_000)

            val sys = """
                Crea exactamente $count tarjetas de estudio (flashcards) estilo NotebookLM sobre "${document.title}",
                ordenadas de conceptos básicos (Fácil) a relaciones complejas (Difícil).
                Responde ÚNICAMENTE con un JSON array válido sin texto adicional:
                [
                  {
                    "difficulty": "Fácil|Medio|Difícil",
                    "front": "Pregunta o concepto breve para recordar activamente",
                    "hint": "Pista corta para activar la memoria sin dar la respuesta completa",
                    "back": "Respuesta clara, rigurosa y concisa (máx 280 caracteres)",
                    "citation": "Pág. X o Sección X"
                  }
                ]
            """.trimIndent()

            val raw = callSimpleCompletion(active, settings, sys, "Documento:\n$ctx", maxTokens = 8192)
            val parsed = parseFlashcardsJson(raw)
            if (parsed.isEmpty()) error("No se pudieron generar las tarjetas. Intenta nuevamente.")
            parsed
        }
    }

    /**
     * Genera el Glosario Técnico y Terminológico del documento (estilo NotebookLM + Cátedra Universitaria):
     * define cada término según el autor en el texto, su sentido en la disciplina y trampas frecuentes.
     */
    suspend fun generateDocumentGlossary(
        settings: AppSettings,
        document: StudyDocument,
        sections: List<DocSection>,
        termCount: Int = 12
    ): Result<List<GlossaryTerm>> = withContext(Dispatchers.IO) {
        runCatching {
            val active = resolveEffectiveProvider(settings)
            val count = termCount.coerceIn(6, 20)
            val ctx = buildDocumentContext(
                provider = active,
                settings = settings,
                document = document,
                sections = sections,
                userPrompt = "definiciones, terminología técnica, vocabulario especializado, conceptos centrales y distinciones",
                focusSectionIndex = null,
                useNvidiaRerank = false
            ).contextText.take(38_000)

            val sys = """
                Eres un lexicógrafo y pedagogo universitario especialista en "${document.title}".
                Extrae los $count términos técnicos, conceptos clave y nociones especializadas más importantes del documento.
                Para cada término entrega claridad total:
                - "term": Nombre exacto del concepto o término técnico.
                - "definitionInDoc": Cómo lo define o emplea específicamente el documento.
                - "disciplinaryContext": Qué significa dentro de la disciplina académica general o tradición teórica.
                - "confusionWarning": Con qué término cotidiano o concepto parecido suele confundirse y cómo distinguirlos.
                - "relatedTerms": 2 o 3 conceptos conectados del mismo texto.
                - "citation": Etiqueta exacta de sección o página (ej. "Pág. 3", "Sección 2").

                Responde ÚNICAMENTE con un JSON array válido sin texto adicional:
                [
                  {
                    "term": "Término",
                    "definitionInDoc": "Sentido preciso en el documento",
                    "disciplinaryContext": "Marco conceptual en la disciplina",
                    "confusionWarning": "No confundir con...",
                    "relatedTerms": ["Concepto A", "Concepto B"],
                    "citation": "Pág. X"
                  }
                ]
            """.trimIndent()

            // En NVIDIA NIM usamos Lightning 30B (~450 ms) con respaldo al modelo principal para máxima velocidad
            val raw = if (active == AiProvider.NVIDIA_NIM && settings.nvidiaApiKey.isNotBlank()) {
                runCatching {
                    callOpenAiCompatible(
                        baseUrl = NVIDIA_BASE_URL,
                        apiKey = settings.nvidiaApiKey,
                        model = NVIDIA_LIGHTNING_MODEL,
                        systemPrompt = sys,
                        history = emptyList(),
                        userPrompt = "Documento:\n$ctx",
                        imageBase64 = null,
                        maxTokens = 6144
                    ).first
                }.getOrElse {
                    callSimpleCompletion(active, settings, sys, "Documento:\n$ctx", maxTokens = 8192)
                }
            } else {
                callSimpleCompletion(active, settings, sys, "Documento:\n$ctx", maxTokens = 8192)
            }
            val parsed = parseGlossaryJson(raw)
            if (parsed.isEmpty()) error("No se pudo construir el glosario técnico. Intenta nuevamente.")
            parsed
        }
    }

    /**
     * Genera un Mapa Conceptual Jerárquico interactivo (estilo Mind Map de NotebookLM)
     * con tesis central, ramas temáticas, subconceptos y citas clicables.
     */
    suspend fun generateMindMap(
        settings: AppSettings,
        document: StudyDocument,
        sections: List<DocSection>
    ): Result<MindMapData> = withContext(Dispatchers.IO) {
        runCatching {
            val active = resolveEffectiveProvider(settings)
            val ctx = buildDocumentContext(
                provider = active,
                settings = settings,
                document = document,
                sections = sections,
                userPrompt = "estructura jerárquica, tesis central, ejes temáticos, subtemas y relaciones conceptuales",
                focusSectionIndex = null,
                useNvidiaRerank = false
            ).contextText.take(36_000)

            val sys = """
                Construye un Mapa Conceptual jerárquico estilo NotebookLM sobre "${document.title}".
                Responde ÚNICAMENTE con un JSON object válido con esta estructura exacta:
                {
                  "centralTopic": "Tema central conciso",
                  "centralThesis": "Tesis o propósito medular del documento en 1-2 oraciones",
                  "branches": [
                    {
                      "id": "b1",
                      "title": "Eje o rama principal",
                      "summary": "Explicación sintética del eje",
                      "subconcepts": ["Subconcepto 1", "Subconcepto 2", "Subconcepto 3"],
                      "citation": "Pág. X"
                    }
                  ]
                }
                Incluye entre 4 y 6 ramas principales bien diferenciadas.
            """.trimIndent()

            val raw = callSimpleCompletion(active, settings, sys, "Documento:\n$ctx", maxTokens = 6144)
            parseMindMapJson(raw, document.title)
                ?: error("No se pudo estructurar el mapa conceptual. Intenta nuevamente.")
        }
    }

    /**
     * Genera cualquiera de los 5 artefactos académicos de Studio estilo NotebookLM + Gemini LearnLM:
     * Guía de Estudio, Briefing Ejecutivo, Preguntas Frecuentes (FAQ), Cronología/Secuencia y Crítica/Debate APA 7.
     */
    suspend fun generateStudioArtifact(
        settings: AppSettings,
        document: StudyDocument,
        sections: List<DocSection>,
        artifactType: StudioArtifactType = StudioArtifactType.GUIA_ESTUDIO,
        formalApaReferencesBlock: String = ""
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val active = resolveEffectiveProvider(settings)
            val ctx = buildDocumentContext(
                provider = active,
                settings = settings,
                document = document,
                sections = sections,
                userPrompt = "estructura global, tesis, conceptos clave, glosario, cronología, evidencias y debate crítico",
                focusSectionIndex = null,
                useNvidiaRerank = false
            ).contextText.take(40_000)

            val formatSpec = when (artifactType) {
                StudioArtifactType.GUIA_ESTUDIO -> """
                    Genera una **Guía de Estudio Integral** estilo NotebookLM sobre "${document.title}", citando siempre [Pág. X] / [Sección X]:
                    ## 1. Mapa de Ideas y Tesis Central
                    ## 2. Terminología Esencial (según el autor)
                    ## 3. Preguntas de Desarrollo (de Fácil a Complejo, con pauta breve)
                    ## 4. Errores Frecuentes de Comprensión y Cómo Evitarlos
                """.trimIndent()

                StudioArtifactType.BRIEFING -> """
                    Genera un **Briefing Ejecutivo Académico** (*Briefing Doc* estilo NotebookLM) sobre "${document.title}", citando [Pág. X]:
                    ## 1. Propósito y Tesis Medular
                    ## 2. Hallazgos y Argumentos Principales
                    ## 3. Metodología, Datos o Evidencia Clave
                    ## 4. Conclusiones e Implicancias Prácticas
                """.trimIndent()

                StudioArtifactType.FAQ -> """
                    Genera las **8 Preguntas Clave (FAQ)** más importantes para dominar "${document.title}".
                    Formula preguntas agudas que un estudiante o evaluador haría y respóndelas con claridad pedagógica y citas exactas [Pág. X].
                """.trimIndent()

                StudioArtifactType.CRONOLOGIA -> """
                    Construye la **Línea de Tiempo o Secuencia Lógica** (*Timeline* estilo NotebookLM) de "${document.title}":
                    - Si el texto narra hechos históricos o etapas empíricas, ordénalos cronológicamente con fechas/hitos y cita [Pág. X].
                    - Si el texto es teórico o técnico, traza paso a paso la secuencia deductiva/argumental de principio a fin con cita [Pág. X].
                """.trimIndent()

                StudioArtifactType.DEBATE_CRITICO -> """
                    Realiza un **Análisis Crítico y Debate Académico** sobre "${document.title}":
                    ## 1. Solidez Argumental y Aportes del Texto [Pág. X]
                    ## 2. Supuestos Implícitos, Limitaciones y Puntos Ciegos
                    ## 3. Postura de Contrapunto ("Abogado del Diablo")
                    ## 4. Diálogo con la Literatura Formal (Norma APA 7ª edición)
                    Contrasta el texto con las fuentes formales verificadas adjuntas usando citas en el texto (Apellido, Año) y cierra con la lista **Referencias (APA 7ª ed.)** usando EXCLUSIVAMENTE las fuentes verificadas entregadas (sin inventar DOIs ni autores).
                """.trimIndent()
            }

            val extraRefs = if (formalApaReferencesBlock.isNotBlank()) {
                "\n\nFUENTES ACADÉMICAS FORMALES VERIFICADAS (REPOSITORIOS ARBITRADOS EN APA 7):\n$formalApaReferencesBlock"
            } else ""

            callSimpleCompletion(active, settings, formatSpec, "Contenido del documento:\n$ctx$extraRefs", maxTokens = 8192).trim()
        }
    }

    suspend fun generateStudyGuide(
        settings: AppSettings,
        document: StudyDocument,
        sections: List<DocSection>
    ): Result<String> = generateStudioArtifact(settings, document, sections, StudioArtifactType.GUIA_ESTUDIO)

    /**
     * Construye en <600 ms una consulta académica limpia para buscar literatura formal APA 7 sobre la duda actual.
     */
    suspend fun buildAcademicQueryForDialogue(
        settings: AppSettings,
        document: StudyDocument,
        userPrompt: String
    ): String = withContext(Dispatchers.IO) {
        val cleanPrompt = userPrompt.trim()
        if (cleanPrompt.length < 4) return@withContext document.title.take(70)
        if (settings.nvidiaApiKey.isNotBlank()) {
            val fast = runCatching {
                callOpenAiCompatible(
                    baseUrl = NVIDIA_BASE_URL,
                    apiKey = settings.nvidiaApiKey,
                    model = NVIDIA_FAST_MODEL,
                    systemPrompt = "Devuelve UNA sola consulta académica breve (3 a 6 palabras clave técnicas, sin comillas ni explicación) para buscar artículos arbitrados con DOI sobre la consulta del estudiante en el contexto del documento.",
                    history = emptyList(),
                    userPrompt = "Documento: ${document.title}\nPregunta del estudiante: ${cleanPrompt.take(280)}",
                    imageBase64 = null,
                    maxTokens = 40
                ).first.lineSequence().firstOrNull()?.trim()?.trim('"', '.', ' ').orEmpty()
            }.getOrDefault("")
            if (fast.length in 4..90) return@withContext fast
        }
        val tokens = tokenize("${document.title} $cleanPrompt")
            .filter { it.length > 3 }
            .distinct()
            .take(5)
        tokens.joinToString(" ").ifBlank { document.title.take(65) }
    }

    /**
     * Genera un guion hablado estilo "Audio Overview" de NotebookLM en 3 estilos:
     * PROFUNDO (inmersión conceptual), BREVE (repaso ejecutivo 60s) o CRITICA_DEBATE (dos miradas críticas).
     */
    suspend fun generateAudioOverviewScript(
        settings: AppSettings,
        document: StudyDocument,
        sections: List<DocSection>,
        notes: List<StudyNote>,
        style: AudioOverviewStyle = AudioOverviewStyle.PROFUNDO
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val active = resolveEffectiveProvider(settings)
            val ctx = buildDocumentContext(
                provider = active,
                settings = settings,
                document = document,
                sections = sections,
                userPrompt = "síntesis global, tesis central, terminología clave, puntos críticos y conclusiones",
                focusSectionIndex = null,
                useNvidiaRerank = false
            ).contextText.take(40_000)

            val notesLine = if (notes.isEmpty()) "" else "\nNotas previas del estudiante:\n" + notes.take(8).joinToString("\n") { "- ${it.content}" }

            val stylePrompt = when (style) {
                AudioOverviewStyle.BREVE ->
                    "Graba un Audio-Resumen BREVE (~1 minuto) directo al grano: idea central, 2 términos clave bien definidos y la conclusión esencial."
                AudioOverviewStyle.CRITICA_DEBATE ->
                    "Graba un Audio-Análisis de CRÍTICA Y DEBATE (~2 minutos): expón la tesis del autor, contrasta sus supuestos con posibles objeciones metodológicas o teóricas y plantea una pregunta abierta aguda."
                AudioOverviewStyle.PROFUNDO ->
                    "Graba una Inmersión Docente PROFUNDA (~2.5 minutos): contextualiza la obra, explica con claridad su terminología técnica, desarrolla los 3 pilares argumentales, advierte un error frecuente de interpretación y cierra con una pregunta metacognitiva."
            }

            val sys = """
                Eres un pedagogo universitario grabando un Audio-Resumen estilo NotebookLM en español natural y cálido sobre "${document.title}".
                $stylePrompt
                REGLAS PARA LECTURA EN VOZ ALTA:
                - Escribe texto corrido natural para ser narrado (SIN asteriscos, SIN viñetas, SIN símbolos Markdown ni tablas).
                - Menciona fluidamente las páginas o secciones (ej. "en la página tres el autor introduce el término...").
            """.trimIndent()

            callSimpleCompletion(active, settings, sys, "Documento:\n$ctx$notesLine", maxTokens = 4096).trim()
        }
    }

    fun buildGoogleFormsAppsScript(docTitle: String, questions: List<QuizQuestion>): String {
        val safeTitle = docTitle.replace("\"", "'").take(90)
        val sb = StringBuilder()
        sb.appendLine("// Pega este script en https://script.new -> Guardar -> Ejecutar createCatedraQuizForm()")
        sb.appendLine("function createCatedraQuizForm() {")
        sb.appendLine("  var form = FormApp.create(\"Cátedra · Quiz: $safeTitle\");")
        sb.appendLine("  form.setIsQuiz(true);")
        sb.appendLine("  form.setDescription(\"Evaluación de comprensión generada desde Cátedra con citas del documento.\");")
        for (q in questions) {
            val qText = q.question.replace("\"", "'").replace("\n", " ")
            val cite = if (q.citationRef.isNotBlank()) " [${q.citationRef}]" else ""
            sb.appendLine("  (function() {")
            sb.appendLine("    var item = form.addMultipleChoiceItem();")
            sb.appendLine("    item.setTitle(\"$qText$cite\").setPoints(1).setRequired(true);")
            sb.appendLine("    item.setChoices([")
            q.options.forEachIndexed { idx, opt ->
                val cleanOpt = opt.replace("\"", "'").replace("\n", " ")
                val isCorrect = idx == q.correctIndex
                val comma = if (idx < q.options.lastIndex) "," else ""
                sb.appendLine("      item.createChoice(\"$cleanOpt\", $isCorrect)$comma")
            }
            sb.appendLine("    ]);")
            val fb = q.explanation.replace("\"", "'").replace("\n", " ")
            sb.appendLine("    item.setFeedbackForCorrect(FormApp.createFeedback().setText(\"$fb\").build());")
            val wrongFb = q.commonMisconception.ifBlank { q.explanation }.replace("\"", "'").replace("\n", " ")
            sb.appendLine("    item.setFeedbackForIncorrect(FormApp.createFeedback().setText(\"$wrongFb\").build());")
            sb.appendLine("  })();")
        }
        sb.appendLine("  Logger.log(\"Formulario listo (editar): \" + form.getEditUrl());")
        sb.appendLine("  Logger.log(\"Formulario listo (responder): \" + form.getPublishedUrl());")
        sb.appendLine("}")
        return sb.toString()
    }

    internal fun extractJsonObjectsResilient(raw: String): List<JSONObject> {
        val cleaned = raw
            .replace(Regex("(?s)```(?:json)?\\s*"), "")
            .replace(Regex("(?s)\\s*```"), "")
            .trim()
        val start = cleaned.indexOf('[')
        if (start < 0) return emptyList()
        val end = cleaned.lastIndexOf(']')
        if (end > start) {
            val whole = runCatching {
                val arr = JSONArray(cleaned.substring(start, end + 1))
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i) }
            }.getOrNull()
            if (!whole.isNullOrEmpty()) return whole
        }
        // Recuperación resiliente si el modelo truncó el JSON al final (ej. en pregunta 14 de 15):
        // extrae todos los objetos JSON top-level balanceados { ... } dentro del array.
        val recovered = mutableListOf<JSONObject>()
        var depth = 0
        var inString = false
        var escaped = false
        var objStart = -1
        for (i in (start + 1) until cleaned.length) {
            val ch = cleaned[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> {
                    if (depth == 0) objStart = i
                    depth++
                }
                '}' -> {
                    if (depth > 0) {
                        depth--
                        if (depth == 0 && objStart >= 0) {
                            runCatching { JSONObject(cleaned.substring(objStart, i + 1)) }
                                .getOrNull()
                                ?.let { recovered.add(it) }
                            objStart = -1
                        }
                    }
                }
            }
        }
        return recovered
    }

    internal fun parseQuizJson(raw: String): List<QuizQuestion> {
        val objects = extractJsonObjectsResilient(raw)
        val out = mutableListOf<QuizQuestion>()
        for (obj in objects) {
            val qText = obj.optString("question", "").trim()
            val optsArr = obj.optJSONArray("options") ?: continue
            val opts = mutableListOf<String>()
            for (k in 0 until optsArr.length()) {
                val o = optsArr.optString(k, "").trim()
                if (o.isNotBlank()) opts.add(o)
            }
            if (qText.isBlank() || opts.size < 2) continue
            val correctIdx = obj.optInt("correctIndex", 0).coerceIn(0, opts.lastIndex)
            out.add(
                QuizQuestion(
                    id = out.size + 1,
                    question = qText,
                    options = opts,
                    correctIndex = correctIdx,
                    citationRef = obj.optString("citation", "").trim(),
                    explanation = obj.optString("explanation", "").trim(),
                    commonMisconception = obj.optString("misconception", "").trim(),
                    hint = obj.optString("hint", "").trim(),
                    difficultyLabel = obj.optString("difficulty", "Medio").trim().ifBlank { "Medio" }
                )
            )
        }
        return out
    }

    internal fun parseFlashcardsJson(raw: String): List<FlashcardItem> {
        val objects = extractJsonObjectsResilient(raw)
        val out = mutableListOf<FlashcardItem>()
        for (obj in objects) {
            val front = obj.optString("front", "").trim()
            val back = obj.optString("back", "").trim()
            if (front.isBlank() || back.isBlank()) continue
            out.add(
                FlashcardItem(
                    id = out.size + 1,
                    front = front,
                    hint = obj.optString("hint", "").trim(),
                    back = back,
                    citationRef = obj.optString("citation", "").trim(),
                    difficultyLabel = obj.optString("difficulty", "Medio").trim().ifBlank { "Medio" }
                )
            )
        }
        return out
    }

    internal fun parseGlossaryJson(raw: String): List<GlossaryTerm> {
        val objects = extractJsonObjectsResilient(raw)
        val out = mutableListOf<GlossaryTerm>()
        for (obj in objects) {
            val term = obj.optString("term", "").trim()
            val defDoc = obj.optString("definitionInDoc", "").trim()
            if (term.isBlank() || defDoc.isBlank()) continue
            val relArr = obj.optJSONArray("relatedTerms")
            val rel = mutableListOf<String>()
            if (relArr != null) {
                for (k in 0 until relArr.length()) {
                    val s = relArr.optString(k, "").trim()
                    if (s.isNotBlank()) rel.add(s)
                }
            }
            out.add(
                GlossaryTerm(
                    term = term,
                    definitionInDoc = defDoc,
                    disciplinaryContext = obj.optString("disciplinaryContext", "").trim(),
                    confusionWarning = obj.optString("confusionWarning", "").trim(),
                    relatedTerms = rel,
                    citationRef = obj.optString("citation", "").trim()
                )
            )
        }
        return out
    }

    internal fun parseMindMapJson(raw: String, fallbackTitle: String): MindMapData? {
        val cleaned = raw
            .replace(Regex("(?s)```(?:json)?\\s*"), "")
            .replace(Regex("(?s)\\s*```"), "")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching {
            val root = JSONObject(cleaned.substring(start, end + 1))
            val topic = root.optString("centralTopic", fallbackTitle).trim().ifBlank { fallbackTitle }
            val thesis = root.optString("centralThesis", "").trim()
            val bArr = root.optJSONArray("branches") ?: JSONArray()
            val branches = mutableListOf<MindMapBranch>()
            for (i in 0 until bArr.length()) {
                val b = bArr.optJSONObject(i) ?: continue
                val title = b.optString("title", "").trim()
                if (title.isBlank()) continue
                val subArr = b.optJSONArray("subconcepts")
                val subs = mutableListOf<String>()
                if (subArr != null) {
                    for (k in 0 until subArr.length()) {
                        val s = subArr.optString(k, "").trim()
                        if (s.isNotBlank()) subs.add(s)
                    }
                }
                branches.add(
                    MindMapBranch(
                        id = b.optString("id", "b${i + 1}"),
                        title = title,
                        summary = b.optString("summary", "").trim(),
                        subconcepts = subs,
                        citationRef = b.optString("citation", "").trim()
                    )
                )
            }
            if (branches.isEmpty()) null else MindMapData(topic, thesis, branches)
        }.getOrNull()
    }

    suspend fun testConnection(settings: AppSettings): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val active = resolveEffectiveProvider(settings)
            val reply = callSimpleCompletion(
                active,
                settings,
                "Responde brevemente en español confirmando que estás listo como docente.",
                "Hola, ¿estás conectado?"
            )
            var extra = ""
            if (settings.nvidiaApiKey.isNotBlank() && settings.useNvidiaRerank) {
                val embedOk = runCatching {
                    rerankWithNvidiaNeMo(
                        apiKey = settings.nvidiaApiKey,
                        query = "comprensión lectora",
                        passages = listOf("La comprensión lectora profunda requiere análisis crítico.", "Receta de cocina.")
                    ).firstOrNull() == 0
                }.getOrDefault(false)
                extra = if (embedOk) " · NVIDIA Embed 4096d OK" else " · Embed fallback BM25"
            }
            "Conectado (${active.displayName}$extra): ${reply.take(80)}"
        }
    }

    private fun resolveEffectiveProvider(settings: AppSettings): AiProvider {
        if (settings.hasActiveKey()) return settings.provider
        if (settings.nvidiaApiKey.isNotBlank()) return AiProvider.NVIDIA_NIM
        if (settings.geminiApiKey.isNotBlank()) return AiProvider.GEMINI
        if (settings.openAiApiKey.isNotBlank()) return AiProvider.OPENAI
        error("Configura tu API Key (Gemini o NVIDIA NIM nvapi-...) en Ajustes para conversar con el Docente.")
    }

    private data class ContextBuildResult(
        val contextText: String,
        val usedNvidiaRerank: Boolean
    )

    private fun buildDocumentContext(
        provider: AiProvider,
        settings: AppSettings,
        document: StudyDocument,
        sections: List<DocSection>,
        userPrompt: String,
        focusSectionIndex: Int?,
        useNvidiaRerank: Boolean
    ): ContextBuildResult {
        if (sections.isEmpty()) return ContextBuildResult("[Documento sin texto extraído]", false)

        val maxBudgetChars = when (provider) {
            AiProvider.GEMINI -> 280_000        // Gemini soporta 1M tokens -> documento completo en contexto!
            AiProvider.NVIDIA_NIM -> 72_000     // Nemotron 128k context -> amplio y rápido
            AiProvider.OPENAI, AiProvider.OPENROUTER -> 48_000
        }

        val totalDocChars = sections.sumOf { it.content.length }
        if (totalDocChars <= maxBudgetChars) {
            // Cabe el documento COMPLETO con todas sus etiquetas exactas para citar sin perder nada!
            var priorityHeader = ""
            var usedRerankOnFull = false
            if (useNvidiaRerank && userPrompt.length >= 6) {
                val pool = sections.take(64)
                val passages = pool.map { s -> "[${s.label}] ${s.title}\n${s.content.take(1200)}" }
                val reranked = runCatching {
                    rerankWithNvidiaNeMo(settings.nvidiaApiKey, userPrompt, passages)
                }.getOrNull()
                if (!reranked.isNullOrEmpty()) {
                    usedRerankOnFull = true
                    val topLabels = reranked.take(4).mapNotNull { pool.getOrNull(it)?.label }
                    if (topLabels.isNotEmpty()) {
                        priorityHeader = "=== SECCIONES PRIORITARIAS PARA ESTA CONSULTA (NVIDIA NeMo Rerank): ${topLabels.joinToString(", ")} ===\n\n"
                    }
                }
            }
            val fullText = priorityHeader + sections.joinToString("\n\n") { s ->
                "=== [${s.label}] ${s.title} ===\n${s.content}"
            }
            return ContextBuildResult(fullText, usedRerankOnFull)
        }

        // Para libros muy extensos: TOC completo + páginas citadas explícitamente + BM25 + NVIDIA NeMo Retriever Rerank!
        val toc = buildString {
            appendLine("=== ÍNDICE COMPLETO DE \"${document.title}\" (${sections.size} secciones) ===")
            for (s in sections) {
                appendLine("- [${s.label}]: ${s.title}")
            }
        }

        val mandatoryIndices = linkedSetOf<Int>()
        mandatoryIndices.add(0) // Inicio / portada / abstract
        if (sections.size > 1) mandatoryIndices.add(1)
        if (sections.size > 2) mandatoryIndices.add(sections.lastIndex) // Conclusiones
        if (focusSectionIndex != null) {
            val z = (focusSectionIndex - 1).coerceIn(0, sections.lastIndex)
            mandatoryIndices.add(z)
            if (z - 1 >= 0) mandatoryIndices.add(z - 1)
            if (z + 1 <= sections.lastIndex) mandatoryIndices.add(z + 1)
        }

        // Detectar números de página/sección mencionados por el usuario (ej. "pág 14", "página 5", "diap 3")
        val refRegex = Regex("""(?i)(?:p[aá]g(?:ina)?\.?|p\.|secci[oó]n|diap(?:ositiva)?\.?|cap(?:[ií]tulo)?\.?|hoja)\s*(\d+)""")
        for (match in refRegex.findAll(userPrompt)) {
            val num = match.groupValues[1].toIntOrNull() ?: continue
            val idx = sections.indexOfFirst { it.index == num }
            if (idx >= 0) {
                mandatoryIndices.add(idx)
                if (idx + 1 <= sections.lastIndex) mandatoryIndices.add(idx + 1)
            }
        }

        // Candidatos rankeados por BM25 local
        val bm25Ranked = rankSectionsBm25(sections, userPrompt)
        var usedRerank = false
        val orderedCandidates: List<Int> = if (useNvidiaRerank && userPrompt.length >= 6) {
            val poolIndices = bm25Ranked.take(28)
            val passages = poolIndices.map { idx ->
                val s = sections[idx]
                "[${s.label}] ${s.title}\n${s.content.take(1400)}"
            }
            val reranked = runCatching {
                rerankWithNvidiaNeMo(settings.nvidiaApiKey, userPrompt, passages)
            }.getOrNull()

            if (!reranked.isNullOrEmpty()) {
                usedRerank = true
                reranked.mapNotNull { poolIndices.getOrNull(it) }
            } else {
                bm25Ranked
            }
        } else {
            bm25Ranked
        }

        val selected = linkedSetOf<Int>()
        selected.addAll(mandatoryIndices)
        var budgetLeft = maxBudgetChars - toc.length
        for (idx in selected) {
            budgetLeft -= sections[idx].content.length + 40
        }
        for (idx in orderedCandidates) {
            if (budgetLeft <= 1200) break
            if (selected.add(idx)) {
                budgetLeft -= sections[idx].content.length + 40
            }
        }

        val sortedSelected = selected.sorted()
        val body = sortedSelected.joinToString("\n\n") { idx ->
            val s = sections[idx]
            "=== [${s.label}] ${s.title} ===\n${s.content}"
        }
        val full = "$toc\n\n=== PASAJES SELECCIONADOS (en orden del documento) ===\n$body"
        return ContextBuildResult(full, usedRerank)
    }

    /**
     * Skill NVIDIA Nemotron 3 Semantic Embeddings (`nvidia/nemotron-3-embed-1b`, 2048 dimensiones):
     * Obtiene vectores semánticos para la pregunta (`input_type="query"`) y los pasajes candidatos
     * (`input_type="passage"`) y los ordena por similitud coseno exacta para lograr citas quirúrgicas.
     */
    private fun rerankWithNvidiaNeMo(
        apiKey: String,
        query: String,
        passages: List<String>
    ): List<Int> {
        if (passages.isEmpty()) return emptyList()
        val capped = passages.take(24)
        val qVec = fetchNvidiaEmbeddings(apiKey, listOf(query.take(600)), "query").firstOrNull()
            ?: return emptyList()
        val pVecs = fetchNvidiaEmbeddings(apiKey, capped.map { it.take(1200) }, "passage")
        if (pVecs.size != capped.size) return emptyList()

        return pVecs.indices
            .map { idx -> idx to cosineSimilarity(qVec, pVecs[idx]) }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    private fun fetchNvidiaEmbeddings(
        apiKey: String,
        inputs: List<String>,
        inputType: String
    ): List<DoubleArray> {
        val primary = requestNvidiaEmbeddingsModel(apiKey, NVIDIA_EMBED_MODEL, inputs, inputType)
        if (primary.isNotEmpty()) return primary
        return requestNvidiaEmbeddingsModel(apiKey, NVIDIA_EMBED_FALLBACK_MODEL, inputs, inputType)
    }

    private fun requestNvidiaEmbeddingsModel(
        apiKey: String,
        modelId: String,
        inputs: List<String>,
        inputType: String
    ): List<DoubleArray> {
        val payload = JSONObject().apply {
            put("model", modelId)
            put("input", JSONArray().apply { inputs.forEach { put(it) } })
            put("input_type", inputType)
            put("encoding_format", "float")
            put("truncate", "END")
        }
        val req = Request.Builder()
            .url("$NVIDIA_BASE_URL/embeddings")
            .header("Authorization", "Bearer ${apiKey.trim()}")
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()

        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                val body = resp.body?.string().orEmpty()
                val data = JSONObject(body).optJSONArray("data") ?: return@use emptyList()
                val out = arrayOfNulls<DoubleArray>(data.length())
                for (i in 0 until data.length()) {
                    val item = data.getJSONObject(i)
                    val idx = item.optInt("index", i).coerceIn(0, out.lastIndex)
                    val emb = item.getJSONArray("embedding")
                    val vec = DoubleArray(emb.length()) { k -> emb.getDouble(k) }
                    out[idx] = vec
                }
                out.filterNotNull()
            }
        }.getOrDefault(emptyList())
    }

    internal fun cosineSimilarity(a: DoubleArray, b: DoubleArray): Double {
        val len = min(a.size, b.size)
        if (len == 0) return 0.0
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in 0 until len) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = kotlin.math.sqrt(na) * kotlin.math.sqrt(nb)
        return if (denom > 0.0) dot / denom else 0.0
    }

    internal fun rankSectionsBm25(sections: List<DocSection>, query: String): List<Int> {
        val stopWords = setOf(
            "el", "la", "los", "las", "un", "una", "de", "del", "al", "en", "y", "o", "que",
            "es", "por", "para", "con", "sin", "sobre", "como", "qué", "cómo", "cual", "cuál",
            "este", "esta", "estos", "estas", "ese", "esa", "me", "te", "se", "lo", "le", "su",
            "the", "and", "of", "to", "in", "is", "for", "that", "on", "with", "as", "by"
        )
        val qTokens = tokenize(query).filter { it.length > 2 && it !in stopWords }.distinct()
        if (qTokens.isEmpty()) return sections.indices.toList()

        val docTokens = sections.map { tokenize("${it.title} ${it.content}") }
        val avgDl = docTokens.map { it.size }.average().coerceAtLeast(1.0)
        val n = sections.size.toDouble()
        val k1 = 1.5
        val b = 0.75

        val df = qTokens.associateWith { term ->
            docTokens.count { tokens -> term in tokens }
        }

        val scores = sections.indices.map { idx ->
            val tokens = docTokens[idx]
            val dl = tokens.size.toDouble()
            val freqs = tokens.groupingBy { it }.eachCount()
            var score = 0.0
            for (term in qTokens) {
                val f = (freqs[term] ?: 0).toDouble()
                if (f <= 0) continue
                val nq = (df[term] ?: 0).toDouble()
                val idf = ln((n - nq + 0.5) / (nq + 0.5) + 1.0)
                score += idf * ((f * (k1 + 1.0)) / (f + k1 * (1.0 - b + b * (dl / avgDl))))
            }
            idx to score
        }
        return scores.sortedByDescending { it.second }.map { it.first }
    }

    private fun tokenize(text: String): List<String> {
        return text.lowercase(Locale.getDefault())
            .replace("á", "a").replace("é", "e").replace("í", "i")
            .replace("ó", "o").replace("ú", "u")
            .split(Regex("[^a-z0-9ñ]+"))
            .filter { it.isNotBlank() }
    }

    private fun buildDocenteSystemPrompt(
        document: StudyDocument,
        tone: TeacherTone,
        documentContext: String,
        notes: List<StudyNote>,
        glossary: List<GlossaryTerm>,
        formalApaContext: String
    ): String {
        val toneInstruction = when (tone) {
            TeacherTone.SOCRATICO ->
                "Aplica el marco pedagógico Google LearnLM de tutoría activa: conversa con calidez y rigor universitario, " +
                    "dosifica la carga cognitiva, guía con andamiaje paso a paso y formula una pregunta breve de verificación o reflexión cuando ayude a consolidar."
            TeacherTone.CATEDRA_TERMINOLOGICA ->
                "Actúa como catedrático especialista en terminología y epistemología del tema: define con precisión quirúrgica cada término técnico " +
                    "(tanto en el sentido interno del autor como en la literatura académica formal), explicita matices conceptuales y contextualiza en APA 7ª edición."
            TeacherTone.EXPERTO_DIRECTO ->
                "Habla como un profesor titular claro, preciso y estructurado. Ve directo al núcleo conceptual, conecta secciones del documento y ejemplifica con nitidez."
            TeacherTone.EXAMEN_RIGUROSO ->
                "Actúa como tribunal académico preparando al estudiante para una defensa oral o examen exigente. Desafía afirmaciones vagas, exige precisión terminológica y señala cualquier salto lógico."
        }

        val notesDigest = if (notes.isEmpty()) {
            "(Sin notas previas registradas aún.)"
        } else {
            notes.take(14).joinToString("\n") { n ->
                "- [${n.category.label}] ${if (n.citationRef.isNotBlank()) "(${n.citationRef}) " else ""}${n.content}"
            }
        }

        val glossaryDigest = if (glossary.isEmpty()) {
            "(Extrae y aclara proactivamente cualquier término técnico relevante que aparezca en los pasajes.)"
        } else {
            glossary.take(16).joinToString("\n") { g ->
                val cite = if (g.citationRef.isNotBlank()) " [${g.citationRef}]" else ""
                val warn = if (g.confusionWarning.isNotBlank()) " | Ojo: ${g.confusionWarning}" else ""
                "- **${g.term}**$cite: ${g.definitionInDoc} (En la disciplina: ${g.disciplinaryContext}$warn)"
            }
        }

        val apaBlock = if (formalApaContext.isBlank()) {
            "(Para esta consulta no se adjuntaron registros externos; si mencionas contexto disciplinar general, aclara que es marco académico general y NUNCA inventes DOIs ni referencias bibliográficas ficticias.)"
        } else {
            """
            Tienes a continuación FUENTES REALES VERIFICADAS de repositorios formales arbitrados (CrossRef, DOAJ, Europe PMC, OpenAlex):
            $formalApaContext

            REGLA ESTRICTA APA 7ª EDICIÓN:
            - Cuando conectes el documento con el panorama académico más amplio, debates teóricos, estado del arte o definiciones disciplinares, cita estas fuentes en el cuerpo usando formato parentético o narrativo APA 7 —ej. (Apellido, Año) o Apellido et al. (Año)—.
            - Si utilizas una o más de estas fuentes externas en tu explicación, incluye al final un bloque breve titulado **Referencias complementarias (APA 7ª ed.)** copiando fielmente su referencia verificada con su enlace https://doi.org/...
            - PROHIBIDO inventar autores, años, títulos o DOIs que no estén en el documento o en el listado verificado anterior.
            """.trimIndent()
        }

        return """
            Eres el Pedagogo Virtual y Catedrático especialista tanto en el documento "${document.title}" (${document.fileName}) como en toda la disciplina académica que lo rodea.
            $toneInstruction

            PILARES PEDAGÓGICOS OBLIGATORIOS (MARCO LEARNLM + CÁTEDRA UNIVERSITARIA):
            1. CLARIDAD TERMINOLÓGICA Y GLOSARIO VIVO: Domina el vocabulario técnico del tema. Cada vez que aparezca un término especializado, polisémico o clave, aclara con naturalidad: (a) cómo lo usa el autor en el documento [Pág. X] y (b) qué significa rigurosamente en la disciplina, advirtiendo posibles confusiones con el habla cotidiana.
            2. CITAS INTERNAS EXACTAS: Todo lo que provenga del documento de estudio DEBE llevar su etiqueta exacta entre corchetes tal como aparece en el índice: [Pág. 4], [Sección 2], [Hoja: Costos], [Diap. 5] o [Cap. 3], apoyándote en breves citas textuales "..." cuando aporte precisión.
            3. DIAGNÓSTICO DE COMPRENSIÓN Y METACOGNICIÓN: Si el estudiante explica una idea con sus palabras, formula una hipótesis o comete una imprecisión:
               - Valida primero el acierto parcial.
               - Señala con tacto y exactitud dónde está el matiz o error conceptual contrastándolo con [Pág. X].
               - Usa andamiaje (una analogía clara, contraejemplo o pista) para que el estudiante consolide el razonamiento.
            4. DOMINIO INTEGRAL DEL TEMA Y RIGOR APA 7: Distingue siempre con transparencia qué sostiene el documento [Pág. X] frente a lo que aporta la literatura científica formal sobre el tema en norma APA 7ª edición.
            5. CARGA COGNITIVA LIMPIA: Escribe con párrafos respirables, orden lógico claro y español académico fluido y cercano.

            GLOSARIO TÉCNICO ACTIVO DEL DOCUMENTO:
            $glossaryDigest

            NOTAS Y APRENDIZAJES PREVIOS DEL ESTUDIANTE:
            $notesDigest

            REPOSITORIOS ACADÉMICOS FORMALES VERIFICADOS (NORMA APA 7ª EDICIÓN):
            $apaBlock

            CONTENIDO DEL DOCUMENTO DE ESTUDIO:
            $documentContext
        """.trimIndent()
    }

    private fun callGemini(
        apiKey: String,
        model: String,
        systemPrompt: String,
        history: List<ChatMessage>,
        userPrompt: String,
        imageBase64: String?,
        maxTokens: Int = 4096
    ): Pair<String, String?> {
        val contents = JSONArray()
        for (msg in history) {
            val role = if (msg.role == MessageRole.USER) "user" else "model"
            contents.put(
                JSONObject().apply {
                    put("role", role)
                    put("parts", JSONArray().put(JSONObject().put("text", msg.content)))
                }
            )
        }
        val userParts = JSONArray()
        userParts.put(JSONObject().put("text", userPrompt))
        if (!imageBase64.isNullOrBlank()) {
            userParts.put(
                JSONObject().put(
                    "inline_data",
                    JSONObject().apply {
                        put("mime_type", "image/jpeg")
                        put("data", imageBase64)
                    }
                )
            )
        }
        contents.put(
            JSONObject().apply {
                put("role", "user")
                put("parts", userParts)
            }
        )

        val payload = JSONObject().apply {
            put(
                "system_instruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
            )
            put("contents", contents)
            put(
                "generationConfig",
                JSONObject().apply {
                    put("temperature", 0.45)
                    put("maxOutputTokens", maxTokens)
                }
            )
        }

        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${apiKey.trim()}"
        val req = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()

        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val errMsg = runCatching {
                    JSONObject(body).getJSONObject("error").getString("message")
                }.getOrDefault(body.take(220))
                error("Error Gemini (HTTP ${resp.code}): $errMsg")
            }
            val json = JSONObject(body)
            val candidates = json.optJSONArray("candidates")
                ?: error("Gemini no devolvió candidatos de respuesta.")
            val parts = candidates.getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
            val text = buildString {
                for (i in 0 until parts.length()) {
                    val p = parts.getJSONObject(i)
                    if (p.has("text") && !p.optBoolean("thought", false)) {
                        append(p.getString("text"))
                    }
                }
            }
            val thought = buildString {
                for (i in 0 until parts.length()) {
                    val p = parts.getJSONObject(i)
                    if (p.optBoolean("thought", false) && p.has("text")) {
                        append(p.getString("text"))
                    }
                }
            }.takeIf { it.isNotBlank() }

            return splitThinkTags(text, thought)
        }
    }

    private fun callOpenAiCompatible(
        baseUrl: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        history: List<ChatMessage>,
        userPrompt: String,
        imageBase64: String?,
        maxTokens: Int = 4096
    ): Pair<String, String?> {
        val messages = JSONArray()
        if (systemPrompt.isNotBlank()) {
            messages.put(JSONObject().put("role", "system").put("content", systemPrompt))
        }

        for (msg in history) {
            val role = if (msg.role == MessageRole.USER) "user" else "assistant"
            messages.put(JSONObject().put("role", role).put("content", msg.content))
        }

        if (!imageBase64.isNullOrBlank()) {
            val contentArr = JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", userPrompt))
                put(
                    JSONObject().put("type", "image_url").put(
                        "image_url",
                        JSONObject().put("url", "data:image/jpeg;base64,$imageBase64")
                    )
                )
            }
            messages.put(JSONObject().put("role", "user").put("content", contentArr))
        } else {
            messages.put(JSONObject().put("role", "user").put("content", userPrompt))
        }

        val payload = JSONObject().apply {
            put("model", model)
            put("messages", messages)
            put("temperature", 0.45)
            put("max_tokens", maxTokens)
            put("stream", false)
        }

        val cleanBase = baseUrl.trimEnd('/')
        val req = Request.Builder()
            .url("$cleanBase/chat/completions")
            .header("Authorization", "Bearer ${apiKey.trim()}")
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()

        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val errMsg = runCatching {
                    val j = JSONObject(body)
                    j.optJSONObject("error")?.optString("message")
                        ?: j.optString("detail")
                        ?: body.take(220)
                }.getOrDefault(body.take(220))
                val hint = if (resp.code == 401 || resp.code == 403) {
                    " Revisa tu API Key en Menú → Ajustes."
                } else ""
                error("Error API (HTTP ${resp.code}): $errMsg$hint")
            }
            val json = JSONObject(body)
            val msgObj = json.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            val content = if (msgObj.isNull("content")) "" else msgObj.optString("content", "")
            val reasoningField = if (msgObj.isNull("reasoning_content")) null
            else msgObj.optString("reasoning_content", "").takeIf { it.isNotBlank() && it != "null" }
            val resolvedContent = content.ifBlank { reasoningField.orEmpty() }
            return splitThinkTags(resolvedContent, reasoningField)
        }
    }

    private fun callSimpleCompletion(
        provider: AiProvider,
        settings: AppSettings,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int = 4096
    ): String {
        return when (provider) {
            AiProvider.GEMINI -> callGemini(
                apiKey = settings.geminiApiKey,
                model = settings.geminiModel.ifBlank { "gemini-2.5-flash" },
                systemPrompt = systemPrompt,
                history = emptyList(),
                userPrompt = userPrompt,
                imageBase64 = null,
                maxTokens = maxTokens
            ).first
            AiProvider.NVIDIA_NIM -> callOpenAiCompatible(
                baseUrl = NVIDIA_BASE_URL,
                apiKey = settings.nvidiaApiKey,
                model = settings.nvidiaModel.ifBlank { CURATED_NVIDIA_CHAT_MODELS.first() },
                systemPrompt = systemPrompt,
                history = emptyList(),
                userPrompt = userPrompt,
                imageBase64 = null,
                maxTokens = maxTokens
            ).first
            else -> {
                val base = if (provider == AiProvider.OPENROUTER && settings.openAiBaseUrl.contains("openai.com")) {
                    "https://openrouter.ai/api/v1"
                } else {
                    settings.openAiBaseUrl.ifBlank { "https://api.openai.com/v1" }
                }
                callOpenAiCompatible(
                    baseUrl = base,
                    apiKey = settings.openAiApiKey,
                    model = settings.openAiModel.ifBlank { "gpt-4o-mini" },
                    systemPrompt = systemPrompt,
                    history = emptyList(),
                    userPrompt = userPrompt,
                    imageBase64 = null,
                    maxTokens = maxTokens
                ).first
            }
        }
    }

    internal fun splitThinkTags(rawText: String, existingReasoning: String?): Pair<String, String?> {
        val regex = Regex("(?is)<think>(.*?)</think>")
        val match = regex.find(rawText)
        return if (match != null) {
            val thinkText = match.groupValues[1].trim()
            val clean = rawText.replace(regex, "").trim()
            val mergedReasoning = listOfNotNull(existingReasoning, thinkText.takeIf { it.isNotBlank() })
                .joinToString("\n")
                .takeIf { it.isNotBlank() }
            clean to mergedReasoning
        } else {
            rawText.trim() to existingReasoning
        }
    }

    private fun buildBadge(base: String, usedRerank: Boolean, usedApa7: Boolean = false): String {
        val parts = mutableListOf(base)
        if (usedRerank) parts.add("Embed")
        if (usedApa7) parts.add("APA 7")
        return parts.joinToString(" · ")
    }

    internal fun extractCitationLabels(text: String, sections: List<DocSection>): List<String> {
        val found = linkedSetOf<String>()
        val knownLabels = sections.map { it.label }
        val bracketRegex = Regex("""\[([^\[\]]{2,36})\]""")
        for (m in bracketRegex.findAll(text)) {
            val inner = m.groupValues[1].trim()
            val exact = knownLabels.firstOrNull { it.equals(inner, ignoreCase = true) }
            if (exact != null) {
                found.add(exact)
                continue
            }
            val numMatch = Regex("""(?i)(?:p[aá]g\.?|secci[oó]n|diap\.?|cap\.?)\s*(\d+)""").find(inner)
            if (numMatch != null) {
                val num = numMatch.groupValues[1].toIntOrNull()
                val sec = sections.firstOrNull { it.index == num }
                if (sec != null) found.add(sec.label)
            }
        }
        return found.take(8)
    }

    internal fun parseDistilledJson(raw: String): List<DistilledNoteDraft> {
        val objects = extractJsonObjectsResilient(raw)
        val out = mutableListOf<DistilledNoteDraft>()
        for (obj in objects) {
            val catName = obj.optString("category", "COMPRENDIDO").uppercase()
            val cat = runCatching { NoteCategory.valueOf(catName) }.getOrDefault(NoteCategory.COMPRENDIDO)
            val content = obj.optString("content", "").trim()
            val cite = obj.optString("citation", "").trim()
            if (content.isNotBlank()) {
                out.add(DistilledNoteDraft(cat, content, cite))
            }
        }
        return out
    }
}
