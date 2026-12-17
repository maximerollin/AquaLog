package com.maximerollin.aqualog

import com.maximerollin.aqualog.shared.CloudAuthenticationExpiredException
import com.maximerollin.aqualog.shared.SyncConflictException
import com.maximerollin.aqualog.shared.SyncNetworkException
import com.maximerollin.aqualog.shared.SyncServerException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * One signed-in request to Supabase. An error says the HTTP status and nothing of the request or its answer: either can
 * hold an invitation token or what someone recorded.
 */
internal class SupabaseRest(private val configuration: SupabaseConfiguration) {
    fun request(
        path: String,
        method: String,
        accessToken: String,
        body: String? = null,
        prefer: String? = null,
    ): String {
        val connection = URL("${configuration.projectUrl}$path").openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = method
            connection.connectTimeout = 20_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("apikey", configuration.anonymousKey)
            connection.setRequestProperty("Authorization", "Bearer $accessToken")
            prefer?.let { connection.setRequestProperty("Prefer", it) }
            if (body != null) {
                connection.setRequestProperty("Content-Type", "application/json")
                connection.doOutput = true
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            val status = connection.responseCode
            val response = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            if (status == HttpURLConnection.HTTP_UNAUTHORIZED) throw CloudAuthenticationExpiredException()
            if (status == HttpURLConnection.HTTP_CONFLICT) {
                throw SyncConflictException("Supabase rejected a concurrent write (HTTP $status)")
            }
            if (status !in 200..299) throw SyncServerException("Supabase sync failed (HTTP $status)", status)
            response
        } catch (network: IOException) {
            throw SyncNetworkException(network.message?.take(160) ?: "Network request failed")
        } finally {
            connection.disconnect()
        }
    }
}
