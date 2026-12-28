package com.hearyou.redis;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RateLimit {
    String keyPrefix() default "hearyou:rl";
    int maxRequests() default 20;
    long windowMillis() default 60_000L;
}
