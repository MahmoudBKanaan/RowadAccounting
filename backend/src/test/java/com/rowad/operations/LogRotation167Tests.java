package com.rowad.operations;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.core.rolling.FixedWindowRollingPolicy;
import ch.qos.logback.core.rolling.RollingFileAppender;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LogRotation167Tests {
    @TempDir Path root;
    @Test void realProductionFixedWindowRetainsOnlyTwoArchives() throws Exception {
        String source;
        try(var input=getClass().getResourceAsStream("/logback-spring.xml")) {
            assertNotNull(input);source=new String(input.readAllBytes(),StandardCharsets.UTF_8);
        }
        assertTrue(source.contains("<maxFileSize>10MB</maxFileSize>"));
        var profile=Pattern.compile("(?s)<springProfile name=\"prod\">(.*?)</springProfile>").matcher(source);
        assertTrue(profile.find());
        String xml="<configuration>"+profile.group(1)+"</configuration>";
        var context=new LoggerContext();context.setMDCAdapter(new ch.qos.logback.classic.util.LogbackMDCAdapter());
        context.putProperty("ROWAD_LOG_DIR",root.toString());
        try {
            var configure=new JoranConfigurator();configure.setContext(context);
            configure.doConfigure(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            var logger=context.getLogger("com.rowad.operations.rotationFixture");
            var appender=(RollingFileAppender<?>)context.getLogger("com.rowad").getAppender("LOCAL_FILE");
            assertNotNull(appender);assertTrue(appender.isStarted());
            var policy=(FixedWindowRollingPolicy)appender.getRollingPolicy();
            assertEquals(1,policy.getMinIndex());assertEquals(2,policy.getMaxIndex());
            for(int n=0;n<6;n++){logger.info("Disposable rotation fixture {}",n);appender.rollover();}
            logger.info("Current retained fixture");
            try(var files=Files.list(root)){assertEquals(3,files.count());}
            assertTrue(Files.readString(root.resolve("app.1.log")).contains("fixture 5"));
            assertTrue(Files.readString(root.resolve("app.2.log")).contains("fixture 4"));
            assertTrue(Files.readString(root.resolve("app.log")).contains("Current retained fixture"));
        } finally {context.stop();}
    }
}
