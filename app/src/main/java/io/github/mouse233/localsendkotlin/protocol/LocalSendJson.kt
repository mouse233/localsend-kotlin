package io.github.mouse233.localsendkotlin.protocol

import kotlinx.serialization.json.Json

/** Accept extensions from peers and keep the JSON shape used by older clients and saved devices. */
internal val localSendJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}
