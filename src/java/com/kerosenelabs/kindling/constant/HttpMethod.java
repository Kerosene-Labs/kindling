package com.kerosenelabs.kindling.constant;

/** Methods Kindling parses. Any other request method is answered with 501 before a handler runs. */
public enum HttpMethod {
    GET,
    PUT,
    POST,
    PATCH,
    DELETE,
}
