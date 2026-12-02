package jp.masaomaker.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** Preflight bounds recursion and token count before allocating an untrusted JSON tree. */
object ImportJson {
    fun objectValue(text: String): JsonObject {
        require(text.toByteArray().size <= 8 * 1024 * 1024) { "JSONは8MiB以下にしてください" }
        var depth=0;var quote=false;var escape=false;var structural=0
        text.forEach { c ->
            if(quote){if(escape)escape=false else if(c=='\\')escape=true else if(c=='"')quote=false}
            else when(c){'"'->quote=true;'[','{'->{depth++;require(depth<=128)};']','}'->depth--;',',':'->{structural++;require(structural<=2_000_000){"JSON要素が解析上限を超えました"}}}
        }
        return MasaoAdapter.json.parseToJsonElement(text).jsonObject
    }
}
