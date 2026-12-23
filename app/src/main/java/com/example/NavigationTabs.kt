package com.example

/**
 * Primary 4-area navigation tabs for Cadê Minha Grana? 2.0,
 * with legacy aliases preserved for compatibility.
 */
enum class CurrentTab {
    INICIO,
    MOVIMENTACOES,
    ANALISES,
    AJUSTES;

    companion object {
        val GASTOS: CurrentTab get() = INICIO
        val RECEITAS: CurrentTab get() = ANALISES
        val CONFIGURACOES: CurrentTab get() = AJUSTES
    }
}
