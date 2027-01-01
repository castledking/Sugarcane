// Compile the pinned SugarCarpet sources against this server. Keep plugin classes
// off the server class path so an administrator's standalone jar can take priority.
val sugarSources = rootProject.layout.projectDirectory.dir("sugarcarpet")
val javaSets = extensions.getByType<SourceSetContainer>()
val mainClasses = tasks.named<JavaCompile>("compileJava")
val sugarCarpet = javaSets.create("sugarCarpet") {
    java.setSrcDirs(listOf(sugarSources.dir("java")))
    resources.setSrcDirs(listOf(sugarSources.dir("resources")))
    compileClasspath = javaSets.getByName("main").compileClasspath + files(mainClasses.flatMap { it.destinationDirectory })
}
val sugarVersion = providers.fileContents(sugarSources.file("version.txt")).asText.get().trim()
tasks.named<ProcessResources>(sugarCarpet.processResourcesTaskName) {
    val pluginVersion = sugarVersion
    inputs.property("version", sugarVersion)
    filesMatching("plugin.yml") { expand("version" to pluginVersion) }
}
val bundledCarpet = tasks.register<Jar>("bundleSugarCarpet") {
    from(sugarCarpet.output)
    archiveFileName.set("SugarCarpet.jar")
    destinationDirectory.set(layout.buildDirectory.dir("embedded"))
}
tasks.named<Jar>("jar") {
    from(bundledCarpet) { into("META-INF/sugarcane") }
}
