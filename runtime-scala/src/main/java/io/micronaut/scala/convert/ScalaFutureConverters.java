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
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionContext;
import io.micronaut.core.convert.MutableConversionService;
import io.micronaut.core.type.Argument;
import io.micronaut.scala.annotation.ScalaUnit;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import scala.concurrent.ExecutionContext;
import scala.concurrent.Future;
import scala.concurrent.Promise;
import scala.runtime.BoxedUnit;
import scala.util.Failure;
import scala.util.Success;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Makes {@code scala.concurrent.Future} an asynchronous type to Micronaut: one that emits a
 * single value, as Reactor's {@code Mono} is.
 *
 * <p>Without this Core takes a method that returns a {@code Future} for one that returns its
 * result. A controller then writes the {@code Future} object as the response, and advice such as
 * {@code @Retryable} is done when the method returns rather than when the future completes.</p>
 *
 * <p>Core's own path for {@code CompletionStage} would fit an eager type better, but it is only
 * taken for {@code java.util.concurrent} types.</p>
 *
 * <p>This class links to Core's reactive module, which an application without HTTP or retries
 * may not have, so it must only be loaded when that is present.</p>
 */
@Internal
final class ScalaFutureConverters {

    private ScalaFutureConverters() {
    }

    static void register(MutableConversionService conversionService) {
        registerReactiveType();
        // Core asks these for the subtypes of the target as well, which neither can produce. That is
        // decided first, because making a future subscribes to the publisher.
        conversionService.addConverter(Future.class, Publisher.class, (future, targetType, context) ->
            targetType == Publisher.class ? Optional.of(toPublisher(future)) : Optional.empty());
        conversionService.addConverter(Publisher.class, Future.class, (publisher, targetType, context) ->
            targetType == Future.class ? Optional.of(toFuture(publisher, context)) : Optional.empty());
    }

    /**
     * Every conversion service registers its converters, while the reactive types are global, so
     * what decides is whether Core has the type already. A flag of this class would not do: in a
     * native image it could be set while the image is built, and the types read again at run time.
     */
    private static synchronized void registerReactiveType() {
        if (!Publishers.getKnownSingleTypes().contains(Future.class)) {
            Publishers.registerReactiveSingle(Future.class);
        }
    }

    /**
     * A publisher of the value of the future, or of nothing if that is {@code null}. The unit value
     * is emitted as any other, since what the future was declared to return is not known here: a
     * {@code Future[Any]} that holds it has to hold it after advice too.
     *
     * <p>Every subscriber has a {@code CompletableFuture} of its own, because cancelling a
     * subscription cancels that, and the others still have to receive the value.</p>
     */
    private static Publisher<Object> toPublisher(Future<?> future) {
        return Publishers.fromCompletableFuture(() -> toCompletableFuture(future));
    }

    /**
     * The outcome is copied by a callback rather than through {@code FutureConverters} and
     * {@code thenApply}, which would hide the exception of the future in a
     * {@code CompletionException} and keep an {@code @Error} method from matching it.
     */
    private static CompletableFuture<@Nullable Object> toCompletableFuture(Future<?> future) {
        CompletableFuture<@Nullable Object> result = new CompletableFuture<>();
        future.onComplete(outcome -> {
            if (outcome instanceof Failure<?> failure) {
                result.completeExceptionally(failure.exception());
            } else {
                result.complete(((Success<?>) outcome).value());
            }
            return BoxedUnit.UNIT;
        }, ExecutionContext.parasitic$.MODULE$);
        return result;
    }

    /**
     * A future of the value of the publisher, which is subscribed to right away: a {@code Future}
     * is running when it is returned.
     */
    private static Future<Object> toFuture(Publisher<?> publisher, ConversionContext context) {
        Promise<Object> promise = Promise.apply();
        publisher.subscribe(new ValueSubscriber(promise, isUnit(context)));
        return promise.future();
    }

    /**
     * Whether the future is a {@code Future[Unit]}. A {@code Future[java.lang.Void]} is not, and
     * holds {@code null}, although both are reported with {@code Void} as the type argument.
     */
    private static boolean isUnit(ConversionContext context) {
        if (!(context instanceof ArgumentConversionContext<?> argumentContext)) {
            return false;
        }
        Argument<?> result = argumentContext.getArgument().getFirstTypeVariable().orElse(Argument.OBJECT_ARGUMENT);
        return result.getType() == BoxedUnit.class
            || result.getType() == Void.class && result.getAnnotationMetadata().hasAnnotation(ScalaUnit.class);
    }

    /**
     * Completes a promise with the value of a publisher once that has completed, as an error can
     * follow the value: that of a transaction is emitted before the commit. The first value is
     * taken if there is a second one, and {@code null} if there is none.
     *
     * <p>The promise of a {@code Future[Unit]} is completed with the unit value in each case.
     * {@code null} is not a value of {@code Unit}, and {@code case ()} does not match it.</p>
     */
    private static final class ValueSubscriber implements Subscriber<Object> {
        private final Promise<Object> promise;
        private final boolean unit;
        private @Nullable Subscription subscription;
        private @Nullable Object value;

        ValueSubscriber(Promise<Object> promise, boolean unit) {
            this.promise = promise;
            this.unit = unit;
        }

        @Override
        public void onSubscribe(Subscription subscription) {
            this.subscription = subscription;
            subscription.request(2);
        }

        @Override
        public void onNext(Object next) {
            if (value == null) {
                value = next;
            } else if (subscription != null) {
                subscription.cancel();
                onComplete();
            }
        }

        @Override
        public void onError(Throwable error) {
            promise.tryFailure(error);
        }

        @Override
        @SuppressWarnings("NullAway") // A Scala Future can hold null, which stands for a missing value
        public void onComplete() {
            promise.trySuccess(unit ? BoxedUnit.UNIT : value);
        }
    }
}
