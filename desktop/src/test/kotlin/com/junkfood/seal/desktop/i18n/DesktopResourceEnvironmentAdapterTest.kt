package com.junkfood.seal.desktop.i18n

import androidx.compose.runtime.ProvidableCompositionLocal
import kotlin.reflect.KFunction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DesktopResourceEnvironmentAdapterTest {
    @Test
    fun `Compose resources reflection API surface remains available`() {
        val resourceEnvironmentKt =
            Class.forName("org.jetbrains.compose.resources.ResourceEnvironmentKt")
        val resourceEnvironment =
            Class.forName("org.jetbrains.compose.resources.ResourceEnvironment")
        val languageQualifier =
            Class.forName("org.jetbrains.compose.resources.LanguageQualifier")
        val regionQualifier =
            Class.forName("org.jetbrains.compose.resources.RegionQualifier")
        val themeQualifier =
            Class.forName("org.jetbrains.compose.resources.ThemeQualifier")
        val densityQualifier =
            Class.forName("org.jetbrains.compose.resources.DensityQualifier")

        resourceEnvironmentKt.getMethod("getSystemResourceEnvironment")
        resourceEnvironmentKt.getMethod("setGetResourceEnvironment", KFunction::class.java)
        resourceEnvironmentKt.getMethod("getLocalComposeEnvironment")
        Class.forName("org.jetbrains.compose.resources.ComposeEnvironment")

        languageQualifier.getConstructor(String::class.java)
        regionQualifier.getConstructor(String::class.java)
        resourceEnvironment.getConstructor(
            languageQualifier,
            regionQualifier,
            themeQualifier,
            densityQualifier,
        )
        resourceEnvironment.getMethod("getLanguage\$library")
        resourceEnvironment.getMethod("getRegion\$library")
        resourceEnvironment.getMethod("getTheme\$library")
        resourceEnvironment.getMethod("getDensity\$library")
    }

    @Test
    fun `system environment is captured before provider installation`() {
        val base = Any()
        val override = Any()
        val bridge = FakeResourceEnvironmentBridge(base, override)
        val controller = DesktopResourceEnvironmentController(bridge)

        controller.setLanguageOverride("zh-Hans")

        assertTrue(controller.installProvider())
        assertEquals(listOf("system", "install"), bridge.events)
        assertTrue(bridge.installedProvider != null)
        assertSame(override, controller.currentEnvironmentOrNull())
    }

    @Test
    fun `locale reflection failure falls back to captured system environment`() {
        val base = Any()
        val bridge = FakeResourceEnvironmentBridge(base, Any(), failOverride = true)
        val controller = DesktopResourceEnvironmentController(bridge)

        controller.setLanguageOverride("zh-Hans")

        assertSame(base, controller.currentEnvironmentOrNull())
    }

    @Test
    fun `missing reflection leaves the default Compose provider untouched`() {
        val bridge = FakeResourceEnvironmentBridge(systemEnvironment = null, overrideEnvironment = Any())
        val controller = DesktopResourceEnvironmentController(bridge)

        assertFalse(controller.installProvider())
        assertNull(controller.currentEnvironmentOrNull())
        assertEquals(listOf("system"), bridge.events)
    }

    @Test
    fun `provider installation failure does not discard the system environment`() {
        val base = Any()
        val bridge = FakeResourceEnvironmentBridge(base, Any(), failInstall = true)
        val controller = DesktopResourceEnvironmentController(bridge)

        assertFalse(controller.installProvider())
        assertSame(base, controller.currentEnvironmentOrNull())
    }

    @Test
    fun `clearing the override restores the captured system environment`() {
        val base = Any()
        val override = Any()
        val controller = DesktopResourceEnvironmentController(FakeResourceEnvironmentBridge(base, override))

        controller.setLanguageOverride("zh-Hans")
        assertSame(override, controller.currentEnvironmentOrNull())

        controller.setLanguageOverride(null)
        assertSame(base, controller.currentEnvironmentOrNull())
    }
}

private class FakeResourceEnvironmentBridge(
    private val systemEnvironment: Any?,
    private val overrideEnvironment: Any,
    private val failOverride: Boolean = false,
    private val failInstall: Boolean = false,
) : DesktopResourceEnvironmentBridge {
    val events = mutableListOf<String>()
    var installedProvider: KFunction<Any>? = null

    override fun systemEnvironment(): Any {
        events += "system"
        return systemEnvironment ?: error("reflection unavailable")
    }

    override fun environmentWithLocale(base: Any, locale: DesktopResourceLocale): Any {
        if (failOverride) error("qualifier API changed")
        return overrideEnvironment
    }

    override fun installProvider(provider: KFunction<Any>) {
        events += "install"
        if (failInstall) error("provider API changed")
        installedProvider = provider
    }

    override fun localComposeEnvironment(): ProvidableCompositionLocal<Any> =
        error("not needed by this test")

    override fun composeEnvironment(environment: Any): Any =
        error("not needed by this test")
}
