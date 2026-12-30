package com.petnest.admin;
import java.time.Clock;
import org.springframework.context.annotation.*;
@Configuration
public class StoreClock { @Bean Clock businessClock() { return Clock.systemUTC(); } }

