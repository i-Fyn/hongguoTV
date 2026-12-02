// SPDX-License-Identifier: GPL-3.0-only
// Ported from qq294716498/HongguoTV-Phone-TV-NoAds provider_hongguo_single_v5.go
// (2026-12 single-episode v5 playback signature).
package com.hongguotv.core

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.digests.SM3Digest
import org.bouncycastle.util.encoders.Base64

/** 单集 v5 播放接口的真实 X-Argus / X-Ladon 签名（与 medusa 无共用密钥）。 */
internal object SingleV5Signature {
    private fun md5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b)

    private fun sm3(b: ByteArray) =
        SM3Digest().run {
            update(b, 0, b.size)
            ByteArray(32).also { doFinal(it, 0) }
        }

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun Int.u() = this and 255

    private fun ByteArray.u(at: Int) = this[at].toInt() and 255

    private fun le64(n: Long) =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(n).array()

    private fun word(b: ByteArray, at: Int) =
        ByteBuffer.wrap(b, at, 8).order(ByteOrder.LITTLE_ENDIAN).long

    /** hongguoCommentPad：补足到 16 字节，填充值等于补齐长度。 */
    private fun pad(b: ByteArray) =
        b + ByteArray(16 - b.size % 16) { (16 - b.size % 16).toByte() }

    private fun ByteArrayOutputStream.varint(value: Long) {
        var n = value
        while (n ushr 7 != 0L) {
            write((n.toInt() and 127) or 128)
            n = n ushr 7
        }
        write(n.toInt())
    }

    private fun ByteArrayOutputStream.number(field: Int, value: Long) {
        varint((field.toLong() shl 3))
        varint(value)
    }

    private fun ByteArrayOutputStream.bytes(field: Int, value: ByteArray) {
        varint((field.toLong() shl 3) or 2)
        varint(value.size.toLong())
        write(value)
    }

    private fun ByteArrayOutputStream.text(field: Int, value: String) = bytes(field, value.toByteArray())

    fun argus(
        query: String,
        body: ByteArray,
        ts: Int,
        deviceId: String,
        iid: String,
        versionName: String,
        nonce: Int,
    ): String {
        val bodyHash = sm3(if (body.isEmpty()) ByteArray(16) else md5(body))
        val queryHash = if (query.isEmpty()) sm3(ByteArray(16)) else sm3(query.toByteArray())
        val counters =
            ByteArrayOutputStream().apply {
                number(1, 1)
                number(2, 1)
                number(3, 1)
                number(7, 0xc792ecccL)
            }.toByteArray()
        val device =
            ByteArrayOutputStream().apply {
                text(1, "NX551J")
                number(2, 8196)
                number(4, 0x80e0d800L)
            }.toByteArray()
        val message =
            ByteArrayOutputStream().apply {
                number(1, 1077940818L)
                number(2, 2)
                number(3, nonce.toLong() and 0xFFFFFFFFL)
                text(4, "8662")
                text(5, deviceId)
                text(6, "1611921764")
                text(7, versionName)
                text(8, "v04.04.05-ov-android")
                number(9, 134744640L)
                bytes(10, ByteArray(8))
                number(11, 0)
                number(12, ((ts shl 1).toLong() and 0xFFFFFFFFL))
                bytes(13, bodyHash.copyOf(6))
                bytes(14, queryHash.copyOf(6))
                bytes(15, counters)
                text(16, iid)
                text(20, "none")
                number(21, 738)
                bytes(23, device)
                number(25, 2)
            }.toByteArray()
        val rounds = LongArray(72)
        val key = hex("fc78e0a9657a0c748ce51559903ccf03510e51d3cff232d71343e88a321c5304")
        for (i in 0..3) rounds[i] = word(key, i * 8)
        for (i in 4..71) {
            var mixed = java.lang.Long.rotateRight(rounds[i - 1], 3) xor rounds[i - 3]
            mixed = mixed xor java.lang.Long.rotateRight(mixed, 1)
            rounds[i] =
                rounds[i - 4].inv() xor
                    mixed xor
                    ((0x3dc94c3a046d678bL ushr ((i - 4) % 62)) and 1L) xor
                    3L
        }
        val data = pad(message)
        for (at in data.indices step 16) {
            var left = word(data, at)
            var right = word(data, at + 8)
            for (round in rounds) {
                val next =
                    left xor
                        (java.lang.Long.rotateLeft(right, 1) and java.lang.Long.rotateLeft(right, 8)) xor
                        java.lang.Long.rotateLeft(right, 2) xor
                        round
                left = right
                right = next
            }
            le64(left).copyInto(data, at)
            le64(right).copyInto(data, at + 8)
        }
        val mask = hex("f2f7fcfff2f7fcff")
        val frame =
            ByteArrayOutputStream()
                .apply {
                    write(mask)
                    write(data)
                    write(hex("eafb2cfe8568519154"))
                }.toByteArray()
        for (i in mask.size until frame.size) frame[i] = (frame.u(i) xor mask.u(i % mask.size)).toByte()
        frame.reverse()
        val container = pad(frame + byteArrayOf(0x61, 0x6f))
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(hex("d31e3718288a1027baab59f146a09a9c"), "AES"),
            IvParameterSpec(hex("ea180a0336ed352fcd24e4d50018ae54")),
        )
        return Base64.toBase64String(byteArrayOf(0xf2.toByte(), 0x81.toByte()) + cipher.doFinal(container))
    }

    fun ladon(ts: Int, prefix: ByteArray): String {
        val ascii = md5(prefix + "8662".toByteArray()).joinToString("") { "%02x".format(it) }.toByteArray()
        val queue = java.util.ArrayDeque<Long>()
        queue.add(word(ascii, 16))
        queue.add(word(ascii, 24))
        var left = word(ascii, 0)
        var right = word(ascii, 8)
        val keys = LongArray(34)
        for (i in keys.indices) {
            keys[i] = left
            val next = (java.lang.Long.rotateRight(right, 8) + left) xor i.toLong()
            queue.add(next)
            left = next xor java.lang.Long.rotateLeft(left, 3)
            right = queue.removeFirst()
        }
        val data = pad("$ts-1611921764-8662".toByteArray())
        for (at in data.indices step 16) {
            var a = word(data, at)
            var b = word(data, at + 8)
            for (k in keys) {
                b = k xor (a + java.lang.Long.rotateRight(b, 8))
                a = b xor java.lang.Long.rotateLeft(a, 3)
            }
            le64(a).copyInto(data, at)
            le64(b).copyInto(data, at + 8)
        }
        return Base64.toBase64String(prefix + data)
    }
}
