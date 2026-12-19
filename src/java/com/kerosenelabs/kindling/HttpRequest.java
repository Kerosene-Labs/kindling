package com.kerosenelabs.kindling;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map.Entry;
import java.util.regex.Pattern;

import com.kerosenelabs.kindling.constant.HttpMethod;
import com.kerosenelabs.kindling.constant.HttpStatus;
import com.kerosenelabs.kindling.dto.HttpRequestHead;
import com.kerosenelabs.kindling.exception.KindlingException;

/**
 * One request read from a connection. The reader accepts the HTTP/1.1 subset Kindling serves: origin-form targets,
 * a Content-Length body and no transfer codings. Anything else is refused with a {@link Rejected} carrying the
 * response status, before any handler runs.
 */
public class HttpRequest {
    /** Largest request head, including the request line, the header lines and their line endings. */
    public static final int MAX_HEAD_BYTES = 16 * 1024;
    /** Largest request body. Larger declared lengths are refused before the body is read. */
    public static final int MAX_BODY_BYTES = 1024 * 1024;

    private static final Pattern TOKEN = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+");
    private static final Pattern LENGTH = Pattern.compile("[0-9]{1,10}");

    /** A request refused before any handler ran. {@link #status()} is the response the client should receive. */
    public static final class Rejected extends KindlingException {
        private final HttpStatus status;

        public Rejected(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }

        public HttpStatus status() {
            return status;
        }
    }

    private HttpMethod httpMethod;
    private String resource;
    private String path;
    private HashMap<String, String> queryParameters;
    private String protocolVersion;
    private HashMap<String, String> headers;
    private String content;

    /**
     * Read one request. Header names are normalized to lower case. The body is decoded as strict UTF-8.
     *
     * @param input the connection; it is read up to the end of this request only
     * @throws KindlingException a {@link Rejected} for a request the client should be told about, or a KindlingException
     *                           whose cause is the I/O failure when the connection failed
     */
    public HttpRequest(InputStream input) throws KindlingException {
        var in = input instanceof BufferedInputStream buffered ? buffered : new BufferedInputStream(input);
        try {
            List<String> messageHead = readMessageHead(in);

            HttpRequestHead httpRequestLine = parseRequestLine(messageHead.get(0));
            httpMethod = httpRequestLine.getHttpMethod();
            resource = httpRequestLine.getResource();
            protocolVersion = httpRequestLine.getProtocol();
            int question = resource.indexOf('?');
            path = question < 0 ? resource : resource.substring(0, question);
            queryParameters = question < 0 ? new HashMap<>() : parseQueryParameters(resource.substring(question + 1));

            headers = parseHttpHeaders(messageHead);
            content = readContent(in);
        } catch (SocketTimeoutException timeout) {
            throw new Rejected(HttpStatus.REQUEST_TIMEOUT, "Timed out while reading the request");
        } catch (IOException e) {
            throw new KindlingException(e);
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

    /**
     * Get every header, keyed by lower-case name. A repeated header other than Content-Length is joined with ", ".
     */
    public HashMap<String, String> getHeaders() {
        return headers;
    }

    /**
     * Get one header by name, ignoring case.
     *
     * @return the value, or null when the request did not send the header
     */
    public String getHeader(String name) {
        return headers.get(name.toLowerCase(Locale.ROOT));
    }

    public String getProtocolVersion() {
        return protocolVersion;
    }

    /**
     * Get the body decoded as UTF-8.
     *
     * @return the body, or null when the request has no body
     */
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
     * Read the message head one line at a time, up to the empty line that ends it. Lines end in LF; a CR before the LF
     * is removed.
     */
    private static List<String> readMessageHead(InputStream in) throws IOException, Rejected {
        var lines = new ArrayList<String>();
        int total = 0;
        while (true) {
            var raw = new ByteArrayOutputStream();
            while (true) {
                int b = in.read();
                if (b < 0) throw new EOFException("Connection closed before the end of the message head");
                if (++total > MAX_HEAD_BYTES) {
                    throw new Rejected(HttpStatus.REQUEST_HEADER_FIELDS_TOO_LARGE, "The request head is too large");
                }
                if (b == '\n') break;
                raw.write(b);
            }
            byte[] bytes = raw.toByteArray();
            int length = bytes.length > 0 && bytes[bytes.length - 1] == '\r' ? bytes.length - 1 : bytes.length;
            String line = new String(bytes, 0, length, StandardCharsets.ISO_8859_1);
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if ((c < 0x20 && c != '\t') || c == 0x7f) throw new Rejected(HttpStatus.BAD_REQUEST, "Control character in the request head");
            }
            if (line.isEmpty()) {
                if (lines.isEmpty()) throw new Rejected(HttpStatus.BAD_REQUEST, "Missing request line");
                return lines;
            }
            lines.add(line);
        }
    }

    /**
     * Parse the request line. An HTTP request line is always the first line in an
     * HTTP request message.
     * 
     * @param requestLine the first line of the head
     * @return HttpRequestLine object
     */
    private static HttpRequestHead parseRequestLine(String requestLine) throws Rejected {
        String[] parts = requestLine.split(" ", -1);
        if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) {
            throw new Rejected(HttpStatus.BAD_REQUEST, "Malformed request line");
        }
        HttpMethod method = null;
        for (HttpMethod candidate : HttpMethod.values()) {
            if (candidate.name().equals(parts[0])) method = candidate;
        }
        if (method == null) {
            if (!TOKEN.matcher(parts[0]).matches()) throw new Rejected(HttpStatus.BAD_REQUEST, "Malformed request method");
            throw new Rejected(HttpStatus.NOT_IMPLEMENTED, "Unsupported request method");
        }
        if (!parts[2].equals("HTTP/1.1") && !parts[2].equals("HTTP/1.0")) {
            if (parts[2].startsWith("HTTP/")) throw new Rejected(HttpStatus.HTTP_VERSION_NOT_SUPPORTED, "Unsupported HTTP version");
            throw new Rejected(HttpStatus.BAD_REQUEST, "Malformed protocol version");
        }
        if (!parts[1].startsWith("/") || parts[1].indexOf('\t') >= 0) throw new Rejected(HttpStatus.BAD_REQUEST, "The request target must start with /");
        return new HttpRequestHead(method, parts[1], parts[2]);
    }

    private static HashMap<String, String> parseQueryParameters(String query) throws Rejected {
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
                throw new Rejected(HttpStatus.BAD_REQUEST, "Malformed query encoding");
            }
        }
        return params;
    }

    /**
     * Parse the header lines. Names are case-insensitive and must be tokens; obsolete line folding is refused.
     * Conflicting Content-Length values and any Transfer-Encoding are refused.
     */
    private static HashMap<String, String> parseHttpHeaders(List<String> messageHead) throws Rejected {
        HashMap<String, String> headers = new HashMap<>();
        for (int n = 1; n < messageHead.size(); n++) {
            String line = messageHead.get(n);
            if (line.charAt(0) == ' ' || line.charAt(0) == '\t') {
                throw new Rejected(HttpStatus.BAD_REQUEST, "Obsolete line folding is not accepted");
            }
            int colon = line.indexOf(':');
            if (colon <= 0) throw new Rejected(HttpStatus.BAD_REQUEST, "Malformed header");
            String name = line.substring(0, colon);
            if (!TOKEN.matcher(name).matches()) throw new Rejected(HttpStatus.BAD_REQUEST, "Malformed header name");
            String key = name.toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).replaceAll("^[ \t]+|[ \t]+$", "");
            String previous = headers.get(key);
            if (previous != null) {
                if (key.equals("content-length")) {
                    if (!previous.equals(value)) throw new Rejected(HttpStatus.BAD_REQUEST, "Conflicting Content-Length headers");
                    continue;
                }
                value = previous + ", " + value;
            }
            headers.put(key, value);
        }
        if (headers.containsKey("transfer-encoding")) {
            throw new Rejected(HttpStatus.NOT_IMPLEMENTED, "Transfer-Encoding is not supported");
        }
        return headers;
    }

    /**
     * Read exactly the declared body. Writes must declare their length, and an over-size declaration is refused before
     * any body byte is read.
     */
    private String readContent(InputStream in) throws IOException, Rejected {
        String declared = headers.get("content-length");
        if (declared == null) {
            if (httpMethod == HttpMethod.POST || httpMethod == HttpMethod.PUT || httpMethod == HttpMethod.PATCH) {
                throw new Rejected(HttpStatus.LENGTH_REQUIRED, "Content-Length is required");
            }
            return null;
        }
        if (!LENGTH.matcher(declared).matches()) throw new Rejected(HttpStatus.BAD_REQUEST, "Invalid Content-Length");
        long length = Long.parseLong(declared);
        if (length > MAX_BODY_BYTES) throw new Rejected(HttpStatus.PAYLOAD_TOO_LARGE, "The request body is too large");
        if (length == 0) return null;
        byte[] bytes = in.readNBytes((int) length);
        if (bytes.length < length) throw new EOFException("Connection closed before the end of the body");
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalid) {
            throw new Rejected(HttpStatus.BAD_REQUEST, "The request body is not valid UTF-8");
        }
    }
}
