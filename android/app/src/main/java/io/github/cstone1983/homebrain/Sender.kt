package io.github.cstone1983.homebrain

import org.json.JSONObject
import java.io.IOException

data class FlushResult(
    val sent: Int = 0,
    val left: Int = 0,
    val offline: Boolean = false,
    val failed: List<String> = emptyList(),
    val signInNeeded: Boolean = false,
)

/** Sends the [Outbox] to the server, oldest first. Stops at the first dropped connection (the
 *  rest waits for next time) and drops only items the server says it will never take. */
class Sender(private val api: Api, private val outbox: Outbox) {
    suspend fun flush(): FlushResult {
        var sent = 0
        var offline = false
        var signIn = false
        val failed = ArrayList<String>()
        for (item in outbox.items()) {
            try {
                if (item.s("kind") == "note") {
                    api.post("/entries/capture", JSONObject().put("text", item.s("text")).put("id", item.s("id")).put("source", "app"))
                } else {
                    val f = outbox.fileOf(item)
                    if (!f.exists()) {
                        outbox.remove(item.s("id"))
                        continue
                    }
                    val fields = mutableMapOf("caption" to item.s("caption"), "source" to "app")
                    if (item.s("field") in setOf("entry_id", "asset_id", "person_id")) fields[item.s("field")] = item.s("target")
                    api.upload(f, item.s("mime"), fields)
                }
                outbox.remove(item.s("id"))
                sent++
            } catch (e: SignInRequired) {
                signIn = true
                offline = true
                break
            } catch (e: ApiException) {
                if (e.code in 400..499 && e.code != 408 && e.code != 429) {
                    outbox.remove(item.s("id"))
                    failed.add("Home Brain refused a saved item: " + (e.message ?: "HTTP ${e.code}"))
                } else {
                    offline = true
                    break
                }
            } catch (e: IOException) {
                offline = true
                break
            }
        }
        return FlushResult(sent, outbox.size, offline, failed, signIn)
    }
}
