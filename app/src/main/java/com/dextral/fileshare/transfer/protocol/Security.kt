package com.dextral.fileshare.transfer.protocol

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom

object Tokens {
    private val random = SecureRandom()

    // No 0/o/1/l to keep tokens readable when typed into a PC browser.
    private const val ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789"

    fun generate(length: Int = 24): String =
        buildString(length) { repeat(length) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }

    /** Constant-time comparison so the token can't be guessed byte by byte via timing. */
    fun matches(expected: String, provided: String?): Boolean {
        if (provided == null) return false
        return MessageDigest.isEqual(expected.toByteArray(), provided.toByteArray())
    }
}

object Hashing {
    fun newDigest(): MessageDigest = MessageDigest.getInstance("SHA-256")

    fun sha256(input: InputStream): String = input.use {
        val md = newDigest()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = it.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
        md.digest().toHex()
    }

    fun sha256(file: File): String = sha256(file.inputStream())

    fun ByteArray.toHex(): String {
        val hex = "0123456789abcdef"
        val sb = StringBuilder(size * 2)
        for (b in this) {
            val v = b.toInt() and 0xff
            sb.append(hex[v ushr 4]).append(hex[v and 0x0f])
        }
        return sb.toString()
    }
}
