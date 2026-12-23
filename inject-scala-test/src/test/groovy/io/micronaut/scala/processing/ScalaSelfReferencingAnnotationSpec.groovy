/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.scala.processing

import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import spock.lang.TempDir

import javax.tools.ToolProvider
import java.nio.file.Files
import java.nio.file.Path

/**
 * An annotation type whose own meta-annotations name it, as Core declares
 * {@code @Indexed(Endpoint.class) @interface Endpoint}. Modelling it never ended.
 */
class ScalaSelfReferencingAnnotationSpec extends AbstractScalaTypeElementSpec {

    @TempDir
    Path workDirectory

    void "models an annotation whose meta-annotation has its class as a value"() {
        when:
        def element = buildClassElement('selfref.Marked', '''
package selfref

import scala.annotation.StaticAnnotation

class Holder(val value: Class[?]) extends StaticAnnotation

@Holder(classOf[Marker])
@jakarta.inject.Singleton
class Marker(val name: String = "") extends StaticAnnotation

@Marker("a")
class Marked
''')

        then:
        element.stringValue('selfref.Marker', 'name').get() == 'a'
        element.stringValue('selfref.Holder').get() == 'selfref.Marker'
        element.hasStereotype('jakarta.inject.Singleton')
    }

    void "models two annotations whose meta-annotations name each other, whichever is used first"() {
        when:
        def element = buildClassElement('mutual.Marked', """
package mutual

import scala.annotation.StaticAnnotation

class Holder(val value: Class[?]) extends StaticAnnotation

@Holder(classOf[Second])
@jakarta.inject.Singleton
class First extends StaticAnnotation

@Holder(classOf[First])
@jakarta.inject.Singleton
class Second extends StaticAnnotation

@$before
class Before

@$used
class Marked
""")

        then:
        element.hasStereotype('jakarta.inject.Singleton')
        element.stringValue('mutual.Holder').get() == "mutual.$before"

        where:
        before   | used
        'First'  | 'Second'
        'Second' | 'First'
    }

    void "models an annotation nested in the meta-annotations of its own declaration"() {
        when:
        def element = buildClassElement('nested.Marked', '''
package nested

import scala.annotation.StaticAnnotation

class Example(val value: Marker) extends StaticAnnotation

@Example(new Marker("x"))
@jakarta.inject.Singleton
class Marker(val name: String) extends StaticAnnotation

@Marker("a")
class Marked
''')

        then:
        element.stringValue('nested.Marker', 'name').get() == 'a'
        element.hasStereotype('jakarta.inject.Singleton')
        element.getAnnotation('nested.Example').getAnnotation('value').get().stringValue('name').get() == 'x'
    }

    void "models an annotation used only by another one before it is used itself"() {
        when: 'Outer is modelled while Inner, whose value it is nested in, is being modelled'
        def element = buildClassElement('nested.Marked', '''
package nested

import scala.annotation.StaticAnnotation

class Link(val value: Class[?]) extends StaticAnnotation

class Example(val value: Outer) extends StaticAnnotation

@Link(classOf[Inner])
@jakarta.inject.Singleton
class Outer(val name: String) extends StaticAnnotation

@Example(new Outer("x"))
class Inner extends StaticAnnotation

@Outer("first")
class Before

@Inner
class Between

@Outer("a")
class Marked
''')

        then:
        element.stringValue('nested.Outer', 'name').get() == 'a'
        element.hasStereotype('jakarta.inject.Singleton')
    }

    void "models an annotation on one of its own members"() {
        given:
        Path source = workDirectory.resolve('Marker.java')
        Files.writeString(source, '''
package member;

@jakarta.inject.Singleton
public @interface Marker {
    @Marker("described")
    String value();
}
''')
        Path library = Files.createDirectories(workDirectory.resolve('classes'))
        assert ToolProvider.systemJavaCompiler.run(null, null, null, '-d', library.toString(),
            '-classpath', System.getProperty('micronaut.scala.test.classpath'), source.toString()) == 0

        when:
        def element = buildClassElementAgainst([library], 'member.Marked', '''
package member

@Marker("a")
class Marked:
  def marker: Marker = null
''')
        def member = element.findMethod('marker').get().returnType.findMethod('value').get()

        then:
        element.stringValue('member.Marker').get() == 'a'
        element.hasStereotype('jakarta.inject.Singleton')
        member.stringValue('member.Marker').get() == 'described'
    }

    void "models an annotation on the classpath which names itself"() {
        given:
        Path source = workDirectory.resolve('Marker.java')
        Files.writeString(source, '''
package selfref;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

@io.micronaut.core.annotation.Indexed(Marker.class)
@jakarta.inject.Singleton
@Retention(RetentionPolicy.RUNTIME)
public @interface Marker {
}
''')
        Path library = Files.createDirectories(workDirectory.resolve('classes'))
        assert ToolProvider.systemJavaCompiler.run(null, null, null, '-d', library.toString(),
            '-classpath', System.getProperty('micronaut.scala.test.classpath'), source.toString()) == 0

        when:
        def element = buildClassElementAgainst([library], 'selfref.Marked', '''
package selfref

@Marker
class Marked
''')

        then:
        element.hasStereotype('jakarta.inject.Singleton')
        element.stringValue('io.micronaut.core.annotation.Indexed').get() == 'selfref.Marker'
    }
}
