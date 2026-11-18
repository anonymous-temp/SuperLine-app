package com.superline.core.cards

object CardReference {
    private val pattern = Regex("card_[0-9a-f]{12}")
    fun valid(id: String) = pattern.matches(id)
}
