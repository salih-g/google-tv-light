package dev.salih.tvhome;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;

/**
 * The panel's direct line: the abstract Unix socket "tvhome.panel", which only the ADB shell (uid 2000) may use; the
 * tablet reaches it through its ADB connection (service localabstract:tvhome.panel). Each client gets the current
 * state first, then every change, one JSON line each. Every client has its own bounded queue and its own two
 * threads, so a slow or vanished client never holds up Home, the session callbacks or another client: when its queue
 * fills, or 40 s pass without a line from it, it is closed and can reconnect for a fresh state. Each line the client
 * sends (its heartbeat) is answered with an empty line, so the tablet can tell a TV that went to sleep from a quiet one.
 */
final class PanelSocket {
    static final String NAME = "tvhome.panel";
    private static final String TAG = "TvHomePanel";
    private static final int SHELL_UID = 2000, MAX_CLIENTS = 4, QUEUE = 256, SILENCE_MS = 40_000;
    private static final String CLOSE = new String("close");   // marker in a queue, compared by identity

    /** Lines a client gets first, computed while the panel's lock is held, so no change can come before or between. */
    interface Hello { List<String> lines(); }

    private final Object lock;
    private final Hello hello;
    private final LocalServerSocket server;
    private final List<Client> clients = new ArrayList<>();   // guarded by lock
    private volatile boolean closed, connected;

    /** Binds the socket and starts accepting. `lock` is the one Panel holds while it sends a line. */
    PanelSocket(Object lock, Hello hello) throws IOException {
        this.lock = lock; this.hello = hello;
        server = new LocalServerSocket(NAME);
        Thread t = new Thread(this::accept, "panel-accept");
        t.setDaemon(true);
        t.start();
    }

    /** True while a client is connected. */
    boolean connected() { return connected; }

    /** Queues the line for every client; call with the lock held. Never blocks. */
    void send(String line) {
        for (Client c : new ArrayList<>(clients)) c.offer(line);
    }

    void close() {
        closed = true;
        // close() alone doesn't wake a thread waiting in accept() on Android; shutting the descriptor down does.
        try { Os.shutdown(server.getFileDescriptor(), OsConstants.SHUT_RDWR); } catch (ErrnoException ignored) { }
        try { server.close(); } catch (IOException ignored) { }
        synchronized (lock) { for (Client c : new ArrayList<>(clients)) c.close(); }
    }

    private void accept() {
        while (!closed) {
            LocalSocket s;
            try { s = server.accept(); } catch (IOException e) { if (closed) return; Log.w(TAG, "accept failed", e); continue; }
            try {
                if (s.getPeerCredentials().getUid() != SHELL_UID) { s.close(); continue; }
                s.setSoTimeout(SILENCE_MS);   // both reading and writing: a vanished client can't hold a thread longer
                Client c = new Client(s);
                synchronized (lock) {
                    if (closed) { c.close(); return; }
                    if (clients.size() >= MAX_CLIENTS) clients.get(0).close();   // the oldest is likely a dead one
                    connected = true;   // first: a change from here on is queued after the first lines
                    for (String line : hello.lines()) c.offer(line);
                    clients.add(c);
                }
                c.start();
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "client not taken", e);
                synchronized (lock) { connected = !clients.isEmpty(); }
                try { s.close(); } catch (IOException ignored) { }
            }
        }
    }

    private final class Client {
        private final LocalSocket socket;
        private final BlockingQueue<String> queue = new ArrayBlockingQueue<>(QUEUE + 1);   // + room for CLOSE
        private boolean gone;   // guarded by lock

        Client(LocalSocket socket) { this.socket = socket; }

        void start() {
            Thread w = new Thread(this::write, "panel-write"), r = new Thread(this::read, "panel-read");
            w.setDaemon(true); r.setDaemon(true);
            w.start(); r.start();
        }

        /** With the lock held. A client that has fallen this far behind is closed; it reconnects to a fresh state. */
        void offer(String line) {
            if (gone) return;
            if (queue.size() >= QUEUE || !queue.offer(line)) close();
        }

        /** With the lock held, or from its own threads (which take it). Wakes both of its threads. */
        void close() {
            synchronized (lock) {
                if (gone) return;
                gone = true;
                clients.remove(this);
                connected = !clients.isEmpty();
                queue.clear();
                queue.offer(CLOSE);
            }
            try { socket.shutdownInput(); } catch (IOException ignored) { }
            try { socket.shutdownOutput(); } catch (IOException ignored) { }
        }

        private void write() {
            try (OutputStream out = socket.getOutputStream()) {
                while (true) {
                    String line = queue.take();
                    if (line == CLOSE) break;
                    out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
            } catch (IOException | InterruptedException e) {
                // gone, or 40 s without being able to write
            } finally {
                close();
                try { socket.close(); } catch (IOException ignored) { }
            }
        }

        /** Each line from the client is its heartbeat; the answer is an empty line, in order with the rest. */
        private void read() {
            try {
                BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                while (in.readLine() != null) synchronized (lock) { offer(""); }
            } catch (IOException e) {
                // 40 s of silence, or gone
            } finally {
                close();
            }
        }
    }
}
