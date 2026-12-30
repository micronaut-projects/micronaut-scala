package example.testresources;

/**
 * What {@link GreetingResolver} depends on, in a library of its own.
 */
enum Greetings {

    HELLO("Hello");

    private final String text;

    Greetings(String text) {
        this.text = text;
    }

    String text() {
        return text;
    }
}
