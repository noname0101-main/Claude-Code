package dk.skaermro.logik

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Invitationer skal stå præcis, som Firebase skriver e-mail og telefonnummer i login-tokenet. */
class AdresseTest {

    @Test
    fun `danske numre kan skrives uden +45`() {
        assertEquals("+4512345678", normaliserTelefon("12 34 56 78"))
        assertEquals("+4512345678", normaliserTelefon("12345678"))
        assertEquals("+4512345678", normaliserTelefon("+45 12-34-56-78"))
        assertEquals("+4512345678", normaliserTelefon("0045 12345678"))
    }

    @Test
    fun `andre lande skal have + foran`() {
        assertEquals("+46701234567", normaliserTelefon("+46 70 123 45 67"))
        assertEquals("+14155552671", normaliserTelefon("+1 (415) 555-2671"))
    }

    @Test
    fun `det, der ikke er et telefonnummer, afvises`() {
        assertNull(normaliserTelefon("1234"))
        assertNull(normaliserTelefon("+0123456789"))
        assertNull(normaliserTelefon("abc"))
        assertNull(normaliserTelefon(""))
    }

    @Test
    fun `en invitation er en e-mail med små bogstaver eller et telefonnummer`() {
        assertEquals("sara.jensen@outlook.dk", invitationsadresse("  Sara.Jensen@Outlook.dk "))
        assertEquals("+4512345678", invitationsadresse("12 34 56 78"))
        assertNull(invitationsadresse("sara@"))
        assertNull(invitationsadresse("ikke en adresse"))
        assertTrue(erEmail("a@b.dk"))
        assertFalse(erEmail("a b@c.dk"))
    }

    @Test
    fun `danske numre vises i par`() {
        assertEquals("+45 12 34 56 78", visTelefon("+4512345678"))
        assertEquals("+46701234567", visTelefon("+46701234567"))
    }
}
