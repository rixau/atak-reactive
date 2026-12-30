package dev.atakreactive.example;

import com.atakmap.coremap.log.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Integration-test only: a web server on the device that stands in for another site,
 * and records what reached it. The Test page uses it to check the navigation lock
 * without the network. Loopback only, on a free port, and only while a test runs.
 */
class OtherSite {

    private static final String TAG = "OtherSite";
    private static final int READ_TIMEOUT_MS = 2000;

    private final List<String> hits = new CopyOnWriteArrayList<>();
    private ServerSocket server;

    /** @return the port, or -1 if the server could not start */
    synchronized int start() {
        stop();
        hits.clear();
        try {
            ServerSocket s = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
            server = s;
            Thread t = new Thread(() -> serve(s), "atak-reactive-other-site");
            t.setDaemon(true);
            t.start();
            return s.getLocalPort();
        } catch (IOException e) {
            Log.w(TAG, "Could not start", e);
            return -1;
        }
    }

    synchronized void stop() {
        if (server == null) return;
        try {
            server.close();
        } catch (IOException ignored) {
            // nothing left to close
        }
        server = null;
    }

    /** The paths requested so far, one per line. CORS preflights are left out. */
    String hits() {
        StringBuilder all = new StringBuilder();
        for (String hit : hits) all.append(hit).append('\n');
        return all.toString();
    }

    private void serve(ServerSocket s) {
        while (!s.isClosed()) {
            try (Socket socket = s.accept()) {
                socket.setSoTimeout(READ_TIMEOUT_MS);
                BufferedReader in = new BufferedReader(new InputStreamReader(
                        socket.getInputStream(), StandardCharsets.US_ASCII));
                String request = in.readLine();
                // A connection Chromium opened ahead of time and never used.
                if (request == null) continue;
                String line = request;
                while (line != null && !line.isEmpty()) line = in.readLine();
                String[] parts = request.split(" ");
                if (parts.length > 1 && !parts[0].equals("OPTIONS")) hits.add(parts[1]);
                socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n"
                        + "Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Headers: *\r\n"
                        + "Access-Control-Allow-Private-Network: true\r\n"
                        + "Content-Length: 2\r\nConnection: close\r\n\r\nok")
                        .getBytes(StandardCharsets.US_ASCII));
            } catch (IOException e) {
                // Stopped, or one connection failed; the loop condition says which.
            }
        }
    }
}
