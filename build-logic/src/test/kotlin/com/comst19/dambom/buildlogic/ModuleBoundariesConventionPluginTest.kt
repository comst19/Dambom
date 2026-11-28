package com.comst19.dambom.buildlogic

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ModuleBoundariesConventionPluginTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `test-only okhttp declarations and transitive project dependencies pass checkModuleBoundaries`() {
        val root =
            createProject(
                featureImplDeps =
                    """
                    implementation(project(":core:common-ui"))
                    implementation("androidx.media3:media3-datasource:1.0.0")
                    testImplementation(libs.okhttp.mockwebserver)
                    testImplementation("com.squareup.okhttp3:okhttp:4.12.0")
                    androidTestImplementation(libs.media3.datasource.okhttp)
                    """.trimIndent(),
                coreCommonUiDeps =
                    """
                    implementation("com.squareup.okhttp3:okhttp:4.12.0")
                    """.trimIndent(),
                coreDomainDeps =
                    """
                    implementation("javax.inject:javax.inject:1")
                    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
                    """.trimIndent(),
            )

        val result =
            GradleRunner
                .create()
                .withProjectDir(root)
                .withPluginClasspath()
                .withArguments("checkModuleBoundaries")
                .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":checkModuleBoundaries")?.outcome)
    }

    @Test
    fun `direct string and version catalog okhttp declarations fail checkModuleBoundaries`() {
        val root =
            createProject(
                featureImplDeps =
                    """
                    implementation("com.squareup.okhttp3:okhttp:4.12.0")
                    googlePlayDebugImplementation(libs.media3.datasource.okhttp)
                    """.trimIndent(),
                featureApiDeps =
                    """
                    api(libs.okhttp.core)
                    """.trimIndent(),
                presentationDeps =
                    """
                    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")
                    """.trimIndent(),
                coreDomainDeps =
                    """
                    implementation("androidx.media3:media3-datasource-okhttp:1.0.0")
                    """.trimIndent(),
            )

        val result =
            GradleRunner
                .create()
                .withProjectDir(root)
                .withPluginClasspath()
                .withArguments("checkModuleBoundaries")
                .buildAndFail()

        assertEquals(TaskOutcome.FAILED, result.task(":checkModuleBoundaries")?.outcome)
        assertTrue(result.output.contains(":feature:sample:impl (implementation) -> com.squareup.okhttp3:okhttp"))
        assertTrue(
            result.output.contains(
                ":feature:sample:impl (googlePlayDebugImplementation) -> androidx.media3:media3-datasource-okhttp",
            ),
        )
        assertTrue(result.output.contains(":feature:sample:api (api) -> com.squareup.okhttp3:okhttp"))
        assertTrue(result.output.contains(":presentation (implementation) -> com.squareup.okhttp3:logging-interceptor"))
        assertTrue(result.output.contains(":core:domain (implementation) -> androidx.media3:media3-datasource-okhttp"))
    }

    private fun createProject(
        coreCommonUiDeps: String = "",
        coreDomainDeps: String = "",
        featureApiDeps: String = "",
        featureImplDeps: String = "",
        presentationDeps: String = "",
    ): File {
        val root = tempFolder.newFolder("boundary-project")
        File(root, "settings.gradle.kts").writeText(
            """
            rootProject.name = "boundary-test"
            dependencyResolutionManagement {
                versionCatalogs {
                    create("libs") {
                        library("okhttp-core", "com.squareup.okhttp3", "okhttp").version("4.12.0")
                        library("okhttp-mockwebserver", "com.squareup.okhttp3", "mockwebserver").version("4.12.0")
                        library("media3-datasource-okhttp", "androidx.media3", "media3-datasource-okhttp").version("1.0.0")
                    }
                }
            }
            include(":core:common-ui")
            include(":core:domain")
            include(":feature:sample:api")
            include(":feature:sample:impl")
            include(":presentation")
            """.trimIndent(),
        )
        File(root, "build.gradle.kts").writeText(
            """
            plugins {
                id("dambom.module.boundaries")
            }
            """.trimIndent(),
        )
        writeSubproject(root, "core/common-ui", coreCommonUiDeps)
        writeSubproject(root, "core/domain", coreDomainDeps)
        writeSubproject(root, "feature/sample/api", featureApiDeps)
        writeSubproject(root, "feature/sample/impl", featureImplDeps)
        writeSubproject(root, "presentation", presentationDeps)
        return root
    }

    private fun writeSubproject(
        root: File,
        relativePath: String,
        dependenciesBlock: String,
    ) {
        val dir = File(root, relativePath).apply { mkdirs() }
        File(dir, "build.gradle.kts").writeText(
            """
            val api by configurations.creating
            val implementation by configurations.creating
            val googlePlayDebugImplementation by configurations.creating
            val testImplementation by configurations.creating
            val androidTestImplementation by configurations.creating

            dependencies {
                $dependenciesBlock
            }
            """.trimIndent(),
        )
    }
}
