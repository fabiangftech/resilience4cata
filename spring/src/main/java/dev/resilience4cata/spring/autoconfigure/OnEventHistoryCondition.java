package dev.resilience4cata.spring.autoconfigure;

import org.springframework.boot.autoconfigure.condition.ConditionMessage;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Matches when {@code resilience4cata.spring.events.buffer-size} is set to anything but 0. A value that is not a number
 * matches too: the binding of {@link ResilienceEventsProperties} then fails the startup with the property's name.
 */
final class OnEventHistoryCondition extends SpringBootCondition {

    private static final String PROPERTY = ResilienceEventsProperties.PREFIX + ".buffer-size";

    @Override
    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        String value = context.getEnvironment().getProperty(PROPERTY, "0").strip();
        ConditionMessage.Builder message = ConditionMessage.forCondition("resilience4cata event history");
        return isZero(value)
                ? ConditionOutcome.noMatch(message.because(PROPERTY + " is 0 or not set"))
                : ConditionOutcome.match(message.because(PROPERTY + " is " + value));
    }

    private static boolean isZero(String value) {
        try {
            return Integer.parseInt(value) == 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
