import com.android.build.api.dsl.ApplicationExtension
plugins {
    id("com.android.application")
    id("build-logic.android.base")
}

extensions.findByType(ApplicationExtension::class)?.run {
    defaultConfig {
        versionCode = Common.getBuildVersionCode(providers.gradleProperty("buildTimestamp").orNull)
        versionName = Common.getBuildVersionName(project)
    }

    androidResources {
        // 与 LanguageManager.Language 保持一致，第三方库只带这些语言
        localeFilters += setOf(
            "en", "zh", "b+zh+Hant", "ja", "ko", "es", "pt", "fr", "de", "it", "ru", "tr", "in", "vi", "th"
        )
    }
}
