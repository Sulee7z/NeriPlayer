package moe.ouom.neriplayer.platform.customsource

import java.security.MessageDigest
import java.util.Base64
import java.util.Locale

/** LX Mobile tx/utils/crypto.js zzcSign. */
internal fun lxTencentSearchSign(body: String): String {
    val bytes = MessageDigest.getInstance("SHA-1").digest(body.toByteArray(Charsets.UTF_8))
    val hash = bytes.joinToString("") { "%02X".format(it) }
    fun pick(indexes: List<Int>) = indexes.mapNotNull { hash.getOrNull(it) }.joinToString("")
    val scramble = listOf(89, 39, 179, 150, 218, 82, 58, 252, 177, 52, 186, 123, 120, 64, 242, 133, 143, 161, 121, 179)
    val encoded = Base64.getEncoder().encodeToString(ByteArray(20) { (scramble[it] xor (bytes[it].toInt() and 255)).toByte() })
        .replace(Regex("[/+=]"), "")
    return ("zzc" + pick(listOf(23, 14, 6, 36, 16, 40, 7, 19)) + encoded +
        pick(listOf(16, 1, 32, 12, 19, 27, 8, 5))).lowercase(Locale.ROOT)
}
