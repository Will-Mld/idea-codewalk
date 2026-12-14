// Builds the Codewalk plugin ZIP: build/distributions/codewalk-<version>.zip
//   gradlew buildPlugin        compile, prepare the engine + starter kit, run the core checks, package
//   gradlew coreChecks         only the IDE-free checks (they also validate the sample walk the kit ships)
//   gradlew runIde             a sandbox IDEA with the plugin installed
// build.sh is the quick local route without Gradle; both package the same layout:
//   codewalk/lib/*.jar, codewalk/engine/ (the repository's engine, trimmed by tools/patch_engine.py, with prompts/ and
//   examples/), codewalk/starter/codewalk-starter/ (tools/assemble_starter.py), codewalk/plantuml/ (PlantUML's release
//   jar, unchanged, with its notices: third-party/plantuml/), LICENSE.md, PRIVACY.md, THIRD-PARTY-NOTICES.md
import java.security.MessageDigest

plugins {
    java
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "dev.arahet"
version = providers.gradleProperty("pluginVersion").get()

// Codewalk itself (github.com/Will-Mld/arahet): the engine, prompts, sample walk and starter docs the plugin ships.
// Found in this order: -PcodewalkRepo=<folder>; the git submodule codewalk/ (git clone --recursive); the folder one up
// (this repository checked out as the idea-plugin/ folder of an arahet checkout).
val repoRoot: File = providers.gradleProperty("codewalkRepo").map { file(it) }.orNull
    ?: listOf(layout.projectDirectory.dir("codewalk").asFile, layout.projectDirectory.asFile.parentFile)
        .firstOrNull { File(it, "codewalk.py").isFile }
    ?: throw GradleException("Codewalk's source is missing: git submodule update --init (or -PcodewalkRepo=<arahet folder>)")
val windows = System.getProperty("os.name").startsWith("Windows")
val python: String = providers.gradleProperty("python").getOrElse(if (windows) "python" else "python3")

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}

dependencies {
    intellijPlatform {
        val localIde = providers.gradleProperty("localIde").orNull
        if (!localIde.isNullOrBlank()) local(localIde) else intellijIdea(providers.gradleProperty("platformVersion"))
        bundledPlugin("com.intellij.modules.jcef")   // the diagram window
        bundledPlugin("com.intellij.mcpServer")      // optional at run time (codewalk-mcp.xml)
    }
}

intellijPlatform {
    buildSearchableOptions = false
    instrumentCode = false
    pluginConfiguration {
        version = project.version.toString()
        ideaVersion {
            sinceBuild = "262"
            untilBuild = provider { null }
        }
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 21
    options.encoding = "UTF-8"
    options.compilerArgs.add("-Xlint:deprecation,removal")
}

// The engine the plugin ships: the repository's own, trimmed for the plugin.
val engineBase = layout.buildDirectory.dir("engine")
val prepareEngine = tasks.register<Exec>("prepareEngine") {
    description = "Copies the repository's engine for the plugin (tools/patch_engine.py)"
    inputs.files(listOf("codewalk.py", "walk_schema.py", "walk_generator.py", "walk_share.py", "bundles.py", "consent.py", "page.html", "LICENSE", "ADDITIONAL-PERMISSION.md").map { File(repoRoot, it) })
    inputs.file("tools/patch_engine.py")
    outputs.dir(engineBase)
    doFirst { engineBase.get().asFile.deleteRecursively() }
    commandLine(python, "-I", "tools/patch_engine.py", repoRoot.path, engineBase.get().asFile.path)
}

// The starter kit: docs + the sample walk of codewalk's own code; fails if the walk does not validate.
val starterOut = layout.buildDirectory.dir("starter")
val assembleStarter = tasks.register<Exec>("assembleStarter") {
    description = "Assembles the starter kit (tools/assemble_starter.py) and validates its sample walk"
    inputs.dir(File(repoRoot, "starter")).optional()
    inputs.dir(File(repoRoot, "walks/codewalk-design"))
    inputs.files(listOf("codewalk.py", "walk_schema.py", "bootstrap.py", "mcp_server.py", "page.html", "README.md", "LICENSE", "ADDITIONAL-PERMISSION.md").map { File(repoRoot, it) })
    inputs.file("tools/assemble_starter.py")
    outputs.dir(starterOut)
    // The code files come from the walk's own pointers, which Gradle cannot see: assemble every time (a few seconds)
    // rather than ship a stale sample.
    outputs.upToDateWhen { false }
    commandLine(python, "-I", "tools/assemble_starter.py", "--repo", repoRoot.path, "--out", starterOut.get().asFile.path, "--force", "--writable")
}

// PlantUML for ＋ New walk: the PlantUML project's release file, shipped
// unchanged in codewalk/plantuml/ with NOTICE.txt and the license texts. The jar (17.9 MB) is not in git: put it in
// third-party/plantuml/; the build stops unless its SHA-256 is the one pinned in plantuml.sha256.
val plantumlDir = layout.projectDirectory.dir("third-party/plantuml")
val checkPlantUml = tasks.register("checkPlantUml") {
    description = "Checks that third-party/plantuml holds PlantUML's release jar (SHA-256 in plantuml.sha256)"
    val dir = plantumlDir.asFile
    inputs.dir(dir)
    doLast {
        val (want, name) = File(dir, "plantuml.sha256").readText().trim().split(Regex("\\s+"), limit = 2)
        val jar = File(dir, name.removePrefix("*"))
        if (!jar.isFile) throw GradleException("PlantUML jar missing: $jar\nGet https://github.com/plantuml/plantuml/releases/download/v1.2026.9/$name")
        val got = MessageDigest.getInstance("SHA-256").digest(jar.readBytes()).joinToString("") { "%02x".format(it) }
        if (got != want) throw GradleException("$jar is not PlantUML's release file: SHA-256 $got, expected $want")
    }
}

tasks.prepareSandbox {
    dependsOn(prepareEngine, assembleStarter, checkPlantUml)
    from(engineBase) { into(pluginName.map { "$it/engine" }) }
    from(File(repoRoot, "prompts")) { include("*.md"); into(pluginName.map { "$it/engine/prompts" }) }
    from(File(repoRoot, "walks/codewalk-design/codewalk-design.walk.json")) { into(pluginName.map { "$it/engine/examples" }) }
    from(starterOut) { into(pluginName.map { "$it/starter" }) }
    from(plantumlDir) { include("plantuml-mit-*.jar", "NOTICE.txt", "*-*.txt"); into(pluginName.map { "$it/plantuml" }) }
    from(files("LICENSE.md", "PRIVACY.md", "THIRD-PARTY-NOTICES.md")) { into(pluginName) }
}

// IDE-free checks (CoreChecks): run against the engine and starter kit exactly as the plugin ships them.
val coreChecks = tasks.register<JavaExec>("coreChecks") {
    group = "verification"
    description = "IDE-free checks against the shipped engine, the sample walk and the starter kit"
    dependsOn(tasks.prepareSandbox, tasks.testClasses)
    mainClass = "dev.arahet.idea.core.CoreChecks"
    classpath = sourceSets.test.get().output + sourceSets.main.get().output + configurations.compileClasspath.get()
    maxHeapSize = "256m"
    val plugin = tasks.prepareSandbox.flatMap { it.pluginDirectory }
    val setupDir = layout.projectDirectory.dir("src/main/resources/setup").asFile
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        val dir = plugin.get().asFile
        listOf("-Dcodewalk.engine=${File(dir, "engine")}", "-Dcodewalk.fixture=$repoRoot",
               "-Dcodewalk.starter=${File(dir, "starter/codewalk-starter")}", "-Dcodewalk.python=$python",
               "-Dcodewalk.setup=$setupDir", "-Dcodewalk.plantuml=${File(dir, "plantuml")}",
               "-Dcodewalk.strict=true")
    })
}
tasks.check { dependsOn(coreChecks) }
// The checks are coreChecks above (a plain Java program); src/test holds no JUnit tests, so Gradle's own test task is
// off: Gradle 9 fails a test task that finds no tests, which would break `gradlew build` and `gradlew check`.
tasks.test { enabled = false }
tasks.buildPlugin { dependsOn(coreChecks) }
tasks.composedJar { archiveFileName = "codewalk.jar" }     // the same layout as build.sh: codewalk/lib/codewalk.jar
