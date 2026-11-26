package vn.bridgenotibank.prototype
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object CloudProvision {
    fun deploy(app: BridgeApp, account: String, token: String, name: String, dbId: String, variant: String, priority: String, testApi: Boolean, realtime: Boolean) {
        require(account.matches(Regex("[a-f0-9]{32}")) && dbId.matches(Regex("[a-f0-9-]{36}")))
        val base = "https://api.cloudflare.com/client/v4/accounts/$account"
        val marker = "$account/$name/$dbId"
        var page = 1; var exists = false; var pages: Int
        do {
            val response = CloudApi.request("$base/workers/scripts?per_page=20&page=$page", token)
            val scripts = response.getJSONArray("result")
            exists = exists || (0 until scripts.length()).any { scripts.getJSONObject(it).optString("id") == name }
            val reportedPages = response.optJSONObject("result_info")?.optInt("total_pages", 0) ?: 0
            pages = maxOf(reportedPages, if (scripts.length() == 20) page + 1 else page)
            page++
            require(page <= 1000) { "Too many existing Workers to verify safe creation." }
        } while (page <= pages)
        app.settings.edit().putString("createdD1", "$account/$dbId").commit()
        require(!exists || app.settings.getString("createdWorker", "") == marker)
        val queryUrl = "$base/d1/database/$dbId/query"
        fun sql(value: String): JSONObject = CloudApi.request(queryUrl, token, "POST", JSONObject().put("sql", value)).also { check(it.getBoolean("success")) }
        // Recover a partially applied schema without re-running an ALTER that already succeeded.
        for (migration in listOf("0001_phase0.sql", "0002_production.sql")) {
            val content = app.assets.open("backend/$migration").bufferedReader().use { it.readText() }
            for (statement in content.split(';').map { it.trim() }.filter { it.isNotEmpty() }) {
                val alter = Regex("ALTER TABLE (\\w+) ADD COLUMN (\\w+)").find(statement)
                if (alter != null) {
                    val rows = sql("PRAGMA table_info(${alter.groupValues[1]})").getJSONArray("result").getJSONObject(0).getJSONArray("results")
                    if ((0 until rows.length()).any { rows.getJSONObject(it).getString("name") == alter.groupValues[2] }) continue
                }
                val idempotent = statement.replace(Regex("CREATE TABLE (?!IF NOT EXISTS)"), "CREATE TABLE IF NOT EXISTS ").replace(Regex("CREATE INDEX (?!IF NOT EXISTS)"), "CREATE INDEX IF NOT EXISTS ")
                sql(idempotent)
            }
        }
        val boundary = "bridge-" + java.util.UUID.randomUUID().toString()
        val output = java.io.ByteArrayOutputStream()
        fun part(partName: String, content: String, filename: String? = null) {
            output.write("--$boundary\r\nContent-Disposition: form-data; name=\"$partName\"${if (filename == null) "" else "; filename=\"$filename\""}\r\nContent-Type: ${if (filename == null) "application/json" else "application/javascript+module"}\r\n\r\n".toByteArray())
            output.write(content.toByteArray()); output.write("\r\n".toByteArray())
        }
        part("metadata", JSONObject().put("main_module", "worker.mjs").put("compatibility_date", "2026-11-01")
            .put("bindings", JSONArray().put(JSONObject().put("type", "d1").put("name", "DB").put("id", dbId)))
            .put("observability", JSONObject().put("enabled", false)).toString())
        for (module in listOf("worker.mjs", "common.mjs", "delivery.mjs", "push.mjs", "archive.mjs", "telegram.mjs")) part(module, app.assets.open("backend/$module").bufferedReader().use { it.readText() }, module)
        output.write("--$boundary--\r\n".toByteArray()); require(output.size() <= 256 * 1024)
        val connection = URL("$base/workers/scripts/$name").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "PUT"; connection.doOutput = true; connection.useCaches = false; connection.instanceFollowRedirects = false
            connection.connectTimeout = 10000; connection.readTimeout = 20000
            connection.setRequestProperty("Authorization", "Bearer $token"); connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            connection.setFixedLengthStreamingMode(output.size()); connection.outputStream.use { output.writeTo(it) }
            check(connection.responseCode in 200..299)
            check(JSONObject(String(connection.inputStream.use { it.readBytesBounded(32768) }, Charsets.UTF_8)).getBoolean("success"))
        } finally { connection.disconnect() }
        app.settings.edit().putString("createdWorker", marker)
            .putString("pushVariant", variant).putString("pushPriority", priority)
            .putBoolean("allowTestApi", testApi).putBoolean("telegramRealtime", realtime).commit()
        // Cron schedule and workers.dev route APIs use different body shapes; set via bounded JSON request helper.
        CloudApi.request("$base/workers/scripts/$name/subdomain", token, "POST", JSONObject().put("enabled", true))
        CloudApi.requestArray("$base/workers/scripts/$name/schedules", token, "PUT", JSONArray().put(JSONObject().put("cron", "*/5 * * * *")))
    }
}
