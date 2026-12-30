package com.petnest.admin;
import org.springframework.stereotype.Component;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.scheduling.annotation.*;
@Component @EnableScheduling
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="petnest.care.scheduling.enabled",havingValue="true",matchIfMissing=true)
public class CareScheduler {
 private final CareService care; private final Environment env;
 public CareScheduler(CareService care,Environment env){this.care=care;this.env=env;}
 @Scheduled(initialDelay=5000,fixedDelay=60000) public void recover(){care.compensate(env.acceptsProfiles(Profiles.of("demo & !prod"))&&!env.getProperty("AI_REPORT_ENABLED",Boolean.class,false));}
}
