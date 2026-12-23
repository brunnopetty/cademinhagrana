package com.example

import android.content.Context

/** UI-only payment preferences; deliberately stored outside Room. */
object PaymentMethodPreferences {
    private const val PREFS = "payment_method_preferences"
    private const val KEY_DEFAULT = "default_method"
    private const val KEY_FAVORITES = "favorite_methods"
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun defaultMethod(context: Context): String = prefs(context).getString(KEY_DEFAULT, "credit_card") ?: "credit_card"
    fun setDefaultMethod(context: Context, code: String) { prefs(context).edit().putString(KEY_DEFAULT, code).apply() }
    fun favorites(context: Context): Set<String> = prefs(context).getStringSet(KEY_FAVORITES, setOf("credit_card"))?.toSet() ?: setOf("credit_card")
    fun setFavorite(context: Context, code: String, favorite: Boolean) { val values = favorites(context).toMutableSet(); if (favorite) values.add(code) else values.remove(code); prefs(context).edit().putStringSet(KEY_FAVORITES, values).apply() }
}
