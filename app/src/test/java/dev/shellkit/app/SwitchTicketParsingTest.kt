package dev.shellkit.app

import dev.shellkit.app.engine.SwitchContainerReader
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SwitchTicketParsingTest {

    private fun buildTicket(sigType: Int, dataOff: Int, tikKeyGen: Int, rightsIdKeyGen: Int): ByteArray {
        val buf = ByteArray(dataOff + 0x180)
        ByteBuffer.wrap(buf, 0, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(sigType)
        for (i in 0 until 16) buf[dataOff + 0x40 + i] = (0xA0 + i).toByte()
        buf[dataOff + 0x141] = 0 // common titlekey
        buf[dataOff + 0x145] = tikKeyGen.toByte()
        // rightsId: 0100DE70085E8000 00000000000000XX
        val tid = byteArrayOf(0x01, 0x00, 0xDE.toByte(), 0x70, 0x08, 0x5E, 0x80.toByte(), 0x00)
        System.arraycopy(tid, 0, buf, dataOff + 0x160, 8)
        buf[dataOff + 0x160 + 15] = rightsIdKeyGen.toByte()
        return buf
    }

    @Test
    fun parsesRsa2048Rsa4096AndEcdsaTickets() {
        val rsa2048 = SwitchContainerReader.parseRawTicketBytes(buildTicket(0x00010004, 0x140, tikKeyGen = 0, rightsIdKeyGen = 4))
        assertNotNull(rsa2048)
        assertEquals("0100de70085e80000000000000000004", rsa2048!!.rightsIdHex)
        assertEquals(0, rsa2048.tikKeyGenRaw)
        assertEquals(4, rsa2048.rightsIdKeyGenRaw)
        assertArrayEquals(ByteArray(16) { (0xA0 + it).toByte() }, rsa2048.encTitleKey)

        val rsa4096 = SwitchContainerReader.parseRawTicketBytes(buildTicket(0x00010003, 0x240, tikKeyGen = 5, rightsIdKeyGen = 5))
        assertNotNull(rsa4096)
        assertEquals("0100de70085e80000000000000000005", rsa4096!!.rightsIdHex)
        assertEquals(5, rsa4096.tikKeyGenRaw)

        val ecdsa = SwitchContainerReader.parseRawTicketBytes(buildTicket(0x00010005, 0x80, tikKeyGen = 3, rightsIdKeyGen = 3))
        assertNotNull(ecdsa)
        assertEquals("0100de70085e80000000000000000003", ecdsa!!.rightsIdHex)
        assertEquals(3, ecdsa.tikKeyGenRaw)

        assertNull(SwitchContainerReader.parseRawTicketBytes(ByteArray(64)))
    }
}
