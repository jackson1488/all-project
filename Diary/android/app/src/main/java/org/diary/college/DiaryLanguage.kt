package org.diary.college

import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.LocaleList
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

internal val diaryLanguages = listOf("ky" to "Кыргызча", "ru" to "Русский", "en" to "English")

@Composable
internal fun DiaryLanguage(model: DiaryModel, content: @Composable () -> Unit) {
    val selected by model.language.collectAsState()
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val locale = (selected ?: configuration.locales[0]?.language)
        ?.takeIf { code -> diaryLanguages.any { it.first == code } } ?: "en"
    val localizedConfiguration = remember(configuration, locale) {
        Configuration(configuration).apply { setLocales(LocaleList(Locale.forLanguageTag(locale))) }
    }
    val localizedContext = remember(context, localizedConfiguration) {
        val translatedResources = context.createConfigurationContext(localizedConfiguration).resources
        object : ContextWrapper(context) {
            override fun getResources() = translatedResources
            override fun getAssets() = translatedResources.assets
        }
    }
    CompositionLocalProvider(
        LocalConfiguration provides localizedConfiguration,
        LocalContext provides localizedContext,
        content = content
    )
}
