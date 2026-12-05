package net.nover.android.core.text

import net.nover.android.core.net.IpLiterals

/** Client-side input checks mirroring docs/API.md. The server re-checks everything. */
object Validation {
    const val PASSWORD_MIN = 10
    const val PASSWORD_MAX = 128
    const val CODE_LENGTH = 10
    const val EMAIL_MAX = 254
    const val CLIENT_NAME_MAX = 64
    const val MAX_CUSTOM_DNS = 4

    enum class EmailProblem { EMPTY, INVALID, TOO_LONG }
    enum class PasswordProblem { EMPTY, TOO_SHORT, TOO_LONG }
    enum class CodeProblem { EMPTY, WRONG_LENGTH, INVALID_CHARS }
    enum class DnsProblem { EMPTY, INVALID_ADDRESS, TOO_MANY }

    private val emailRegex = Regex("""^[^\s@]+@[^\s@]+\.[^\s@]+$""")

    fun normalizeEmail(input: String): String = input.trim()

    fun checkEmail(input: String): EmailProblem? {
        val e = normalizeEmail(input)
        return when {
            e.isEmpty() -> EmailProblem.EMPTY
            e.length > EMAIL_MAX -> EmailProblem.TOO_LONG
            !emailRegex.matches(e) -> EmailProblem.INVALID
            else -> null
        }
    }

    /** Length is counted in characters (code points), not UTF-16 units. */
    fun checkPassword(password: String): PasswordProblem? {
        val n = password.codePointCount(0, password.length)
        return when {
            n == 0 -> PasswordProblem.EMPTY
            n < PASSWORD_MIN -> PasswordProblem.TOO_SHORT
            n > PASSWORD_MAX -> PasswordProblem.TOO_LONG
            else -> null
        }
    }

    fun passwordsMatch(password: String, confirmation: String): Boolean = password == confirmation

    /** Reset and e-mail verification codes: 10 characters, sent by e-mail. */
    fun normalizeCode(input: String): String = input.filterNot { it.isWhitespace() || it == '-' }

    fun checkCode(input: String): CodeProblem? {
        val c = normalizeCode(input)
        return when {
            c.isEmpty() -> CodeProblem.EMPTY
            !c.all { it.isLetterOrDigit() && it.code < 128 } -> CodeProblem.INVALID_CHARS
            c.length != CODE_LENGTH -> CodeProblem.WRONG_LENGTH
            else -> null
        }
    }

    /** Splits user input ("1.1.1.1, 2606:4700::1111") into addresses. */
    fun parseDnsList(input: String): List<String> =
        input.split(',', ' ', '\n', ';').map(String::trim).filter(String::isNotEmpty).distinct()

    fun checkDnsList(addresses: List<String>): DnsProblem? = when {
        addresses.isEmpty() -> DnsProblem.EMPTY
        addresses.size > MAX_CUSTOM_DNS -> DnsProblem.TOO_MANY
        addresses.any { !IpLiterals.isIp(it) } -> DnsProblem.INVALID_ADDRESS
        else -> null
    }

    /** `client_name` / device name: printable, at most 64 characters. */
    fun clientName(raw: String, fallback: String = "Android"): String {
        val cleaned = raw.filter { !it.isISOControl() }.trim().ifEmpty { fallback }
        return if (cleaned.length <= CLIENT_NAME_MAX) cleaned else cleaned.take(CLIENT_NAME_MAX).trimEnd()
    }
}
