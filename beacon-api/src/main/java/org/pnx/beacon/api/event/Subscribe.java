package org.pnx.beacon.api.event;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a public method taking exactly one event parameter as an event handler.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Subscribe {

    PostOrder order() default PostOrder.NORMAL;

    /** When true, the handler is skipped for events a previous handler cancelled. */
    boolean ignoreCancelled() default false;
}
