package com.agentickitchen.android.ui

import com.agentickitchen.shared.ai.ShoppingCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiptReviewTest {
    private val milk = EditableShoppingItem(ShoppingCandidate(
        displayName = "Süt", quantity = 2.0, unit = "L", confidence = .95, estimated = false
    ))
    private val bread = EditableShoppingItem(ShoppingCandidate(
        displayName = "Ekmek", confidence = .95, estimated = false
    ))

    @Test
    fun incompleteCheckedRowBlocksAllUntilCorrectedOrExcluded() {
        assertTrue(listOf(milk, bread).reviewedSelection(true).isEmpty())
        assertEquals(2000.0, listOf(milk, bread.copy(included = false)).reviewedSelection(true).single().quantity)
        val corrected = bread.copy(quantity = "0,5", unit = "kg")
        val result = listOf(milk, corrected).reviewedSelection(true)
        assertEquals(listOf(2000.0, 500.0), result.map { it.quantity })
    }

    @Test
    fun pricesAndUnrecognizedUnitsCannotBeConfirmed() {
        listOf("£1.99", "1e2", "2 x 1", "NaN", "0").forEach {
            assertTrue(listOf(milk.copy(quantity = it)).reviewedSelection(true).isEmpty())
        }
        listOf("1", "GBP", "packet", "").forEach {
            assertTrue(listOf(milk.copy(unit = it)).reviewedSelection(true).isEmpty())
        }
    }
}
