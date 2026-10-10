package com.rowad;

import com.rowad.testing.DisposableDatabaseGuard;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import static org.junit.jupiter.api.Assertions.*;

/** Production-equivalent role policy on uniquely named physically owned databases. */
@EnabledIfEnvironmentVariable(named="ROWAD_ROLE_SEPARATION_RUN_ID", matches="[a-f0-9]{32}")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@Execution(ExecutionMode.SAME_THREAD)
class DatabaseRoleSeparationTests {
    private static Path root;
    private static String prefix, source, restored;
    private static final Properties evidence = new Properties();
    private static int denied, nativeCommands;
    private static String id(int number) { return String.format("00000000-3636-4000-8000-%012d", number); }
    private static String q(String value) { return "'" + value.replace("'", "''") + "'"; }
    private static String url(String database) { return "jdbc:postgresql://127.0.0.1:55435/" + database; }
    private static String hash(Path path) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }
    private static Connection connection(String database, String user) throws Exception {
        assertTrue(database.equals("rowad_test_0205") || database.matches(prefix + "_(source|restored|runtime_denied|backup_denied)"));
        assertTrue(List.of("postgres","rowad_migrator","rowad_runtime","rowad_backup").contains(user));
        // Proof uses the guarded control server before opening any limited-role session.
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        return DriverManager.getConnection(url(database), user, "disposable-trust-only");
    }
    private static void execute(Connection connection, String sql) throws Exception {
        try(var statement=connection.createStatement()){statement.execute(sql);}
    }
    private static String scalar(Connection connection, String sql) throws Exception {
        try(var statement=connection.createStatement();var rows=statement.executeQuery(sql)){
            assertTrue(rows.next());return rows.getString(1);
        }
    }
    private static void save() throws Exception {
        evidence.setProperty("deniedStatements", ""+denied);
        evidence.setProperty("nativeCommands", ""+nativeCommands);
        try(var out=Files.newOutputStream(root.resolve("qualification.xml"))){evidence.storeToXML(out,"Database role boundary qualification","UTF-8");}
    }
    private static void create(String database) throws Exception {
        try(var c=connection("rowad_test_0205","postgres")){
            execute(c,"CREATE DATABASE "+database+" OWNER rowad_migrator");
            execute(c,"REVOKE ALL ON DATABASE "+database+" FROM PUBLIC");
            execute(c,"GRANT CONNECT ON DATABASE "+database+" TO rowad_runtime,rowad_backup");
        }
        try(var c=connection(database,"rowad_migrator")){execute(c,"GRANT USAGE ON SCHEMA public TO rowad_runtime");}
    }
    private static Flyway flyway(String database){
        return Flyway.configure().dataSource(url(database),"rowad_migrator","disposable-trust-only")
                .locations("classpath:db/migration").cleanDisabled(true).outOfOrder(false).load();
    }
    private static String snapshot(String database) throws Exception {
        StringBuilder output=new StringBuilder();
        try(var c=connection(database,"rowad_backup")){
            var tables=new ArrayList<String>();
            try(var s=c.createStatement();var rows=s.executeQuery("SELECT tablename FROM pg_tables WHERE schemaname='public' ORDER BY tablename")){
                while(rows.next())tables.add(rows.getString(1));
            }
            for(String table:tables){assertTrue(table.matches("[a-z_]+"));output.append(table).append(':').append(scalar(c,
                    "SELECT coalesce(jsonb_agg(j ORDER BY j::text),'[]'::jsonb)::text FROM (SELECT to_jsonb(t) j FROM public."+table+" t) x")).append('\n');}
            try(var s=c.createStatement();var rows=s.executeQuery("SELECT sequencename FROM pg_sequences WHERE schemaname='public' ORDER BY sequencename")){
                while(rows.next()){String sequence=rows.getString(1);assertTrue(sequence.matches("[a-z_]+"));output.append(sequence).append(':')
                    .append(scalar(c,"SELECT last_value::text||':'||is_called::text FROM "+sequence)).append('\n');}
            }
        }
        return output.toString();
    }
    private static String structure(String database) throws Exception {
        try(var c=connection(database,"postgres")){
            return scalar(c,"SELECT jsonb_build_object('constraints',(SELECT jsonb_agg(jsonb_build_object('table',conrelid::regclass::text,'name',conname,"
                    +"'definition',pg_get_constraintdef(oid),'validated',convalidated) ORDER BY conrelid::regclass::text,conname) FROM pg_constraint WHERE connamespace='public'::regnamespace),"
                    +"'triggers',(SELECT jsonb_agg(jsonb_build_object('table',tgrelid::regclass::text,'name',tgname,'enabled',tgenabled,'definition',pg_get_triggerdef(oid)) ORDER BY tgrelid::regclass::text,tgname) FROM pg_trigger WHERE NOT tgisinternal AND tgrelid IN(SELECT oid FROM pg_class WHERE relnamespace='public'::regnamespace)),"
                    +"'functions',(SELECT jsonb_agg(jsonb_build_object('name',proname,'body',pg_get_functiondef(oid),'definer',prosecdef,'owner',pg_get_userbyid(proowner)) ORDER BY proname) FROM pg_proc WHERE pronamespace='public'::regnamespace),"
                    +"'owners',(SELECT jsonb_agg(jsonb_build_object('name',relname,'kind',relkind,'owner',pg_get_userbyid(relowner),'acl',relacl) ORDER BY relname) FROM pg_class WHERE relnamespace='public'::regnamespace),"
                    +"'databaseAcl',(SELECT datacl FROM pg_database WHERE datname=current_database()),"
                    +"'schemaAcl',(SELECT nspacl FROM pg_namespace WHERE nspname='public'))::text");
        }
    }
    private static void reject(String database,String user,String sql,String state) throws Exception {
        try(var c=connection(database,user)){
            c.setAutoCommit(sql.startsWith("CREATE DATABASE "));
            SQLException error=assertThrows(SQLException.class,()->execute(c,sql),user+": "+sql);
            assertEquals(state,error.getSQLState(),sql);
            if(!c.getAutoCommit())c.rollback();
            String name="denial."+(++denied);
            evidence.setProperty(name+".user",user);evidence.setProperty(name+".database",database);
            evidence.setProperty(name+".sql",sql);evidence.setProperty(name+".sqlState",error.getSQLState());save();
        }
    }
    private static int nativeCommand(String name,String tool,List<String> arguments,int expected) throws Exception {
        Path executable=Path.of(System.getenv("ROWAD_ROLE_PGBIN"),tool+".exe").toRealPath();
        assertTrue(executable.startsWith(Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).getParent().resolve("tools/postgres").toRealPath()));
        List<String> command=new ArrayList<>();command.add(executable.toString());command.addAll(arguments);
        Files.writeString(root.resolve(name+"-command.txt"),String.join("\n",command));
        var builder=new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(root.resolve(name+".log").toFile());
        builder.environment().keySet().removeIf(k->k.startsWith("PG"));
        Process process=builder.start();
        if(!process.waitFor(120,TimeUnit.SECONDS)){process.destroyForcibly();process.waitFor(20,TimeUnit.SECONDS);fail("Native command timed out: "+name);}
        nativeCommands++;evidence.setProperty(name+".exitCode",""+process.exitValue());
        evidence.setProperty(name+".expectedExit",""+expected);evidence.setProperty(name+".logSha256",hash(root.resolve(name+".log")));save();
        assertEquals(expected,process.exitValue(),Files.readString(root.resolve(name+".log")));
        return process.exitValue();
    }
    private static void zip(String name,Path dump) throws Exception {
        Path archive=root.resolve(name+".zip");
        try(var output=new ZipOutputStream(Files.newOutputStream(archive))){output.putNextEntry(new ZipEntry(dump.getFileName().toString()));Files.copy(dump,output);output.closeEntry();}
        evidence.setProperty(name+".dumpSha256",hash(dump));evidence.setProperty(name+".zipSha256",hash(archive));save();
    }
    private static void order(Connection c,int n,boolean manual) throws Exception {
        execute(c,"INSERT INTO sales_order(id,number_value,created_by,customer_name,customer_phone,pricing_mode,total_before_discount,discount_amount,net_amount,vat_amount,gross_total,manual_review_required,review_status) VALUES("
                +q(id(n))+",nextval('order_number_seq'),"+q(id(1))+",'عميل تحقق صلاحيات','0500000000',"+q(manual?"MANUAL":"CATALOG")+",115,0,100,15,115,"+manual+","+q(manual?"PENDING":"NONE")+")");
        execute(c,"INSERT INTO order_line(id,order_id,position,catalog_item_id,category_id,category_code_snapshot,category_name_snapshot,kind_snapshot,name_snapshot,unit_snapshot,catalog_price_gross_snapshot,applied_unit_price_gross,quantity,vat_rate_pct,gross_before_discount,discount_amount,net_amount,vat_amount,gross_after_discount,manual_price_used) VALUES("
                +q(id(n+100))+","+q(id(n))+",1,"+q(id(3))+",'00000000-0000-4000-8000-000000000001','PRINTING','الطباعة','PRODUCT','صنف تحقق','قطعة',115,115,1,15,115,0,100,15,115,"+manual+")");
    }
    private static void payment(Connection c,int order,int n,String net,String vat,String gross) throws Exception {
        execute(c,"INSERT INTO order_payment(id,order_id,confirmed_by,paid_at,net_amount,vat_amount,gross_amount) VALUES("
                +q(id(n))+","+q(id(order))+","+q(id(2))+",CURRENT_TIMESTAMP,"+net+","+vat+","+gross+")");
        execute(c,"INSERT INTO receipt(id,payment_id,order_id,number_value,issued_by,issued_at,snapshot_json,snapshot_html,template_version) VALUES("
                +q(id(n+1000))+","+q(id(n))+","+q(id(order))+",nextval('receipt_number_seq'),"+q(id(2))+",CURRENT_TIMESTAMP,'{\"roleFixture\":true}','<p>Internal receipt fixture</p>','role-fixture')");
    }
    private static void seed() throws Exception {
        try(var c=connection(source,"rowad_runtime")){
            c.setAutoCommit(false);
            for(int n:List.of(1,2))execute(c,"INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES("
                    +q(id(n))+","+q("rolefixture"+n)+","+q("rolefixture"+n)+",'مستخدم تحقق','fixture-only-noncredential',FALSE)");
            execute(c,"INSERT INTO catalog_item(id,name_ar,category_id,kind,unit,gross_price,active) VALUES("+q(id(3))+",'صنف تحقق','00000000-0000-4000-8000-000000000001','PRODUCT','قطعة',115,TRUE)");
            for(int n:List.of(10,11,12,13)){
                order(c,n,n==12);
                if(n==10||n==11){
                    payment(c,n,n+300,"0.87","0.13","1.00");execute(c,"UPDATE sales_order SET status='PARTIALLY_PAID',version=version+1 WHERE id="+q(id(n)));
                    payment(c,n,n+400,"99.13","14.87","114.00");execute(c,"UPDATE sales_order SET status='PAID',version=version+1 WHERE id="+q(id(n)));
                }
            }
            execute(c,"INSERT INTO invoice(id,order_id,number_value,issued_by,issued_at,snapshot_json,snapshot_html,template_version) VALUES("+q(id(210))+","+q(id(10))+",nextval('invoice_number_seq'),"+q(id(1))+",CURRENT_TIMESTAMP,'{\"roleFixture\":true}','<p>Internal document fixture</p>','role-fixture')");
            execute(c,"UPDATE sales_order SET invoice_id="+q(id(210))+" WHERE id="+q(id(10)));
            execute(c,"INSERT INTO order_refund(id,order_id,payment_id,confirmed_by,refunded_at,net_amount,vat_amount,gross_amount) VALUES("+q(id(511))+","+q(id(11))+","+q(id(311))+","+q(id(1))+",CURRENT_TIMESTAMP,100,15,115)");
            execute(c,"UPDATE sales_order SET status='REFUNDED',version=version+1 WHERE id="+q(id(11)));
            execute(c,"UPDATE sales_order SET review_status='INVESTIGATING',review_note='سبب تحقق',reviewed_by="+q(id(2))+",reviewed_at=CURRENT_TIMESTAMP,version=version+1,review_version=review_version+1 WHERE id="+q(id(12)));
            execute(c,"INSERT INTO order_review_event(id,order_id,actor_id,action,note,order_version) VALUES("+q(id(612))+","+q(id(12))+","+q(id(2))+",'INVESTIGATE','سبب تحقق',1)");
            execute(c,"INSERT INTO production_task(id,number_value,created_by,title) VALUES("+q(id(700))+",nextval('task_number_seq'),"+q(id(1))+",'مهمة تحقق')");
            for(int n:List.of(800,801)){
                Path file=root.resolve("attachment-"+n+".txt");Files.writeString(file,"Role fixture attachment "+n);
                execute(c,"INSERT INTO file_object(id,storage_key,original_name,byte_size,mime_classification,sha256,uploader_id,verified_at) VALUES("+q(id(n))+","+q(id(n+10000))+",'fixture.txt',"+Files.size(file)+",'text/plain',"+q(hash(file))+","+q(id(1))+",CURRENT_TIMESTAMP)");
            }
            execute(c,"INSERT INTO task_attachment(task_id,file_id,attached_by,kind,position) VALUES("+q(id(700))+","+q(id(800))+","+q(id(1))+",'DESIGN',1)");
            execute(c,"INSERT INTO task_order_line(task_id,order_line_id,position) VALUES("+q(id(700))+","+q(id(110))+",1)");
            execute(c,"INSERT INTO complaint(id,submitted_by,anonymous,type_code,title,body) VALUES("+q(id(900))+","+q(id(1))+",FALSE,'BILLING','شكوى تحقق','نص تحقق')");
            execute(c,"INSERT INTO complaint_attachment(complaint_id,file_id,submitted_by,position) VALUES("+q(id(900))+","+q(id(801))+","+q(id(1))+",1)");
            c.commit();
        }
    }
    private static String canonicalLiteralArrayCast(String definition) {
        // pg_dump/reparse converts a constant varchar[] -> text[] coercion to
        // the equivalent text coercion of each varchar literal. Preserve every
        // literal, ordering, type and surrounding predicate; normalize only
        // this exact all-literal, lossless cast form.
        String literal="'(?:[^']|'')*'::character varying";
        var array=java.util.regex.Pattern.compile("\\(\\(ARRAY\\[("+literal+"(?:, "+literal+")*)\\]\\)::text\\[\\]\\)");
        return array.matcher(definition).replaceAll(match->{
            String elements=java.util.regex.Pattern.compile(literal).matcher(match.group(1))
                    .replaceAll(element->java.util.regex.Matcher.quoteReplacement("("+element.group()+")::text"));
            return java.util.regex.Matcher.quoteReplacement("(ARRAY["+elements+"])");
        });
    }
    private static String comparableStructure(String json) throws Exception {
        var tree=new tools.jackson.databind.ObjectMapper().readTree(json);
        for(var constraint:tree.get("constraints")){
            ((tools.jackson.databind.node.ObjectNode)constraint).put("definition",
                    canonicalLiteralArrayCast(constraint.get("definition").asText()));
        }
        return tree.toString();
    }
    @BeforeAll static void initialize() throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();
        prefix="rowad_roles_"+System.getenv("ROWAD_ROLE_SEPARATION_RUN_ID").substring(0,8);
        source=prefix+"_source";restored=prefix+"_restored";
        root=Path.of(System.getenv("ROWAD_TEST_EVIDENCE_DIR")).toRealPath().resolve("role-separation");Files.createDirectory(root);
        evidence.setProperty("result","RUNNING");evidence.setProperty("productionTouched","false");evidence.setProperty("startedAtUtc",Instant.now().toString());save();
        Path copied=Path.of("").toAbsolutePath().getParent();
        for(String script:List.of("deployment/scripts/setup.ps1","deployment/scripts/Restore-Host.ps1","deployment/scripts/Restore-RuntimeStage.ps1")){
            String text=Files.readString(copied.resolve(script));
            for(String name:List.of("rowad_migrator","rowad_runtime","rowad_backup"))assertTrue(text.contains("CREATE ROLE "+name+" LOGIN PASSWORD"));
            assertTrue(text.contains("GRANT pg_read_all_data TO rowad_backup;"));
            assertTrue(text.contains("REVOKE ALL ON DATABASE rowad FROM PUBLIC;"));
            assertTrue(text.contains("GRANT USAGE ON SCHEMA public TO rowad_runtime;"));
        }
        create(source);flyway(source).migrate();flyway(source).validate();seed();
        Files.writeString(root.resolve("seeded-snapshot.txt"),snapshot(source));
        Files.writeString(root.resolve("seeded-structure.txt"),structure(source));
    }
    @Test @Order(0) void equivalentArrayCastComparisonStillRejectsChangedRules() {
        String old="CHECK (((state)::text = ANY ((ARRAY['PENDING'::character varying, 'READY'::character varying])::text[])))";
        String restored="CHECK (((state)::text = ANY (ARRAY[('PENDING'::character varying)::text, ('READY'::character varying)::text])))";
        assertEquals(canonicalLiteralArrayCast(old),canonicalLiteralArrayCast(restored));
        assertNotEquals(canonicalLiteralArrayCast(old.replace("READY","FAILED")),canonicalLiteralArrayCast(restored));
        assertNotEquals(canonicalLiteralArrayCast(old.replace("::text[]","::integer[]")),canonicalLiteralArrayCast(restored));
        assertNotEquals(canonicalLiteralArrayCast(old.replace(" = ANY "," <> ALL ")),canonicalLiteralArrayCast(restored));
        evidence.setProperty("equivalentCastComparisonControls","PASS");
    }
    @Test @Order(1) void fourDatabaseRolesHaveSeparatePrivileges() throws Exception {
        try(var c=connection(source,"postgres")){
            assertEquals("4",scalar(c,"SELECT count(*) FROM pg_roles WHERE rolname IN('postgres','rowad_migrator','rowad_runtime','rowad_backup')"));
            assertEquals("t",scalar(c,"SELECT rolsuper FROM pg_roles WHERE rolname='postgres'"));
            assertEquals("0",scalar(c,"SELECT count(*) FROM pg_roles WHERE rolname IN('rowad_migrator','rowad_runtime','rowad_backup') AND (rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls OR NOT rolcanlogin)"));
            assertEquals("rowad_migrator",scalar(c,"SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname=current_database()"));
            assertEquals("0",scalar(c,"SELECT count(*) FROM pg_class WHERE relnamespace='public'::regnamespace AND relowner<>(SELECT oid FROM pg_roles WHERE rolname='rowad_migrator')"));
            assertEquals("0",scalar(c,"SELECT count(*) FROM pg_proc WHERE pronamespace='public'::regnamespace AND (prosecdef OR proowner<>(SELECT oid FROM pg_roles WHERE rolname='rowad_migrator'))"));
            assertEquals("f",scalar(c,"SELECT pg_has_role('rowad_runtime','rowad_migrator','MEMBER') OR pg_has_role('rowad_runtime','rowad_backup','MEMBER') OR pg_has_role('rowad_runtime','postgres','MEMBER')"));
            assertEquals("f",scalar(c,"SELECT pg_has_role('rowad_backup','rowad_migrator','MEMBER') OR pg_has_role('rowad_backup','postgres','MEMBER')"));
            assertEquals("t",scalar(c,"SELECT pg_has_role('rowad_backup','pg_read_all_data','MEMBER')"));
            for(String user:List.of("rowad_runtime","rowad_backup")){
                assertEquals("f",scalar(c,"SELECT has_schema_privilege("+q(user)+",'public','CREATE')"));
                assertEquals("f",scalar(c,"SELECT has_database_privilege("+q(user)+",current_database(),'CREATE') OR has_database_privilege("+q(user)+",current_database(),'TEMP')"));
            }
            Files.writeString(root.resolve("role-facts.txt"),scalar(c,"SELECT jsonb_agg(jsonb_build_object('name',rolname,'superuser',rolsuper,'createdb',rolcreatedb,'createrole',rolcreaterole,'replication',rolreplication,'bypassrls',rolbypassrls,'login',rolcanlogin) ORDER BY rolname)::text FROM pg_roles WHERE rolname IN('postgres','rowad_migrator','rowad_runtime','rowad_backup')"));
        }
        for(String user:List.of("postgres","rowad_migrator","rowad_runtime","rowad_backup"))try(var c=connection(source,user)){assertEquals(user,scalar(c,"SELECT current_user"));}
        evidence.setProperty("roles","PASS");save();
    }
    private static void runtimeDdl(String database) throws Exception {
        for(String sql:List.of("DROP SCHEMA public CASCADE","CREATE SCHEMA unauthorized_schema","CREATE TABLE public.unauthorized_table(id int)",
                "CREATE TEMP TABLE unauthorized_temp(id int)","DROP TABLE sales_order CASCADE","TRUNCATE sales_order CASCADE",
                "ALTER TABLE sales_order DISABLE TRIGGER ALL","ALTER TABLE sales_order DISABLE TRIGGER USER",
                "ALTER TABLE sales_order DROP CONSTRAINT sales_order_amounts","ALTER TABLE sales_order OWNER TO rowad_runtime",
                "CREATE OR REPLACE FUNCTION public.guard_sales_order_change() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NEW; END $$",
                "SET session_replication_role=replica","SET ROLE postgres","SET ROLE rowad_migrator","SET ROLE rowad_backup",
                "SET SESSION AUTHORIZATION postgres","SET SESSION AUTHORIZATION rowad_migrator",
                "GRANT rowad_migrator TO rowad_runtime","ALTER ROLE rowad_runtime SUPERUSER",
                "CREATE ROLE unauthorized_login LOGIN","CREATE DATABASE unauthorized_database",
                "COPY (SELECT 1) TO PROGRAM 'cmd /c exit 0'","SELECT pg_read_file('PG_VERSION')")){
            reject(database,"rowad_runtime",sql,"42501");
        }
    }
    @Test @Order(2) void runtimeCannotDropSchemasOrDisableEnforcement() throws Exception {
        String data=snapshot(source),schema=structure(source);runtimeDdl(source);
        assertEquals(data,snapshot(source));assertEquals(schema,structure(source));
        evidence.setProperty("runtimeDdlAndEscalation","PASS");save();
    }
    private static void historyDenials(String database) throws Exception {
        for(String table:List.of("invoice","receipt","order_payment","order_refund","order_review_event","task_order_line_claim","flyway_schema_history")){
            String column=switch(table){case "invoice","receipt"->"snapshot_json='{}'::jsonb";case "order_payment","order_refund"->"gross_amount=1";case "order_review_event"->"note='tampered'";case "task_order_line_claim"->"first_task_id="+q(id(999));default->"checksum=0";};
            reject(database,"rowad_runtime","UPDATE "+table+" SET "+column,"42501");
            reject(database,"rowad_runtime","DELETE FROM "+table,"42501");
        }
        reject(database,"rowad_runtime","SELECT * FROM flyway_schema_history","42501");
        reject(database,"rowad_runtime","UPDATE sales_order SET customer_name='tampered' WHERE id="+q(id(10)),"23514");
        reject(database,"rowad_runtime","UPDATE order_line SET name_snapshot='tampered' WHERE id="+q(id(110)),"23514");
        try(var c=connection(database,"rowad_runtime")){
            c.setAutoCommit(false);execute(c,"SET CONSTRAINTS ALL DEFERRED");
            execute(c,"UPDATE sales_order SET status='PAID' WHERE id="+q(id(13)));
            SQLException failure=assertThrows(SQLException.class,c::commit);
            assertEquals("23514",failure.getSQLState());c.rollback();
            evidence.setProperty(database+".deferredInvalidFinanceSqlState",failure.getSQLState());save();
        }
    }
    @Test @Order(3) void financialAndReviewHistoryRemainProtectedWithUsablePdfCache() throws Exception {
        String data=snapshot(source),schema=structure(source);historyDenials(source);
        assertEquals(data,snapshot(source));assertEquals(schema,structure(source));
        try(var c=connection(source,"rowad_runtime")){
            execute(c,"UPDATE invoice SET render_state='READY',pdf_bytes=decode('25504446','hex'),pdf_sha256=encode(sha256(decode('25504446','hex')),'hex'),rendered_at=CURRENT_TIMESTAMP,render_attempts=1 WHERE id="+q(id(210)));
            assertEquals("READY",scalar(c,"SELECT render_state FROM invoice WHERE id="+q(id(210))));
        }
        reject(source,"rowad_runtime","UPDATE invoice SET render_attempts=2 WHERE id="+q(id(210)),"23514");
        evidence.setProperty("runtimeFinancialHistory","PASS");evidence.setProperty("boundedPdfCache","PASS");save();
    }
    @Test @Order(4) void backupReadsAllBusinessHistoryAndDumpsWithoutWritePrivileges() throws Exception {
        String data=snapshot(source),schema=structure(source);
        for(String sql:List.of("INSERT INTO app_role(id,code,name_ar) VALUES("+q(id(999))+",'UNAUTHORIZED','bad')", "UPDATE company_settings SET address='tampered'",
                "DELETE FROM order_payment","CREATE TABLE public.unauthorized_backup(id int)","DROP SCHEMA public CASCADE","SET ROLE rowad_migrator","SET ROLE postgres"))reject(source,"rowad_backup",sql,"42501");
        try(var c=connection(source,"rowad_migrator")){execute(c,"CREATE TABLE backup_future_grant_probe(value int)");execute(c,"INSERT INTO backup_future_grant_probe VALUES(36)");}
        try(var c=connection(source,"rowad_backup")){assertEquals("36",scalar(c,"SELECT value FROM backup_future_grant_probe"));}
        try(var c=connection(source,"rowad_migrator")){execute(c,"DROP TABLE backup_future_grant_probe");}
        assertEquals(data,snapshot(source));assertEquals(schema,structure(source));
        try(var c=connection(source,"rowad_backup")){
            assertEquals("47",scalar(c,"SELECT count(*) FROM flyway_schema_history WHERE success"));
            String references=scalar(c,"WITH refs AS(SELECT file_id,'task_attachment' type FROM task_attachment UNION ALL SELECT file_id,'complaint_attachment' FROM complaint_attachment) SELECT jsonb_agg(jsonb_build_object('type',r.type,'id',r.file_id,'key',f.storage_key,'bytes',f.byte_size,'sha256',f.sha256) ORDER BY r.type,r.file_id)::text FROM refs r JOIN file_object f ON f.id=r.file_id");
            Files.writeString(root.resolve("backup-file-references.txt"),references);
            assertEquals("2",scalar(c,"SELECT count(*) FROM file_object"));
        }
        Path dump=root.resolve("backup.dump");
        nativeCommand("backup-role-dump","pg_dump",List.of("-h","127.0.0.1","-p","55435","-U","rowad_backup","-d",source,"--format=custom","--no-owner","--file="+dump),0);
        assertEquals("PGDMP",new String(Files.readAllBytes(dump),0,5,StandardCharsets.US_ASCII));zip("backup",dump);
        nativeCommand("backup-archive-list","pg_restore",List.of("--list",dump.toString()),0);
        nativeCommand("runtime-dump-denied","pg_dump",List.of("-h","127.0.0.1","-p","55435","-U","rowad_runtime","-d",source,"--format=custom","--no-owner","--file="+root.resolve("runtime-denied.dump")),1);
        assertTrue(Files.readString(root.resolve("runtime-dump-denied.log")).contains("permission denied"));
        Files.writeString(root.resolve("backup-source-snapshot.txt"),snapshot(source));
        Files.writeString(root.resolve("backup-source-structure.txt"),structure(source));
        evidence.setProperty("backupReadAndDump","PASS");save();
    }
    @Test @Order(5) void migratorRestoresDataOwnershipAndEnforcementWithoutSuperuser() throws Exception {
        create(restored);
        nativeCommand("migrator-restore","pg_restore",List.of("-h","127.0.0.1","-p","55435","-U","rowad_migrator","-d",restored,"--exit-on-error","--no-owner","--role=rowad_migrator",root.resolve("backup.dump").toString()),0);
        assertEquals(Files.readString(root.resolve("backup-source-snapshot.txt")),snapshot(restored));
        assertEquals(comparableStructure(Files.readString(root.resolve("backup-source-structure.txt"))),comparableStructure(structure(restored)));
        flyway(restored).validate();assertEquals(0,flyway(restored).migrate().migrationsExecuted);
        String data=snapshot(restored),schema=structure(restored);runtimeDdl(restored);historyDenials(restored);
        assertEquals(data,snapshot(restored));assertEquals(schema,structure(restored));
        assertEquals(Files.readString(root.resolve("backup-source-snapshot.txt")),snapshot(source));
        Files.writeString(root.resolve("restored-snapshot.txt"),data);Files.writeString(root.resolve("restored-structure.txt"),schema);
        evidence.setProperty("migratorRestore","PASS");evidence.setProperty("restoredRuntimeBoundaries","PASS");evidence.setProperty("sourceUnchanged","true");save();
    }
    @Test @Order(6) void runtimeAndBackupCannotReplaceTheMigrationRoleForRestore() throws Exception {
        for(String user:List.of("rowad_runtime","rowad_backup")){
            String destination=prefix+(user.equals("rowad_runtime")?"_runtime_denied":"_backup_denied");create(destination);
            String name=user+"-restore-denied";
            nativeCommand(name,"pg_restore",List.of("-h","127.0.0.1","-p","55435","-U",user,"-d",destination,"--exit-on-error","--no-owner",root.resolve("backup.dump").toString()),1);
            assertTrue(Files.readString(root.resolve(name+".log")).contains("permission denied") || Files.readString(root.resolve(name+".log")).contains("must be owner"));
            try(var c=connection(destination,"postgres")){assertEquals("0",scalar(c,"SELECT count(*) FROM pg_tables WHERE schemaname='public'"));}
        }
        evidence.setProperty("wrongRoleRestoresDenied","PASS");save();
    }
    @AfterAll static void cleanup() throws Exception {
        if(root==null)return;
        try{
            for(String database:List.of(source,restored,prefix+"_runtime_denied",prefix+"_backup_denied")){
                boolean exists;
                try(var c=connection("rowad_test_0205","postgres")){exists="1".equals(scalar(c,"SELECT count(*) FROM pg_database WHERE datname="+q(database)));}
                if(!exists)continue;
                if(database.equals(source)||database.equals(restored)){
                    Path dump=root.resolve(database+"-after.dump");
                    nativeCommand(database+"-archive","pg_dump",List.of("-h","127.0.0.1","-p","55435","-U","rowad_backup","-d",database,"--format=custom","--no-owner","--file="+dump),0);
                    zip(database+"-after",dump);
                }
                try(var c=connection("rowad_test_0205","postgres")){execute(c,"DROP DATABASE "+database);}
            }
            evidence.setProperty("ownedCleanup","PASS");
            if(List.of("roles","runtimeDdlAndEscalation","runtimeFinancialHistory","backupReadAndDump","migratorRestore","wrongRoleRestoresDenied").stream().allMatch(k->"PASS".equals(evidence.getProperty(k))))evidence.setProperty("result","PASS");
            else evidence.setProperty("result","FAIL");
        }finally{evidence.setProperty("completedAtUtc",Instant.now().toString());save();}
    }
}
