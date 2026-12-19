package com.kerosenelabs.kindling;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.net.SocketException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSocket;

import com.kerosenelabs.kindling.constant.HttpStatus;
import com.kerosenelabs.kindling.exception.KindlingException;
import com.kerosenelabs.kindling.handler.ErrorHandler;
import com.kerosenelabs.kindling.handler.ErrorHandler.ConnectionPhase;
import com.kerosenelabs.kindling.handler.RequestHandler;

/**
 * The HTTPS Server singleton
 */
public class KindlingServer {
    /** Longest wait for each read, including the TLS handshake. A silent client receives 408 after this long. */
    static final int READ_TIMEOUT_MILLIS = 10_000;
    private static KindlingServer instance = null;
    private List<RequestHandler> requestHandlers = new ArrayList<>();
    private volatile ErrorHandler errorHandler = new ErrorHandler() {
    };
    private WorkerThreadNameGenerator workerThreadNameGenerator = new WorkerThreadNameGenerator() {
        @Override
        public String generate() {
            return "req:" + UUID.randomUUID().toString();
        }
    };

    private KindlingServer() {
    }

    public static KindlingServer getInstance() {
        if (instance == null) {
            instance = new KindlingServer();
        }
        return instance;
    }

    /**
     * Set the worker thread name generator. By default, this defaults to a
     * anonymous class that generates a random UUID.
     * 
     * @param workerThreadNameGeneratorClass
     * @throws KindlingException
     */
    public void setWorkerThreadNameGenerator(Class<WorkerThreadNameGenerator> workerThreadNameGeneratorClass)
            throws KindlingException {
        try {
            workerThreadNameGenerator = workerThreadNameGeneratorClass.getDeclaredConstructor().newInstance();
        } catch (InstantiationException | IllegalAccessException | IllegalArgumentException | InvocationTargetException
                | NoSuchMethodException | SecurityException e) {
            throw new KindlingException(e);
        }
    }

    /**
     * Replace the {@link ErrorHandler}, which reports malformed requests, failed
     * request handlers and broken connections.
     *
     * @param errorHandler handler used for every later failure
     */
    public void setErrorHandler(ErrorHandler errorHandler) {
        this.errorHandler = Objects.requireNonNull(errorHandler);
    }

    /**
     * Install a {@link RequestHandler}.
     * 
     * @param requestHandler
     * @throws KindlingException
     */
    public void installRequestHandler(RequestHandler requestHandler) throws KindlingException {
        for (RequestHandler handler : requestHandlers) {
            if (handler.equals(requestHandler)) {
                throw new KindlingException("Programming error, duplicate request handler");
            }
        }
        requestHandlers.add(requestHandler);
    }

    /**
     * Start serving the application
     * 
     * @return
     * @throws KindlingException
     */
    public void serve(int port, Path keystorePath, String keyStorePassword) throws KindlingException {
        // set the system preferences for the keystore path and password
        System.setProperty("javax.net.ssl.keyStore", keystorePath.toAbsolutePath().toString());
        System.setProperty("javax.net.ssl.keyStorePassword", keyStorePassword);

        // create an atomic reference to store any critical exceptions that occur within
        // the thread
        AtomicReference<Throwable> threadException = new AtomicReference<>();

        Thread thread = Thread.ofVirtual().name("k-https").start(() -> {
            SSLServerSocketFactory socketFactory = (SSLServerSocketFactory) SSLServerSocketFactory.getDefault();
            try (SSLServerSocket socket = (SSLServerSocket) socketFactory.createServerSocket(port)) {
                serve(socket);
            } catch (Exception e) {
                threadException.set(e);
            }
        });

        // set the thread exception handler
        thread.setUncaughtExceptionHandler((t, throwable) -> threadException.set(throwable));

        // wait for the main thread to terminate
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new KindlingException(e);
        }

        if (threadException.get() != null) {
            throw new KindlingException(threadException.get());
        }
    }

    /**
     * Accept connections until the caller closes its bound TLS listener.
     * This method blocks the calling thread and does not change JVM TLS settings.
     * Closing the listener stops acceptance without waiting for current workers.
     *
     * @param listener bound TLS socket owned and closed by the caller
     * @throws IOException if accepting a connection fails while the listener is open
     */
    public void serve(SSLServerSocket listener) throws IOException {
        while (!listener.isClosed()) {
            try {
                dispatchWorker((SSLSocket) listener.accept());
            } catch (SocketException e) {
                if (!listener.isClosed()) {
                    throw e;
                }
            }
        }
    }

    /**
     * Dispatch a worker to handle a particular request
     * 
     * @param sslSocket
     */
    private void dispatchWorker(SSLSocket sslSocket) {
        String workerThreadName = workerThreadNameGenerator.generate();
        Thread.ofVirtual().name(workerThreadName).start(() -> {
            ConnectionPhase phase = ConnectionPhase.HANDSHAKE;
            try (sslSocket) {
                sslSocket.setSoTimeout(READ_TIMEOUT_MILLIS);
                sslSocket.startHandshake();
                phase = ConnectionPhase.READ;
                HttpResponse response = respond(sslSocket.getInputStream());
                if (response != null) {
                    phase = ConnectionPhase.WRITE;
                    sslSocket.getOutputStream().write(response.toBytes());
                    sslSocket.getOutputStream().flush();
                }
            } catch (IOException e) {
                errorHandler.onConnectionFailure(phase, e);
            }
        });
    }

    /**
     * Read one request and produce its response.
     *
     * @return the response, or null if the error handler chose not to send one
     * @throws IOException if the request cannot be read from the connection
     */
    private HttpResponse respond(InputStream input) throws IOException {
        HttpRequest httpRequest;
        try {
            httpRequest = new HttpRequest(new BufferedInputStream(input));
        } catch (KindlingException | RuntimeException e) {
            if (e.getCause() instanceof IOException io) {
                throw io;
            }
            return errorHandler.onMalformedRequest(e);
        }

        try {
            HttpResponse response = null;
            // iterate over request handlers, finding one that can take this request.
            // note: we catch all exceptions here during the handle() so that way we can
            // pass the error handling to the request handler.
            for (RequestHandler requestHandler : requestHandlers) {
                if (requestHandler.accepts(httpRequest)) {
                    try {
                        response = requestHandler.handle(httpRequest);
                    } catch (Exception e) {
                        response = requestHandler.handleError(e);
                    }
                }
            }
            // if there were no request handlers
            if (response == null) {
                response = new HttpResponse.Builder().status(HttpStatus.NOT_FOUND).content("Not Found").build();
            }
            return response;
        } catch (Throwable e) {
            return errorHandler.onHandlerFailure(httpRequest, e);
        }
    }
}
