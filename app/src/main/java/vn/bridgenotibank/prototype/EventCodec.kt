package vn.bridgenotibank.prototype

import org.json.JSONObject

/** Bounded strict input; unknown fields cannot become arbitrary displayed notification text. */
object EventCodec {
    private val fields = setOf("eventId", "bankLabel", "amountMinor", "currency", "scale", "direction", "acceptedAt", "replay")
    fun decode(text: String): BridgeEvent {
        require(text.toByteArray(Charsets.UTF_8).size <= 2048)
        val value = JSONObject(text)
        require(value.keys().asSequence().all { it in fields })
        val event = BridgeEvent(
            value.getString("eventId"), value.getString("bankLabel"),
            value.getString("amountMinor").toLong(), value.getString("currency"),
            value.getInt("scale"), value.getString("direction"),
            value.getLong("acceptedAt"), value.optBoolean("replay", false),
        )
        require(event.isValid())
        return event
    }
    fun encode(event: BridgeEvent): String = JSONObject().apply {
        put("eventId", event.eventId); put("bankLabel", event.bankLabel)
        put("amountMinor", event.amountMinor.toString()); put("currency", event.currency)
        put("scale", event.scale); put("direction", event.direction)
        put("acceptedAt", event.acceptedAt); put("replay", event.replay)
    }.toString()
}
