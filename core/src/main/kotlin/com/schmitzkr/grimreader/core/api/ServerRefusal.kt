package com.schmitzkr.grimreader.core.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * True when an error answer came from Grimmory itself rather than from
 * something in front of it, such as a VPN gateway or a login proxy that
 * answers while the server is out of reach. Grimmory's errors are JSON
 * carrying the `status` they were sent with and a `timestamp`.
 */
internal fun isServerRefusal(status: Int, body: String?): Boolean {
    val error = runCatching { Json.parseToJsonElement(body.orEmpty()) as? JsonObject }.getOrNull() ?: return false
    return (error["status"] as? JsonPrimitive)?.intOrNull == status && "timestamp" in error
}
