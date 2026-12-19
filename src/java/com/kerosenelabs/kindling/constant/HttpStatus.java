package com.kerosenelabs.kindling.constant;

public enum HttpStatus {
    OK(200, "OK"),
    CREATED(201, "Created"),
    NO_CONTENT(204, "No Content"),
    MOVED_PERMANENTLY(301, "Moved Permanently"),
    FOUND(302, "Found"),
    SEE_OTHER(303, "See Other"),
    TEMPORARY_REDIRECT(307, "Temporary Redirect"),
    PERMANENT_REDIRECT(308, "Permanent Redirect"),
    BAD_REQUEST(400, "Bad Request"),
    UNAUTHORIZED(401, "Unauthorized"),
    FORBIDDEN(403, "Forbidden"),
    NOT_FOUND(404, "Not Found"),
    METHOD_NOT_ALLOWED(405, "Method Not Allowed"),
    REQUEST_TIMEOUT(408, "Request Timeout"),
    CONFLICT(409, "Conflict"),
    LENGTH_REQUIRED(411, "Length Required"),
    PAYLOAD_TOO_LARGE(413, "Payload Too Large"),
    UNSUPPORTED_MEDIA_TYPE(415, "Unsupported Media Type"),
    REQUEST_HEADER_FIELDS_TOO_LARGE(431, "Request Header Fields Too Large"),
    INTERNAL_SERVER_ERROR(500, "Internal Server Error"),
    NOT_IMPLEMENTED(501, "Not Implemented"),
    BAD_GATEWAY(502, "Bad Gateway"),
    SERVICE_UNAVAILABLE(503, "Service Unavailable"),
    GATEWAY_TIMEOUT(504, "Gateway Timeout"),
    HTTP_VERSION_NOT_SUPPORTED(505, "HTTP Version Not Supported");

    private final int number;
    private final String plainEnglish;

    HttpStatus(int number, String plainEnglish) {
        this.number = number;
        this.plainEnglish = plainEnglish;
    }

    /**
     * Get the number representation of this status code.
     * 
     * @return Int, ex: 200
     */
    public int getNumber() {
        return number;
    }

    /**
     * Whether this status sends the client to the URL in the Location header.
     */
    public boolean isRedirect() {
        return number >= 300 && number < 400;
    }

    /**
     * Get the plain english description of this status code.
     * 
     * @return String, ex: OK
     */
    public String getDescription() {
        return plainEnglish;
    }

    @Override
    public String toString() {
        return Integer.toString(number) + " " + plainEnglish;
    }
}
