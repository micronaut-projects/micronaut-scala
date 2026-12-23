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
package io.micronaut.scala.validation;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.core.annotation.Internal;
import io.micronaut.validation.validator.extractors.ValueExtractorDefinition;
import io.micronaut.validation.validator.extractors.ValueExtractorRegistry;
import jakarta.inject.Singleton;
import jakarta.validation.valueextraction.ValueExtractor;
import jakarta.validation.valueextraction.ValueExtractorDeclarationException;
import scala.Option;
import scala.Tuple2;
import scala.collection.Iterator;
import scala.collection.Map;
import scala.collection.Seq;
import scala.collection.Set;

/**
 * Lets Micronaut Validation apply constraints to the elements of {@code Option} and Scala
 * collections.
 *
 * <p>The extractors are added to the registry rather than declared as beans, because the registry
 * refuses a second extractor for one type argument: an extractor which the application declares
 * for a Scala type is there first, and is used instead of the one here.</p>
 *
 * <p>There is no extractor for every Scala {@code Iterable}. A {@code Map} is one too, and
 * Micronaut Validation takes any extractor whose type matches.</p>
 */
@Internal
@Singleton
@Requires(classes = ValueExtractorRegistry.class)
final class ScalaValueExtractors implements BeanCreatedEventListener<ValueExtractorRegistry> {

    @Override
    public ValueExtractorRegistry onCreated(BeanCreatedEvent<ValueExtractorRegistry> event) {
        ValueExtractorRegistry registry = event.getBean();
        // An empty option is validated as null, as an empty java.util.Optional is
        add(registry, Option.class, 0, (option, receiver) ->
            receiver.value(null, option.isEmpty() ? null : option.get()));
        add(registry, Seq.class, 0, (seq, receiver) -> {
            Iterator<?> elements = seq.iterator();
            int index = 0;
            while (elements.hasNext()) {
                receiver.indexedValue("<list element>", index++, elements.next());
            }
        });
        add(registry, Set.class, 0, (set, receiver) -> {
            Iterator<?> elements = set.iterator();
            while (elements.hasNext()) {
                receiver.iterableValue("<iterable element>", elements.next());
            }
        });
        add(registry, Map.class, 0, (map, receiver) -> {
            Iterator<?> entries = map.iterator();
            while (entries.hasNext()) {
                Tuple2<?, ?> entry = (Tuple2<?, ?>) entries.next();
                receiver.keyedValue("<map key>", entry._1(), entry._1());
            }
        });
        add(registry, Map.class, 1, (map, receiver) -> {
            Iterator<?> entries = map.iterator();
            while (entries.hasNext()) {
                Tuple2<?, ?> entry = (Tuple2<?, ?>) entries.next();
                receiver.keyedValue("<map value>", entry._1(), entry._2());
            }
        });
        return registry;
    }

    private static <T> void add(ValueExtractorRegistry registry, Class<T> containerType, int typeArgumentIndex, ValueExtractor<T> extractor) {
        try {
            registry.addValueExtractor(new ValueExtractorDefinition<>(containerType, Object.class, typeArgumentIndex, false, extractor));
        } catch (ValueExtractorDeclarationException e) {
            // The application has its own extractor for this type argument
        }
    }
}
