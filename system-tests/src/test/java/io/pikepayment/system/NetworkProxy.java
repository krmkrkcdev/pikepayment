package io.pikepayment.system;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A TCP connection that can be cut. While it is cut, connections stay open and bytes vanish, as with a broken network:
 * the caller cannot tell whether its request arrived. Refusing connections would be the easier failure.
 */
final class NetworkProxy implements AutoCloseable {

    private final String host;
    private final int port;
    private final ServerSocket server = new ServerSocket(0);
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();
    private volatile boolean cut;

    NetworkProxy(String host, int port) throws IOException {
        this.host = host;
        this.port = port;
        Thread.ofVirtual().start(this::accept);
    }

    int port() {
        return server.getLocalPort();
    }

    void cut() {
        cut = true;
    }

    /** Old connections have lost bytes and must not go on. */
    void heal() {
        cut = false;
        open.forEach(NetworkProxy::close);
        open.clear();
    }

    private void accept() {
        while (!server.isClosed()) {
            try {
                Socket client = server.accept();
                open.add(client);
                if (!cut) {
                    Thread.ofVirtual().start(() -> connect(client));
                }
            } catch (IOException closed) {
                // close() ends the loop
            }
        }
    }

    private void connect(Socket client) {
        try {
            Socket target = new Socket(host, port);
            open.add(target);
            AtomicBoolean broken = new AtomicBoolean();
            Thread.ofVirtual().start(() -> pump(client, target, broken));
            pump(target, client, broken);
        } catch (IOException targetIsDown) {
            close(client);
        }
    }

    private void pump(Socket from, Socket to, AtomicBoolean broken) {
        byte[] buffer = new byte[8192];
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                if (cut) {
                    broken.set(true);
                }
                if (!broken.get()) {
                    out.write(buffer, 0, n);
                }
            }
        } catch (IOException ended) {
            // one side is gone, so the other one has to go too
        } finally {
            close(from);
            close(to);
        }
    }

    private static void close(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // nothing left to do
        }
    }

    @Override
    public void close() throws IOException {
        server.close();
        heal();
    }
}
