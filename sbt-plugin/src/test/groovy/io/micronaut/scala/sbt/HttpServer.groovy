package io.micronaut.scala.sbt

import groovy.transform.CompileStatic

/**
 * What a test knows about the server of an application that runs in another process: its port.
 */
@CompileStatic
class HttpServer {

    final int port

    HttpServer(int port = new ServerSocket(0).withCloseable { it.localPort }) {
        this.port = port
    }

    /** What the server answers, or the reason why it does not. */
    String get(String path) {
        try {
            new URI("http://localhost:$port$path").toURL().text
        } catch (IOException e) {
            e.message
        }
    }

    boolean isListening() {
        isListening(port)
    }

    static boolean isListening(int port) {
        try {
            new Socket('localhost', port).close()
            true
        } catch (IOException ignored) {
            false
        }
    }
}
