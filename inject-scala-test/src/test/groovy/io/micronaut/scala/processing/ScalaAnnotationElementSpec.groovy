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

import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.PropertySource
import io.micronaut.core.annotation.AnnotationBuilder
import io.micronaut.core.annotation.AnnotationBuilderRegistry
import io.micronaut.core.annotation.AnnotationClassValue
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.core.annotation.AnnotationValueProvider
import io.micronaut.core.annotation.Generated
import io.micronaut.core.annotation.Introspected
import io.micronaut.inject.ast.AnnotationElement
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaCompiler
import jakarta.inject.Named
import jakarta.inject.Singleton
import spock.lang.TempDir

import javax.tools.ToolProvider
import java.lang.annotation.ElementType
import java.lang.annotation.RetentionPolicy
import java.nio.file.Files
import java.nio.file.Path

/**
 * Annotation interfaces as elements, ported from the Kotlin module's
 * {@code KotlinAnnotationElementSpec}, and the builders generated for them, ported from the
 * Java module's {@code AnnotationBuildersSpec}. The annotations are written in Java, since
 * those of Scala are classes.
 */
class ScalaAnnotationElementSpec extends AbstractScalaTypeElementSpec {

    private static final String ANNOTATIONS = '''
package lib;

import java.lang.annotation.*;

public class Holder {

    public enum Shade { LIGHT, DARK }

    public @interface Marker { }

    @Retention(RetentionPolicy.RUNTIME)
    public @interface Tag {
        String value() default "none";
        int weight() default 1;
    }

    @Marker
    @Inherited
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Sample {
        String name();
        int count() default 3;
        long big() default 4L;
        boolean flag() default true;
        double ratio() default 0.5;
        float fraction() default 1.5f;
        byte small() default 1;
        short tiny() default 2;
        char letter() default 'x';
        Class<?> type() default Object.class;
        Class<?>[] types() default {String.class};
        Shade shade() default Shade.DARK;
        Shade[] shades() default {Shade.LIGHT};
        @Marker String[] names() default {"a", "b"};
        int[] numbers() default {1, 2};
        Tag tag() default @Tag("default");
        Tag[] tags() default {@Tag("one")};
        String empty() default "";
    }

    @Target({ElementType.METHOD, ElementType.TYPE_USE})
    @Retention(RetentionPolicy.SOURCE)
    @Repeatable(Repeats.class)
    public @interface Repeat { String value(); }

    @Target({ElementType.METHOD, ElementType.TYPE_USE})
    @Retention(RetentionPolicy.SOURCE)
    public @interface Repeats { Repeat[] value(); }

    @Target({})
    public @interface Untargeted { }

    @Target(ElementType.FIELD)
    public @interface One { }

    @Sample(name = "jvm", count = 9)
    public static class Annotated { }

    @interface Hidden { }

    public @interface Dollar { String foo$bar() default "x"; }
}
'''

    @TempDir
    Path dir

    void 'an annotation interface is an annotation element'() {
        expect:
        annotation('lib.Holder$Sample').inherited
        !annotation('lib.Holder$Tag').inherited
        annotation(Introspected.name).inherited
        !annotation(Singleton.name).inherited

        and: 'and so is a copy'
        with(annotation('lib.Holder$Repeat').withAnnotationMetadata(AnnotationMetadata.EMPTY_METADATA)) {
            it instanceof AnnotationElement
            it.targets == EnumSet.of(ElementType.METHOD, ElementType.TYPE_USE)
            it.repeatableContainer.get() == 'lib.Holder$Repeats'
            it.retentionPolicy == RetentionPolicy.SOURCE
            it.members*.name == ['value']
        }
    }

    void 'an annotated use of an annotation interface is an annotation element'() {
        given:
        def element = buildClassElementAgainst([annotations()], 'app.Uses', '''
package app

class Uses(val field: lib.Holder.Sample | Null, val array: Array[lib.Holder.Sample] | Null)
''')
        def fields = element.getEnclosedElements(ElementQuery.ALL_FIELDS).collectEntries { [it.name, it.type] }

        expect:
        fields.values().every { it instanceof AnnotationElement && it.nullable && it.members.size() == 18 }
        fields.field.hasAnnotation('lib.Holder$Marker')
        fields.array.array
        fields.array.fromArray() instanceof AnnotationElement
        !annotation('lib.Holder$Sample').nullable
    }

    void 'a member of a Java annotation can have a dollar sign in its name'() {
        given:
        def members = annotation('lib.Holder$Dollar').members

        expect:
        members*.name == ['foo$bar']
        members[0].defaultValue.get() == 'x'
    }

    void 'an annotated use has what is added to its annotation interface later'() {
        given:
        def element = buildClassElementAgainst([annotations()], 'app.Uses', '''
package app

class Uses(val field: lib.Holder.Sample | Null, val plain: lib.Holder.Sample)
''')
        def visitorContext = element.visitorContext
        def type = element.getEnclosedElements(ElementQuery.ALL_FIELDS.named('field')).first().type
        def array = type.withArrayDimensions(1)
        def declaration = visitorContext.getClassElement('lib.Holder$Sample').get()

        expect:
        !type.hasAnnotation('test.Added')

        when:
        declaration.annotate('test.Added')

        then:
        type.hasAnnotation('test.Added')
        type.nullable
        array.fromArray().hasAnnotation('test.Added')
        !array.hasAnnotation('test.Added') // an array has annotations of its own, as that of any class
        !declaration.nullable

        when: 'the use is annotated'
        type.annotate('test.Own')

        then:
        type.hasAnnotation('test.Own')
        !declaration.hasAnnotation('test.Own')
    }

    void 'a trait that extends StaticAnnotation is no annotation element'() {
        given:
        def element = buildClassElement('test.TagBase', '''
package test

trait TagBase extends scala.annotation.StaticAnnotation
class Tag extends TagBase
''')

        expect:
        element.interface
        !(element instanceof AnnotationElement)
    }

    void 'the targets, the container and the retention are those of the declaration'() {
        expect:
        annotation('lib.Holder$Repeat').targets == EnumSet.of(ElementType.METHOD, ElementType.TYPE_USE)
        annotation('lib.Holder$One').targets == EnumSet.of(ElementType.FIELD)
        annotation('lib.Holder$Untargeted').targets.empty
        annotation('lib.Holder$Tag').targets == AnnotationElement.DEFAULT_TARGETS
        annotation(Introspected.name).targets == EnumSet.copyOf(Introspected.getAnnotation(java.lang.annotation.Target).value().toList())

        and:
        annotation('lib.Holder$Repeat').repeatableContainer == Optional.of('lib.Holder$Repeats')
        annotation('lib.Holder$Tag').repeatableContainer.empty
        annotation(Property.name).repeatableContainer == Optional.of(PropertySource.name)

        and:
        annotation('lib.Holder$Repeat').retentionPolicy == RetentionPolicy.SOURCE
        annotation('lib.Holder$One').retentionPolicy == RetentionPolicy.RUNTIME
        annotation('lib.Holder$Tag').retentionPolicy == RetentionPolicy.RUNTIME
        annotation(Generated.name).retentionPolicy == RetentionPolicy.CLASS
    }

    void 'the members are in declaration order with their types, defaults and annotations'() {
        given:
        def sample = annotation('lib.Holder$Sample')
        def members = sample.members.collectEntries { [it.name, it] }

        expect:
        members.keySet().toList() == ['name', 'count', 'big', 'flag', 'ratio', 'fraction', 'small', 'tiny', 'letter', 'type',
                                      'types', 'shade', 'shades', 'names', 'numbers', 'tag', 'tags', 'empty']
        members.values().every { it.declaringType.name == 'lib.Holder$Sample' }
        members.name.type.name == 'java.lang.String'
        members.count.primitive
        members.type.type.name == 'java.lang.Class'
        members.shade.type.enum
        members.values().findAll { it.array }*.name == ['types', 'shades', 'names', 'numbers', 'tags']
        members.tag.type instanceof AnnotationElement
        members.tags.type instanceof AnnotationElement
        members.tags.type.fromArray().members*.name == ['value', 'weight']

        and:
        members.name.defaultValue.empty
        members.count.defaultValue.get() == 3
        members.empty.defaultValue.get() == ''
        members.shade.defaultValue.get() == 'DARK'
        members.names.defaultValue.get() == ['a', 'b'] as String[]
        ((AnnotationClassValue) members.type.defaultValue.get()).name == 'java.lang.Object'
        ((AnnotationValue) members.tag.defaultValue.get()).stringValue().get() == 'default'

        and: 'the annotations of a member are its own'
        members.values().findAll { it.hasAnnotation('lib.Holder$Marker') }*.name == ['names']

        and: 'of an annotation of a library too'
        annotation(Named.name).members*.name == ['value']
        annotation(Named.name).members[0].defaultValue.get() == ''
        annotation(Singleton.name).members.empty
        annotation(Property.name).members*.name == ['name', 'value', 'defaultValue']
    }

    void 'an annotation interface in a Java source of the same compilation is an annotation element'() {
        given:
        def types = [:]
        ScalaCompiler.compile([
            ScalaCompiler.SourceFile.java('lib.Holder', ANNOTATIONS),
            ScalaCompiler.SourceFile.scala('app.Uses', '''
package app

class Uses(val sample: lib.Holder.Sample, val repeat: lib.Holder.Repeat)
''')], [], [], { ClassElement element ->
            if (element.name == 'app.Uses') {
                element.getEnclosedElements(ElementQuery.ALL_FIELDS).each { types[it.name] = it.type }
            }
        })

        expect:
        types.sample instanceof AnnotationElement
        types.sample.inherited
        types.sample.retentionPolicy == RetentionPolicy.RUNTIME
        types.sample.members*.name.take(3) == ['name', 'count', 'big']
        types.sample.members*.name.size() == 18
        types.sample.members[1].type.primitive
        // The compiler's Java parser skips the value of a default
        types.sample.members*.defaultValue.every { it.empty }
        types.repeat.targets == EnumSet.of(ElementType.METHOD, ElementType.TYPE_USE)
        types.repeat.repeatableContainer == Optional.of('lib.Holder$Repeats')
        types.repeat.retentionPolicy == RetentionPolicy.SOURCE
    }

    void 'an annotation of Scala is a class, not an annotation interface'() {
        given:
        def element = buildClassElement('test.Tagged', '''
package test

import scala.annotation.StaticAnnotation

class tagged(val value: String) extends StaticAnnotation
class Tagged(val field: tagged)
''')

        expect:
        !(element.getEnclosedElements(ElementQuery.ALL_FIELDS).first().type instanceof AnnotationElement)
    }

    void 'the builders of the annotations registered on a class are generated, with those of their members'() {
        given:
        def classLoader = buildHolder('classOf[lib.Holder.Sample]')
        def samples = builder(classLoader, 'app.Registered', 'lib.Holder$Sample')
        def tags = builder(classLoader, 'app.Registered', 'lib.Holder$Tag')
        def jvm = classLoader.loadClass('lib.Holder$Annotated').getAnnotation(classLoader.loadClass('lib.Holder$Sample'))

        when:
        def sample = samples.build([name: 'n', count: '7', shade: 'LIGHT', type: 'java.lang.Long', names: 'p,q', numbers: [3, '4'],
                                    shades: ['DARK', 'LIGHT'], tags: [tags.build([value: 't'])]])

        then:
        sample.name() == 'n'
        sample.count() == 7
        sample.big() == 4L
        sample.flag()
        sample.ratio() == 0.5d
        sample.fraction() == 1.5f
        sample.small() == (byte) 1
        sample.tiny() == (short) 2
        sample.letter() == (char) 'x'
        sample.type() == Long
        sample.types() == [String] as Class[]
        sample.shade().name() == 'LIGHT'
        sample.shades()*.name() == ['DARK', 'LIGHT']
        sample.names() == ['p', 'q'] as String[]
        sample.numbers() == [3, 4] as int[]
        sample.tag().value() == 'default'
        sample.tags()*.value() == ['t']
        ((AnnotationValueProvider) sample).annotationValue().stringValue('shade').get() == 'LIGHT'

        and: 'they are equal to the annotations of the JVM'
        with(samples.build([name: 'jvm', count: 9])) {
            it == jvm
            jvm == it
            it.hashCode() == jvm.hashCode()
        }
        samples.build(samples.toMap(jvm)) == jvm
    }

    void 'the builder of an annotation of a library is generated and listed as a service'() {
        given:
        def classLoader = buildHolder('classOf[jakarta.inject.Named], classOf[io.micronaut.context.annotation.Requirements]')

        expect:
        builder(classLoader, 'app.Registered', 'jakarta.inject.Named').build([value: 'n']).value() == 'n'
        builder(classLoader, 'app.Registered', 'io.micronaut.context.annotation.Requires').build([property: 'a']).property() == 'a'
        Files.exists(output.resolve('META-INF/micronaut/' + AnnotationBuilder.name + '/app.Registered$jakarta_inject_Named' + AnnotationBuilderRegistry.BUILDER_SUFFIX))
    }

    private Path output

    private ClassLoader buildHolder(String types) {
        def compilation = ScalaCompiler.compile([ScalaCompiler.SourceFile.scala('app.Registered', '''
package app

import io.micronaut.core.annotation.RegisterAnnotations

@RegisterAnnotations(Array(ANNOTATIONS))
class Registered
'''.replace('ANNOTATIONS', types))], [], [annotations()], { })
        output = compilation.outputDirectory()
        return compilation.classLoader()
    }

    private static AnnotationBuilder builder(ClassLoader classLoader, String holder, String annotation) {
        String name = holder + '$' + AnnotationBuilderRegistry.mangle(annotation) + AnnotationBuilderRegistry.BUILDER_SUFFIX
        return (AnnotationBuilder) classLoader.loadClass(name).getDeclaredConstructor().newInstance()
    }

    private AnnotationElement annotation(String name) {
        def element = buildClassElementAgainst([annotations()], 'app.Uses', "package app\n\nclass Uses(val field: ${name.replace('$', '.')})\n")
        return (AnnotationElement) element.getEnclosedElements(ElementQuery.ALL_FIELDS).first().type
    }

    private Path annotations() {
        Path source = Files.createDirectories(dir.resolve('src/lib')).resolve('Holder.java')
        Path classes = Files.createDirectories(dir.resolve('classes'))
        if (!Files.exists(source)) {
            Files.writeString(source, ANNOTATIONS)
            assert ToolProvider.systemJavaCompiler.run(null, null, null, '-proc:none', '-d', classes.toString(), source.toString()) == 0
        }
        return classes
    }
}
