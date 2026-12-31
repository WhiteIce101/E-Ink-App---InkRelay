package dev.inkrelay

import android.nfc.tech.NfcA

internal object PanelEeprom {
    private const val LOG_PAGE = 0x33
    private const val PAGE_SIZE = 4
    private const val USER_START = 0x04 * PAGE_SIZE
    private const val LOG_START = LOG_PAGE * PAGE_SIZE
    private val signature = byteArrayOf(0x49, 0x52)

    fun read(link: NfcA): ByteArray {
        // Type 2 READ returns four consecutive pages.
        val memory = ByteArray((LOG_PAGE + 1) * PAGE_SIZE)
        for (page in 0..LOG_PAGE step 4) {
            val reply = link.transceive(byteArrayOf(0x30, page.toByte()))
            check(reply.size == 16) { "EEPROM 第 %02X 頁讀取失敗".format(page) }
            reply.copyInto(memory, page * PAGE_SIZE)
        }
        return memory
    }

    private fun hasLog(memory: ByteArray) =
        memory[LOG_START] == signature[0] && memory[LOG_START + 1] == signature[1] &&
            (memory[LOG_START + 2].toInt() and 0xE0) == 0 &&
            (memory[LOG_START + 3].toInt() and 0xE0) == 0

    fun canSave(memory: ByteArray) =
        // Require unformatted memory and no other user data. Never touch OTP, lock or configuration pages.
        memory.sliceArray(0x03 * PAGE_SIZE until LOG_START).all { it == 0.toByte() } &&
            (hasLog(memory) || memory.copyOfRange(LOG_START, memory.size).all { it == 0.toByte() })

    fun save(link: NfcA, memory: ByteArray, first: Int, last: Int): ByteArray {
        check(canSave(memory)) { "EEPROM 已有其他資料或格式，無法寫入紀錄。" }
        val payload = signature + byteArrayOf((first and 0x1F).toByte(), (last and 0x1F).toByte())
        if (memory.copyOfRange(LOG_START, memory.size).contentEquals(payload)) return memory
        val reply = link.transceive(byteArrayOf(0xA2.toByte(), LOG_PAGE.toByte()) + payload)
        check(reply.size == 1 && reply[0].toInt() == 0x0A) { "EEPROM 寫入未獲確認" }
        val verified = read(link)
        check(verified.copyOfRange(LOG_START, verified.size).contentEquals(payload)) {
            "EEPROM 寫入驗證失敗"
        }
        return verified
    }

    fun describe(memory: ByteArray): String {
        val summary = if (hasLog(memory)) {
            "InkRelay 電源紀錄：首次 %02X，最後 %02X".format(
                memory[LOG_START + 2], memory[LOG_START + 3],
            )
        } else {
            "沒有 InkRelay 電源紀錄。"
        }
        val pages = memory.asList().chunked(PAGE_SIZE).mapIndexed { page, bytes ->
            "%02X  %s".format(page, bytes.joinToString(" ") { "%02X".format(it) })
        }
        return (listOf(summary, "", "頁面  資料（hex）") + pages).joinToString("\n")
    }
}
