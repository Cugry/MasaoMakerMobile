package jp.masaomaker.core

import kotlinx.serialization.json.*

data class DocumentedIntegerRange(val minimum: Int?, val maximum: Int?) {
    fun contains(value: Int) = (minimum == null || value >= minimum) && (maximum == null || value <= maximum)
    val label get() = when {
        minimum == null && maximum == null -> "整数"
        maximum == null -> "$minimum 以上"
        else -> "$minimum〜$maximum"
    }
}

/** Canonical definitions for the standard construction settings. */
data class ConstructionChoice(val value: String, val label: String) {
    val display get() = "$value  $label"
}
data class ConstructionParameter(val category: String, val key: String, val defaultValue: String,
    val documentedType: String, val description: String, val sharedWith: String,
    val choices: List<ConstructionChoice> = emptyList(), val choiceNotes: String = "") {
    fun applicability(family: RuntimeFamily) = RuntimeProfiles.get(family).parameter(key)
    val integer get() = documentedType.substringBefore(' ') == "integer"
    val ranges: List<DocumentedIntegerRange> by lazy {
        if (!integer) emptyList() else {
            val bounds = documentedType.split(' ').drop(1).filter(String::isNotEmpty).map(String::toInt)
            if (bounds.isEmpty()) listOf(DocumentedIntegerRange(null, null))
            else bounds.chunked(2).map { DocumentedIntegerRange(it[0], it.getOrNull(1)) }
        }
    }
    val typeLabel get() = when {
        integer -> "整数 · ${ranges.joinToString(" または ") { it.label }}"
        documentedType == "string" -> "文字列"
        else -> "型・範囲の記載なし"
    }
    val name get() = description.lineSequence().firstOrNull()?.takeIf(String::isNotBlank) ?: key
    fun choice(value: String): ConstructionChoice? = value.toIntOrNull()?.let { number -> choices.firstOrNull { it.value.toInt() == number } }
    fun validationError(value: String, family: RuntimeFamily = RuntimeFamily.FX, manualInput: Boolean = false): String? {
        if (!integer) return null
        val number = value.toIntOrNull() ?: return "整数を入力してください（32bit整数）。"
        if (manualInput && choices.isNotEmpty()) return null
        if (family == RuntimeFamily.V28) {
            // Only use native bounds that were confirmed in the supplied V28 source.
            val native = when (key) {
                "game_speed" -> 1..300 // MasaoConstruction.start
                "stage_max", "stage_kaishi" -> 1..4 // MainProgram.init
                "stage_select" -> 1..2 // MasaoConstruction.init_j / MainProgram.init
                else -> null
            }
            return if (native == null || number in native) null else "Version 2.8の有効範囲：${native.first}〜${native.last}"
        }
        return if (ranges.any { it.contains(number) }) null else "資料の有効範囲：${ranges.joinToString(" または ") { it.label }}"
    }
    fun matches(query: String) = listOf(key, category, description, defaultValue).any { it.contains(query.trim(), ignoreCase = true) }
}

data class ConstructionParameterIssue(val key: String, val message: String)

object ConstructionParameters {
    private val data by lazy {
        val stream = ConstructionParameters::class.java.getResourceAsStream("/masao/construction-parameters.json")
            ?: error("設定項目の参照データがありません")
        stream.bufferedReader(Charsets.UTF_8).use { MasaoAdapter.json.parseToJsonElement(it.readText()).jsonObject }
            .also { require(it.getValue("version").jsonPrimitive.int == 1) }
    }
    val sourceSha256 get() = data.getValue("sourceSha256").jsonPrimitive.content
    val notice get() = data.getValue("notice").jsonPrimitive.content
    val all: List<ConstructionParameter> by lazy {
        data.getValue("entries").jsonArray.map { element ->
            val row = element.jsonObject
            fun text(key: String) = row.getValue(key).jsonPrimitive.content
            val choices = row["choices"]?.jsonArray?.map { choice ->
                val option = choice.jsonObject
                ConstructionChoice(option.getValue("value").jsonPrimitive.content, option.getValue("label").jsonPrimitive.content)
            }.orEmpty()
            ConstructionParameter(text("category"), text("key"), text("defaultValue"), text("type"), text("description"), text("sharedWith"),
                choices, row["choiceNotes"]?.jsonPrimitive?.content.orEmpty())
        }.also { require(it.map { field -> field.key }.distinct().size == it.size) }
    }
    val categories by lazy { all.map { it.category }.distinct() }
    private val byKey by lazy { all.associateBy { it.key } }
    fun find(key: String) = byKey[key]
    fun issues(project: MasaoProject): List<ConstructionParameterIssue> = all.mapNotNull { field ->
        project.parameters[field.key]?.let { value -> field.validationError(value, project.runtimeFamily)?.let { reason ->
            ConstructionParameterIssue(field.key, "${field.name} (${field.key}): 値「$value」 · $reason")
        } }
    }
    fun search(query: String = "", category: String? = null, configured: Set<String>? = null, family: RuntimeFamily = RuntimeFamily.FX, preserved: Set<String> = emptySet()) = all.filter {
        (it.applicability(family) == Capability.Supported || it.key in preserved) &&
        (category == null || it.category == category) && (configured == null || it.key in configured) && it.matches(query)
    }
    fun change(project: MasaoProject, key: String, value: String?, manualInput: Boolean = false): EditCommand.Parameter? {
        val field = find(key) ?: error("一覧にない設定項目です")
        require(value == null || field.applicability(project.runtimeFamily) == Capability.Supported || key in project.parameters) { "${project.runtimeFamily.label}では未対応の設定を新規追加できません" }
        require(!MasaoAdapter.isMapParameter(key))
        value?.let { require(field.validationError(it, project.runtimeFamily, manualInput) == null) { field.validationError(it, project.runtimeFamily, manualInput).orEmpty() } }
        val before = project.parameters[key]
        return if (before == value) null else EditCommand.Parameter(key, before, value)
    }
}
