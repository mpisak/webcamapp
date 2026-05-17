package pl.nexus.lancam

import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight MJPEG HTTP server.
 *
 * pushFrame() is non-blocking — it just stores the latest JPEG and wakes
 * per-client threads. The camera thread is never stalled by network I/O.
 */
class MjpegServer(private val port: Int) {

    companion object {
        private const val TAG = "MjpegServer"
        private const val BOUNDARY = "LanCamBoundary"
    }

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null

    @Volatile private var latestJpeg: ByteArray? = null
    private val frameSeq = AtomicLong(0)
    private val frameLock = Object()

    @Volatile var streamWidth  = 0
    @Volatile var streamHeight = 0

    fun setResolution(w: Int, h: Int) { streamWidth = w; streamHeight = h }

    // ── Public API ────────────────────────────────────────────────────────────

    fun start() {
        if (running.getAndSet(true)) return
        Thread(::acceptLoop, "MjpegServer-Accept").start()
    }

    fun stop() {
        running.set(false)
        synchronized(frameLock) { frameLock.notifyAll() }
        try { serverSocket?.close() } catch (_: Exception) {}
    }

    /** Non-blocking — just stores the frame and wakes client threads. */
    fun pushFrame(jpeg: ByteArray) {
        latestJpeg = jpeg
        frameSeq.incrementAndGet()
        synchronized(frameLock) { frameLock.notifyAll() }
    }

    // ── Accept loop ───────────────────────────────────────────────────────────

    private fun acceptLoop() {
        try {
            serverSocket = ServerSocket(port).also { it.reuseAddress = true }
            Log.i(TAG, "Listening on port $port")
            while (running.get()) {
                val client = try { serverSocket!!.accept() } catch (_: Exception) { break }
                Thread({ handleClient(client) }, "MjpegServer-Client").start()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Accept loop error", e)
        }
    }

    // ── Request handler ───────────────────────────────────────────────────────

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 5000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
            val requestLine = reader.readLine() ?: return
            val path = (requestLine.split(" ").getOrNull(1) ?: "/").substringBefore('?')

            // Read headers until blank line
            var acceptsHtml = false
            var line = reader.readLine()
            while (!line.isNullOrEmpty()) {
                if (line.startsWith("Accept:", ignoreCase = true) &&
                    line.contains("text/html", ignoreCase = true)) {
                    acceptsHtml = true
                }
                line = reader.readLine()
            }

            when {
                path == "/stream" -> if (acceptsHtml) handleStreamPage(socket) else handleStream(socket)
                path == "/snapshot"                    -> handleSnapshot(socket)
                path == "/info"                        -> handleInfo(socket)
                path == "/" || path == "/index.html"   -> handleViewer(socket)
                else                                   -> send404(socket)
            }
        } catch (_: Exception) {}
        finally { try { socket.close() } catch (_: Exception) {} }
    }

    // ── Route: MJPEG stream ───────────────────────────────────────────────────

    private fun handleStream(socket: Socket) {
        socket.soTimeout = 0
        socket.tcpNoDelay = true
        // Small send buffer (~1 frame) — when write() blocks (client slow/buffer full),
        // the camera thread keeps updating latestJpeg. After write() unblocks we pick up
        // the freshest frame instead of delivering stale buffered ones.
        socket.sendBufferSize = 65536
        val out = socket.getOutputStream()
        out.write(
            ("HTTP/1.1 200 OK\r\n" +
             "Content-Type: multipart/x-mixed-replace; boundary=$BOUNDARY\r\n" +
             "Cache-Control: no-cache\r\n" +
             "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
        )

        var lastSeq = -1L
        val tail = "\r\n".toByteArray(Charsets.US_ASCII)

        try {
            while (running.get()) {
                val seq = frameSeq.get()
                if (seq == lastSeq) {
                    synchronized(frameLock) {
                        if (frameSeq.get() == lastSeq) frameLock.wait(1000)
                    }
                    continue
                }
                val jpeg = latestJpeg ?: continue
                lastSeq = seq

                val header = "--$BOUNDARY\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpeg.size}\r\n\r\n"
                    .toByteArray(Charsets.US_ASCII)
                out.write(header)
                out.write(jpeg)  // blocks only until kernel send buffer drains — then we grab latest frame
                out.write(tail)
            }
        } catch (_: Exception) {}
    }

    // ── Route: /stream for browsers (HTML wrapper with auto-reconnect) ───────

    private fun handleStreamPage(socket: Socket) {
        val html = buildStreamPageHtml()
        val body = html.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: text/html; charset=utf-8\r\n" +
                "Content-Length: ${body.size}\r\n\r\n"
        try {
            val out = socket.getOutputStream()
            out.write(header.toByteArray(Charsets.US_ASCII))
            out.write(body)
            out.flush()
        } catch (_: Exception) {}
    }

    private fun buildStreamPageHtml() = """<!DOCTYPE html>
<html>
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>LanCam stream</title>
<style>
  *{margin:0;padding:0;box-sizing:border-box}
  html,body{width:100%;height:100%;background:#000;overflow:hidden;
            display:flex;align-items:center;justify-content:center}
  img{max-width:100%;max-height:100%;object-fit:contain;display:block}
  #status{position:fixed;top:8px;left:8px;font:11px/1 monospace;
          color:#6abf3e;background:#000a;padding:3px 8px;border-radius:3px;
          letter-spacing:.08em}
  #status.off{color:#e05}
</style>
</head>
<body>
<div id="status">LIVE</div>
<img id="feed" alt="">
<script>
  var feed   = document.getElementById('feed');
  var status = document.getElementById('status');
  var retry  = null;
  var alive  = false;

  function start() {
    feed.src = '/stream?' + Date.now();
  }

  feed.onload = function() {
    alive = true;
    status.className = '';
    status.textContent = 'LIVE';
  };

  feed.onerror = function() {
    alive = false;
    status.className = 'off';
    status.textContent = 'OFFLINE';
    feed.src = '';
    clearTimeout(retry);
    retry = setTimeout(start, 2000);
  };

  // Polling via /snapshot — catches cases where onerror doesn't fire
  setInterval(function() {
    fetch('/snapshot?' + Date.now(), {method:'HEAD', cache:'no-store'})
      .then(function(r) {
        if (r.ok) {
          if (!alive) { clearTimeout(retry); start(); }
        } else {
          if (alive) { alive = false; status.className='off'; status.textContent='OFFLINE'; }
        }
      })
      .catch(function() {
        if (alive) { alive = false; status.className='off'; status.textContent='OFFLINE'; }
      });
  }, 3000);

  start();
</script>
</body>
</html>"""

    // ── Route: info (JSON with resolution) ───────────────────────────────────

    private fun handleInfo(socket: Socket) {
        val body = """{"width":$streamWidth,"height":$streamHeight}""".toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/json\r\n" +
                "Content-Length: ${body.size}\r\n" +
                "Access-Control-Allow-Origin: *\r\n\r\n"
        try { socket.getOutputStream().apply { write(header.toByteArray()); write(body); flush() } }
        catch (_: Exception) {}
    }

    // ── Route: snapshot ──────────────────────────────────────────────────────

    private fun handleSnapshot(socket: Socket) {
        val jpeg = latestJpeg
        if (jpeg == null) { send404(socket); return }
        val out = socket.getOutputStream()
        val header = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: image/jpeg\r\nContent-Length: ${jpeg.size}\r\n" +
                "Cache-Control: no-cache\r\nAccess-Control-Allow-Origin: *\r\n\r\n"
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(jpeg)
        out.flush()
    }

    // ── Route: HTML viewer ────────────────────────────────────────────────────

    private fun handleViewer(socket: Socket) {
        val html = buildViewerHtml()
        val body = html.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: text/html; charset=utf-8\r\n" +
                "Content-Length: ${body.size}\r\n\r\n"
        val out = socket.getOutputStream()
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(body)
        out.flush()
    }

    // ── Route: 404 ────────────────────────────────────────────────────────────

    private fun send404(socket: Socket) {
        val body = "404 Not Found".toByteArray()
        val header = "HTTP/1.1 404 Not Found\r\nContent-Length: ${body.size}\r\n\r\n"
        try { socket.getOutputStream().apply { write(header.toByteArray()); write(body); flush() } }
        catch (_: Exception) {}
    }

    // ── HTML viewer page ──────────────────────────────────────────────────────

    private fun buildViewerHtml() = """<!DOCTYPE html>
<html lang="pl">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>LanCam</title>
<style>
  :root{--bg:#0a0a0a;--fg:#f0f0f0;--accent:#6abf3e;--dim:#555}
  *{box-sizing:border-box;margin:0;padding:0}
  body{background:var(--bg);color:var(--fg);font-family:'Courier New',monospace;
       display:flex;flex-direction:column;align-items:center;min-height:100vh;padding:20px}
  h1{font-size:1.1rem;letter-spacing:.2em;color:var(--accent);margin-bottom:4px;text-transform:uppercase}
  p.sub{font-size:.7rem;color:var(--dim);margin-bottom:20px;letter-spacing:.1em}
  .stream-wrap{position:relative;max-width:100%;background:#111;border:1px solid #222;
               display:flex;align-items:center;justify-content:center}
  img#feed{max-width:100%;max-height:80vh;display:block}
  .badge{position:absolute;top:8px;left:8px;background:#000a;color:var(--accent);
         font-size:.65rem;padding:3px 8px;border-radius:3px;letter-spacing:.1em}
  .badge.off{color:#e05;}
  .controls{display:flex;gap:12px;margin-top:16px;flex-wrap:wrap;justify-content:center}
  button{background:#111;color:var(--fg);border:1px solid #333;padding:7px 16px;
         font-family:inherit;font-size:.75rem;letter-spacing:.1em;cursor:pointer;
         border-radius:2px;transition:border-color .2s,color .2s}
  button:hover{border-color:var(--accent);color:var(--accent)}
  #obsinfo{font-size:.7rem;color:var(--dim);margin-top:14px;text-align:center;line-height:1.8}
  #obsinfo span{color:var(--fg)}
  #url{font-size:.7rem;color:var(--dim);margin-top:6px}
  #url a{color:#6abf3e;text-decoration:none}
</style>
</head>
<body>
<h1>&#9679; LanCam</h1>
<p class="sub">live stream &mdash; lokalny podgląd kamery</p>

<div class="stream-wrap">
  <img id="feed" alt="stream">
  <span class="badge" id="badge">LIVE</span>
</div>

<div class="controls">
  <button onclick="snap()">&#128247; Snapshot</button>
  <button onclick="toggleFull()">&#9974; Pełny ekran</button>
</div>

<div id="obsinfo">
  OBS: Szerokość&nbsp;<span id="obsW">—</span>&nbsp;× Wysokość&nbsp;<span id="obsH">—</span>
</div>
<p id="url">URL: <a id="srclink" href="/stream">/stream</a></p>

<script>
  const feed  = document.getElementById('feed');
  const badge = document.getElementById('badge');
  const obsW  = document.getElementById('obsW');
  const obsH  = document.getElementById('obsH');
  const link  = document.getElementById('srclink');
  link.textContent = window.location.origin + '/stream';
  link.href = '/stream';

  let alive = false;
  let retryTimer = null;

  function startStream() {
    feed.src = '/stream?' + Date.now();
  }

  feed.onload = function() {
    setLive(true);
    fetchInfo();
  };

  feed.onerror = function() {
    setLive(false);
    feed.src = '';
    scheduleRetry();
  };

  function setLive(on) {
    alive = on;
    badge.className = on ? 'badge' : 'badge off';
    badge.textContent = on ? 'LIVE' : 'OFFLINE';
  }

  function scheduleRetry() {
    clearTimeout(retryTimer);
    retryTimer = setTimeout(startStream, 2000);
  }

  // Periodic health check via /snapshot — covers cases where onload/onerror
  // don't fire reliably (e.g. OBS browser source)
  setInterval(function() {
    fetch('/snapshot?' + Date.now(), {method:'HEAD', cache:'no-store'})
      .then(function(r) {
        if (r.ok) {
          if (!alive) { clearTimeout(retryTimer); startStream(); }
        } else {
          setLive(false);
        }
      })
      .catch(function() {
        if (alive) setLive(false);
      });
  }, 3000);

  function fetchInfo() {
    fetch('/info').then(r => r.json()).then(d => {
      if (d.width > 0)  obsW.textContent = d.width;
      if (d.height > 0) obsH.textContent = d.height;
    }).catch(() => {});
  }

  function snap() {
    const a = document.createElement('a');
    a.href = '/snapshot?' + Date.now(); a.download = 'lancam_snap.jpg'; a.click();
  }
  function toggleFull() {
    const el = document.querySelector('.stream-wrap');
    if (!document.fullscreenElement) el.requestFullscreen();
    else document.exitFullscreen();
  }

  startStream();
</script>
</body>
</html>"""
}
