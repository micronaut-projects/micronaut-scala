package example.testresources;

import io.micronaut.testresources.core.TestResourcesResolver;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Supplies the greeting of the application, which needs no container.
 */
public final class GreetingResolver implements TestResourcesResolver {

    private static final String PROPERTY = "greeting.text";

    @Override
    public List<String> getResolvableProperties(Map<String, Collection<String>> propertyEntries, Map<String, Object> testResourcesConfig) {
        return List.of(PROPERTY);
    }

    @Override
    public Optional<String> resolve(String propertyName, Map<String, Object> properties, Map<String, Object> testResourcesConfig) {
        return PROPERTY.equals(propertyName) ? Optional.of(Greetings.HELLO.text()) : Optional.empty();
    }
}
