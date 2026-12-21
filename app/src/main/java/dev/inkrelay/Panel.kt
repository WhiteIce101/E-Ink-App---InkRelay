package dev.inkrelay

class Panel(private val exchange: (ByteArray) -> ByteArray) {
    companion object {
        const val WIDTH = 264
        const val HEIGHT = 176
        const val SIZE = WIDTH * HEIGHT / 8
        const val COUNT = (SIZE + 59) / 60

        fun frame(image: ByteArray, index: Int): ByteArray {
            require(image.size == SIZE && index in 0 until COUNT)
            val start = index * 60
            val length = minOf(60, SIZE - start)
            // B1 is the RF TxRU command. UART begins at 2E.
            val bytes = ByteArray(length + 5)
            bytes[0] = 0xB1.toByte()
            bytes[1] = 0x2E
            bytes[2] = length.toByte()
            bytes[3] = index.toByte()
            image.copyInto(bytes, 4, start, start + length)
            var xor = length xor index
            for (i in 4 until bytes.lastIndex) xor = xor xor bytes[i].toInt()
            bytes[bytes.lastIndex] = xor.toByte()
            return bytes
        }
    }

    private fun command(vararg bytes: Int): ByteArray {
        val result = exchange(ByteArray(bytes.size) { bytes[it].toByte() })
        check(result.isNotEmpty()) { "SIC4310 沒有回應" }
        return result
    }

    private fun read(register: Int): Int {
        val reply = command(0xB5, register)
        check(reply.size >= 2) { "讀取暫存器 %02X 失敗".format(register) }
        return reply[1].toInt() and 255
    }

    private fun write(register: Int, value: Int) {
        val status = command(0xB6, register, value).first().toInt() and 255
        check(status == 0x1A || status == 0x0A) { "寫入 %02X 回應 %02X".format(register, status) }
    }

    fun send(image: ByteArray, update: (Int, String) -> Unit) {
        require(image.size == SIZE)
        update(0, "檢查面板電源")
        read(1)
        command(0xB4, 255)
        val direction = read(8) and 0xFE
        val mode = read(9) and 0xFE
        val output = read(10)
        write(8, direction)
        write(9, mode)
        write(14, 1)
        write(13, 1)
        val deadline = System.nanoTime() + 8_000_000_000L
        while (read(1) and 0x10 == 0) {
            check(System.nanoTime() < deadline) { "電源未就緒，請調整手機位置" }
        }
        command(0xB4, 255)
        // GPIO3 wakes the STM8. GPIO7 is the MCU's ready signal.
        fun wake(dir: Int, gpioMode: Int) {
            write(8, dir or 8)
            write(9, gpioMode and 0xF7)
            write(10, output or 8)
            write(10, output and 0xF7)
            write(8, dir and 0xF7)
            write(9, gpioMode and 0xF7)
        }
        update(0, "喚醒 STM8")
        val oldTime = read(3)
        write(3, 8)
        wake(direction, mode)
        wake(direction, mode)
        val id = command(0xB3, 0x13)
        if (oldTime != 8) write(3, oldTime)
        check(id.size >= 2 && id.last().toInt() == 0x31) {
            "STM8 ID 預期 31，收到 " + id.joinToString(" ") { "%02X".format(it) }
        }
        write(8, direction and 0x76)
        write(9, mode and 0x76)
        wake(direction and 0x76, mode and 0x76)
        for (index in 0 until COUNT) {
            val limit = if (index == 2) 1000 else 100
            var polls = 0
            while (read(11) and 0x80 == 0) {
                check(++polls <= limit) { "第 ${index + 1} 包等待 GPIO7 逾時" }
                Thread.sleep(5)
            }
            var retries = 0
            while (true) {
                val response = exchange(frame(image, index))
                val status = response.firstOrNull()?.toInt()?.and(255)
                if (status == 0x1A || status == 0x0A) break

                // 收到 0x90 等 XVDD_DROP (bit 4) 時，清除旗標並等待電源恢復後重試
                if (status != null && (status and 0x10) != 0 && ++retries <= 5) {
                    command(0xB4, 255) // Clear_Flag
                    val waitEnd = System.nanoTime() + 1_000_000_000L
                    while (read(1) and 0x10 == 0 && System.nanoTime() < waitEnd) {
                        Thread.sleep(10)
                    }
                    continuend
                }
            check(status == 0x1A || status == 0x0A) {
                "第 ${index + 1} 包回應 " + response.joinToString(" ") { "%02X".format(it) }
            }
            update(index + 1, "傳送中，請保持手機貼近線圈")
        }
    }
}
