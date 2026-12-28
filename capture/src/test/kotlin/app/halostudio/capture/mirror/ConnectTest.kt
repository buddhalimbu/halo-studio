package app.halostudio.capture.mirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

class ConnectTest {
    @Test fun codeSurvivesTheTrip() {
        val c = PairCode(listOf(PairCode.Address("192.168.1.5", 47800), PairCode.Address("192.168.43.1", 47800)), "Sajilo Live Redmi & me")
        assertEquals(c, PairCode.parse(c.text()))
    }

    @Test fun picksTheSharedNetwork() {
        val c = PairCode(listOf(PairCode.Address("192.168.1.5", 1), PairCode.Address("192.168.43.1", 2)), "")
        assertEquals(2, c.best(listOf("192.168.43.77" to 24))?.port)
        assertEquals(1, c.best(listOf("10.0.0.3" to 8))?.port)
    }

    @Test fun refusesOtherCodes() {
        for (t in listOf("https://example.com", "sajilolive://send?a=8.8.8.8:47800", "sajilolive://send?a=evil.com:80", "sajilolive://send?a=192.168.1.5:99999", "sajilolive://send?", ""))
            assertNull(t, PairCode.parse(t))
    }

    /** Leftovers from an earlier connection are skipped, and the stream after the mark is read whole. */
    @Test fun cableFindsTheFreshStart() {
        val b = ByteArrayOutputStream()
        b.write(ByteArray(5000) { (it * 7).toByte() }); b.write(UsbCable.MARK, 0, 9); b.write(UsbCable.MARK)
        val o = DataOutputStream(b)
        MirrorProtocol.writeHeader(o); MirrorProtocol.write(o, MirrorProtocol.HELLO, 0, 0, "Redmi".toByteArray())
        val i = DataInputStream(ByteArrayInputStream(b.toByteArray()))
        UsbCable.skipTo(UsbCable.MARK, i)
        MirrorProtocol.readHeader(i)
        assertEquals("Redmi", String(MirrorProtocol.read(i).data))
    }
}
