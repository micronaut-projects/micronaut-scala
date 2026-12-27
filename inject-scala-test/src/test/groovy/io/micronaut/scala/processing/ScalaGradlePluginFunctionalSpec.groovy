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

import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

/**
 * Drives the compiler plugin through a real Gradle build, because how Gradle turns
 * {@code scalaCompilerPlugins} into {@code -Xplugin} arguments decides whether the plugin
 * can be published thin.
 *
 * <p>{@code -Xplugin} is a "load a plugin from each classpath" setting: dotty builds one
 * classloader per argument over the paths in that argument, and that loader does not see
 * the compile classpath. A thin jar therefore depends entirely on whether the build tool
 * emits one {@code -Xplugin} argument holding the whole classpath, or one per file.</p>
 *
 * <p>These tests answer that for Gradle: <strong>one per file</strong>. A jar carrying only
 * this plugin's classes fails with {@code NoClassDefFoundError} even when every dependency
 * is declared in {@code scalaCompilerPlugins} beside it, so the published artifact cannot be
 * thin for Gradle consumers.</p>
 *
 * <p>No repositories: every dependency is passed to the generated project as a file, so the
 * test is hermetic and does not resolve anything.</p>
 */
class ScalaGradlePluginFunctionalSpec extends Specification {

    @TempDir
    Path projectDir

    private static List<String> jarsOf(String property) {
        String value = System.getProperty(property)
        if (value == null || value.isEmpty()) {
            throw new IllegalStateException("System property [$property] is missing")
        }
        value.split(File.pathSeparator).findAll { it.endsWith('.jar') }
    }

    private static String pluginJar() {
        String jar = System.getProperty('micronaut.scala.plugin.jar')
        if (jar == null) {
            throw new IllegalStateException('System property [micronaut.scala.plugin.jar] is missing')
        }
        jar
    }

    /** The jars a generated project compiles against: the harness classpath, minus its own outputs. */
    private static List<String> compileJars() {
        jarsOf('micronaut.scala.test.classpath')
    }

    private static String fileList(Collection<String> paths) {
        paths.collect { "'" + it.replace('\\', '\\\\') + "'" }.join(', ')
    }

    private void writeProject(Collection<String> pluginFiles, Collection<String> visitorFiles = []) {
        projectDir.resolve('settings.gradle').toFile().text = "rootProject.name = 'consumer'\n"
        projectDir.resolve('build.gradle').toFile().text = """
plugins {
    id 'scala'
}

// Needed for the Zinc compiler Gradle resolves for itself; the build runs --offline so
// everything comes from the shared cache rather than the network.
repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}


dependencies {
    implementation files(${fileList(compileJars() + visitorFiles)})
    scalaCompilerPlugins files(${fileList(pluginFiles)})
}

// Records what Gradle actually handed the compiler, which is the thing under test.
tasks.withType(ScalaCompile).configureEach {
    // The plugin targets the JDK 25 baseline. Without a release Gradle infers Java 8 for
    // the generated project and dotty rejects the output version outright.
    options.release = 25
    scalaCompileOptions.additionalParameters = (scalaCompileOptions.additionalParameters ?: []) +
            ['-J--add-modules=java.compiler']
    doFirst {
        file("\$buildDir/plugin-files.txt").parentFile.mkdirs()
        file("\$buildDir/plugin-files.txt").text = scalaCompilerPlugins.files.join('\\n')
    }
}
"""
        Path source = projectDir.resolve('src/main/scala/demo')
        source.toFile().mkdirs()
        source.resolve('Demo.scala').toFile().text = '''
package demo

import jakarta.inject.Singleton

@Singleton
class Demo {
  def hi(): String = "hi"
}
'''
    }

    /**
     * Runs the repository's own Gradle wrapper against the generated project.
     *
     * <p>Deliberately the wrapper as a separate process rather than the TestKit runner:
     * TestKit brings Gradle's own Groovy onto the test classpath, which this repository's
     * Spock version refuses to run against, and a separate process is closer to what a user
     * actually does.</p>
     */
    private String run(Collection<String> pluginFiles) {
        writeProject(pluginFiles)
        return rerun()
    }

    /** Runs the build again over whatever is currently in the project directory. */
    private String rerun() {
        def root = System.getProperty('micronaut.scala.repository.root')
        // `gradlew` is a shell script, which Windows cannot execute; there the wrapper is
        // `gradlew.bat`, and a batch file is run through cmd.exe rather than directly. It is
        // named relative to the working directory: cmd.exe strips the outer quotes of a /c
        // command line that holds more than one quoted argument, so a quoted wrapper path and a
        // quoted -p path, both with spaces, would be split before Gradle started. This way only
        // the -p argument can need quotes.
        boolean windows = System.getProperty('os.name').toLowerCase(Locale.ROOT).startsWith('windows')
        def command = windows
            ? ['cmd.exe', '/c', '.\\gradlew.bat']
            : [new File(root, 'gradlew').absolutePath]
        command += ['-p', projectDir.toFile().absolutePath, 'compileScala', '--offline', '--stacktrace']
        def process = new ProcessBuilder(command).directory(new File(root)).redirectErrorStream(true).start()
        String output = process.inputStream.text
        int status = process.waitFor()
        if (status != 0) {
            throw new IllegalStateException("Consumer build failed:\n" + output)
        }
        output
    }

    void 'the published plugin generates a bean definition through a Gradle build'() {
        when:
        run([pluginJar()])

        then: 'the plugin ran, and the definition it writes is in the build output'
        projectDir.resolve('build/classes/scala/main/demo/$Demo$Definition.class').toFile().exists()
    }

    void 'the compiler plugin classpath is what the build declares'() {
        when: 'the plugin jar plus the jars it needs, as a thin publication would resolve'
        def pluginFiles = [pluginJar()] + jarsOf('micronaut.scala.plugin.runtimeClasspath')
        run(pluginFiles)

        then: 'every declared file reaches the compiler as a plugin path'
        def recorded = projectDir.resolve('build/plugin-files.txt').toFile().readLines()
        recorded.size() == pluginFiles.size()

        and: 'and the plugin still loads and runs with them alongside it'
        projectDir.resolve('build/classes/scala/main/demo/$Demo$Definition.class').toFile().exists()
    }
    /**
     * Repacks the published jar keeping only this plugin's own classes and descriptors, which
     * is what a thin publication would contain.
     */
    private String thinJar() {
        def source = new java.util.jar.JarFile(new File(pluginJar()))
        def target = projectDir.resolve('thin-plugin.jar').toFile()
        target.withOutputStream { out ->
            def jar = new java.util.jar.JarOutputStream(out)
            source.entries().each { entry ->
                boolean keep = entry.name == 'plugin.properties' ||
                        entry.name.startsWith('io/micronaut/scala/') ||
                        entry.name.startsWith('META-INF/services/')
                if (keep && !entry.isDirectory()) {
                    jar.putNextEntry(new java.util.zip.ZipEntry(entry.name))
                    source.getInputStream(entry).withStream { input -> jar << input }
                    jar.closeEntry()
                }
            }
            jar.finish()
        }
        source.close()
        target.absolutePath
    }

    void 'a thin plugin jar cannot load, even with its dependencies declared alongside it'() {
        given: '''the decisive case for packaging: if this loaded, the plugin jar would not
                  have to bundle what it compiles against'''
        def thin = thinJar()
        def dependencies = jarsOf('micronaut.scala.plugin.runtimeClasspath')

        when: 'the plugin carries only its own classes, with every dependency declared too'
        run([thin] + dependencies)

        then: 'Gradle passes each file as its own -Xplugin, and dotty gives each argument its'
        def e = thrown(IllegalStateException)

        and: 'own classloader -- so the plugin cannot see the jars declared beside it'
        e.message.contains('NoClassDefFoundError')
        e.message.contains('io/micronaut/inject/processing/ProcessingException')
    }

    void 'a thin plugin jar on its own cannot load either'() {
        given:
        def thin = thinJar()

        when: 'here the dependencies are only on the compile classpath, which it cannot see'
        run([thin])

        then:
        def e = thrown(IllegalStateException)
        e.message.contains('NoClassDefFoundError')
    }

    private java.nio.file.Path sourceDir() {
        projectDir.resolve('src/main/scala/demo')
    }

    private List<String> generatedDefinitions() {
        def classes = projectDir.resolve('build/classes/scala/main/demo').toFile()
        classes.exists() ? classes.list().findAll { it.endsWith('$Definition.class') }.sort() : []
    }

    private List<String> beanMarkers() {
        def markers = projectDir.resolve(
                'build/classes/scala/main/META-INF/micronaut/io.micronaut.inject.BeanDefinitionReference').toFile()
        markers.exists() ? markers.list().sort() : []
    }

    private void writeSource(String name, String body) {
        sourceDir().resolve(name + '.scala').toFile().text = """
package demo

import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import jakarta.inject.Singleton

$body
"""
    }

    /** Zinc compiles everything again once half of the sources have to be, so there must be more than those. */
    private void writeUnrelatedSources() {
        (1..6).each { writeSource("Unrelated$it", "class Unrelated$it") }
    }

    private File definition(String bean) {
        projectDir.resolve("build/classes/scala/main/demo/\$${bean}\$Definition.class").toFile()
    }

    private long definitionTime(String bean) {
        definition(bean).lastModified()
    }

    /** The class file as text, in which the names it has as constants can be found. */
    private String definitionText(String bean) {
        definition(bean).getText('ISO-8859-1')
    }

    private String visitorJar(Class<?>... types) {
        def target = projectDir.resolve('visitor.jar').toFile()
        target.withOutputStream { out ->
            def jar = new java.util.jar.JarOutputStream(out)
            types.each { type ->
                String path = type.name.replace('.', '/') + '.class'
                jar.putNextEntry(new java.util.zip.ZipEntry(path))
                type.classLoader.getResourceAsStream(path).withStream { input -> jar << input }
                jar.closeEntry()
            }
            jar.putNextEntry(new java.util.zip.ZipEntry('META-INF/services/io.micronaut.inject.visitor.TypeElementVisitor'))
            jar << types*.name.join('\n').bytes
            jar.closeEntry()
            jar.finish()
        }
        target.absolutePath
    }

    void 'a class generated for several sources outlives each of them'() {
        given:
        writeProject([pluginJar()], [visitorJar(RegistryGeneratingVisitor, RegistryGeneratingVisitor.Isolating)])
        writeUnrelatedSources()
        writeSource('ContributorA', 'class ContributorA')
        writeSource('ContributorB', 'class ContributorB')
        rerun()
        def classes = projectDir.resolve('build/classes/scala/main').toFile()
        def exists = { String name -> new File(classes, "demo/${name}.class").exists() }
        def marked = { String name -> new File(classes, "META-INF/micronaut/demo.Service/demo.$name").exists() }

        expect:
        ['Registry', 'OwnContributorA', 'OwnContributorB', 'UnnamedContributorA'].every { exists(it) && marked(it) }
        exists('ListedContributorA')

        when: 'one source changes, so the visitor of the registry sees that one alone'
        def other = new File(classes, 'demo/OwnContributorB.class')
        long untouched = other.lastModified()
        writeSource('ContributorA', 'class ContributorA:\n  def value: Int = 1')
        rerun()

        then:
        ['Registry', 'OwnContributorA', 'OwnContributorB', 'UnnamedContributorA'].every { exists(it) && marked(it) }
        other.lastModified() == untouched

        when: 'that source is deleted'
        sourceDir().resolve('ContributorA.scala').toFile().delete()
        rerun()

        then: 'the registry is still there for the other one, with its marker'
        exists('Registry')
        marked('Registry')

        and: 'what was generated for the deleted source alone is gone'
        !exists('OwnContributorA')
        !marked('OwnContributorA')
        exists('OwnContributorB')
        marked('OwnContributorB')

        and: 'a class which was written without naming an element is kept, with its marker'
        exists('UnnamedContributorA')
        marked('UnnamedContributorA')

        and: 'a class which a shared service file still lists is kept'
        new File(classes, 'META-INF/services/demo.Service').text.contains('demo.ListedContributorA')
        exists('ListedContributorA')
    }

    void 'a visitor of the whole module sees the classes an incremental build does not compile'() {
        given:
        writeProject([pluginJar()], [visitorJar(ModuleListingVisitor, ModuleListingVisitor.Isolating)])
        writeUnrelatedSources()
        writeSource('Book', '''
/** A book. */
@Introspected
case class Book(
  title: String,
  pages: Int)
''')
        writeSource('Library', '''
/** A library. */
@Introspected
class Library:
  /** Its name. */
  val name: String = "city"
  /** Finds one. */
  def find(title: String): Book = Book(title, 1)

object Shelf:
  /** On a shelf. */
  @Introspected
  class Item

/** One of all. */
@Introspected
object Only
''')
        def classes = projectDir.resolve('build/classes/scala/main').toFile()
        def listing = { new File(classes, 'META-INF/listing.txt').readLines() }
        def names = { new File(classes, 'META-INF/names.txt').readLines() }
        def times = {
            ['demo/Library.class', 'demo/ForLibrary.class', 'META-INF/micronaut/demo.Service/demo.ForLibrary']
                .collect { Files.getLastModifiedTime(classes.toPath().resolve(it)) }
        }
        String library = '/A library./demo.Library /Its name./name:java.lang.String name=city /Finds one./find()'
        String only = '/One of all./demo.Only$'
        String item = '/On a shelf./demo.Shelf$Item'
        rerun()

        expect:
        listing() == ['/A book./demo.Book title:java.lang.String pages:int', library, only, item]
        names() == ['demo.Book', 'demo.Library', 'demo.Only$', 'demo.Shelf$Item']

        when: 'one source changes in a way that no other has to be compiled for'
        def untouched = times()
        writeSource('Unrelated1', '@Introspected\nclass Unrelated1')
        rerun()

        then: 'all are there, as when all are compiled'
        listing() == ['/A book./demo.Book title:java.lang.String pages:int', library, only, item, 'demo.Unrelated1']
        names() == ['demo.Book', 'demo.Library', 'demo.Only$', 'demo.Shelf$Item', 'demo.Unrelated1']

        and: 'what there was for the others is not written again'
        times() == untouched

        when: 'a class changes which another one uses'
        writeSource('Book', '''
/** A book. */
@Introspected
case class Book(title: String, pages: Long)
''')
        writeSource('Library', new File(sourceDir().toFile(), 'Library.scala').text.split('jakarta.inject.Singleton')[1].replace('title, 1', 'title, 1L'))
        rerun()

        then:
        listing() == ['/A book./demo.Book title:java.lang.String pages:long', library, only, item, 'demo.Unrelated1']

        when: 'a source is deleted and another one changes'
        sourceDir().resolve('Unrelated1.scala').toFile().delete()
        writeSource('Unrelated2', 'class Unrelated2:\n  def value: Int = 1')
        rerun()

        then:
        listing() == ['/A book./demo.Book title:java.lang.String pages:long', library, only, item]
        names() == ['demo.Book', 'demo.Library', 'demo.Only$', 'demo.Shelf$Item']
        !new File(classes, 'demo/ForUnrelated1.class').exists()
    }

    void 'an incremental build has the literals of the fields it does not compile'() {
        given:
        writeProject([pluginJar()], [visitorJar(ModuleListingVisitor)])
        writeUnrelatedSources()
        writeSource('Literals', '''
@Introspected
class Literals:
  private val bool: Boolean = true
  private val byte: Byte = -1
  private val short: Short = 2
  private val char: Char = 'c'
  private val int: Int = -70000
  private val sum: Int = 1 + 2
  private val long: Long = 1099511627776L
  private val float: Float = 1.5f
  private val double: Double = -2.5
  private val nested: Map[String, List[Array[Int]]] = Map.empty
  private val empty: String = ""
  private val text: String = "a$b, caf\u00e9"
  private val inferred = "inferred"
  private val first, second: String = "shared"
  private val left, middle, right = 7
  final val constant = "constant"
  final val folded = 1 + 2
  private val singleton: 1 = one
  private def one: 1 = 1
  private var changing: String = "changing"
  private val computed: String = text.trim
  @Introspected
  class Inner:
    private val inner: Int = 5
object Literals:
  @Introspected
  class InCompanion
@Singleton
object Modelled:
  @Introspected
  class InObject
''')
        def listing = { projectDir.resolve('build/classes/scala/main/META-INF/listing.txt').toFile().readLines() }
        rerun()
        def compiled = listing()

        expect:
        compiled.size() == 5
        compiled[0].contains(' bool=true byte=-1 short=2 char=c int=-70000 long=1099511627776 float=1.5 double=-2.5 empty= text=a$b, caf\u00e9 inferred=inferred first=shared second=shared left=7 middle=7 right=7 constant=constant')
        !compiled[0].contains('sum=')
        !compiled[0].contains('folded=')
        !compiled[0].contains('singleton=')
        !compiled[0].contains('changing=')
        !compiled[0].contains('computed=')
        compiled[1] == 'demo.Literals$InCompanion of demo.Literals as demo.Literals.InCompanion'
        compiled[2].contains(' inner=5 of demo.Literals as demo.Literals.Inner')
        compiled[4].startsWith('demo.Modelled$InObject of demo.Modelled$ as ')

        when:
        writeSource('Unrelated1', 'class Unrelated1:\n  def value: Int = 2')
        rerun()

        then:
        listing() == compiled
    }

    void 'a class which refers to what is gone is visited when it is compiled again'() {
        given:
        writeProject([pluginJar()], [visitorJar(ModuleListingVisitor)])
        writeUnrelatedSources()
        writeSource('Source', '''
class Old
trait OldTrait[T]
class OldMarker(val value: String) extends scala.annotation.StaticAnnotation
object Source:
  type Base = Old
  type Trait = OldTrait[String]
  type Marker = OldMarker
  def first = Old()
''')
        writeSource('User', '''
@Introspected
class User:
  val first = Source.first
  def findFirst = Source.first

@Introspected
class Extending extends Source.Base:
  val name: String = "extending"

@Introspected
@Source.Marker("mixing")
class Mixing extends Source.Trait
''')
        def listing = { projectDir.resolve('build/classes/scala/main/META-INF/listing.txt').toFile().readLines() }
        rerun()

        expect:
        listing() == ['demo.Extending name:java.lang.String name=extending', 'demo.Mixing', 'demo.User first:demo.Old findFirst()']

        when: 'the build does not know yet that User has to be compiled again'
        writeSource('Source', '''
class New
trait NewTrait[T]
class NewMarker(val value: String) extends scala.annotation.StaticAnnotation
object Source:
  type Base = New
  type Trait = NewTrait[String]
  type Marker = NewMarker
  def first = New()
''')
        rerun()

        then:
        listing() == ['demo.Extending name:java.lang.String name=extending', 'demo.Mixing', 'demo.User first:demo.New findFirst()']
    }

    void 'an incremental build imports the same classes of a package'() {
        given:
        writeProject([pluginJar()], [visitorJar(ModuleListingVisitor)])
        writeUnrelatedSources()
        writeSource('Imports', '''
@io.micronaut.context.annotation.ClassImport(packages = Array("demo"), annotate = Array(classOf[Introspected]))
class Imports
''')
        writeSource('Imported', '''
class Imported:
  class Inner

@Singleton
object Only
''')
        def listing = { projectDir.resolve('build/classes/scala/main/META-INF/listing.txt').toFile().readLines() }
        rerun()
        def compiled = listing()

        expect:
        compiled.any { it.startsWith('demo.Imported') }
        compiled.any { it.startsWith('demo.Imported$Inner') }
        compiled.any { it.startsWith('demo.Only$') }

        when:
        writeSource('Unrelated1', 'class Unrelated1:\n  def value: Int = 2')
        rerun()

        then:
        listing() == compiled
    }

    void 'an incremental build has the imports and package objects which it does not compile'() {
        given:
        writeProject([pluginJar()], [visitorJar(ModuleListingVisitor)])
        writeUnrelatedSources()
        sourceDir().resolve('package.scala').toFile().text = '''
/** The demo. */
package object demo:
  val marker = 1
'''
        writeSource('Imports', '''
@io.micronaut.context.annotation.ClassImport(classes = Array(classOf[Imported]), annotate = Array(classOf[Introspected]))
class Imports
''')
        writeSource('Imported', 'class Imported:\n  def value: Int = 1')
        writeSource('Book', '@Introspected\nclass Book')
        def listing = { projectDir.resolve('build/classes/scala/main/META-INF/listing.txt').toFile().readLines() }
        rerun()

        expect:
        listing() == ['demo.Book in /The demo./', 'demo.Imported in /The demo./']

        when: 'the imported class changes, which the import and the package object are not compiled for'
        writeSource('Imported', 'class Imported:\n  def value: Int = 2')
        rerun()

        then:
        listing() == ['demo.Book in /The demo./', 'demo.Imported in /The demo./']

        when: 'another class changes'
        writeSource('Unrelated1', 'class Unrelated1:\n  def value: Int = 2')
        rerun()

        then:
        listing() == ['demo.Book in /The demo./', 'demo.Imported in /The demo./']
    }

    void 'a bean registered for methods of several sources goes with the source of the first'() {
        given: 'two methods of the same name'
        writeProject([pluginJar()], [visitorJar(RegisteringVisitor)])
        writeUnrelatedSources()
        writeSource('Made', 'class Made')
        writeSource('MakerA', 'class MakerA:\n  def make(): String = "a"')
        writeSource('MakerB', 'class MakerB:\n  def make(): String = "b"')
        rerun()
        def registeredClasses = { generatedDefinitions() - ['$Demo$Definition.class'] }
        def registeredMarkers = { beanMarkers() - ['demo.$Demo$Definition'] }

        expect:
        registeredClasses().size() == 1
        registeredMarkers().size() == 1

        when: 'the source of the second is deleted'
        sourceDir().resolve('MakerB.scala').toFile().delete()
        rerun()

        then:
        registeredClasses().size() == 1
        registeredMarkers().size() == 1

        when: 'the source of the first is deleted'
        sourceDir().resolve('MakerA.scala').toFile().delete()
        rerun()

        then:
        registeredClasses().empty
        registeredMarkers().empty
    }

    void 'the definition of a bean goes with its source'() {
        given: 'two beans, compiled together'
        writeProject([pluginJar()])
        writeUnrelatedSources()
        writeSource('Second', '@Singleton\nclass Second')
        rerun()

        expect:
        generatedDefinitions() == ['$Demo$Definition.class', '$Second$Definition.class']
        beanMarkers() == ['demo.$Demo$Definition', 'demo.$Second$Definition']

        when: 'one source is deleted and the project is rebuilt'
        long untouched = definitionTime('Demo')
        sourceDir().resolve('Second.scala').toFile().delete()
        rerun()

        then: 'its definition and marker are gone, and the other bean was not even compiled again'
        generatedDefinitions() == ['$Demo$Definition.class']
        beanMarkers() == ['demo.$Demo$Definition']
        definitionTime('Demo') == untouched
    }

    void 'what is no longer generated for a source which is still there is deleted'() {
        given:
        writeProject([pluginJar()])
        writeUnrelatedSources()
        writeSource('Second', '@Singleton\nclass Second')
        writeSource('Third', '@Introspected\nclass Third(val name: String)')
        rerun()
        def classes = projectDir.resolve('build/classes/scala/main').toFile()
        def generatedFor = { String type ->
            def found = []
            classes.eachFileRecurse { if (it.file && it.name.contains('$' + type + '$')) found << it.name }
            found
        }

        expect:
        !generatedFor('Second').empty
        !generatedFor('Third').empty

        when: 'the annotations are removed'
        long untouched = definitionTime('Demo')
        writeSource('Second', 'class Second')
        writeSource('Third', 'class Third(val name: String)')
        rerun()

        then:
        generatedFor('Second').empty
        generatedFor('Third').empty
        new File(classes, 'demo/Second.class').exists()
        new File(classes, 'demo/Third.class').exists()
        generatedDefinitions() == ['$Demo$Definition.class']

        and: 'the other bean was not compiled again'
        definitionTime('Demo') == untouched
    }

    void 'a definition outlives a change of another source it depends on'() {
        given: 'a bean with a superclass and a condition from other sources'
        writeProject([pluginJar()])
        writeUnrelatedSources()
        writeSource('Base', 'abstract class Base:\n  def value: Int = 1')
        writeSource('Condition', 'class Condition:\n  def value: Int = 1')
        writeSource('Second', '@Singleton\n@Requires(classes = Array(classOf[Condition]))\nclass Second extends Base')
        rerun()

        when: 'only the bodies of the others change, so the source of the bean is not compiled again'
        long untouched = definitionTime('Second')
        writeSource('Base', 'abstract class Base:\n  def value: Int = 2')
        writeSource('Condition', 'class Condition:\n  def value: Int = 2')
        rerun()

        then:
        generatedDefinitions() == ['$Demo$Definition.class', '$Second$Definition.class']
        beanMarkers() == ['demo.$Demo$Definition', 'demo.$Second$Definition']
        definitionTime('Second') == untouched

        when: 'the source of the bean changes, which no longer has the condition'
        assert definitionText('Second').contains('demo.Condition')
        writeSource('Second', '@Singleton\nclass Second extends Base:\n  def other: Int = 3')
        rerun()

        then: 'it is written again'
        generatedDefinitions() == ['$Demo$Definition.class', '$Second$Definition.class']
        beanMarkers() == ['demo.$Demo$Definition', 'demo.$Second$Definition']
        !definitionText('Second').contains('demo.Condition')
    }

    void 'the definition of an inherited factory method belongs to the source of the factory'() {
        given: 'a factory whose methods are declared in another source'
        writeProject([pluginJar()])
        writeUnrelatedSources()
        def base = { int value ->
            writeSource('Base', """class Product(val value: Int)

abstract class Base:
  @Bean
  def product(): Product = Product(value)
  def value: Int = $value""")
        }
        base(1)
        writeSource('Products', '@Factory\nclass Products extends Base')
        rerun()
        def definitions = generatedDefinitions()
        def markers = beanMarkers()

        expect: 'one for the factory, one for its product and one for the other bean'
        definitions.size() == 3
        markers.size() == 3

        when: 'only the body of the method changes, so the source of the factory is not compiled again'
        long untouched = definitionTime('Products')
        base(2)
        rerun()

        then:
        generatedDefinitions() == definitions
        beanMarkers() == markers
        definitionTime('Products') == untouched

        when: 'the factory is deleted'
        sourceDir().resolve('Products.scala').toFile().delete()
        rerun()

        then:
        generatedDefinitions() == ['$Demo$Definition.class']
        beanMarkers() == ['demo.$Demo$Definition']
    }

    void 'each bean gets its own marker file rather than a shared service file'() {
        given:
        writeProject([pluginJar()])
        sourceDir().resolve('Second.scala').toFile().text = '''
package demo

import jakarta.inject.Singleton

@Singleton
class Second
'''
        rerun()

        expect: 'one empty file per implementation, named for the class'
        beanMarkers() == ['demo.$Demo$Definition', 'demo.$Second$Definition']

        and: 'so a partial recompile cannot truncate the others, which a single'
        beanMarkers().every {
            projectDir.resolve(
                'build/classes/scala/main/META-INF/micronaut/io.micronaut.inject.BeanDefinitionReference'
            ).resolve(it).toFile().length() == 0
        }
    }

}
