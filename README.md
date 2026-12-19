# Kindling

*The fuel that'll ignite your application.*

A programmable TLS HTTP/1.1 server with no runtime dependencies.

## Key Features

* SSL/TLS only (using `SSLServerSocket`)
* No magic with visible control flow
* Light weight
* No runtime dependencies
* Virtual Threads

## Maven

Build with a JDK 21 installation and Maven using `mvn clean verify`. The Maven build shares the Espresso source tree. The library jar includes the MIT license and omits the example Main class. JUnit is used only for tests.

To use Kindling, add the repository and dependency to your project.

```xml
<repositories>
    <repository>
        <id>github</id>
        <url>https://maven.pkg.github.com/kerosene-labs/kindling</url>
        <snapshots><enabled>false</enabled></snapshots>
    </repository>
</repositories>
<dependencies>
    <dependency>
        <groupId>io.kerosenelabs</groupId>
        <artifactId>kindling</artifactId>
        <version>0.8.0</version>
    </dependency>
</dependencies>
```

[Configure GitHub Packages authentication](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-apache-maven-registry) for the server ID `github` using a token with package read access. Keep credentials outside the project. To build without registry credentials, check out the matching tag and run `mvn clean install` locally. The Java package remains `com.kerosenelabs.kindling`.

Maintainers publish by pushing a version tag matching the POM, such as `v0.8.0`. The Maven workflow tests and analyzes the tagged revision before deploying to GitHub Packages. Pull requests only run verification.

## Using a caller-owned TLS socket

Install handlers before serving. Given a configured `SSLContext context`, the caller can choose the binding and TLS settings without changing JVM properties.

```java
try (var listener = (SSLServerSocket) context.getServerSocketFactory()
        .createServerSocket(0, 10, InetAddress.getLoopbackAddress())) {
    System.out.println(listener.getLocalPort());
    KindlingServer.getInstance().serve(listener);
}
```

The call blocks. Close the listener from another thread to stop accepting connections. Workers already handling requests may finish later. Other accept failures propagate as IOException. The existing port and keystore overload remains available.

## Reading request bodies and methods

Kindling parses `GET`, `POST`, `PUT`, `PATCH` and `DELETE`. Any other method, a `Transfer-Encoding` header, or an HTTP version other than 1.0 or 1.1 is refused before a handler runs. `POST`, `PUT` and `PATCH` must declare a `Content-Length`, or they receive 411. A declared body over 1 MiB receives 413 before any body byte is read. `getContent()` returns the body decoded as strict UTF-8, or null when there is none. Invalid UTF-8 receives 400. The body is read by byte count, so a multibyte character split across reads arrives intact.

`getHeader(name)` ignores case. `getHeaders()` is keyed by lower-case name, and a repeated header other than `Content-Length` is joined with `, `. A silent client receives 408 after 10 seconds, including during the TLS handshake.

Every response closes its connection. `HttpResponse.Builder` writes a 204 without a body, Content-Type or Content-Length. Header names and values may not contain line breaks or non-ASCII characters.

## Sending redirects and text

Set a redirect status (`MOVED_PERMANENTLY`, `FOUND`, `SEE_OTHER`, `TEMPORARY_REDIRECT` or `PERMANENT_REDIRECT`) and a `Location` header. Building a redirect without one throws `IllegalArgumentException`. Kindling sends the location as written. Validate a destination that comes from a request before using it.

```java
var headers = new HashMap<>(Map.of("Location", "/home"));
return new HttpResponse.Builder().status(HttpStatus.SEE_OTHER).headers(headers).build();
```

Bodies are always UTF-8, so `contentType` adds `; charset=utf-8` to `text/` types, including the default `text/plain`. For any other type or parameter, set a `Content-Type` header and leave `contentType` unset. That value is sent unchanged.

## Reading query values

`getResource()` preserves the raw request target. `getPath()` stops at the first question mark. The existing `getQueryParmeters()` accessor returns UTF-8 form-decoded values. A bare key or an empty value maps to an empty string. Empty pairs are skipped and the last value wins for repeated keys. Use the raw target when duplicates or the distinction between `?key` and `?key=` matter. Malformed percent escapes return HTTP 400 before handler dispatch.

## Handling server errors

A `RequestHandler` deals with its own exceptions in `handleError`. An `ErrorHandler` covers everything outside that. Override the methods you need and install it before serving.

```java
server.setErrorHandler(new ErrorHandler() {
    @Override
    public void onConnectionFailure(ConnectionPhase phase, IOException error) {
        logger.log(Level.WARNING, "Connection failed during {0}", phase);
    }
});
```

| Method | Called when | Default |
| --- | --- | --- |
| `onMalformedRequest` | The request is refused before dispatch: unparseable, unsupported method (501), missing length (411), oversized body (413), slow read (408) or a malformed query escape | The status carried by `HttpRequest.Rejected`, with its description |
| `onHandlerFailure` | `accepts` or `handleError` throws, or a handler throws an `Error` | Print the stack trace, plain 500 |
| `onConnectionFailure` | The TLS handshake, request read or response write fails | Print the stack trace |

Return null from the first two to close the connection without a response. Each method runs on the worker thread for that connection, so `Thread.currentThread().getName()` matches the name seen by the request handler. Exception messages can quote client data. Leave them out of logs that must not retain it.

## Example

Below is an example implementation of a Kindling Server with a simple request handler that responds with a JSON object
to a `GET` request on the `/` resource.

```java
public class Main {
    public static void main(String[] args) throws KindlingException {

        KindlingServer server = KindlingServer.getInstance();

        // test request handler
        server.installRequestHandler(new RequestHandler() {
            /**
             * Tell the server what type of request this handler can work with
             */
            @Override
            public boolean accepts(HttpRequest httpRequest) throws KindlingException {
                return httpRequest.getHttpMethod().equals(HttpMethod.GET) && httpRequest.getResource().equals("/");
            }

            /**
             * Do your business logic here
             */
            @Override
            public HttpResponse handle(HttpRequest httpRequest) throws KindlingException {
                return new HttpResponse.Builder()
                        .status(HttpStatus.OK)
                        .contentType(MimeType.APPLICATION_JSON)
                        .content("{\"key\": \"value\"}")
                        .build();
            }
        });

        // serve our server
        server.serve(8443, Path.of("keystore.p12"), "password");
    }
}

```

Let's break down the components above.

* KindlingServer
  * The singleton that contains the application context
  * Manages the `SSLServerSocket` and the virtual thread that is assigned to each request
* RequestHandler
  * Accepts
    * Called when a request is received
    * Return a boolean telling the server if we can handle this request
  * Handle
    * If the `accepts()` method returns true, `handle()` is called
    * Do your business logic here, returning an `HttpResponse`
* Server Serve
  * Start serving the `SSLServerSocket` on the provided port with the given `P12` keystore
