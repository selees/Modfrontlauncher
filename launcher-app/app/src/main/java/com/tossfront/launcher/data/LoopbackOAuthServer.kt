package com.tossfront.launcher.data

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException

/**
 * Lightweight temporary loopback HTTP listener for Spotify OAuth callbacks
 * when the user configures a loopback redirect URI such as http://127.0.0.1:8888/callback.
 */
class LoopbackOAuthServer {
    @Volatile
    private var serverSocket: ServerSocket? = null

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    suspend fun awaitCallback(redirectUri: String, timeoutMs: Long = 180_000L): Uri? =
        withContext(Dispatchers.IO) {
            stop()
            val parsed = runCatching { Uri.parse(redirectUri.trim()) }.getOrNull() ?: return@withContext null
            val host = parsed.host ?: return@withContext null
            if (host != "127.0.0.1" && !host.equals("localhost", ignoreCase = true)) {
                return@withContext null
            }
            val port = if (parsed.port > 0) parsed.port else 80

            runCatching {
                val ss = ServerSocket(port, 4, InetAddress.getByName("127.0.0.1"))
                ss.soTimeout = timeoutMs.toInt()
                serverSocket = ss
                ss.use { server ->
                    val client = server.accept()
                    client.use { sock ->
                        sock.soTimeout = 5000
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                        val requestLine = reader.readLine().orEmpty()
                        val pathAndQuery = requestLine.split(" ").getOrNull(1).orEmpty()
                        val fullUri = Uri.parse("http://127.0.0.1:$port$pathAndQuery")

                        val html = """
                            <!doctype html>
                            <html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
                            <title>Spotify 로그인 완료</title>
                            <style>body{background:#080c13;color:#f8fafc;font-family:sans-serif;display:flex;align-items:center;justify-content:center;height:100vh;margin:0;text-align:center}
                            .box{padding:24px}.ok{color:#1db954;font-size:22px;font-weight:700;margin-bottom:8px}.sub{color:#94a3b8;font-size:14px}</style></head>
                            <body><div class="box"><div class="ok">Spotify 로그인 완료</div>
                            <div class="sub">잠시 후 런처로 돌아갑니다...</div></div>
                            <script>setTimeout(function(){window.location.href='frontlauncher://spotify-done';},400);</script>
                            </body></html>
                        """.trimIndent()
                        val bodyBytes = html.toByteArray(Charsets.UTF_8)
                        val resp = buildString {
                            append("HTTP/1.1 200 OK\r\n")
                            append("Content-Type: text/html; charset=utf-8\r\n")
                            append("Content-Length: ${bodyBytes.size}\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        sock.getOutputStream().write(resp.toByteArray(Charsets.US_ASCII))
                        sock.getOutputStream().write(bodyBytes)
                        sock.getOutputStream().flush()
                        fullUri
                    }
                }
            }.onFailure {
                if (it !is SocketTimeoutException) {
                    // ignore closed socket
                }
            }.getOrNull()
        }
}
