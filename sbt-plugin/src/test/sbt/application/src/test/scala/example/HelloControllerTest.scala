package example

import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

import scala.compiletime.uninitialized

@MicronautTest
class HelloControllerTest:

  @Inject
  @Client("/")
  var client: HttpClient = uninitialized

  @Test
  def greets(): Unit =
    assertEquals("Hello", client.toBlocking.retrieve("/hello"))
