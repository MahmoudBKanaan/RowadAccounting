package com.rowad;

import com.rowad.testing.DisposableDatabaseGuard;
import jakarta.persistence.EntityManagerFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Arrays;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;

import static org.junit.jupiter.api.Assertions.*;

/** Uses prod configuration, with only connection and isolated filesystem/listener inputs changed. */
@EnabledIfEnvironmentVariable(named="ROWAD_PRODUCTION_STARTUP_RUN_ID", matches="[a-f0-9]{32}")
@Execution(ExecutionMode.SAME_THREAD)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ProductionStartupPolicyTests {
    private static final Map<String,String> facts = new TreeMap<>();
    private static Path evidence;
    private static String run;
    private static int passed;
    private static final String[] BUSINESS = {"app_user", "sales_order", "order_line", "order_payment",
        "order_refund", "invoice", "receipt", "production_task", "complaint", "file_object",
        "order_review_event", "task_order_line_claim"};

    @BeforeAll static void guard() throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        run=System.getenv("ROWAD_PRODUCTION_STARTUP_RUN_ID");
        evidence=Path.of(System.getenv("ROWAD_TEST_EVIDENCE_DIR"), "production-startup");
        Files.createDirectories(evidence);
        String compose=Files.readString(Path.of("../deployment/compose.yaml"));
        assertTrue(compose.contains("SPRING_PROFILES_ACTIVE: prod"));
        facts.put("composeProfile", "prod");
        facts.put("productionTouched", "false");
        assertFalse(Files.exists(Path.of("src/main/resources/data.sql")));
        assertFalse(Files.exists(Path.of("src/main/resources/schema.sql")));
    }

    private static String db(int caseNumber) { return "rowad_prod_"+run.substring(0,8)+"_"+caseNumber; }
    private static String url(int caseNumber) { return "jdbc:postgresql://127.0.0.1:55435/"+db(caseNumber); }
    private static JdbcTemplate sql(int number) throws Exception {
        // Prove the physical server again before any connection/mutation of an owned case database.
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        var data=new org.springframework.jdbc.datasource.DriverManagerDataSource(
            url(number), "rowad_migrator", "disposable-trust-only");
        try(var c=data.getConnection();var s=c.createStatement();var rs=s.executeQuery("SHOW data_directory")) {
            assertTrue(rs.next());
            assertEquals(Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath(),
                Path.of(rs.getString(1)).toRealPath());
        }
        return new JdbcTemplate(data);
    }
    private static void fresh(int number, boolean migrate) throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        try(var c=DriverManager.getConnection("jdbc:postgresql://127.0.0.1:55435/postgres", "postgres", "disposable-trust-only");
            var s=c.createStatement()) {
            s.execute("CREATE DATABASE "+db(number)+" OWNER rowad_migrator");
        }
        sql(number).execute("GRANT USAGE ON SCHEMA public TO rowad_runtime");
        if(migrate) Flyway.configure().dataSource(url(number),"rowad_migrator","disposable-trust-only")
            .locations("classpath:db/migration").load().migrate();
    }
    private static ConfigurableApplicationContext start(int number, String... extra) throws Exception {
        sql(number); // Guard before Spring/Flyway obtains a connection.
        var paths=evidence.resolve("case-"+number); Files.createDirectories(paths);
        var multipart=paths.resolve("uploads/multipart-temp"); Files.createDirectories(multipart);
        var args=new java.util.ArrayList<String>(java.util.List.of(
            "--spring.profiles.active=prod", "--spring.datasource.url="+url(number),
            "--spring.flyway.url="+url(number), "--server.address=127.0.0.1", "--server.port=0",
            "--management.server.address=127.0.0.1", "--management.server.port=0",
            "--rowad.upload.root="+paths.resolve("uploads"),
            "--rowad.upload.multipart-temp-root="+multipart,
            "--spring.servlet.multipart.location="+multipart));
        args.addAll(Arrays.asList(extra));
        return new SpringApplicationBuilder(RowadApplication.class).run(args.toArray(String[]::new));
    }
    private static void settings(ConfigurableApplicationContext context, String name) throws Exception {
        var env=context.getEnvironment();
        var properties=new Properties();
        for(var entry:Map.of("spring.jpa.hibernate.ddl-auto","validate",
            "spring.sql.init.mode","never", "spring.session.jdbc.initialize-schema","never",
            "spring.flyway.enabled","true", "spring.flyway.validate-on-migrate","true").entrySet()) {
            assertEquals(entry.getValue(), env.getProperty(entry.getKey()));
            properties.setProperty(entry.getKey(),env.getProperty(entry.getKey()));
        }
        assertArrayEquals(new String[]{"prod"},env.getActiveProfiles());
        properties.setProperty("activeProfiles",String.join(",",env.getActiveProfiles()));
        var flyway=context.getBean(Flyway.class);
        assertTrue(flyway.getConfiguration().isValidateOnMigrate());
        assertTrue(flyway.validateWithResult().validationSuccessful);
        assertEquals("47",flyway.info().current().getVersion().getVersion());
        assertEquals(47,flyway.info().applied().length);
        assertEquals("validate",context.getBean(EntityManagerFactory.class).getProperties().get("hibernate.hbm2ddl.auto"));
        assertEquals("rowad_runtime",context.getBean(JdbcTemplate.class).queryForObject("SELECT current_user",String.class));
        properties.setProperty("hibernate.hbm2ddl.auto","validate");
        properties.setProperty("flyway.applied","47");
        properties.setProperty("flyway.validate","PASS");
        properties.setProperty("runtimeUser","rowad_runtime");
        var runners=new TreeMap<String,String>();
        context.getBeansOfType(ApplicationRunner.class).forEach((k,v)->runners.put(k,v.getClass().getName()));
        context.getBeansOfType(CommandLineRunner.class).forEach((k,v)->runners.put(k,v.getClass().getName()));
        assertEquals(Map.of("migrationHealthIndicator","com.rowad.operations.MigrationHealthIndicator"), runners);
        properties.setProperty("startupRunners",runners.toString());
        save(name+"-settings.xml",properties);
    }
    private static Properties snapshot(int number, String name) throws Exception {
        var jdbc=sql(number);var snapshot=new Properties();
        for(String table:jdbc.queryForList("SELECT tablename FROM pg_tables WHERE schemaname='public' ORDER BY tablename",String.class)) {
            snapshot.setProperty("table."+table,jdbc.queryForObject("SELECT coalesce(jsonb_agg(to_jsonb(t) ORDER BY to_jsonb(t)::text),'[]'::jsonb)::text FROM public.\""+table+"\" t",String.class));
        }
        for(String sequence:jdbc.queryForList("SELECT sequencename FROM pg_sequences WHERE schemaname='public' ORDER BY sequencename",String.class)) {
            snapshot.setProperty("sequence."+sequence,jdbc.queryForObject("SELECT jsonb_build_object('last_value',last_value,'is_called',is_called)::text FROM public.\""+sequence+"\"",String.class));
        }
        snapshot.setProperty("schema",jdbc.queryForObject("""
            SELECT jsonb_build_object('relations',(SELECT jsonb_agg(jsonb_build_array(c.relname,c.relkind,c.relowner,c.relacl) ORDER BY c.relname) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public'),
            'columns',(SELECT jsonb_agg(jsonb_build_array(c.relname,a.attname,a.atttypid,a.attnotnull,a.attidentity,a.attgenerated) ORDER BY c.relname,a.attnum) FROM pg_attribute a JOIN pg_class c ON c.oid=a.attrelid JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public' AND a.attnum>0 AND NOT a.attisdropped),
            'constraints',(SELECT jsonb_agg(jsonb_build_array(c.conname,pg_get_constraintdef(c.oid),c.convalidated) ORDER BY c.conname,c.conrelid) FROM pg_constraint c JOIN pg_namespace n ON n.oid=c.connamespace WHERE n.nspname='public'),
            'triggers',(SELECT jsonb_agg(jsonb_build_array(t.tgname,pg_get_triggerdef(t.oid),t.tgenabled) ORDER BY t.tgname,t.tgrelid) FROM pg_trigger t JOIN pg_class c ON c.oid=t.tgrelid JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public' AND NOT t.tgisinternal))::text
            """,String.class));
        save(name+"-snapshot.xml",snapshot);return snapshot;
    }
    private static void save(String name,Properties properties) throws Exception {
        try(var out=Files.newOutputStream(evidence.resolve(name))) {properties.storeToXML(out,"Owned disposable production-profile qualification","UTF-8");}
    }
    private static void noDevelopmentData(int number) throws Exception {
        var jdbc=sql(number);
        for(String table:BUSINESS) assertEquals(0L,jdbc.queryForObject("SELECT count(*) FROM "+table,Long.class),table);
        assertEquals(4L,jdbc.queryForObject("SELECT count(*) FROM app_role",Long.class));
        assertEquals(58L,jdbc.queryForObject("SELECT count(*) FROM catalog_item WHERE source_code IS NOT NULL",Long.class));
        assertEquals(7L,jdbc.queryForObject("SELECT count(*) FROM application_option",Long.class));
        assertEquals(2L,jdbc.queryForObject("SELECT count(*) FROM pg_tables WHERE schemaname='public' AND tablename IN ('spring_session','spring_session_attributes') AND tableowner='rowad_migrator'",Long.class));
    }
    @Test @Order(1) void freshProdUsesFlywayAndValidationWithoutDevelopmentData() throws Exception {
        fresh(1,false);
        assertEquals(0L,sql(1).queryForObject("SELECT count(*) FROM pg_tables WHERE schemaname='public'",Long.class));
        try(var context=start(1)) { settings(context,"fresh");noDevelopmentData(1);snapshot(1,"fresh"); }
        facts.put("freshProductionStartup","PASS");passed++;
    }
    @Test @Order(2) void repeatProdPreservesAllRowsSequencesSchemaSettingsAndSessionBytes() throws Exception {
        var jdbc=sql(1);
        jdbc.update("UPDATE application_option SET name_ar='Isolated saved option',version=version+1 WHERE code='CLEAR_ACRYLIC'");
        long now=System.currentTimeMillis();
        jdbc.update("INSERT INTO spring_session VALUES (?,?,?, ?, ?, ?, ?)","11111111-1111-1111-1111-111111111111","22222222-2222-2222-2222-222222222222",now,now,86400,now+86400000,"isolated-session-fixture");
        jdbc.update("INSERT INTO spring_session_attributes VALUES (?,?,?)","11111111-1111-1111-1111-111111111111","fixture-bytes",new byte[]{0,1,2,3,(byte)255});
        var before=snapshot(1,"repeat-before");
        try(var context=start(1)) { settings(context,"repeat");assertEquals(before,snapshot(1,"repeat-during")); }
        assertEquals(before,snapshot(1,"repeat-after"));noDevelopmentData(1);
        facts.put("repeatAllDataAndSchemaUnchanged","PASS");passed++;
    }
    @Test @Order(3) void mappedSchemaMismatchFailsWithoutRecreatingOrAlteringSchema() throws Exception {
        fresh(3,true);sql(3).execute("ALTER TABLE production_task RENAME COLUMN number_value TO number_value_missing");
        var before=snapshot(3,"mapped-missing-before");
        Exception failure=assertThrows(Exception.class,()-> {try(var ignored=start(3)) { fail("Mapped schema mismatch unexpectedly started"); }});
        var messages=new StringBuilder();for(Throwable cause=failure;cause!=null;cause=cause.getCause())messages.append(cause.getMessage()).append('\n');
        assertTrue(messages.toString().contains("number_value"),messages.toString());
        boolean schemaValidationFailure=false;
        for(Throwable cause=failure;cause!=null;cause=cause.getCause()) {
            if(cause instanceof org.hibernate.tool.schema.spi.SchemaManagementException) schemaValidationFailure=true;
        }
        assertTrue(schemaValidationFailure,messages.toString());
        assertTrue(messages.toString().contains("missing column"),messages.toString());
        var error=new Properties();error.setProperty("startupFailure",messages.toString());save("mapped-missing-failure.xml",error);
        assertEquals(before,snapshot(3,"mapped-missing-after"));
        facts.put("mappedMismatchNoSchemaRecreation","PASS");passed++;
    }
    @Test @Order(4) void missingSessionTablesAreNeverAutomaticallyInitialized() throws Exception {
        fresh(4,true);
        sql(4).execute("ALTER TABLE spring_session_attributes RENAME TO spring_session_attributes_absent");
        sql(4).execute("ALTER TABLE spring_session RENAME TO spring_session_absent");
        var before=snapshot(4,"session-missing-before");
        try(var context=start(4)) {
            settings(context,"session-missing");
            var failure=assertThrows(DataAccessException.class,()->context.getBean(JdbcIndexedSessionRepository.class).findById("missing"));
            assertTrue(failure.getMostSpecificCause().getMessage().contains("spring_session"));
            var observation=new Properties();observation.setProperty("sessionOperation", "FAIL_EXPECTED_MISSING_TABLE");
            var client=java.net.http.HttpClient.newHttpClient();
            var response=client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+context.getEnvironment().getProperty("local.management.port")+"/actuator/health/readiness")).timeout(java.time.Duration.ofSeconds(10)).GET().build(),java.net.http.HttpResponse.BodyHandlers.ofString());
            observation.setProperty("readinessHttp",Integer.toString(response.statusCode()));observation.setProperty("readinessBody",response.body());save("session-missing-observation.xml",observation);
            facts.put("missingSessionReadinessHttp",Integer.toString(response.statusCode()));
            assertEquals(before,snapshot(4,"session-missing-during"));
        }
        assertEquals(before,snapshot(4,"session-missing-after"));
        facts.put("sessionInitializationDisabled","PASS");passed++;
    }
    @Test @Order(5) void withoutFlywayAnEmptyDatabaseCannotBeCreatedByHibernateOrInitializers() throws Exception {
        fresh(5,false);var before=snapshot(5,"flyway-disabled-before");
        Exception failure=assertThrows(Exception.class,()-> {try(var ignored=start(5,"--spring.flyway.enabled=false")) {fail("Empty database unexpectedly started without Flyway");}});
        var error=new Properties();error.setProperty("startupFailure",failure.toString());save("flyway-disabled-failure.xml",error);
        assertEquals(before,snapshot(5,"flyway-disabled-after"));
        facts.put("noFlywayEmptySchemaNotCreated","PASS");passed++;
    }
    @AfterAll static void finish() throws Exception {
        if(evidence!=null) {
            facts.put("passedCases",Integer.toString(passed));facts.put("result",passed==5?"PASS":"FAIL");
            facts.put("fixtureDisposition","Retained inside stopped owned disposable cluster");
            var properties=new Properties();properties.putAll(facts);save("qualification.xml",properties);
        }
    }
}
