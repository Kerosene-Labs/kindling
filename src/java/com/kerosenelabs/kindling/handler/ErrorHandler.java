package com.kerosenelabs.kindling.handler;

import com.kerosenelabs.kindling.HttpRequest;
import com.kerosenelabs.kindling.HttpResponse;
import com.kerosenelabs.kindling.constant.HttpStatus;

import java.io.IOException;

/**
 * Decides how the server reports failures that no {@link RequestHandler} dealt with. Install one with
 * {@link com.kerosenelabs.kindling.KindlingServer#setErrorHandler(ErrorHandler)}. Override only the cases you need.
 * <p>
 * Methods run on the connection's worker thread and can be called concurrently. Exception messages can quote data
 * sent by the client.
 */
public interface ErrorHandler {
    /** The point at which a connection failed. */
    enum ConnectionPhase {
        /** TLS negotiation, for example when the client does not trust the certificate. */
        HANDSHAKE,
        /** Reading the request, including a client that closes the connection without sending a complete one. */
        READ,
        /** Writing the response. Request handling has already finished. */
        WRITE
    }

    /**
     * The client sent something that could not be parsed or was refused before dispatch, such as an unsupported method,
     * a missing Content-Length or an oversized body. No {@link RequestHandler} was called. The error is a
     * {@link HttpRequest.Rejected} carrying the status to send. The default sends that status with its description.
     *
     * @param error the parsing failure
     * @return the response to send, or null to close the connection without one
     */
    default HttpResponse onMalformedRequest(Exception error) {
        HttpStatus status = error instanceof HttpRequest.Rejected rejected ? rejected.status() : HttpStatus.BAD_REQUEST;
        return new HttpResponse.Builder().status(status).content(status.getDescription()).build();
    }

    /**
     * A {@link RequestHandler} failed outside its own error handling. This covers failures in accepts and handleError,
     * and any {@link Error}. The default prints the stack trace and sends a plain 500.
     *
     * @param request the request being handled
     * @param error   what the handler threw
     * @return the response to send, or null to close the connection without one
     */
    default HttpResponse onHandlerFailure(HttpRequest request, Throwable error) {
        error.printStackTrace();
        return new HttpResponse.Builder().status(HttpStatus.INTERNAL_SERVER_ERROR).content("Internal Server Error")
                .build();
    }

    /**
     * The connection failed, so no response can be delivered. The default prints the stack trace.
     *
     * @param phase where the connection failed
     * @param error the I/O or TLS failure
     */
    default void onConnectionFailure(ConnectionPhase phase, IOException error) {
        error.printStackTrace();
    }
}
