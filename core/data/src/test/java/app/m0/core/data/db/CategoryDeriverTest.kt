package app.m0.core.data.db

import app.m0.core.domain.model.Category
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CategoryDeriverTest {

    private fun derive(text: String) = CategoryDeriver.deriveCategory(emptyList(), "file", rawText = text)

    @Test
    fun `words that merely contain a keyword stay uncategorised`() {
        assertEquals(Category.Notes, derive("Since 2020 the medicine and vaccine market grew."))
        assertEquals(Category.Notes, derive("The semiconductor market reached 600 billion dollars."))
    }

    @Test
    fun `whole keywords still categorise`() {
        assertEquals(Category.Business, derive("CIN: U72900KA2010PTC054321"))
        assertEquals(Category.Business, derive("GST Registration Certificate"))
        assertEquals(Category.Insurance, derive("Your insurance policy is attached"))
        assertEquals(Category.Bills, derive("Electricity bill for June"))
        assertEquals(Category.Bills, derive("Tax Invoice No. 123"))
        assertEquals(Category.Bills, derive("Consumer No 4455"))
    }
}
