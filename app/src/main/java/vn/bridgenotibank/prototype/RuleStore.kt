package vn.bridgenotibank.prototype
import org.json.JSONArray
import org.json.JSONObject

object RuleStore {
    fun decode(raw: String): List<BankRule> {
        require(raw.toByteArray().size <= 32768)
        val array = JSONArray(raw); require(array.length() <= 16)
        return (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            require(o.keys().asSequence().all { it in listOf("package", "bank", "pattern", "currency", "scale", "direction", "grouping", "decimal") })
            BankRule(o.getString("package"), o.getString("bank"), o.getString("pattern"), o.getString("currency"), o.getInt("scale"), o.getString("direction"), o.optString("grouping", ","), o.optString("decimal", ".")).also { BankParser.validate(it) }
        }
    }
    fun load(app: BridgeApp) = decode(app.settings.getString("rules", "[]")!!)
    fun core(event: BridgeEvent) = JSONObject(EventCodec.encode(event)).apply { remove("acceptedAt"); remove("replay") }
}
