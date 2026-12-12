// build.gradle.kts — raiz do projeto Android
plugins {
    id("com.android.application") version "8.7.3" apply false
    // Kotlin 2.4.0 para ser compatível com o AAR do libmpv (compilado com 2.4.0)
    id("org.jetbrains.kotlin.android") version "2.4.0" apply false
}
