package com.agentickitchen.shared.ai

import com.agentickitchen.shared.inventory.InventoryWorkflow
import com.agentickitchen.shared.inventory.ShoppingImportMode
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReceiptExtractionTest {
    private fun line(
        name: String, amount: String?, food: Boolean = true, uncertain: Boolean = false, confidence: Double = .95
    ): String {
        val value = amount?.let { "\"$it\"" } ?: "null"
        return """{"name":"$name","isFood":$food,"amountText":$value,"uncertain":$uncertain,"confidence":$confidence}"""
    }

    private fun read(vararg lines: String) =
        ReceiptExtraction.decode("""{"lines":[${lines.joinToString()}]}""").items

    @Test
    fun explicitMeasurementsOnly() {
        val items = read(
            line("Süt", "2 × 1 L"), line("Eggs", "6 pcs"), line("Makarna", "500g"),
            line("Domates", "0,450 kg"), line("Milk", "2x250ml")
        )
        assertEquals(listOf(2000.0, 6.0, 500.0, 450.0, 500.0), items.map { it.quantity })
        assertEquals(listOf("ml", "adet", "g", "g", "ml"), items.map { it.unit })
        assertEquals("milk", items.first().canonicalIngredientId)
        assertEquals(450.0, read(line("Tomato", ".450 kg")).single().quantity)
    }

    @Test
    fun priceOnlyOrUncertainIsEditableWithoutAnyDefault() {
        val values = listOf(null, "1.99", "£2.50", "2 x £1.50", "2 x", "3.50/kg", "1.2 pcs", "0g", "6 pack", "1L + £2")
        val items = read(*values.map { line("Milk", it) }.toTypedArray(), line("Rice", "1kg", uncertain = true))
        assertEquals(values.size + 1, items.size)
        items.forEach {
            assertNull(it.quantity)
            assertNull(it.unit)
            assertNull(ReceiptExtraction.reviewed(it))
        }
    }

    @Test
    fun filtersNonFoodTotalsAndUnreliableIdentities() {
        val items = read(
            line("Milk", "200ml"), line("VAT", "1g"), line("KDV", null), line("İndirim", null),
            line("Detergent", "1L"), line("Poşet", "1 adet"), line("Plastic bag", null),
            line("Flowers", "1 pcs", food = false), line("Cash", null), line("TOPLAM", null),
            line("Pasta", "1kg", confidence = .64), line("Salt", "1kg", confidence = 1.2)
        )
        assertEquals("Milk", items.single().displayName)
        assertTrue(read().isEmpty())
    }

    @Test
    fun genericOrMalformedResponseCannotBeUsedAsReceipt() {
        assertFailsWith<IllegalArgumentException> { ReceiptExtraction.decode("""{"items":[]}""") }
        assertFailsWith<IllegalArgumentException> { ReceiptExtraction.decode("""{"lines":[{"name":"Milk"}]}""") }
    }

    @Test
    fun correctionReplacesOldIdentityAndNeverReappliesPackageSize() {
        val sample = read(line("Milk", "2 x 1L")).single()
        val edited = ReceiptExtraction.reviewed(sample.copy(
            displayName = "Pirinç", quantity = .5, unit = "kg", packageLabel = "1L"
        ))!!
        assertEquals("rice", edited.canonicalIngredientId)
        assertEquals(500.0, edited.quantity)
        assertEquals("g", edited.unit)
        assertNull(edited.packageLabel)
        listOf(Double.NaN, Double.POSITIVE_INFINITY, 0.0, -1.0).forEach {
            assertNull(ReceiptExtraction.reviewed(sample.copy(quantity = it)))
        }
        assertNull(ReceiptExtraction.reviewed(sample.copy(unit = "ladle")))
    }

    @Test
    fun compatibleDuplicateRowsAccumulateAndIncompatibleDimensionsConflict() {
        var id = 0
        fun plan(vararg lines: String) = InventoryWorkflow.planImport(
            emptyList(), read(*lines), ShoppingImportMode.ADD, "now"
        ) { (++id).toString() }
        val added = plan(line("Rice", "250 g"), line("Pirinç", "0.5kg"))
        assertTrue(added.conflicts.isEmpty())
        assertEquals(1, added.mutations.map { it.item.id }.distinct().size)
        assertEquals(750.0, added.mutations.last().item.quantity)
        assertEquals(listOf("Pirinç"), plan(line("Rice", "1 kg"), line("Pirinç", "1 L")).conflicts)
    }
}
