package jp.masaomaker.core

import kotlinx.serialization.json.*

data class RuntimeImportPreview(val project: MasaoProject, val detection: RuntimeDetection)
object RuntimeImports {
    fun inspect(text: String, title: String): RuntimeImportPreview {
        val project = MasaoAdapter.import(text, title)
        val html = text.trimStart().takeIf { it.startsWith("<") }.orEmpty()
        val root = if (html.isNotEmpty()) MasaoHtmlExtractor.importSingle(html) else ImportJson.objectValue(text)
        val detection = RuntimeDetector.inspect(root, html)
        return RuntimeImportPreview(project, detection)
    }
    fun accept(preview: RuntimeImportPreview, family: RuntimeFamily? = preview.detection.family): MasaoProject {
        requireNotNull(family) { "Runtime Familyを選択してください" }
        return preview.project.copy(runtimeFamily = family)
    }
}
