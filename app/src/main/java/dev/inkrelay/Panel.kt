package dev.inkrelay

class Panel(
    private val log: (String) -> Unit = {},
    private val onPowerStatus: (Int) -> Unit = {},
    private val exchange: (ByteArray) -> ByteArray,
) {
    companion object {
        const val WIDTH = 264
        const val HEIGHT = 176
        const val SIZE = WIDTH * HEIGHT / 8
        const val COUNT = (SIZE + 59) / 60
        const val CMD_EINK = 0x2E
        private const val CMD_EINK_RESTART = 0x32
        const val CMD_CHECKIN_MODE = 0x30
        const val MAX_CHECKIN_BYTES = 32
        val POWER_THRESHOLDS_UA = listOf(500, 1250, 2500, 5000)

        fun frame(image: ByteArray, index: Int): ByteArray {
            require(image.size == SIZE && index in 0 until COUNT)
            val start = index * 60
            val length = minOf(60, SIZE - start)
            // B1 is the RF TxRU command. UART begins at 2E.
            val bytes = ByteArray(length + 5)
            bytes[0] = 0xB1.toByte()
            bytes[1] = CMD_EINK.toByte()
            bytes[2] = length.toByte()
            bytes[3] = index.toByte()
            image.copyInto(bytes, 4, start, start + length)
            var xor = length xor index
            for (i in 4 until bytes.lastIndex) xor = xor xor bytes[i].toInt()
            bytes[bytes.lastIndex] = xor.toByte()
            return bytes
        }

        fun checkInFrame(payload: ByteArray, type: Int = 0x01): ByteArray {
            require(payload.size in 1..MAX_CHECKIN_BYTES) {
                "名稱長度需為 1–$MAX_CHECKIN_BYTES bytes"
            }
            val length = payload.size
            // [B1] [30] [length] [type] [payload...] [xor]
            val bytes = ByteArray(length + 5)
            bytes[0] = 0xB1.toByte()
            bytes[1] = CMD_CHECKIN_MODE.toByte()
            bytes[2] = length.toByte()
            bytes[3] = (type and 0xFF).toByte()
            payload.copyInto(bytes, 4)
            var xor = length xor (type and 0xFF)
            for (i in 4 until bytes.lastIndex) xor = xor xor (bytes[i].toInt() and 0xFF)
            bytes[bytes.lastIndex] = xor.toByte()
            return bytes
        }
    }

    private fun command(vararg bytes: Int): ByteArray {
        val result = exchange(ByteArray(bytes.size) { bytes[it].toByte() })
        if (bytes[0] == 0xB5 && bytes[1] == 1) {
            lastPowerSampleNs = System.nanoTime()
            log("Power_Status reply=${hex(result)}")
            if (result.size >= 2) onPowerStatus(result[1].toInt() and 255)
        }
        check(result.isNotEmpty()) { "SIC4310 沒有回應" }
        return result
    }

    private fun hex(bytes: ByteArray) =
        bytes.joinToString(" ") { "%02X".format(it) }.ifEmpty { "(empty)" }

    private fun read(register: Int): Int {
        val reply = command(0xB5, register)
        check(reply.size >= 2) { "讀取暫存器 %02X 失敗".format(register) }
        return reply[1].toInt() and 255
    }

    private fun write(register: Int, value: Int) {
        val status = command(0xB6, register, value).first().toInt() and 255
        // Power warnings may accompany a successful register write.
        check(isAck(status) || (isPowerFault(status) && read(register) == value)) {
            "寫入 %02X 回應 %02X".format(register, status)
        }
    }

    private fun isAck(status: Int) = status == 0x1A || status == 0x0A

    private fun isPowerFault(status: Int) =
        status and 0x80 != 0 && status and 0x47 == 0 && status and 0x38 != 0

    private var lastPowerSampleNs: Long? = null

    private fun samplePower(force: Boolean = false) {
        val now = System.nanoTime()
        val previous = lastPowerSampleNs
        if (force || previous == null || now - previous >= 100_000_000L) {
            lastPowerSampleNs = now
            runCatching { read(1) }.onFailure { log("Power_Status sample failed: ${it.message}") }
        }
    }

    private class CommandAckException(message: String) : IllegalStateException(message)

    private fun waitForCommandAck(expectedAck: Int, label: String, timeoutMs: Long = 10_000) {
        // TxRU only confirms receipt by the SIC4310. The STM8 replies with
        // expectedAck after processing the packet (or 1F on error/checksum mismatch).
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            samplePower()
            val reply = command(0xB2, 0)
            val status = reply[0].toInt() and 255
            if (!isAck(status) && (status and 0x80 == 0 || status and 0x45 != 0)) {
                log("$label RxRU error=${hex(reply)}")
                throw CommandAckException("$label MCU 回應錯誤 %02X".format(status))
            }
            if (status and 0x80 == 0 || status and 2 == 0) {
                val data = reply.drop(1).map { it.toInt() and 255 }
                if (0x1F in data || expectedAck in data) {
                    log("$label STM8 reply=${hex(reply)}")
                    if (0x1F in data) throw CommandAckException("$label MCU 校驗失敗")
                    return
                }
            }
            if (status and 0x80 != 0 && status and 0x38 != 0) {
                log("$label RxRU power warning=${hex(reply)}")
                command(0xB4, 0x38)
            }
            if (System.nanoTime() >= deadline) {
                throw CommandAckException("$label MCU 未確認")
            }
            Thread.sleep(5)
        }
    }

    private fun preparePanel(powerLevel: Int?, update: (Int, String) -> Unit) {
        read(1)
        command(0xB4, 255)
        val direction = read(8) and 0xFE
        val mode = read(9) and 0xFE
        val output = read(10)
        write(8, direction)
        write(9, mode)
        write(14, 1)
        runCatching { read(0x0D) }.onSuccess { config ->
            val level = (config shr 4) and 0x03
            val bits = level.toString(2).padStart(2, '0')
            val thresholdUa = POWER_THRESHOLDS_UA[level]
            val powerCheckEnabled = config and 0x04 != 0
            log("Peripheral_Config before LDO setup=%02X PW_LV=%s threshold=%d µA PWCHK_EN=%d"
                .format(config, bits, thresholdUa, if (powerCheckEnabled) 1 else 0))
        }.onFailure { error ->
            log("Peripheral_Config read failed: ${error.javaClass.simpleName}: ${error.message}")
        }
        if (powerLevel == null) {
            write(0x0D, 1)
        } else {
            // Turn the LDO off before testing a fresh startup with power qualification enabled.
            val config = (powerLevel shl 4) or 0x05
            log("PW_LV test requested level=${powerLevel.toString(2).padStart(2, '0')} " +
                "threshold=${POWER_THRESHOLDS_UA[powerLevel]} uA")
            write(0x0D, config)
            write(0x0D, config or 0x02)
            val verified = read(0x0D)
            log("PW_LV test Peripheral_Config readback=%02X".format(verified))
            check((verified and 0x37) == (config or 0x02)) { "PW_LV 測試設定未生效" }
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
        val id = try {
            wake(direction, mode)
            Thread.sleep(30)
            wake(direction, mode)
            Thread.sleep(30)
            var reply = command(0xB3, 0x13)
            repeat(2) {
                if (reply.size >= 2 && reply.last().toInt() == 0x31) return@repeat
                Thread.sleep(30)
                wake(direction, mode)
                Thread.sleep(30)
                reply = command(0xB3, 0x13)
            }
            reply
        } finally {
            if (oldTime != 8) write(3, oldTime)
        }
        check(id.size >= 2 && id.last().toInt() == 0x31) {
            "STM8 ID 預期 31，收到 " + id.joinToString(" ") { "%02X".format(it) }
        }
        write(8, direction and 0x76)
        write(9, mode and 0x76)
        wake(direction and 0x76, mode and 0x76)
        log("STM8 ID 已確認，準備等待 GPIO7")
        samplePower(force = true)
    }

    fun sendCheckIn(payload: ByteArray, type: Int = 0x01, update: (String) -> Unit) {
        val frameBytes = checkInFrame(payload, type)
        preparePanel(null) { _, message -> update(message) }
        var polls = 0
        while (read(11) and 0x80 == 0) {
            check(++polls <= 100) { "簽到等待 GPIO7 逾時" }
            samplePower()
            Thread.sleep(5)
        }
        log("checkin TxRU send len=${payload.size} type=%02X".format(type and 0xFF))
        val response = exchange(frameBytes)
        log("checkin TxRU reply=${hex(response)}")
        val status = response.firstOrNull()?.toInt()?.and(255)
        check(status != null && (isAck(status) || isPowerFault(status))) {
            "簽到回應 " + response.joinToString(" ") { "%02X".format(it) }
        }
        waitForCommandAck(CMD_CHECKIN_MODE, "checkin")
        samplePower(force = true)
        update("簽到已確認，STM8 正在傳送至 STM32")
    }

    fun send(image: ByteArray, powerLevel: Int? = null, update: (Int, String) -> Unit) {
        require(image.size == SIZE)
        require(powerLevel == null || powerLevel in POWER_THRESHOLDS_UA.indices)
        preparePanel(powerLevel, update)
        try {
            sendImagePackets(image, update)
        } catch (error: CommandAckException) {
            log("重新傳送影像：${error.message}")
            update(0, "等待 NFC 供電恢復")
            val deadline = System.nanoTime() + 3_000_000_000L
            var readySince: Long? = null
            while (true) {
                val ready = read(1) and 0x0C == 0x0C
                val now = System.nanoTime()
                readySince = if (ready) readySince ?: now else null
                if (readySince != null && now - readySince >= 200_000_000L) break
                check(now < deadline) { "NFC 供電未恢復，請重新貼近後再試" }
                Thread.sleep(25)
            }
            preparePanel(powerLevel, update)
            val reply = command(0xB1, CMD_EINK_RESTART)
            val status = reply[0].toInt() and 255
            check(isAck(status) || isPowerFault(status)) {
                "STM8 重啟刷新指令失敗：${hex(reply)}"
            }
            waitForCommandAck(CMD_EINK_RESTART, "restart")
            sendImagePackets(image, update)
        }
    }

    private fun sendImagePackets(image: ByteArray, update: (Int, String) -> Unit) {
        var previousSendNs = 0L
        for (index in 0 until COUNT) {
            val packetNumber = index + 1
            val label = "packet=$packetNumber/$COUNT"
            val limit = if (index == 2) 1000 else 100
            var polls = 0
            while (read(11) and 0x80 == 0) {
                if (++polls >= limit) {
                    throw CommandAckException("$label 等待 GPIO7 逾時")
                }
                samplePower()
                Thread.sleep(5)
            }
            samplePower()
            val sentAt = System.nanoTime()
            val gap = if (index == 0) "first" else "${(sentAt - previousSendNs) / 1_000_000L}ms"
            previousSendNs = sentAt
            log("$label TxRU send gap=$gap")
            val response = exchange(frame(image, index))
            log("$label TxRU reply=${hex(response)}")
            val status = response.firstOrNull()?.toInt()?.and(255)
            val isFinalPacket = index == COUNT - 1
            try {
                if (status == null || (!isAck(status) && !isPowerFault(status))) {
                    throw CommandAckException("$label TxRU 回應錯誤 ${hex(response)}")
                }
                if (isFinalPacket) {
                    log("UART handoff checkpoint: waiting for final STM8 NFC ACK ($label)")
                }
                // Startup includes a screen clear before the first ACK. Give
                // early packets and the final panel shutdown time to complete.
                val timeoutMs = if (packetNumber <= 3 || isFinalPacket) 10_000L else 500L
                waitForCommandAck(CMD_EINK, label, timeoutMs)
            } catch (error: CommandAckException) {
                if (isFinalPacket) {
                    // A lost final ACK may follow an already completed refresh and UART handoff.
                    throw IllegalStateException("最後一包未確認，請先確認面板畫面", error)
                }
                throw error
            }
            if (isFinalPacket) {
                val elapsedMs = (System.nanoTime() - sentAt) / 1_000_000L
                log("UART handoff checkpoint: final STM8 NFC ACK received after ${elapsedMs}ms (packet=$COUNT/$COUNT)")
                samplePower(force = true)
                log("UART handoff check: with DONE-enabled STM8 firmware, check MB1779B LD2 or ChirpStack for DONE")
            }
            update(packetNumber, "傳送中，請保持手機貼近線圈")
        }
    }
}
