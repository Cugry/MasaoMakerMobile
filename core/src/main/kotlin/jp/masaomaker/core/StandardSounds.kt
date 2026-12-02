package jp.masaomaker.core

/** Unmodified effects from the official Canvas Masao distribution. The engine chooses the format. */
object StandardSounds {
    val names = setOf("bakuhatu", "clear", "coin", "dosun", "fumu", "gameover", "get", "happa",
        "item", "jump", "kiki", "mgan", "mizu", "shot", "sjump", "tobasu")
    val mimeTypes = mapOf("wav" to "audio/wav", "mp3" to "audio/mpeg", "ogg" to "audio/ogg")
    val files = names.flatMap { name -> mimeTypes.keys.map { "$name.$it" } }.toSet()
    val references = files + names.map { "$it.au" }
    fun mimeType(file: String): String? = if (file in files) mimeTypes[file.substringAfterLast('.')] else null
}
