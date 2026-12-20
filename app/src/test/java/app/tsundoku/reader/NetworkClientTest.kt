package app.tsundoku.reader

import app.tsundoku.reader.data.net.readLimited
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class NetworkClientTest {

    @Test
    fun readLimitedReturnsContentWithinLimit() {
        val bytes = "hello".toByteArray()
        assertArrayEquals(bytes, readLimited(ByteArrayInputStream(bytes), 5, "test"))
    }

    @Test
    fun readLimitedRejectsOversizedContent() {
        try {
            readLimited(ByteArrayInputStream(ByteArray(11)), 10, "test")
            fail("expected IOException")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty().contains("上限"))
        }
    }
}
