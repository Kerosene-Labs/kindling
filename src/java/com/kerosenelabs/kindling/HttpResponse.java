package com.kerosenelabs.kindling;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;

import com.kerosenelabs.kindling.constant.HttpStatus;
import com.kerosenelabs.kindling.constant.MimeType;

/**
 * One response. Each response closes its connection after it is written. The head is ASCII and the body is UTF-8, and
 * Content-Length counts the UTF-8 bytes. Text types set through the builder declare that encoding. A 204 response has
 * neither Content-Type nor a body. A redirect requires a Location header.
 */
public class HttpResponse {
    private final HttpStatus httpStatus;
    private final HashMap<String, String> headers;
    private final byte[] body;

    HttpResponse(Builder builder) {
        if (builder.httpStatus == null) throw new IllegalStateException("Set a status before building a response");
        this.httpStatus = builder.httpStatus;
        this.headers = new HashMap<>(builder.headers);
        for (var entry : headers.entrySet()) {
            requireHeaderText(entry.getKey());
            requireHeaderText(entry.getValue());
        }

        if (httpStatus.isRedirect() && headers.entrySet().stream()
                .noneMatch(entry -> entry.getKey().equalsIgnoreCase("location") && !entry.getValue().isBlank())) {
            throw new IllegalArgumentException("A redirect requires a Location header");
        }

        boolean manualType = headers.keySet().stream().anyMatch(key -> key.equalsIgnoreCase("content-type"));
        if (manualType && builder.contentType != null) {
            throw new RuntimeException(
                    "Programming error, you're trying to set the 'Content-Type' header manually AND set it through 'HttpResponse.Builder'");
        }
        headers.keySet().removeIf(key -> key.equalsIgnoreCase("content-length") || key.equalsIgnoreCase("content-type"));

        if (httpStatus == HttpStatus.NO_CONTENT) {
            if (builder.content != null || builder.contentType != null) {
                throw new IllegalArgumentException("A 204 response has no body");
            }
            this.body = null;
        } else {
            this.body = builder.content == null ? null : builder.content.getBytes(StandardCharsets.UTF_8);
            headers.put("Content-Length", Integer.toString(body == null ? 0 : body.length));
            String type = builder.contentType != null ? declared(builder.contentType)
                    : manualType ? builder.headers.entrySet().stream()
                            .filter(entry -> entry.getKey().equalsIgnoreCase("content-type"))
                            .findFirst().orElseThrow().getValue()
                    : declared(MimeType.TEXT_PLAIN);
            headers.put("Content-Type", type);
        }
        if (headers.keySet().stream().noneMatch(key -> key.equalsIgnoreCase("connection"))) {
            headers.put("Connection", "close");
        }
    }

    /** Text without a charset is decoded differently by different clients. JSON and XML define their own default. */
    private static String declared(MimeType type) {
        String name = type.getMimeType();
        return name.startsWith("text/") ? name + "; charset=utf-8" : name;
    }

    private static void requireHeaderText(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != '\t' && (c < 0x20 || c > 0x7e)) {
                throw new IllegalArgumentException("Header text must be printable ASCII without line breaks");
            }
        }
    }

    /** The complete message: status line, headers, a blank line and the body. */
    public byte[] toBytes() {
        var head = new StringBuilder()
                .append("HTTP/1.1 ").append(httpStatus.getNumber()).append(' ').append(httpStatus.getDescription()).append("\r\n");
        for (var entry : headers.entrySet()) {
            head.append(entry.getKey()).append(": ").append(entry.getValue()).append("\r\n");
        }
        head.append("\r\n");
        byte[] headBytes = head.toString().getBytes(StandardCharsets.US_ASCII);
        if (body == null) return headBytes;
        byte[] message = new byte[headBytes.length + body.length];
        System.arraycopy(headBytes, 0, message, 0, headBytes.length);
        System.arraycopy(body, 0, message, headBytes.length, body.length);
        return message;
    }

    public String toString() {
        return new String(toBytes(), StandardCharsets.UTF_8);
    }

    public static class Builder {
        private HttpStatus httpStatus;
        private HashMap<String, String> headers = new HashMap<>();
        private String content;
        private MimeType contentType;

        public Builder status(HttpStatus httpStatus) {
            this.httpStatus = httpStatus;
            return this;
        }

        public Builder headers(HashMap<String, String> headers) {
            this.headers = headers;
            return this;
        }

        public Builder content(String content) {
            this.content = content;
            return this;
        }

        public Builder contentType(MimeType contentType) {
            this.contentType = contentType;
            return this;
        }

        public HttpResponse build() {
            return new HttpResponse(this);
        }
    }
}
