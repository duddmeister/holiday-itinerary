// Lumen's typing simulator: types text on the real key layout with a thumb-noise model,
// through the real InputLogic and SuggestionEngine into a fake editor, and measures what
// comes out. Not part of the app build. See README.md.
plugins {
    kotlin("jvm") version "2.1.0"
    application
}

repositories { mavenCentral() }

kotlin { jvmToolchain(21) }

val app = "../../app/src"

// The handful of Android classes that need a device (a clock, a message loop, ICU), faked.
val stubs: SourceSet by sourceSets.creating { java.srcDir("src/stubs/java") }

sourceSets {
    main {
        kotlin.srcDir("src/main/kotlin")
        kotlin.srcDir("$app/main/java")
        kotlin.include("sim/**")
        kotlin.include("io/github/duddmeister/lumen/engine/**")
        kotlin.include("io/github/duddmeister/lumen/ime/InputLogic.kt")
        kotlin.include("io/github/duddmeister/lumen/ime/EditorContext.kt")
        kotlin.include("io/github/duddmeister/lumen/keyboard/Key.kt")
        kotlin.include("io/github/duddmeister/lumen/keyboard/Layouts.kt")
        // The fakes come first, so they stand in for the framework's own classes.
        compileClasspath = stubs.output + compileClasspath
        runtimeClasspath = stubs.output + runtimeClasspath
    }
    test {
        kotlin.srcDir("$app/test/java")
        kotlin.include("io/github/duddmeister/lumen/engine/**")
        kotlin.include("io/github/duddmeister/lumen/keyboard/**")
        // The simulator's own tests: the keyboard end to end, which needs the fakes.
        kotlin.include("sim/**")
        compileClasspath = stubs.output + compileClasspath
        runtimeClasspath = stubs.output + runtimeClasspath
    }
}

dependencies {
    // The Android framework as plain classes (what Robolectric runs against), for the
    // interfaces and constants InputLogic uses.
    implementation("org.robolectric:android-all:15-robolectric-14663667-2")
    testImplementation("junit:junit:4.13.2")
}

application {
    mainClass.set("sim.MainKt")
    applicationDefaultJvmArgs = listOf("-Xmx6g", "-Dlumen.assets=${rootDir}/../../app/src/main/assets")
}

tasks.named<JavaExec>("run") { workingDir = rootDir }

// The fakes travel in the simulator's own jar, which comes first on the class path.
tasks.jar { from(stubs.output) }

tasks.test {
    systemProperty("lumen.assets", "${rootDir}/../../app/src/main/assets")
    System.getProperty("sim.probe")?.let { systemProperty("sim.probe", it) }
    maxHeapSize = "3g"
    outputs.upToDateWhen { false }
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        // -Dsim.probe="have you_ve_ver.;where r u" prints what the keyboard makes of each (see KeyboardTest).
        showStandardStreams = System.getProperty("sim.probe") != null
    }
}
