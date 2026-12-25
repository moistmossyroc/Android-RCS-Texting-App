package app.rcstext.data

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.MlKit
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.Locale

/** Google's kit has its own start-up taken out in the manifest, because it would slow down every start of the app. */
object MlKitStart {
    private var isDone = false
    @Synchronized fun ensure(context: Context) { if (!isDone) { MlKit.initialize(context.applicationContext); isDone = true } }
}

/**
 * Tells languages apart and translates between them, all on this phone. Only a language itself is downloaded, once.
 * Everything here waits, so none of it belongs on the main thread. Languages are two-letter codes.
 */
class Languages(context: Context) {
    init { MlKitStart.ensure(context) }
    private val models get() = RemoteModelManager.getInstance()

    val all: List<String> get() = TranslateLanguage.getAllLanguages()

    /** Null when it is too short or too mixed to tell. */
    fun languageOf(text: String): String? = LanguageIdentification.getClient().use { Tasks.await(it.identifyLanguage(text)) }.takeIf { it != "und" }?.substringBefore('-')

    /** The one to translate from: what [text] is in, when it can be translated. */
    fun translatable(language: String?): String? = language?.let(TranslateLanguage::fromLanguageTag)

    fun downloaded(): Set<String> = Tasks.await(models.getDownloadedModels(TranslateRemoteModel::class.java)).mapTo(HashSet()) { it.language }
    fun download(language: String) { Tasks.await(models.download(modelOf(language), DownloadConditions.Builder().build())) }
    fun remove(language: String) { Tasks.await(models.deleteDownloadedModel(modelOf(language))) }

    fun translate(text: String, from: String, to: String): String =
        Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(from).setTargetLanguage(to).build()).use { translator ->
            Tasks.await(translator.downloadModelIfNeeded()) // both are here already, this only opens them
            Tasks.await(translator.translate(text))
        }

    private fun modelOf(language: String) = TranslateRemoteModel.Builder(language).build()
}

fun languageName(code: String): String = Locale.forLanguageTag(code).getDisplayLanguage(Locale.US).ifEmpty { code }
