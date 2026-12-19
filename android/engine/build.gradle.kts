plugins {
    kotlin("jvm")
}

kotlin {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    testImplementation(kotlin("test-junit5"))
    implementation("com.google.code.gson:gson:2.13.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    for (name in listOf("PORTES_EXCHANGE_DIR", "PORTES_EXCHANGE_STAGE")) {
        inputs.property(name, providers.environmentVariable(name).orElse(""))
    }
}

val repository = rootDir.parentFile
val portesWeights = repository.resolve(
    "ios/TavliEngine/Sources/TavliEngine/ExplainResources/ExplainerNet_portes.bin"
)

// Package the shared float32 export directly. Only the tests require Python.
tasks.processResources { from(portesWeights) }

val python = providers.environmentVariable("PYTHON").orElse(repository.resolve(".venv/bin/python").path)
val modelCases = tasks.register<Exec>("modelCases") {
    val output = layout.buildDirectory.dir("generated/portesModel")
    val script = rootDir.resolve("tools/portes_model_cases.py")
    workingDir = repository
    commandLine(python.get(), "-B", script, output.get().asFile)
    inputs.files(script, repository.resolve("config/config-portes.yml"), portesWeights)
    inputs.files(fileTree(repository) {
        include("models/portes_gold_*.pth", "ai/**/*.py", "domain/**/*.py", "config/**/*.py")
    })
    outputs.dir(output)
}

tasks.processTestResources { from(modelCases) { include("portes_model_cases.json") } }

val rulesCases = tasks.register<Exec>("rulesCases") {
    val script = repository.resolve("ios/scripts/generate_test_fixtures.py")
    val output = layout.buildDirectory.file("generated/portesRules/portes.json")
    workingDir = repository
    commandLine(python.get(), "-B", script, "--variant", "portes", "--no-model", "--out", output.get().asFile)
    inputs.files(script, repository.resolve("config/config-portes.yml"))
    inputs.files(fileTree(repository) { include("ai/**/*.py", "domain/**/*.py", "config/**/*.py") })
    outputs.file(output)
}

tasks.processTestResources {
    from(rulesCases)
    from(repository.resolve("server/fixtures")) {
        include("match-snapshot*.json")
        into("server")
    }
}
