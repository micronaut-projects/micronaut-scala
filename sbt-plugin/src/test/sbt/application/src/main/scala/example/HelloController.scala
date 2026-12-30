package example

import io.micronaut.http.annotation.{Controller, Get}

@Controller("/hello")
class HelloController(greeting: Greeting):

  @Get(produces = Array("text/plain"))
  def index(): String = greeting.text
