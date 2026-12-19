package com.kerosenelabs.kindling;

import com.kerosenelabs.kindling.constant.HttpMethod;
import com.kerosenelabs.kindling.constant.HttpStatus;
import com.kerosenelabs.kindling.constant.MimeType;
import com.kerosenelabs.kindling.exception.KindlingException;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class RequestFramingTest {
    /** Delivers one byte per read, so every framing decision must survive short reads. */
    private static InputStream dribble(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return new InputStream() {
            int next = 0;

            @Override
            public int read() {
                return next < bytes.length ? bytes[next++] & 0xff : -1;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) {
                if (length == 0) return 0;
                int value = read();
                if (value < 0) return -1;
                buffer[offset] = (byte) value;
                return 1;
            }
        };
    }

    private static HttpRequest.Rejected rejected(String head, String body) {
        var error = assertThrows(KindlingException.class,
                () -> new HttpRequest(dribble(head + body)));
        assertInstanceOf(HttpRequest.Rejected.class, error, head);
        return (HttpRequest.Rejected) error;
    }

    private static byte[] concat(byte[] head, byte[] body) {
        byte[] all = new byte[head.length + body.length];
        System.arraycopy(head, 0, all, 0, head.length);
        System.arraycopy(body, 0, all, head.length, body.length);
        return all;
    }

    private static String post(String headers, String body) {
        return "POST /items HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\n"
                + headers + "\r\n" + body;
    }

    @Test void readsEveryMethodAndBodyAcrossShortReads() throws Exception {
        String body = "{\"name\":\"café ☕\"}";
        int length = body.getBytes(StandardCharsets.UTF_8).length;
        var request = new HttpRequest(dribble(post("Content-Length: " + length + "\r\n", body)));
        assertEquals(HttpMethod.POST, request.getHttpMethod());
        assertEquals(body, request.getContent());
        assertEquals("application/json", request.getHeader("CONTENT-type"));
        assertEquals("HTTP/1.1", request.getProtocolVersion());

        var patch = new HttpRequest(dribble("PATCH /items/7 HTTP/1.1\r\nContent-Length: 2\r\n\r\n{}"));
        assertEquals(HttpMethod.PATCH, patch.getHttpMethod());
        assertEquals("{}", patch.getContent());
        assertEquals("/items/7", patch.getPath());

        var delete = new HttpRequest(dribble("DELETE /items/7 HTTP/1.1\r\n\r\n"));
        assertEquals(HttpMethod.DELETE, delete.getHttpMethod());
        assertNull(delete.getContent());
    }

    @Test void refusesUnsupportedMethodsAndTransferCodings() {
        assertEquals(HttpStatus.NOT_IMPLEMENTED, rejected("BREW / HTTP/1.1\r\n\r\n", "").status());
        assertEquals(HttpStatus.NOT_IMPLEMENTED, rejected("OPTIONS / HTTP/1.1\r\n\r\n", "").status());
        assertEquals(HttpStatus.NOT_IMPLEMENTED,
                rejected("POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n", "0\r\n\r\n").status());
        assertEquals(HttpStatus.HTTP_VERSION_NOT_SUPPORTED, rejected("GET / HTTP/2.0\r\n\r\n", "").status());
    }

    @Test void requiresAndBoundsTheDeclaredLength() {
        assertEquals(HttpStatus.LENGTH_REQUIRED, rejected("POST /items HTTP/1.1\r\n\r\n", "{}").status());
        assertEquals(HttpStatus.LENGTH_REQUIRED, rejected("PUT /items HTTP/1.1\r\n\r\n", "{}").status());
        assertEquals(HttpStatus.LENGTH_REQUIRED, rejected("PATCH /items HTTP/1.1\r\n\r\n", "{}").status());
        for (String declared : new String[]{"+2", "two", "-1", "0x2", "99999999999"}) {
            assertEquals(HttpStatus.BAD_REQUEST,
                    rejected("POST /items HTTP/1.1\r\nContent-Length: " + declared + "\r\n\r\n", "{}").status(), declared);
        }
        assertEquals(HttpStatus.BAD_REQUEST,
                rejected("POST /items HTTP/1.1\r\nContent-Length: 2\r\nContent-Length: 3\r\n\r\n", "{}").status());
        // The oversize check happens before any body byte is read: the body is absent, yet 413 is reported.
        assertEquals(HttpStatus.PAYLOAD_TOO_LARGE,
                rejected("POST /items HTTP/1.1\r\nContent-Length: " + (HttpRequest.MAX_BODY_BYTES + 1) + "\r\n\r\n",
                        "").status());
    }

    @Test void refusesTruncatedBodiesAsConnectionFailures() {
        var error = assertThrows(KindlingException.class, () -> new HttpRequest(dribble(
                "POST /items HTTP/1.1\r\nContent-Length: 10\r\n\r\n{}")));
        assertInstanceOf(IOException.class, error.getCause());
        var head = assertThrows(KindlingException.class, () -> new HttpRequest(dribble("GET / HTTP/1.1\r\n")));
        assertInstanceOf(IOException.class, head.getCause());
    }

    @Test void rejectsInvalidUtf8AndAmbiguousHeaders() {
        var invalid = new ByteArrayInputStream(concat("POST /x HTTP/1.1\r\nContent-Length: 2\r\n\r\n".getBytes(StandardCharsets.US_ASCII), new byte[]{(byte) 0xff, (byte) 0xfe}));
        var error = assertThrows(KindlingException.class, () -> new HttpRequest(invalid));
        assertEquals(HttpStatus.BAD_REQUEST, ((HttpRequest.Rejected) error).status());
        assertEquals(HttpStatus.BAD_REQUEST, rejected("GET / HTTP/1.1\r\nX-Folded: a\r\n b\r\n\r\n", "").status());
        assertEquals(HttpStatus.BAD_REQUEST, rejected("GET / HTTP/1.1\r\nBad Name: x\r\n\r\n", "").status());
        assertEquals(HttpStatus.BAD_REQUEST, rejected("GET / HTTP/1.1\r\nno-colon\r\n\r\n", "").status());
        assertEquals(HttpStatus.BAD_REQUEST, rejected("GET ?x HTTP/1.1\r\n\r\n", "").status());
        assertEquals(HttpStatus.BAD_REQUEST, rejected("GET /\tx HTTP/1.1\r\n\r\n", "").status());
        assertEquals(HttpStatus.BAD_REQUEST, rejected("\r\n", "").status());
    }

    @Test void boundsTheHead() {
        String longValue = "x".repeat(HttpRequest.MAX_HEAD_BYTES);
        assertEquals(HttpStatus.REQUEST_HEADER_FIELDS_TOO_LARGE,
                rejected("GET / HTTP/1.1\r\nX-Long: " + longValue + "\r\n\r\n", "").status());
    }

    @Test void headersAreCaseInsensitiveAndRepeatedValuesJoin() throws Exception {
        var request = new HttpRequest(dribble("GET / HTTP/1.1\r\nAccept: a\r\naccept:  b \r\n\r\n"));
        assertEquals("a, b", request.getHeader("ACCEPT"));
        assertNull(request.getHeader("Missing"));
    }

    @Test void responsesKeepTheHeadAsciiAndCountUtf8Bytes() {
        var response = new HttpResponse.Builder().status(HttpStatus.OK).contentType(MimeType.APPLICATION_JSON)
                .content("{\"v\":\"é\"}").build();
        String text = new String(response.toBytes(), StandardCharsets.UTF_8);
        assertTrue(text.contains("Content-Length: " + "{\"v\":\"é\"}".getBytes(StandardCharsets.UTF_8).length + "\r\n"));
        assertTrue(text.startsWith("HTTP/1.1 200 OK\r\n"));
        assertTrue(text.contains("Connection: close\r\n"));
        assertTrue(text.endsWith("\r\n\r\n{\"v\":\"é\"}"));
    }

    @Test void noContentHasNoBodyOrLength() {
        var response = new HttpResponse.Builder().status(HttpStatus.NO_CONTENT).build();
        String text = new String(response.toBytes(), StandardCharsets.US_ASCII);
        assertEquals("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n", text);
        assertThrows(IllegalArgumentException.class,
                () -> new HttpResponse.Builder().status(HttpStatus.NO_CONTENT).content("x").build());
    }

    @Test void refusesLineBreaksInHeaders() {
        var headers = new java.util.HashMap<String, String>();
        headers.put("Location", "/a\r\nSet-Cookie: stolen=1");
        assertThrows(IllegalArgumentException.class,
                () -> new HttpResponse.Builder().status(HttpStatus.CREATED).headers(headers).build());
    }
}
