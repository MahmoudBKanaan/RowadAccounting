package com.rowad.operations;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class TimeConfiguration {
    /** The host's wall clock is authoritative; services persist UTC instants. */
    @Bean
    Clock rowadClock() { return Clock.systemUTC(); }
}
