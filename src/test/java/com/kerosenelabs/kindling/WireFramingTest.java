package com.kerosenelabs.kindling;

import com.kerosenelabs.kindling.constant.HttpMethod;
import com.kerosenelabs.kindling.constant.HttpStatus;
import com.kerosenelabs.kindling.constant.MimeType;
import com.kerosenelabs.kindling.exception.KindlingException;
import com.kerosenelabs.kindling.handler.RequestHandler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Sends raw bytes over TLS, with pauses between writes, to check framing as a client sees it. */
class WireFramingTest {
    private static final KindlingServer SERVER = KindlingServer.getInstance();
    private static SSLContext context;

    @BeforeAll
    static void install(@TempDir Path directory) throws Exception {
        context = ListenerTest.testContext(directory);
        SERVER.installRequestHandler(new RequestHandler() {
            @Override
            public boolean accepts(HttpRequest request) {
                return request.getPath().startsWith("/framing/");
            }

            @Override
            public HttpResponse handle(HttpRequest request) {
                if (request.getHttpMethod() == HttpMethod.PATCH) {
                    return new HttpResponse.Builder().status(HttpStatus.NO_CONTENT).build();
                }
                return new HttpResponse.Builder().status(HttpStatus.CREATED).contentType(MimeType.APPLICATION_JSON)
                        .content(request.getContent()).build();
            }
        });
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

    /** Writes each part, pausing between parts, then reads until the server closes the connection. */
    private static String exchange(int port, byte[]... parts) throws IOException, InterruptedException {
        try (var socket = context.getSocketFactory().createSocket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            var out = socket.getOutputStream();
            for (byte[] part : parts) {
                out.write(part);
                out.flush();
                Thread.sleep(30);
            }
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    @Test
    void noContentIsSentWithoutBodyOrLength() throws Exception {
        serving(port -> {
            String response = exchange(port, ascii("PATCH /framing/1 HTTP/1.1\r\nContent-Length: 2\r\n\r\n"), ascii("{}"));
            assertTrue(response.startsWith("HTTP/1.1 204 No Content\r\n"), response);
            assertFalse(response.toLowerCase().contains("content-length"), response);
            assertFalse(response.toLowerCase().contains("content-type"), response);
            assertTrue(response.endsWith("\r\n\r\n"), response);
            assertTrue(response.contains("Connection: close\r\n"), response);
        });
    }

    @Test
    void bodiesSplitAcrossReadsKeepTheirMultibyteCharacters() throws Exception {
        byte[] body = "{\"name\":\"café ☕\"}".getBytes(StandardCharsets.UTF_8);
        // Split inside the two-byte é and inside the three-byte coffee cup.
        int first = "{\"name\":\"caf".length() + 1;
        int second = body.length - 3;
        serving(port -> {
            String head = "POST /framing/echo HTTP/1.1\r\nContent-Type: application/json\r\nContent-Length: " + body.length + "\r\n\r\n";
            String response = exchange(port, ascii(head), java.util.Arrays.copyOfRange(body, 0, first),
                    java.util.Arrays.copyOfRange(body, first, second), java.util.Arrays.copyOfRange(body, second, body.length));
            assertTrue(response.startsWith("HTTP/1.1 201 Created\r\n"), response);
            assertTrue(response.endsWith("\r\n\r\n{\"name\":\"café ☕\"}"), response);
        });
    }

    @Test
    void refusesFramingProblemsBeforeTheHandlerRuns() throws Exception {
        serving(port -> {
            assertTrue(exchange(port, ascii("BREW /framing/x HTTP/1.1\r\n\r\n")).startsWith("HTTP/1.1 501 Not Implemented\r\n"));
            assertTrue(exchange(port, ascii("POST /framing/x HTTP/1.1\r\n\r\n{}")).startsWith("HTTP/1.1 411 Length Required\r\n"));
            assertTrue(exchange(port, ascii("POST /framing/x HTTP/1.1\r\nContent-Length: " + (1024 * 1024 + 1) + "\r\n\r\n"))
                    .startsWith("HTTP/1.1 413 Payload Too Large\r\n"));
            assertTrue(exchange(port, ascii("POST /framing/x HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n"))
                    .startsWith("HTTP/1.1 501 Not Implemented\r\n"));
        });
    }
}
