package cn.byfragments.resume.sandbox;

import java.io.IOException;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.util.concurrent.*;

// Only the version's private Unix socket is reachable through the loopback listener.
final class Bridge implements AutoCloseable {
    private final ExecutorService io=Executors.newCachedThreadPool();
    private final ServerSocketChannel server;

    Bridge() throws IOException {
        server=ServerSocketChannel.open().bind(new InetSocketAddress("127.0.0.1",9741));
        io.execute(()->{
            try {
                while (server.isOpen()) {
                    var local=server.accept();
                    io.execute(()->forward(local));
                }
            } catch (IOException e) {
                if (server.isOpen()) System.err.println(e);
            }
        });
    }

    private void forward(SocketChannel local) {
        try (local; var remote=SocketChannel.open(UnixDomainSocketAddress.of("/bridge/team.sock"))) {
            io.execute(()->pipe(local,remote));
            pipe(remote,local);
        } catch (IOException e) { System.err.println(e); }
    }

    private static void pipe(SocketChannel from, SocketChannel to) {
        var buffer=ByteBuffer.allocate(16384);
        try {
            while (from.read(buffer)>=0) {
                buffer.flip();
                while (buffer.hasRemaining()) to.write(buffer);
                buffer.clear();
            }
            to.shutdownOutput();
        } catch (IOException e) {
            if (from.isOpen() && to.isOpen()) System.err.println(e);
            try { to.close(); } catch (IOException close) { System.err.println(close); }
        }
    }

    public void close() throws IOException {
        server.close();
        io.shutdownNow();
    }
}
