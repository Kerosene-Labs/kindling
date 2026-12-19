package com.kerosenelabs.kindling;

import com.kerosenelabs.kindling.exception.KindlingException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import java.io.ByteArrayInputStream;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class QueryTest {
    @Test
    void preservesEmptyValuesAndRawTargetForTheHandler() throws Exception {
        String target = "/hello/Ada?visits=&flag&other=one";
        var request = get(target);
        assertEquals("/hello/Ada", request.getPath());
        assertEquals(target, request.getResource());
        assertEquals(Map.of("visits", "", "flag", "", "other", "one"), request.getQueryParmeters());
    }

    @Test
    void splitsBeforeDecodingAndOnlyAtTheFirstEqualsAndQuestionMark() throws Exception {
        var request = get("/?q=a%26b+c%2Bd&token=x=y?z&word=caf%C3%A9");
        assertEquals(Map.of("q", "a&b c+d", "token", "x=y?z", "word", "café"), request.getQueryParmeters());
    }

    @Test
    void keepsTheLastValueAndSkipsEmptyPairs() throws Exception {
        assertEquals(Map.of("a", "2"), get("/?a=1&&a=2&").getQueryParmeters());
        assertTrue(get("/?").getQueryParmeters().isEmpty());
        assertTrue(get("/").getQueryParmeters().isEmpty());
    }

    @Test
    void reportsMalformedPercentEscapeAsARequestFailure() {
        assertThrows(KindlingException.class, () -> get("/?q=%zz"));
    }

    private HttpRequest get(String target) throws KindlingException {
        return new HttpRequest(new ByteArrayInputStream(
                ("GET " + target + " HTTP/1.1\r\nHost: localhost\r\n\r\n").getBytes(StandardCharsets.US_ASCII)));
    }
}
