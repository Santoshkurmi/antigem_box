package ai.antigem.box.mcp.automation

import android.os.Parcel
import org.json.JSONObject

/**
 * Host-process Binder caller for sending automation commands to a running cloned app (`:p0..:p49`).
 */
object AutomationChannelClient {

    fun call(
        channel: ActiveAppChannel,
        txCode: Int,
        args: JSONObject = JSONObject(),
    ): JSONObject {
        if (!channel.binder.isBinderAlive) {
            return JSONObject().put("ok", false).put("error", "Cloned app ${channel.packageName} (Space ${channel.spaceId}) is no longer running.")
        }
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(AutomationProtocol.DESCRIPTOR)
            data.writeString(args.toString())
            val ok = channel.binder.transact(txCode, data, reply, 0)
            if (!ok) {
                JSONObject().put("ok", false).put("error", "Binder transact returned false")
            } else {
                reply.readException()
                val raw = reply.readString().orEmpty()
                if (raw.isBlank()) JSONObject().put("ok", false).put("error", "Empty response")
                else JSONObject(raw)
            }
        } catch (t: Throwable) {
            JSONObject().put("ok", false).put("error", "${t.javaClass.simpleName}: ${t.message}")
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}
