package eu.kanade.tachiyomi.ui.reader

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class OcrSourceLang(
    val code: String,
    val label: String,
    val translateCode: String,
) {
    EN("en", "EN", "en"),
    KR("kr", "KR", "ko"),
    JP("jp", "JP", "ja"),
}

data class OcrTranslationResult(
    val originalText: String,
    val translatedText: String,
    val lang: OcrSourceLang,
)

object TakimiOcrEngine {
    const val OCR_LANG_PREF_KEY = "takimisu_ocr_source_lang_v1"

    private val json = Json { ignoreUnknownKeys = true }
    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    private val latinRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }
    private val japaneseRecognizer by lazy {
        TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    }
    private val koreanRecognizer by lazy {
        TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
    }

    private fun getRecognizer(lang: OcrSourceLang): TextRecognizer = when (lang) {
        OcrSourceLang.EN -> latinRecognizer
        OcrSourceLang.JP -> japaneseRecognizer
        OcrSourceLang.KR -> koreanRecognizer
    }

    suspend fun recognizeAndTranslate(
        rawBitmap: Bitmap,
        lang: OcrSourceLang,
    ): OcrTranslationResult = withContext(Dispatchers.IO) {
        val prepared = if (rawBitmap.width < 320 || rawBitmap.height < 140) {
            Bitmap.createScaledBitmap(rawBitmap, rawBitmap.width * 2, rawBitmap.height * 2, true)
        } else {
            rawBitmap
        }

        try {
            val image = InputImage.fromBitmap(prepared, 0)
            val visionText = processVisionText(getRecognizer(lang), image)
            val extracted = extractCleanText(visionText, lang)
            if (extracted.isBlank()) {
                throw IllegalStateException("Текст в выделенной области не распознан (${lang.label})")
            }
            val translated = translateToRussian(extracted, lang.translateCode)
            OcrTranslationResult(
                originalText = extracted,
                translatedText = translated,
                lang = lang,
            )
        } finally {
            if (prepared !== rawBitmap) {
                prepared.recycle()
            }
        }
    }

    private suspend fun processVisionText(
        recognizer: TextRecognizer,
        image: InputImage,
    ): Text = suspendCancellableCoroutine { cont ->
        recognizer.process(image)
            .addOnSuccessListener { result ->
                if (cont.isActive) cont.resume(result)
            }
            .addOnFailureListener { err ->
                if (cont.isActive) cont.resumeWithException(err)
            }
    }

    private fun extractCleanText(visionText: Text, lang: OcrSourceLang): String {
        val blocks = visionText.textBlocks
        if (blocks.isEmpty()) return visionText.text.trim()

        val sortedBlocks = if (lang == OcrSourceLang.JP) {
            val verticalCount = blocks.count { b ->
                val box = b.boundingBox ?: return@count false
                box.height() > box.width() * 1.35
            }
            if (verticalCount >= (blocks.size + 1) / 2) {
                blocks.sortedWith(
                    compareByDescending<Text.TextBlock> { it.boundingBox?.right ?: 0 }
                        .thenBy { it.boundingBox?.top ?: 0 },
                )
            } else {
                blocks.sortedWith(
                    compareBy<Text.TextBlock> { it.boundingBox?.top ?: 0 }
                        .thenBy { it.boundingBox?.left ?: 0 },
                )
            }
        } else {
            blocks.sortedWith(
                compareBy<Text.TextBlock> { it.boundingBox?.top ?: 0 }
                    .thenBy { it.boundingBox?.left ?: 0 },
            )
        }

        return when (lang) {
            OcrSourceLang.EN -> sortedBlocks.joinToString("\n") { block ->
                block.text
                    .replace("-\n", "")
                    .replace("\n", " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
            }.trim()

            OcrSourceLang.JP -> sortedBlocks.joinToString("") { block ->
                block.text.replace("\n", "").replace(" ", "").trim()
            }.trim()

            OcrSourceLang.KR -> sortedBlocks.joinToString(" ") { block ->
                block.text
                    .replace("\n", " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
            }.trim()
        }
    }

    private fun translateToRussian(text: String, sourceLang: String): String {
        val encoded = URLEncoder.encode(text, "UTF-8")

        val gtxUrl = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=$sourceLang&tl=ru&dt=t&q=$encoded"
        val gtxResult = runCatching {
            val req = Request.Builder()
                .url(gtxUrl)
                .header("User-Agent", "Mozilla/5.0 (Android 14; Mobile)")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val body = resp.body?.string().orEmpty()
                val root = json.parseToJsonElement(body).jsonArray
                val sentences = root[0].jsonArray
                val sb = StringBuilder()
                for (el in sentences) {
                    val piece = el.jsonArray.firstOrNull()?.jsonPrimitive?.contentOrNull
                    if (!piece.isNullOrEmpty()) sb.append(piece)
                }
                sb.toString().trim()
            }
        }.getOrNull()

        if (!gtxResult.isNullOrBlank()) {
            return gtxResult
        }

        val mmUrl = "https://api.mymemory.translated.net/get?q=$encoded&langpair=$sourceLang|ru"
        val mmResult = runCatching {
            val req = Request.Builder()
                .url(mmUrl)
                .header("User-Agent", "TakimiSU/1.8")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val body = resp.body?.string().orEmpty()
                val root = json.parseToJsonElement(body).jsonObject
                root["responseData"]?.jsonObject?.get("translatedText")?.jsonPrimitive?.contentOrNull?.trim()
            }
        }.getOrNull()

        if (!mmResult.isNullOrBlank()) {
            return mmResult
        }

        throw IllegalStateException("Нет связи с сервисом перевода")
    }
}
