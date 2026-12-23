package com.example.utils

/**
 * Capitalizes the first letter of each word in the given text.
 * Leaves spaces, numbers, and subsequent letters intact to avoid
 * breaking acronyms or disrupting fast typing.
 */
fun capitalizeEachWord(text: String): String {
    if (text.isEmpty()) return text
    val chars = text.toCharArray()
    var capitalizeNext = true
    for (i in chars.indices) {
        if (chars[i].isWhitespace()) {
            capitalizeNext = true
        } else if (capitalizeNext) {
            chars[i] = chars[i].uppercaseChar()
            capitalizeNext = false
        } else {
            capitalizeNext = false
        }
    }
    return String(chars)
}
