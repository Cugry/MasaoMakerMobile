package jp.masaomaker.core

import kotlinx.serialization.json.*
import org.mozilla.javascript.CompilerEnvirons
import org.mozilla.javascript.Context
import org.mozilla.javascript.Parser
import org.mozilla.javascript.Token
import org.mozilla.javascript.ast.*

/** Rhino is used solely as a grammar parser. No Context is entered and no source is compiled or executed. */
internal sealed interface StaticValue {
    data class Data(val value: JsonElement) : StaticValue
    data class Function(val source: String) : StaticValue
    data class Object(val values: LinkedHashMap<String, StaticValue>) : StaticValue
    data class Array(val values: List<StaticValue>) : StaticValue
    data class Unknown(val reason: String) : StaticValue
}
enum class ExtractionStatus { Full, Partial, DynamicUnsupported }
enum class ImportConfidence { High, Medium, Low, Unsupported }
data class ExtractedGame(val label: String, val source: String, val line: Int, val type: String,
    val root: JsonObject?, val advancedUrl: String? = null, val status: ExtractionStatus = ExtractionStatus.Full,
    val confidence: ImportConfidence = ImportConfidence.High, val warnings: List<String> = emptyList(), val targetId: String? = null, val sourceExcerpt: String? = null,
    val column: Int = 1)
internal data class Replacement(val id: String?, val options: JsonObject?, val warnings: List<String>, val line: Int, val sourceExcerpt: String)
internal data class ScriptAnalysis(val games: List<ExtractedGame>, val replacements: List<Replacement>, val helpers: String, val warnings: List<String>, val timingsMs: Map<String, Long>)

internal class JavaScriptStaticAnalyzer(private val cancellation: ImportCancellation) {
    private val global = linkedMapOf<String, StaticValue>()
    private var operations = 0
    private var started = 0L
    private lateinit var sourceText: String
    private fun tick() { cancellation.check(); require(++operations <= 150_000 && System.nanoTime() - started < 8_000_000_000L) { "静的解析の処理上限を超えました" } }
    private fun source(node: AstNode): String = sourceText.substring(node.absolutePosition.coerceIn(0, sourceText.length), (node.absolutePosition + node.length).coerceIn(0, sourceText.length))
    private fun children(node: AstNode): List<AstNode> { val list = mutableListOf<AstNode>(); node.visit { if (it === node) true else { list += it; false } }; return list }
    private fun text(v: StaticValue): String? = (v as? StaticValue.Data)?.value?.let { (it as? JsonPrimitive)?.content ?: if (it == JsonNull) "null" else null }
    private fun json(v: StaticValue, depth: Int = 0): JsonElement? {
        tick(); require(depth < 64)
        return when (v) {
            is StaticValue.Data -> v.value
            is StaticValue.Function -> JsonPrimitive(v.source)
            is StaticValue.Object -> { val entries = v.values.mapValues { json(it.value, depth + 1) ?: return null }; JsonObject(entries) }
            is StaticValue.Array -> JsonArray(v.values.map { json(it, depth + 1) ?: return null })
            is StaticValue.Unknown -> null
        }
    }
    private fun number(value: Double): StaticValue = if (!value.isFinite() || kotlin.math.abs(value) > 9_007_199_254_740_991.0)
        StaticValue.Unknown("安全に表現できない数値") else StaticValue.Data(if (value % 1.0 == 0.0) JsonPrimitive(value.toLong()) else JsonPrimitive(value))
    private fun evaluate(node: AstNode?, env: Map<String, StaticValue>, depth: Int = 0): StaticValue {
        tick(); require(depth < 64) { "式の深さが上限を超えました" }
        fun ev(n: AstNode?) = evaluate(n, env, depth + 1)
        fun unknown(reason: String) = StaticValue.Unknown(reason)
        return when (node) {
            null -> unknown("値がありません")
            is ParenthesizedExpression -> ev(node.expression)
            is StringLiteral -> StaticValue.Data(JsonPrimitive(node.value))
            is NumberLiteral -> number(node.number)
            is KeywordLiteral -> when (node.type) { Token.TRUE -> StaticValue.Data(JsonPrimitive(true)); Token.FALSE -> StaticValue.Data(JsonPrimitive(false)); Token.NULL -> StaticValue.Data(JsonNull); else -> unknown("動的なキーワード") }
            is Name -> env[node.identifier] ?: unknown("未解決の変数: ${node.identifier}")
            is FunctionNode -> StaticValue.Function(source(node))
            is ObjectLiteral -> {
                val map = linkedMapOf<String, StaticValue>()
                for (entry in node.elements) when (entry) {
                    is SpreadObjectProperty -> { val spread = ev(entry.spreadNode.expression) as? StaticValue.Object ?: return unknown("静的でないオブジェクトspread"); map.putAll(spread.values) }
                    is ObjectProperty -> {
                        if (entry.isGetterMethod || entry.isSetterMethod || entry.isMethod) return unknown("getter / setter / methodは評価しません")
                        val key = when (val k = entry.key) { is Name -> k.identifier; is StringLiteral -> k.value; is NumberLiteral -> text(number(k.number)) ?: return unknown("不正な数値キー"); else -> text(ev(k)) ?: return unknown("動的なキー") }
                        map[key] = ev(entry.value)
                    }
                    else -> return unknown("未対応のオブジェクト要素")
                }
                StaticValue.Object(map)
            }
            is ArrayLiteral -> {
                val list = mutableListOf<StaticValue>(); for (entry in node.elements) {
                    if (entry is Spread) list.addAll((ev(entry.expression) as? StaticValue.Array)?.values ?: return unknown("動的な配列spread"))
                    else if (entry is EmptyExpression) return unknown("配列の空要素") else list += ev(entry)
                }; StaticValue.Array(list)
            }
            is PropertyGet -> (ev(node.target) as? StaticValue.Object)?.values?.get(node.property.identifier) ?: unknown("未解決のプロパティ")
            is ElementGet -> { val target = ev(node.target); val key = text(ev(node.element)); when (target) {
                is StaticValue.Object -> target.values[key] ?: unknown("未解決のキー")
                is StaticValue.Array -> key?.toIntOrNull()?.let { target.values.getOrNull(it) } ?: unknown("未解決の添字")
                else -> unknown("動的な参照")
            } }
            is TemplateLiteral -> {
                val builder = StringBuilder(); for (element in node.elements) {
                    builder.append(if (element is TemplateCharacters) element.value else text(ev(element)) ?: return unknown("動的なテンプレート"))
                    require(builder.length <= 1_048_576)
                }; StaticValue.Data(JsonPrimitive(builder.toString()))
            }
            is UnaryExpression -> { val v = ev(node.operand); val p = (v as? StaticValue.Data)?.value as? JsonPrimitive
                when (node.operator) {
                    Token.NEG -> p?.doubleOrNull?.let { number(-it) } ?: unknown("動的な負数")
                    Token.POS -> p?.doubleOrNull?.let { number(it) } ?: unknown("動的な数値")
                    Token.NOT -> p?.booleanOrNull?.let { StaticValue.Data(JsonPrimitive(!it)) } ?: unknown("動的な否定")
                    else -> unknown("未対応の単項演算")
                }
            }
            is InfixExpression -> {
                if (node is Assignment) return unknown("代入式を評価しません")
                val a = ev(node.left); val b = ev(node.right)
                if (node.operator == Token.ADD) {
                    val x = (a as? StaticValue.Data)?.value as? JsonPrimitive; val y = (b as? StaticValue.Data)?.value as? JsonPrimitive
                    when {
                        x == null || y == null -> unknown("動的な加算")
                        x.isString || y.isString -> StaticValue.Data(JsonPrimitive(x.content + y.content).also { require(it.content.length <= 1_048_576) })
                        x.doubleOrNull != null && y.doubleOrNull != null -> number(x.double + y.double)
                        else -> unknown("未対応の加算型")
                    }
                } else unknown("未対応の演算")
            }
            is FunctionCall -> unknown(if (source(node.target).startsWith("document.")) "DOM-generated map: ${source(node.target)}は実行しません" else "dynamic function call: ${source(node.target)}は実行しません")
            else -> unknown("unsupported syntax: ${node.shortName()} は実行せず未解決として扱います")
        }
    }
    private fun params(value: StaticValue): JsonObject? {
        val obj = value as? StaticValue.Object ?: return null
        val result = linkedMapOf<String, JsonElement>()
        obj.values.forEach { (key, v) ->
            val primitive = (v as? StaticValue.Data)?.value as? JsonPrimitive ?: return null
            if (primitive == JsonNull) return null
            val n = primitive.doubleOrNull
            result[key] = JsonPrimitive(if (!primitive.isString && n != null && n % 1.0 == 0.0) n.toLong().toString() else primitive.content)
        }
        return JsonObject(result)
    }
    fun analyze(text: String, sourceName: String, firstLine: Int = 1, firstColumn: Int = 1): ScriptAnalysis {
        require(text.toByteArray().size <= 512 * 1024) { "初期化JavaScriptは512KiB以下にしてください" }
        // Conservative preflight also bounds parser recursion through strings/comments; false negatives are reported, never executed.
        var nesting = 0; var max = 0; var operators = 0; var quote: Char? = null; var escaped = false; var lineComment = false; var blockComment = false
        var i = 0
        while (i < text.length) {
            val c = text[i]; val next = text.getOrNull(i+1)
            when {
                lineComment -> if (c == '\n') lineComment = false
                blockComment -> if (c == '*' && next == '/') { blockComment = false; i++ }
                quote != null -> if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == quote) quote = null
                c == '/' && next == '/' -> { lineComment = true; i++ }
                c == '/' && next == '*' -> { blockComment = true; i++ }
                c in "\"'`" -> quote = c
                c in "({[" -> { nesting++; max = maxOf(max,nesting) }
                c in ")}]" && nesting > 0 -> nesting--
                c in "=+-*/!?&|" -> { operators++; require(operators <= 256) { "式の連続演算が上限を超えました" } }
                c in ";,{}" -> operators = 0
            }
            i++
        }
        require(max < 128) { "JavaScriptの入れ子が上限を超えました" }
        cancellation.check(); operations = 0; started = System.nanoTime(); sourceText = text
        val parseStart = System.nanoTime(); val ast = try { Parser(CompilerEnvirons().apply { languageVersion = Context.VERSION_ES6; isXmlAvailable = false; setRecoverFromErrors(false) }).parse(text, sourceName, firstLine) }
            catch(e: org.mozilla.javascript.EvaluatorException) { error("unsupported syntax: ${e.details()} · $sourceName:${e.lineNumber()}:${e.columnNumber().coerceAtLeast(1)}") }
            catch (_: StackOverflowError) { error("JavaScriptの構文深度が解析上限を超えました") }; val parseMs = (System.nanoTime() - parseStart) / 1_000_000
        var count = 0; ast.visit { require(++count <= 80_000 && it.depth() < 128); cancellation.check(); true }
        val games = mutableListOf<ExtractedGame>(); val replacements = mutableListOf<Replacement>(); val helpers = mutableListOf<String>(); val warnings = mutableListOf<String>()
        // Function declarations are hoisted as source, not invoked.
        children(ast).filterIsInstance<FunctionNode>().filter { it.name.isNotBlank() }.forEach { global[it.name] = StaticValue.Function(source(it)) }
        fun path(node: AstNode): String? = when (node) { is Name -> node.identifier; is PropertyGet -> path(node.target)?.let { "$it.${node.property.identifier}" }; else -> null }
        fun position(node: AstNode): String {
            val at = node.absolutePosition.coerceIn(0, text.length)
            return "$sourceName:${node.lineno.coerceAtLeast(1)}:${at - text.lastIndexOf('\n', (at - 1).coerceAtLeast(0)) + if(node.lineno == firstLine) firstColumn - 1 else 0}"
        }
        fun reasons(value: StaticValue, depth: Int = 0): List<String> {
            require(depth < 64)
            return when(value) { is StaticValue.Unknown -> listOf(value.reason); is StaticValue.Object -> value.values.flatMap { (k, v) -> reasons(v, depth + 1).map { "$k: $it" } }
                is StaticValue.Array -> value.values.flatMap { reasons(it, depth + 1) }; else -> emptyList() }
        }
        fun objectOptions(value: StaticValue): Pair<JsonObject?, List<String>> {
            if (value !is StaticValue.Object) return null to listOf("optionsが動的なため抽出できません")
            val unresolved = value.values.filterValues { json(it) == null }.keys
            return JsonObject(value.values.mapNotNull { (key, v) -> json(v)?.let { key to it } }.toMap()) to unresolved.flatMap { key -> reasons(value.values.getValue(key)).ifEmpty { listOf("静的に解決できない値") }.map { "未解決のoptions: $key · $it" } }
        }
        fun walk(node: AstNode, env: LinkedHashMap<String, StaticValue>, uncertain: Boolean = false, inFunction: Boolean = false) {
            tick()
            when (node) {
                is FunctionNode -> {
                    if (node.name.isNotBlank()) env[node.name] = StaticValue.Function(source(node))
                    if (!inFunction && node.functionType == FunctionNode.FUNCTION_STATEMENT) helpers += source(node)
                    val inner = LinkedHashMap(env); node.params.filterIsInstance<Name>().forEach { inner[it.identifier] = StaticValue.Unknown("関数の引数") }
                    walk(node.body, inner, uncertain, true); return
                }
                is VariableDeclaration -> {
                    node.variables.forEach { v -> val name = (v.target as? Name)?.identifier
                        if (name != null) env[name] = if (uncertain) StaticValue.Unknown("条件・反復内の宣言") else evaluate(v.initializer, env)
                        v.initializer?.let { walk(it, env, uncertain, inFunction) }
                    }
                    if (!inFunction && !uncertain && node.variables.all { it.initializer !is NewExpression && json(evaluate(it.initializer, env)) != null }) helpers += source(node) + ";"
                    return
                }
                is Assignment -> {
                    val name = node.left as? Name
                    if (name != null) env[name.identifier] = if (node.operator == Token.ASSIGN && !uncertain) evaluate(node.right, env) else StaticValue.Unknown("動的な代入")
                    else { var target: AstNode = node.left; while (target is PropertyGet || target is ElementGet) target = if (target is PropertyGet) target.target else (target as ElementGet).target
                        if (target is Name) { val changed = env[target.identifier]; env.keys.toList().filter { it == target.identifier || changed != null && env[it] === changed }.forEach { env[it] = StaticValue.Unknown("unknown mutation: ${target.identifier} · ${position(node)}") } }
                    }
                    if (path(node.left)?.contains(".prototype") == true) warnings += "Runtime prototypeの変更があります。原本Runtimeでは再現できない可能性があります"
                    walk(node.right, env, uncertain, inFunction); return
                }
                is NewExpression -> if (path(node.target) in setOf("CanvasMasao.Game", "JSMasao")) {
                    val evaluatedParams = evaluate(node.arguments.getOrNull(0), env)
                    val p = params(evaluatedParams); val id = text(evaluate(node.arguments.getOrNull(1), env))
                    val evaluatedOptions = if (node.arguments.size < 3) StaticValue.Object(linkedMapOf()) else evaluate(node.arguments[2], env)
                    val (options, issues) = objectOptions(evaluatedOptions)
                    val unresolvedAdvanced = (evaluatedOptions as? StaticValue.Object)?.values?.let { (it["advanced-map"] ?: it["advance-map"]) is StaticValue.Unknown } == true
                    val advanced = options?.get("advanced-map") ?: options?.get("advance-map")
                    val external = (advanced as? JsonPrimitive)?.takeIf { it.isString }?.content
                    val root = p?.let { JsonObject(options.orEmpty().minus("advance-map").minus("advanced-map") + mapOf("params" to it) + if (advanced is JsonObject) mapOf("advanced-map" to advanced) else emptyMap()) }
                    val dynamic = p == null || uncertain || unresolvedAdvanced || advanced != null && advanced !is JsonObject && external == null
                    games += ExtractedGame(id ?: "Game ${games.size + 1}", sourceName, node.lineno, "CanvasMasao.Game", if (dynamic) null else root, external,
                        if (dynamic) ExtractionStatus.DynamicUnsupported else if (issues.isNotEmpty()) ExtractionStatus.Partial else ExtractionStatus.Full,
                        if (dynamic) ImportConfidence.Unsupported else if (inFunction || issues.isNotEmpty()) ImportConfidence.Medium else ImportConfidence.High,
                        issues + if (dynamic) (reasons(evaluatedParams) + reasons(evaluatedOptions) + (if(uncertain) listOf("条件分岐・反復の実行結果が未確定です") else emptyList<String>()) + "params / 制御フローが動的なため実行せず抽出を中止しました").distinct().take(20).map { "$it · ${position(node)}" }
                        else if (inFunction) listOf("関数内の初期化候補です。呼び出されるかどうかは実行して確認していません") else emptyList(), id, if (dynamic || issues.isNotEmpty()) source(node).take(64 * 1024) else null,
                        node.absolutePosition - text.lastIndexOf('\n', (node.absolutePosition - 1).coerceAtLeast(0)) + if(node.lineno == firstLine) firstColumn - 1 else 0)
                    require(games.size <= 32); return
                }
                is FunctionCall -> if (path(node.target) in setOf("JSMasao.replace", "JSMasao.replaceAll", "CanvasMasao.Game.replace", "CanvasMasao.Game.replaceAll")) {
                    val all = path(node.target)!!.endsWith("replaceAll"); val id = if (all) null else text(evaluate(node.arguments.firstOrNull(), env))
                    val (options, issues) = if (node.arguments.size <= if (all) 0 else 1) JsonObject(emptyMap()) to emptyList() else objectOptions(evaluate(node.arguments[if (all) 0 else 1], env))
                    val preserved = options?.let { if (issues.isEmpty() && node.arguments.size > (if (all) 0 else 1)) JsonObject(it + ("runtimeOptions" to JsonPrimitive(source(node.arguments[if (all) 0 else 1])))) else it }; replacements += Replacement(id, if (uncertain || !all && id == null) null else preserved, issues + if (uncertain) listOf("動的なreplace呼び出し") else emptyList(), node.lineno, source(node).take(64 * 1024))
                    return
                }
            }
            val conditional = uncertain || node is IfStatement || node is Loop || node is SwitchStatement || node is ConditionalExpression || node is TryStatement
            children(node).forEach { walk(it, env, conditional, inFunction) }
            // Unknown calls may mutate passed objects or global bindings. Never reuse their pre-call value as proved data.
            if (node is FunctionCall && node !is NewExpression) {
                val name = path(node.target).orEmpty()
                if(name == "document.write" || name == "document.writeln") warnings += "document.write: HTMLを動的生成する呼び出しは実行しません · ${position(node)}"
                if(name.startsWith("document.")) warnings += "DOM-generated map: DOMの実行結果は取得しません · ${position(node)}"
                env.keys.toList().filter { env[it] is StaticValue.Object || env[it] is StaticValue.Array }.forEach { env[it] = StaticValue.Unknown("unknown mutation: 未知の関数呼び出し $name 後の値 · ${position(node)}") }
            }
        }
        val evalStart = System.nanoTime(); walk(ast, global); val evalMs = (System.nanoTime() - evalStart) / 1_000_000
        val helperSource = helpers.joinToString("\n")
        fun withHelpers(root: JsonObject?): JsonObject? = root?.let { if (it.keys.any { k -> k in setOf("userJSCallback", "highscoreCallback", "extensions") } && helperSource.isNotBlank()) JsonObject(it + ("userJS" to JsonPrimitive(helperSource))) else it }
        return ScriptAnalysis(games.map { it.copy(root = withHelpers(it.root)) }, replacements.map { it.copy(options = withHelpers(it.options)) }, helperSource, warnings.distinct(), mapOf("javascriptParse" to parseMs, "staticEval" to evalMs))
    }
}




