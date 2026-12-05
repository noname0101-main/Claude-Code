package net.nover.android.core.text

import net.nover.android.core.text.Validation.CodeProblem
import net.nover.android.core.text.Validation.DnsProblem
import net.nover.android.core.text.Validation.EmailProblem
import net.nover.android.core.text.Validation.PasswordProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ValidationTest {
    @Test
    fun `password length limits are 10 to 128 characters`() {
        assertEquals(PasswordProblem.EMPTY, Validation.checkPassword(""))
        assertEquals(PasswordProblem.TOO_SHORT, Validation.checkPassword("a".repeat(9)))
        assertNull(Validation.checkPassword("a".repeat(10)))
        assertNull(Validation.checkPassword("a".repeat(128)))
        assertEquals(PasswordProblem.TOO_LONG, Validation.checkPassword("a".repeat(129)))
    }

    @Test
    fun `password length counts code points, not UTF-16 units`() {
        // 5 emoji are 10 UTF-16 units but only 5 characters.
        val fiveEmoji = "🔒".repeat(5)
        assertEquals(10, fiveEmoji.length)
        assertEquals(PasswordProblem.TOO_SHORT, Validation.checkPassword(fiveEmoji))
        assertNull(Validation.checkPassword("🔒".repeat(10)))
        // 128 emoji = 256 UTF-16 units, still allowed.
        assertNull(Validation.checkPassword("🔒".repeat(128)))
    }

    @Test
    fun `passwords are not trimmed`() {
        assertNull(Validation.checkPassword("         x"))
        assertFalse(Validation.passwordsMatch("secret-pass", "secret-pass "))
        assertTrue(Validation.passwordsMatch("secret-pass", "secret-pass"))
    }

    @Test
    fun `email checks`() {
        assertEquals(EmailProblem.EMPTY, Validation.checkEmail("   "))
        assertEquals(EmailProblem.INVALID, Validation.checkEmail("no-at-sign"))
        assertEquals(EmailProblem.INVALID, Validation.checkEmail("a@b"))
        assertEquals(EmailProblem.INVALID, Validation.checkEmail("a b@example.com"))
        assertNull(Validation.checkEmail(" user@example.com "))
        assertEquals("user@example.com", Validation.normalizeEmail(" user@example.com "))
        assertEquals(EmailProblem.TOO_LONG, Validation.checkEmail("a".repeat(250) + "@x.dk"))
    }

    @Test
    fun `codes are 10 ASCII letters or digits, spaces and dashes ignored`() {
        assertEquals(CodeProblem.EMPTY, Validation.checkCode(" - "))
        assertNull(Validation.checkCode("ABCDE12345"))
        assertNull(Validation.checkCode("abcde-12345"))
        assertNull(Validation.checkCode(" ABCDE 12345 "))
        assertEquals("ABCDE12345", Validation.normalizeCode("ABCDE-12345 "))
        assertEquals(CodeProblem.WRONG_LENGTH, Validation.checkCode("ABCDE1234"))
        assertEquals(CodeProblem.WRONG_LENGTH, Validation.checkCode("ABCDE123456"))
        assertEquals(CodeProblem.INVALID_CHARS, Validation.checkCode("ABCDE1234!"))
        assertEquals(CodeProblem.INVALID_CHARS, Validation.checkCode("ÆBCDE12345"))
    }

    @Test
    fun `dns list parsing and checks`() {
        val parsed = Validation.parseDnsList(" 9.9.9.9, 2620:fe::fe;9.9.9.9\n149.112.112.112 ")
        assertEquals(listOf("9.9.9.9", "2620:fe::fe", "149.112.112.112"), parsed)
        assertNull(Validation.checkDnsList(parsed))
        assertEquals(DnsProblem.EMPTY, Validation.checkDnsList(emptyList()))
        assertEquals(DnsProblem.INVALID_ADDRESS, Validation.checkDnsList(listOf("dns.example.com")))
        assertEquals(DnsProblem.INVALID_ADDRESS, Validation.checkDnsList(listOf("1.1.1.256")))
        assertEquals(DnsProblem.TOO_MANY, Validation.checkDnsList(listOf("1.1.1.1", "1.0.0.1", "9.9.9.9", "8.8.8.8", "8.8.4.4")))
    }

    @Test
    fun `client name is cleaned and capped at 64 characters`() {
        assertEquals("Pixel 8 (Android)", Validation.clientName(" Pixel 8 (Android)\n"))
        assertEquals("Android", Validation.clientName("  \u0000 "))
        assertEquals(64, Validation.clientName("x".repeat(100)).length)
    }
}
