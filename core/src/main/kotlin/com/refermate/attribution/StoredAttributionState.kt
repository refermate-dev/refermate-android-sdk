package com.refermate.attribution

enum class RefermateCaptureMethod(val wireValue: String) {
    DEEP_LINK("deep_link"),
    PLAY_REFERRER("play_referrer"),
    IOS_SERVER_MATCH("ios_server_match"),
    IOS_PASTE_CONTROL("ios_paste_control");

    companion object {
        fun fromWireValue(value: String?): RefermateCaptureMethod? =
            entries.firstOrNull { it.wireValue == value }
    }
}

enum class RefermateMatchConfidence(val wireValue: String) {
    DETERMINISTIC("deterministic"),
    PROBABILISTIC("probabilistic");

    companion object {
        fun fromWireValue(value: String?): RefermateMatchConfidence? =
            entries.firstOrNull { it.wireValue == value }
    }
}

data class StoredAttributionState(
    val click: String? = null,
    val captureMethod: RefermateCaptureMethod? = null,
    val matchConfidence: RefermateMatchConfidence? = null,
    val installTimeMs: Long? = null,
    val iosDeferredChecked: Boolean = false,
    val iosProbabilisticChecked: Boolean = false,
    val playChecked: Boolean = false,
) {
    fun encode(): String {
        val entries = LinkedHashMap<String, Any?>()
        entries["click"] = click
        if (!click.isNullOrEmpty()) {
            captureMethod?.let { entries["captureMethod"] = it.wireValue }
            matchConfidence?.let { entries["matchConfidence"] = it.wireValue }
        }
        installTimeMs?.let { entries["installTimeMs"] = it }
        entries["iosDeferredChecked"] = iosDeferredChecked
        entries["iosProbabilisticChecked"] = iosProbabilisticChecked
        entries["playChecked"] = playChecked
        return FlatJsonCodec.encodeFlatObject(entries)
    }

    companion object {
        val EMPTY = StoredAttributionState()

        fun decode(raw: String?, allowTest: Boolean = true): StoredAttributionState {
            if (raw.isNullOrBlank()) return EMPTY
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return EMPTY

            val bare = RefermateClickParser.parseClickId(trimmed, allowTest)
            if (bare != null) {
                return StoredAttributionState(
                    click = bare,
                    captureMethod = RefermateCaptureMethod.DEEP_LINK,
                    matchConfidence = RefermateMatchConfidence.DETERMINISTIC,
                    installTimeMs = null,
                    iosDeferredChecked = true,
                    iosProbabilisticChecked = true,
                    playChecked = false,
                )
            }

            val obj = FlatJsonCodec.decodeFlatObject(trimmed) ?: return EMPTY
            val click = RefermateClickParser.parseClickId(obj["click"] as? String, allowTest)
            val playChecked = obj["playChecked"] as? Boolean ?: false
            val iosDeferredChecked = obj["iosDeferredChecked"] as? Boolean ?: true
            val iosProbabilisticChecked = obj["iosProbabilisticChecked"] as? Boolean ?: true

            val captureMethod = if (click != null) {
                RefermateCaptureMethod.fromWireValue(obj["captureMethod"] as? String)
            } else {
                null
            }

            val matchConfidence = if (click != null) {
                RefermateMatchConfidence.fromWireValue(obj["matchConfidence"] as? String)
                    ?: if (captureMethod == RefermateCaptureMethod.IOS_SERVER_MATCH) {
                        RefermateMatchConfidence.PROBABILISTIC
                    } else {
                        RefermateMatchConfidence.DETERMINISTIC
                    }
            } else {
                null
            }

            val installTimeMs = when (val n = obj["installTimeMs"]) {
                is Long -> n.takeIf { it > 0L }
                is Double -> n.takeIf { it.isFinite() && it > 0.0 }?.toLong()
                else -> null
            }

            return StoredAttributionState(
                click = click,
                captureMethod = captureMethod,
                matchConfidence = matchConfidence,
                installTimeMs = installTimeMs,
                iosDeferredChecked = iosDeferredChecked,
                iosProbabilisticChecked = iosProbabilisticChecked,
                playChecked = playChecked,
            )
        }
    }
}
