package ru.rainedev.sirinmusic.data

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Постраничные запросы библиотеки и удаление из очереди: формат ответов
 * сниман с живого сервера (/api/library отдаёт массив + X-Total-Count,
 * /api/artists и /api/albums — {…, "total"}, DELETE /api/session/queue —
 * playResponse). Fixture-сервер, как в прежнем CatalogRepositoryTest.
 */
class MusikApiPagesTest : ru.rainedev.sirinmusic.LocalizedTest() {
    private class Fixture(val server: HttpServer, val api: MusikApi, val queries: MutableMap<String, String> = mutableMapOf()) {
        fun stop() {
            server.stop(0)
            api.client.connectionPool.evictAll()
            api.client.dispatcher.executorService.shutdown()
        }
    }

    private fun fixture(vararg routes: Pair<String, (String?) -> Pair<Int, Pair<Map<String, String>, String>>>): Fixture {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        val queries = mutableMapOf<String, String>()
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            queries[path] = exchange.requestURI.query.orEmpty()
            val route = routes.firstOrNull { it.first == path }?.second
            val (status, headersAndBody) = route?.invoke(exchange.requestURI.query)
                ?: (404 to (emptyMap<String, String>() to "{}"))
            val (headers, body) = headersAndBody
            headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        val api = MusikApi(ServerConnection("http://127.0.0.1:${server.address.port}", "fixture", "client"))
        return Fixture(server, api, queries)
    }

    @Test fun libraryPageReadsTracksAndTotalHeader() = runBlocking {
        val fx = fixture("/api/library" to { _ ->
            200 to (mapOf("X-Total-Count" to "250") to """[{"id":42,"artist":"Artist","title":"Track","album":"Album","ready":true}]""")
        })
        try {
            val page = withTimeout(5_000) { fx.api.libraryPage(q = "key", sort = "plays", offset = 100, limit = 100) }
            assertEquals(250, page.total)
            assertEquals(42L, page.tracks.single().key)
            val query = fx.queries["/api/library"].orEmpty()
            assertTrue(query, query.contains("q=key") && query.contains("sort=plays") &&
                query.contains("offset=100") && query.contains("limit=100"))
        } finally { fx.stop() }
    }

    @Test fun artistsAndAlbumsPagesCarryQueryAndTotal() = runBlocking {
        val fx = fixture(
            "/api/artists" to { _: String? -> 200 to (emptyMap<String, String>() to """{"artists":[{"artist":"Artist","tracks":3}],"count":1,"total":42}""") },
            "/api/albums" to { _: String? -> 200 to (emptyMap<String, String>() to """{"albums":[{"artist":"Artist","album":"Album","tracks":3}],"count":1,"total":7}""") },
        )
        try {
            val artists = withTimeout(5_000) { fx.api.artistsPage(q = "art", sort = "name", limit = 100) }
            assertEquals(42, artists.total)
            assertEquals("Artist", artists.artists.single().artist)
            val aq = fx.queries["/api/artists"].orEmpty()
            assertTrue(aq, aq.contains("q=art") && aq.contains("sort=name"))

            val albums = withTimeout(5_000) { fx.api.albumsPage(artist = "Artist", sort = "random", seed = 5, limit = 100) }
            assertEquals(7, albums.total)
            assertEquals("Album", albums.albums.single().album)
            val bq = fx.queries["/api/albums"].orEmpty()
            assertTrue(bq, bq.contains("artist=Artist") && bq.contains("seed=5") && bq.contains("sort=random"))
            assertFalse(bq, bq.contains("kind="))

            // Вторая полка карточки артиста («Сборники»): kind=collections.
            val collections = withTimeout(5_000) { fx.api.albumsPage(artist = "Artist", kind = "collections", limit = 200) }
            assertEquals(7, collections.total)
            val cq = fx.queries["/api/albums"].orEmpty()
            assertTrue(cq, cq.contains("artist=Artist") && cq.contains("kind=collections") && !cq.contains("seed="))
        } finally { fx.stop() }
    }

    @Test fun removeQueuedSendsDeleteWithIndex() = runBlocking {
        val methods = mutableListOf<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/api/session/queue") { exchange ->
            methods += exchange.requestMethod
            val body = """{"session_id":"s1","current":{"id":42,"title":"Track"},"queue":[],"fixed":false}""".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val api = MusikApi(ServerConnection("http://127.0.0.1:${server.address.port}", "fixture", "client"))
        try {
            val reply = withTimeout(5_000) { api.removeQueued("s1", 2) }
            assertEquals(listOf("DELETE"), methods)
            assertEquals("s1", reply.sessionId)
            assertEquals(42L, reply.current?.key)
            assertFalse(reply.fixed)
        } finally {
            server.stop(0)
            api.client.connectionPool.evictAll(); api.client.dispatcher.executorService.shutdown()
        }
    }
}
