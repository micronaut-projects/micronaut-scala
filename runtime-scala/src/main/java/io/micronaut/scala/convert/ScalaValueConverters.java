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
package io.micronaut.scala.convert;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionContext;
import io.micronaut.core.convert.MutableConversionService;
import io.micronaut.core.convert.TypeConverter;
import io.micronaut.core.convert.exceptions.ConversionErrorException;
import io.micronaut.core.type.Argument;
import scala.concurrent.duration.Duration;
import scala.concurrent.duration.FiniteDuration;
import scala.jdk.javaapi.DurationConverters;
import scala.jdk.javaapi.FutureConverters;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Converters for the Scala value types an application declares where a Java one would declare
 * the {@code java.*} equivalent: a Scala 3 enum, {@code scala.math.BigDecimal} and
 * {@code BigInt}, a {@code scala.concurrent.duration.Duration}, and a
 * {@code scala.concurrent.Future}.
 *
 * <p>Each reuses what Core already does for the Java type and only translates the result, so a
 * duration is written the way it is for a {@code java.time.Duration} ({@code 10s},
 * {@code PT1M}) and a number accepts what Core accepts for a {@code BigDecimal}.</p>
 */
@Internal
final class ScalaValueConverters {

    private final MutableConversionService conversionService;

    ScalaValueConverters(MutableConversionService conversionService) {
        this.conversionService = conversionService;
    }

    void register() {
        // A Scala 3 enum that does not extend java.lang.Enum is not reached by Core's
        // CharSequence -> Enum, so it could not be bound from configuration, a query value or a
        // map key. One that does extend java.lang.Enum still reaches Core's converter first:
        // the target's superclasses are walked before its interfaces.
        add(CharSequence.class, scala.reflect.Enum.class, this::toScalaEnum);

        add(CharSequence.class, scala.math.BigDecimal.class,
            (value, targetType, context) -> convert(value, BigDecimal.class, context).map(decimal -> scala.math.BigDecimal$.MODULE$.apply(decimal)));
        add(Number.class, scala.math.BigDecimal.class,
            (value, targetType, context) -> convert(value, BigDecimal.class, context).map(decimal -> scala.math.BigDecimal$.MODULE$.apply(decimal)));
        add(CharSequence.class, scala.math.BigInt.class,
            (value, targetType, context) -> convert(value, BigInteger.class, context).map(integer -> scala.math.BigInt$.MODULE$.apply(integer)));
        add(Number.class, scala.math.BigInt.class,
            (value, targetType, context) -> convert(value, BigInteger.class, context).map(integer -> scala.math.BigInt$.MODULE$.apply(integer)));
        add(scala.math.BigDecimal.class, BigDecimal.class,
            (value, targetType, context) -> Optional.of(value.bigDecimal()));
        add(scala.math.BigInt.class, BigInteger.class,
            (value, targetType, context) -> Optional.of(value.bigInteger()));

        add(CharSequence.class, Duration.class, this::toScalaDuration);
        add(java.time.Duration.class, Duration.class,
            (value, targetType, context) -> toScalaDuration(value, context));
        add(FiniteDuration.class, java.time.Duration.class,
            (value, targetType, context) -> Optional.of(DurationConverters.toJava(value)));

        add(scala.concurrent.Future.class, CompletionStage.class,
            (future, targetType, context) -> {
                CompletionStage<?> stage = FutureConverters.asJava(future);
                return Optional.of(targetType.isInstance(stage) ? stage : stage.toCompletableFuture());
            });
        add(CompletionStage.class, scala.concurrent.Future.class,
            (stage, targetType, context) -> Optional.of(FutureConverters.asScala(stage)));
        add(CompletableFuture.class, scala.concurrent.Future.class,
            (stage, targetType, context) -> Optional.of(FutureConverters.asScala(stage)));
    }

    /**
     * Registers a converter whose result is checked against the type asked for.
     *
     * <p>Core asks a converter registered for a type to produce that type's subtypes as well,
     * and takes what comes back as an instance of the subtype: a {@code Duration.Infinite}
     * asked of the {@code java.time.Duration} converter, or a particular
     * {@code CompletionStage} asked of the {@code Future} one. A result that is not an instance
     * is declined here instead of failing with a {@code ClassCastException} where it is
     * used.</p>
     */
    private <S, T> void add(Class<S> source, Class<T> target, TypeConverter<S, T> converter) {
        conversionService.addConverter(source, target, (S value, Class<T> targetType, ConversionContext context) ->
            converter.convert(value, targetType, context).filter(targetType::isInstance));
    }

    private <T> Optional<T> convert(Object value, Class<T> type, ConversionContext context) {
        return conversionService.convert(value, type, context);
    }

    private Optional<scala.reflect.Enum> toScalaEnum(CharSequence value, Class<scala.reflect.Enum> targetType,
                                                     ConversionContext context) {
        ScalaEnums.Constants constants = ScalaEnums.constants(targetType);
        if (constants == null) {
            return Optional.empty();
        }
        String name = value.toString();
        scala.reflect.Enum constant = constants.byName(name);
        if (constant == null) {
            context.reject(value, new ConversionErrorException(Argument.of(targetType),
                new IllegalArgumentException("[" + name + "] is not a case of " + targetType.getName()
                    + "; expected one of " + constants.names())));
            return Optional.empty();
        }
        return Optional.of(constant);
    }

    private Optional<Duration> toScalaDuration(CharSequence value, Class<Duration> targetType, ConversionContext context) {
        Optional<java.time.Duration> javaDuration = convert(value, java.time.Duration.class, context);
        if (javaDuration.isPresent()) {
            return toScalaDuration(javaDuration.get(), context);
        }
        // Scala's own notation -- 10 seconds, Inf -- which Core's converter does not read.
        try {
            return Optional.of(Duration.apply(value.toString()));
        } catch (NumberFormatException e) {
            return Optional.empty();
        } catch (IllegalArgumentException e) {
            // Read, but longer than a FiniteDuration can be.
            context.reject(value, e);
            return Optional.empty();
        }
    }

    /**
     * A {@code java.time.Duration} as a Scala one, which is rejected rather than thrown when it
     * is longer than a {@code FiniteDuration} holds: 2<sup>63</sup>-1 nanoseconds, about 292
     * years, where a {@code java.time.Duration} goes far beyond.
     */
    private static Optional<Duration> toScalaDuration(java.time.Duration value, ConversionContext context) {
        try {
            return Optional.of(DurationConverters.toScala(value));
        } catch (IllegalArgumentException e) {
            context.reject(value, e);
            return Optional.empty();
        }
    }
}
