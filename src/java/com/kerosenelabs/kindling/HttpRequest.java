package com.kerosenelabs.kindling;

import java.io.BufferedReader;
import java.io.EOFException;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map.Entry;

import com.kerosenelabs.kindling.constant.HttpMethod;
import com.kerosenelabs.kindling.dto.HttpRequestHead;
import com.kerosenelabs.kindling.exception.KindlingException;
import com.kerosenelabs.kindling.handler.RequestHandler;

/**
 * A generic implementation of {@link RequestHandler}.
 */
public class HttpRequest {
    private HttpMethod httpMethod;
    private String resource;
    private String path;
    private HashMap<String, String> queryParameters;
    private String protocolVersion;
    private HashMap<String, String> headers;
    private String content;

    public HttpRequest(BufferedReader bufferedReader) throws KindlingException {
        List<String> messageHead;
        try {
            messageHead = readRawMessageHead(bufferedReader);
        } catch (IOException e) {
            throw new KindlingException(e);
        }

        // do http request line
        HttpRequestHead httpRequestLine = parseRequestLine(messageHead);
        httpMethod = httpRequestLine.getHttpMethod();
        resource = httpRequestLine.getResource();
        protocolVersion = httpRequestLine.getProtocol();
        int question = resource.indexOf('?');
        path = question < 0 ? resource : resource.substring(0, question);
        queryParameters = question < 0 ? new HashMap<>() : parseQueryParameters(resource.substring(question + 1));

        // do headers
        headers = parseHttpHeaders(messageHead);

        // do the content (if there's no content-length, we assume there's no body)
        int contentLength = Integer.parseInt(headers.getOrDefault("Content-Length", "0"));
        if (contentLength > 0) {
            try {
                content = parseContent(contentLength, bufferedReader);
            } catch (IOException e) {
                throw new KindlingException(e);
            }
        }
    }

    /**
     * Get the Resource (path and query parameters)
     * 
     * @return
     */
    public String getResource() {
        return resource;
    }

    /**
     * Get the path
     * 
     * @return
     */
    public String getPath() {
        return path;
    }

    /**
     * Get the query parameters
     * 
     * @return
     */
    public HashMap<String, String> getQueryParmeters() {
        return queryParameters;
    }

    public HttpMethod getHttpMethod() {
        return httpMethod;
    }

    public HashMap<String, String> getHeaders() {
        return headers;
    }

    public String getProtocolVersion() {
        return protocolVersion;
    }

    public String getContent() {
        return content;
    }

    /**
     * Get a valid re-creation of the HTTP message
     */
    public String toString() {
        StringBuilder stringBuilder = new StringBuilder()
                .append(String.format("%s %s %s\r\n", httpMethod.name(), resource, protocolVersion));
        for (Entry<String, String> entrySet : headers.entrySet()) {
            stringBuilder.append(String.format("%s: %s\r\n", entrySet.getKey(), entrySet.getValue()));
        }
        stringBuilder.append("\r\n");
        if (content != null) {
            stringBuilder.append(content);
        }
        return stringBuilder.toString();
    }

    /**
     * Read the raw HTTP Request message head as a list of Strings. The "HTTP
     * Request Message
     * Head" is known colloquially in this project as the literal text before the
     * content separator.
     * 
     * @param bufferedReader Buffered reader from the socket
     * @return Raw HTTP request message head as a list of Strings
     * @throws IOException
     */
    private static List<String> readRawMessageHead(BufferedReader bufferedReader) throws IOException {
        List<String> messageHead = new ArrayList<>();
        String line;
        while (true) {
            line = bufferedReader.readLine();
            if (line == null) {
                throw new EOFException("Connection closed before the end of the message head");
            }
            messageHead.add(line);
            if (line.isEmpty()) {
                break;
            }
        }
        return messageHead;
    }

    /**
     * Parse the request line. An HTTP request line is always the first line in an
     * HTTP request message.
     * 
     * @param messageHead
     * @return HttpRequestLine object
     */
    private static HttpRequestHead parseRequestLine(List<String> messageHead) {
        String requestLine = messageHead.get(0);
        String[] splitRequestLine = requestLine.split(" ");
        return new HttpRequestHead(HttpMethod.valueOf(splitRequestLine[0]), splitRequestLine[1], splitRequestLine[2]);
    }

    static final class InvalidQuery extends KindlingException {
        InvalidQuery() {
            super("Malformed query encoding");
        }
    }

    private static HashMap<String, String> parseQueryParameters(String query) throws InvalidQuery {
        HashMap<String, String> params = new HashMap<>();
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            // Split before decoding. Values can contain literal '=' and '?' characters.
            int equals = pair.indexOf('=');
            String key = equals < 0 ? pair : pair.substring(0, equals);
            String value = equals < 0 ? "" : pair.substring(equals + 1);
            try {
                params.put(URLDecoder.decode(key, StandardCharsets.UTF_8),
                        URLDecoder.decode(value, StandardCharsets.UTF_8));
            } catch (IllegalArgumentException e) {
                throw new InvalidQuery();
            }
        }
        return params;
    }

    /**
     * Parse HTTP headers from the message head
     * 
     * @param messageHead
     * @return List of ImmutableHttpHeader(s)
     */
    private static HashMap<String, String> parseHttpHeaders(List<String> messageHead) {
        HashMap<String, String> headers = new HashMap<>();

        // note: n=1 here because we are only parsing headers
        int n = 1;
        for (n = 1; n < messageHead.size(); n++) {
            String currentLine = messageHead.get(n);

            // determine our key/value pair for this header string
            StringBuilder headerName = new StringBuilder();
            StringBuilder headerValue = new StringBuilder();

            // iterate over each character in the string
            char[] currentLineChars = currentLine.toCharArray();
            boolean passedSeparator = false;
            int headerCharN;
            for (headerCharN = 0; headerCharN < currentLineChars.length; headerCharN++) {
                // if this is the first colon
                if (currentLineChars[headerCharN] == ':' && !passedSeparator) {
                    passedSeparator = true;
                    headerCharN += 1;
                    continue;
                }

                // if we're not past the first colon, this must be the header name
                if (!passedSeparator) {
                    headerName.append(currentLineChars[headerCharN]);
                } else {
                    headerValue.append(currentLineChars[headerCharN]);
                }
            }

            if (headerName.isEmpty()) {
                continue;
            }

            headers.put(headerName.toString(), headerValue.toString());
        }
        return headers;
    }

    /**
     * Parse the HTTP Content (after the content separator).
     * 
     * @param contentLength  Int value of the Content-Length header
     * @param bufferedReader Buffered Reader from the socket
     * @return String containing the content
     * @throws IOException
     */
    private static String parseContent(int contentLength, BufferedReader bufferedReader) throws IOException {
        char[] content = new char[contentLength];
        bufferedReader.read(content, 0, contentLength);
        return new String(content);
    }
}
