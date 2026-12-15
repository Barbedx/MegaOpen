package ua.megaopen.companion.diag

import ua.megaopen.companion.link.HttpWire

/**
 * The board's side of an HTTP call over the link, injectable for the tests: one request to
 * [path]; [body] (JSON) for a POST, null for a GET. The app's one (App.kt) adds `X-MegaOpen: 1`
 * and goes over the board link.
 */
fun interface BoardCall {
    suspend fun call(method: String, path: String, body: String?): HttpWire.Response
}
