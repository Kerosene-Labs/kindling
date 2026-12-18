package com.kerosenelabs.kindling;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ListenerTest {
    @Test
    void propagatesFailureAndLeavesAnUnboundListenerOpen() throws Exception {
        try (var listener = (SSLServerSocket) SSLServerSocketFactory.getDefault().createServerSocket()) {
            assertThrows(IOException.class, () -> KindlingServer.getInstance().serve(listener));
            assertFalse(listener.isClosed());
        }
    }

    @Test
    void servesWithCallerTlsAndStopsWhenClosed(@TempDir Path directory) throws Exception {
        var context = testContext(directory);
        var listener = (SSLServerSocket) context.getServerSocketFactory()
                .createServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        var serving = new FutureTask<Void>(() -> {
            KindlingServer.getInstance().serve(listener);
            return null;
        });
        try (listener; var client = HttpClient.newBuilder().sslContext(context)
                .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()) {
            Thread.startVirtualThread(serving);
            var uri = URI.create("https://127.0.0.1:" + listener.getLocalPort() + "/unregistered");
            var request = java.net.http.HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).build();
            var response = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
            assertEquals(404, response.statusCode());
            assertEquals("Not Found", response.body());
            var empty = java.net.http.HttpRequest.newBuilder(uri.resolve("/unregistered?visits=&flag"))
                    .timeout(Duration.ofSeconds(5)).build();
            assertEquals(404, client.send(empty, java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode());
            // URI rejects malformed percent escapes, so send this case over the test TLS socket.
            try (var socket = context.getSocketFactory().createSocket("127.0.0.1", listener.getLocalPort())) {
                socket.setSoTimeout(5000);
                var query = "GET /?q=%zz HTTP/1.1\r\nHost: localhost\r\n\r\n";
                socket.getOutputStream().write(query.getBytes(StandardCharsets.US_ASCII));
                var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                assertEquals("HTTP/1.1 400 Bad Request", reader.readLine());
            }
            assertFalse(serving.isDone());
        }
        serving.get(5, TimeUnit.SECONDS);
    }

    private static SSLContext testContext(Path directory) throws Exception {
        var store = directory.resolve("listener.p12");
        var keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
        var password = UUID.randomUUID().toString();
        var command = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "localhost",
                "-storetype", "PKCS12", "-keystore", store.toString(), "-storepass:env", "TEST_PASSWORD",
                "-keyalg", "EC", "-dname", "CN=localhost", "-ext", "SAN=ip:127.0.0.1", "-validity", "1");
        command.environment().put("TEST_PASSWORD", password);
        var process = command.inheritIO().start();
        if (!process.waitFor(20, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            fail("keytool timed out");
        }
        assertEquals(0, process.exitValue());

        var keys = KeyStore.getInstance(store.toFile(), password.toCharArray());
        var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, password.toCharArray());
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(keys);
        var context = SSLContext.getInstance("TLS");
        context.init(managers.getKeyManagers(), trust.getTrustManagers(), null);
        return context;
    }
}
