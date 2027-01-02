package app.annex.wear.ble

import org.junit.Assert.assertEquals
import org.junit.Test

class ModelLabelsTest {
    @Test fun modelsAndFallbacks() {
        assertEquals("Galaxy Watch 5 Pro", watchLabel("SM-R925U"))
        assertEquals("Pixel Watch", watchLabel("Pixel Watch"))
        assertEquals("Wear OS watch", watchLabel(""))
        assertEquals("iPhone 15", phoneLabel("iPhone 15"))
        assertEquals("iPhone", phoneLabel(null))
        assertEquals("iPhone", phoneLabel("iPhone \ninvalid"))
    }
}
