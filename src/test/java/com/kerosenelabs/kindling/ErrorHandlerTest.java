package com.kerosenelabs.kindling;

import com.kerosenelabs.kindling.constant.HttpStatus;
import com.kerosenelabs.kindling.exception.KindlingException;
import com.kerosenelabs.kindling.handler.ErrorHandler;
import com.kerosenelabs.kindling.handler.RequestHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLServerSocket;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ErrorHandlerTest {
    private static final KindlingServer SERVER = KindlingServer.getInstance();
    private static SSLContext context;
    private static final CountDownLatch clientGone = new CountDownLatch(1);

    private record Failure(String kind, Throwable error, String worker) {}

    /** Records each failure and answers with a recognizable body. */
    private static final class Recorder implements ErrorHandler {
        final BlockingQueue<Failure> failures = new LinkedBlockingQueue<>();

        private void record(String kind, Throwable error) {
            failures.add(new Failure(kind, error, Thread.currentThread().getName()));
        }

        @Override
        public HttpResponse onMalformedRequest(Exception error) {
            record("malformed", error);
            return new HttpResponse.Builder().status(HttpStatus.BAD_REQUEST).content("custom 400").build();
        }

        @Override
        public HttpResponse onHandlerFailure(HttpRequest request, Throwable error) {
            record("handler " + request.getPath(), error);
            return new HttpResponse.Builder().status(HttpStatus.INTERNAL_SERVER_ERROR).content("custom 500").build();
        }

        @Override
        public void onConnectionFailure(ConnectionPhase phase, IOException error) {
            record(phase.name(), error);
        }

        Failure next() throws InterruptedException {
            var failure = failures.poll(5, TimeUnit.SECONDS);
            assertNotNull(failure, "no failure reported");
            return failure;
        }
    }

    @BeforeAll
    static void install(@TempDir Path directory) throws Exception {
        context = ListenerTest.testContext(directory);
        SERVER.installRequestHandler(new RequestHandler() {
            @Override
            public boolean accepts(HttpRequest request) {
                if (request.getPath().equals("/errors/accepts")) throw new IllegalStateException("accepts");
                return request.getPath().startsWith("/errors/");
            }

            @Override
            public HttpResponse handle(HttpRequest request) throws KindlingException {
                if (request.getPath().equals("/errors/write")) {
                    try {
                        assertTrue(clientGone.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        throw new KindlingException(e);
                    }
                    return new HttpResponse.Builder().status(HttpStatus.OK).content("undeliverable").build();
                }
                if (request.getPath().equals("/errors/error")) throw new AssertionError("handle");
                throw new IllegalArgumentException(request.getPath());
            }

            @Override
            public HttpResponse handleError(Throwable error) {
                if (error.getMessage().equals("/errors/handled")) {
                    return new HttpResponse.Builder().status(HttpStatus.OK).content("handled").build();
                }
                throw new IllegalStateException("handleError");
            }
        });
    }

    @AfterEach
    void restoreDefaults() {
        SERVER.setErrorHandler(new ErrorHandler() {});
    }

    private interface Exchange {
        void run(int port) throws Exception;
    }

    private static void serving(Exchange exchange) throws Exception {
        try (var listener = (SSLServerSocket) context.getServerSocketFactory()
                .createServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))) {
            Thread.startVirtualThread(() -> {
                try {
                    SERVER.serve(listener);
                } catch (IOException e) {
                    throw new AssertionError(e);
                }
            });
            exchange.run(listener.getLocalPort());
        }
    }

    private static String send(SSLContext client, int port, String text) throws IOException {
        try (var socket = client.getSocketFactory().createSocket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            socket.getOutputStream().write(text.getBytes(StandardCharsets.US_ASCII));
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
        }
    }

    private static String get(int port, String target) throws IOException {
        return send(context, port, "GET " + target + " HTTP/1.1\r\nHost: localhost\r\n\r\n");
    }

    @Test
    void customResponsesCoverMalformedRequestsAndFailedHandlers() throws Exception {
        var recorder = new Recorder();
        SERVER.setErrorHandler(recorder);
        serving(port -> {
            for (String request : new String[]{"BREW / HTTP/1.1\r\n\r\n", "nonsense\r\n\r\n", "\r\n",
                    "GET /?q=%zz HTTP/1.1\r\n\r\n", "GET / HTTP/1.1\r\nContent-Length: many\r\n\r\n"}) {
                assertTrue(send(context, port, request).endsWith("custom 400"), request);
                assertEquals("malformed", recorder.next().kind(), request);
            }
            for (String path : new String[]{"accepts", "error", "handleError"}) {
                assertTrue(get(port, "/errors/" + path).endsWith("custom 500"), path);
                var failure = recorder.next();
                assertEquals("handler /errors/" + path, failure.kind());
                assertTrue(failure.worker().startsWith("req:"), failure.worker());
            }
            assertTrue(get(port, "/errors/handled").endsWith("handled"));
            assertTrue(recorder.failures.isEmpty());
        });
    }

    @Test
    void connectionFailuresNameThePhase() throws Exception {
        var recorder = new Recorder();
        SERVER.setErrorHandler(recorder);
        serving(port -> {
            // The default trust store rejects the test certificate.
            assertThrows(IOException.class, () -> send(SSLContext.getDefault(), port, "unsent"));
            var handshake = recorder.next();
            assertEquals("HANDSHAKE", handshake.kind());
            assertInstanceOf(SSLException.class, handshake.error());
            try (var socket = context.getSocketFactory().createSocket("127.0.0.1", port)) {
                socket.getOutputStream().write("GET / HTTP/1.1\r\n".getBytes(StandardCharsets.US_ASCII));
            }
            var read = recorder.next();
            assertEquals("READ", read.kind());
            assertInstanceOf(EOFException.class, read.error());
            // Reset the connection while the handler is still working.
            try (var raw = new Socket("127.0.0.1", port);
                 var socket = context.getSocketFactory().createSocket(raw, "127.0.0.1", port, false)) {
                socket.getOutputStream().write("GET /errors/write HTTP/1.1\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                Thread.sleep(100);
                raw.setSoLinger(true, 0);
                raw.close();
            }
            Thread.sleep(100);
            clientGone.countDown();
            assertEquals("WRITE", recorder.next().kind());
        });
    }

    @Test
    void nullClosesTheConnectionWithoutAResponse() throws Exception {
        SERVER.setErrorHandler(new ErrorHandler() {
            @Override
            public HttpResponse onMalformedRequest(Exception error) {
                return null;
            }
        });
        serving(port -> assertEquals("", send(context, port, "BREW / HTTP/1.1\r\n\r\n")));
    }

    @Test
    void defaultsAnswerWithoutAnInstalledHandler() throws Exception {
        serving(port -> {
            assertTrue(send(context, port, "BREW / HTTP/1.1\r\n\r\n").startsWith("HTTP/1.1 501 Not Implemented"));
            assertTrue(send(context, port, "GET / HTTP/1.1\r\nContent-Length: many\r\n\r\n").startsWith("HTTP/1.1 400 Bad Request"));
            assertTrue(get(port, "/errors/accepts").startsWith("HTTP/1.1 500 "));
        });
        assertThrows(NullPointerException.class, () -> SERVER.setErrorHandler(null));
    }
}
