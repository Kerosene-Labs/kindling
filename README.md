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
        <version>0.5.1</version>
    </dependency>
</dependencies>
```

[Configure GitHub Packages authentication](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-apache-maven-registry) for the server ID `github` using a token with package read access. Keep credentials outside the project. To build without registry credentials, check out the matching tag and run `mvn clean install` locally. The Java package remains `com.kerosenelabs.kindling`.

Maintainers publish by pushing a version tag matching the POM, such as `v0.5.1`. The Maven workflow tests and analyzes the tagged revision before deploying to GitHub Packages. Pull requests only run verification.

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

## Reading query values

`getResource()` preserves the raw request target. `getPath()` stops at the first question mark. The existing `getQueryParmeters()` accessor returns UTF-8 form-decoded values. A bare key or an empty value maps to an empty string. Empty pairs are skipped and the last value wins for repeated keys. Use the raw target when duplicates or the distinction between `?key` and `?key=` matter. Malformed percent escapes return HTTP 400 before handler dispatch.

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
