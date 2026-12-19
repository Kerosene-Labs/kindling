package com.kerosenelabs.kindling;

import com.kerosenelabs.kindling.constant.HttpStatus;
import com.kerosenelabs.kindling.constant.MimeType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ResponseTest {
    @ParameterizedTest
    @EnumSource(value = HttpStatus.class, names = {
            "MOVED_PERMANENTLY", "FOUND", "SEE_OTHER", "TEMPORARY_REDIRECT", "PERMANENT_REDIRECT"})
    void redirectsCarryALocation(HttpStatus status) {
        for (String name : new String[]{"Location", "location"}) {
            String response = new HttpResponse.Builder().status(status)
                    .headers(new HashMap<>(Map.of(name, "/next?page=2"))).build().toString();
            assertTrue(response.startsWith("HTTP/1.1 " + status + "\r\n"), response);
            assertTrue(response.contains("\r\n" + name + ": /next?page=2\r\n"), response);
            assertTrue(response.contains("\r\nContent-Length: 0\r\n"), response);
        }
        assertThrows(IllegalArgumentException.class, () -> new HttpResponse.Builder().status(status).build());
        assertThrows(IllegalArgumentException.class, () -> new HttpResponse.Builder().status(status)
                .headers(new HashMap<>(Map.of("Location", " "))).build());
    }

    @Test
    void redirectNumbersMatchTheirNames() {
        assertEquals("301 Moved Permanently", HttpStatus.MOVED_PERMANENTLY.toString());
        assertEquals("302 Found", HttpStatus.FOUND.toString());
        assertEquals("303 See Other", HttpStatus.SEE_OTHER.toString());
        assertEquals("307 Temporary Redirect", HttpStatus.TEMPORARY_REDIRECT.toString());
        assertEquals("308 Permanent Redirect", HttpStatus.PERMANENT_REDIRECT.toString());
    }

    @Test
    void textTypesDeclareTheEncodingOfTheBody() {
        assertEquals("text/css; charset=utf-8", contentType(MimeType.TEXT_CSS));
        assertEquals("text/javascript; charset=utf-8", contentType(MimeType.TEXT_JAVASCRIPT));
        assertEquals("text/html; charset=utf-8", contentType(MimeType.TEXT_HTML));
        assertEquals("text/plain; charset=utf-8", contentType(null));
        assertEquals("application/json", contentType(MimeType.APPLICATION_JSON));
        assertEquals("text/css", MimeType.TEXT_CSS.getMimeType());
    }

    @Test
    void manualContentTypesAreSentUnchanged() {
        String response = new HttpResponse.Builder().status(HttpStatus.OK).content("a,b")
                .headers(new HashMap<>(Map.of("Content-Type", "text/csv"))).build().toString();
        assertTrue(response.contains("\r\nContent-Type: text/csv\r\n"), response);
    }

    private static String contentType(MimeType type) {
        return new HttpResponse.Builder().status(HttpStatus.OK).contentType(type).content("café").build().toString()
                .lines().filter(line -> line.startsWith("Content-Type: ")).findFirst().orElseThrow()
                .substring("Content-Type: ".length());
    }
}
