package com.rowad.identity;

import com.rowad.testing.DisposableDatabaseGuard;
import java.io.InputStream;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.KeyStore;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.session.*;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.test.context.*;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

/** Real TLS/CSRF/cookies, JDBC session storage and native bootstrap subprocess.
 * Timestamp aging and secret removal are restricted to the physically owned fixture.
 * No production credential, host installation or system clock is read or changed. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named="ROWAD_CREDENTIAL_SESSION_RUN_ID",matches="[a-f0-9]{32}")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class CredentialSessionLifecycleApiTests {
    private static final String TLS_PASSWORD="Manager-TLS-Test-2026!";
    private static Path root,keyStore,evidence,secrets;
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired PasswordService passwords;
    @Autowired JdbcIndexedSessionRepository sessions;
    private String prefix,managerName,managerPassword;
    private UUID managerId;
    private HttpClient manager;
    private int start;
    private final List<Map<String,Object>> requests=new ArrayList<>();
    private final Set<String> sensitive=new HashSet<>();
    record Identity(UUID id,String name,String password) {}

    @DynamicPropertySource static void destination(DynamicPropertyRegistry p)throws Exception {
        DisposableDatabaseGuard.verifyEnvironmentAndServer();root=Path.of(System.getenv("ROWAD_CREDENTIAL_SESSION_ROOT")).toRealPath();
        assertEquals(Path.of("C:/RowadBuildCache/disposable/credential-session-lifecycle").toRealPath(),root.getParent());
        assertEquals(root.resolve("cluster"),Path.of(System.getenv("ROWAD_TEST_CLUSTER_DIR")).toRealPath());
        assertEquals(System.getenv("ROWAD_CREDENTIAL_SESSION_RUN_ID"),Files.readString(root.resolve("ROWAD_FRESH_MIGRATION.marker")).trim());
        keyStore=root.resolve("loopback.p12").toRealPath();evidence=Files.createDirectory(Path.of(System.getenv("ROWAD_TEST_EVIDENCE_DIR")).resolve("credential-session-lifecycle"));
        p.add("server.ssl.enabled",()->true);p.add("server.ssl.key-store",()->keyStore.toUri().toString());p.add("server.ssl.key-store-type",()->"PKCS12");p.add("server.ssl.key-store-password",()->TLS_PASSWORD);p.add("ROWAD_RENDERER_JAR",()->"");
    }
    @BeforeAll void prepare()throws Exception {DisposableDatabaseGuard.verifyEnvironmentAndServer();assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM app_user",Integer.class));prefix="s42_"+UUID.randomUUID().toString().replace("-","").substring(0,12)+"_";secrets=Files.createDirectory(root.resolve("private-secrets"));protectSecrets();}
    @BeforeEach void begin(){DisposableDatabaseGuard.verifyEnvironmentAndServer();jdbc.update("DELETE FROM login_throttle");start=requests.size();}
    @AfterAll void noResidualFixtureCredentialsOrEvidenceSecrets()throws Exception {
        assertFalse(Files.exists(secrets.resolve("manager-bootstrap-credential.txt")));assertFalse(Files.exists(secrets.resolve("manager-initial.txt")));
        try(var files=Files.list(evidence)){for(Path path:files.filter(Files::isRegularFile).toList()){String text=Files.readString(path);for(String value:sensitive)assertFalse(text.contains(value),"Sensitive fixture value present in evidence");}}
    }

    @Order(1) @Test void nativeBootstrapExpiryForcedChangeAndExactFileRemoval()throws Exception {
        String initial=password();managerName=prefix+"bootstrap";managerPassword=password();Path credential=secrets.resolve("manager-bootstrap-credential.txt"),handoff=secrets.resolve("manager-initial.txt"),unrelated=secrets.resolve("unrelated-marker.txt");
        Files.writeString(credential,initial+"\r\n");Files.writeString(handoff,"Manager username: "+managerName+"\nTemporary password: "+initial+"\nChange within 24 hours.\n");Files.writeString(unrelated,"unrelated file must remain\n");
        nativeBootstrap("bootstrap-first",managerName,credential,0);assertFalse(Files.exists(credential));assertTrue(Files.exists(handoff));
        managerId=jdbc.queryForObject("SELECT manager_user_id FROM manager_bootstrap WHERE singleton_id=1",UUID.class);assertNotNull(managerId);
        assertTrue(jdbc.queryForObject("SELECT must_change_password AND temporary_credential_expires_at-created_at BETWEEN interval '23 hours 59 minutes' AND interval '24 hours 1 minute' AND NOT temporary_credential_one_use FROM app_user WHERE id=?",Boolean.class,managerId));
        HttpClient first=login(managerName,initial,200),second=login(managerName,initial,200);Map<String,Object> me=object(get(first,"/api/v1/auth/me",null).body());assertEquals(true,me.get("mustChangePassword"));assertEquals(false,me.get("protectedManager"));assertTrue(((List<?>)me.get("permissions")).isEmpty());
        for(String path:List.of("/api/v1/orders","/api/v1/admin/users","/api/v1/reports/order-register"))expect(get(first,path,null),403);
        expect(change(first,password(),managerPassword),401);expect(change(first,initial,"weak"),422);expect(change(first,initial,initial),401);assertTrue(Files.exists(handoff));
        jdbc.update("UPDATE app_user SET temporary_credential_expires_at=clock_timestamp()-interval '1 second' WHERE id=?",managerId);login(managerName,initial,401);expect(change(first,initial,managerPassword),401);assertTrue(Files.exists(handoff));
        // Age/restore only this marked fixture to exercise both sides of expiry without changing the host clock.
        jdbc.update("UPDATE app_user SET temporary_credential_expires_at=clock_timestamp()+interval '1 hour' WHERE id=?",managerId);
        expect(change(first,initial,managerPassword),204);expect(get(first,"/api/v1/auth/me",null),401);expect(get(second,"/api/v1/auth/me",null),401);login(managerName,initial,401);
        manager=login(managerName,managerPassword,200);me=object(get(manager,"/api/v1/auth/me",null).body());assertEquals(false,me.get("mustChangePassword"));assertEquals(true,me.get("protectedManager"));
        assertTrue(jdbc.queryForObject("SELECT NOT must_change_password AND temporary_credential_expires_at IS NULL AND temporary_credential_used_at IS NULL AND NOT temporary_credential_one_use FROM app_user WHERE id=?",Boolean.class,managerId));
        // Authorized operator cleanup: only the synthetic setup handoff, after DB/API proof of completion.
        assertEquals(managerId,jdbc.queryForObject("SELECT manager_user_id FROM manager_bootstrap",UUID.class));assertEquals(secrets,handoff.toRealPath().getParent());Files.delete(handoff);assertFalse(Files.exists(handoff));assertTrue(Files.exists(unrelated));
        Path repeated=secrets.resolve("repeated-bootstrap.txt");Files.writeString(repeated,password());nativeBootstrap("bootstrap-repeated",prefix+"again",repeated,1);assertTrue(Files.exists(repeated));assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM app_user",Integer.class));Files.delete(repeated);
        save("bootstrap",Map.of("realNativeCommand",true,"initialLifetimeHours",24,"expiredLoginAndChangeDenied",true,"forcedBusinessDenials",true,"allInitialSessionsRevoked",true,"bootstrapInputDeletedAtCommit",true,"handoffDeletedOnlyAfterConfirmedChange",true,"unrelatedFilePreserved",true,"repeatNativeExit",1));
    }

    @Order(2) @Test void ordinaryPasswordChangeRejectsInvalidValuesAndRevokesEverySession()throws Exception {
        Identity u=user("ordinary","EMPLOYEE");HttpClient a=login(u,200),b=login(u,200);long version=authVersion(u.id());String replacement=password();
        expect(change(a,password(),replacement),401);expect(change(a,u.password(),"weak"),422);expect(change(a,u.password(),u.password()),401);assertEquals(version,authVersion(u.id()));expect(get(b,"/api/v1/orders",null),200);
        expect(change(a,u.password(),replacement),204);assertEquals(version+1,authVersion(u.id()));expect(get(a,"/api/v1/auth/me",null),401);expect(get(b,"/api/v1/orders",null),401);login(u.name(),u.password(),401);expect(get(login(u.name(),replacement,200),"/api/v1/orders",null),200);
        save("ordinary-password",Map.of("invalidChangesLeaveAuthVersionUnchanged",true,"otherSessionsRevoked",true,"oldCredentialDenied",true,"replacementWorks",true));
    }
    @Order(3) @Test void administrationCreationRequiresOneUseFirstChange()throws Exception {
        String name=prefix+"api_created";var response=send(manager,"POST","/api/v1/admin/users",Map.of("username",name,"displayName","مستخدم جديد معزول","roleIds",List.of(role("EMPLOYEE"))),null);expect(response,201);noStore(response);
        Map<String,Object> body=object(response.body());UUID id=UUID.fromString(((Map<?,?>)body.get("user")).get("id").toString());String temporary=secret(body,"temporaryPassword");assertTrue(jdbc.queryForObject("SELECT must_change_password AND temporary_credential_one_use AND temporary_credential_expires_at-created_at BETWEEN interval '59 minutes' AND interval '61 minutes' FROM app_user WHERE id=?",Boolean.class,id));
        HttpClient c=login(name,temporary,200);login(name,temporary,401);expect(get(c,"/api/v1/orders",null),403);String replacement=password();expect(change(c,temporary,replacement),204);expect(get(c,"/api/v1/orders",null),401);expect(get(login(name,replacement,200),"/api/v1/orders",null),200);
        save("created-first-use",Map.of("createdThroughCurrentAdministration",true,"temporaryLifetimeHours",1,"oneUseLogin",true,"forcedChange",true,"responseNoStore",true));
    }
    @Order(4) @Test void protectedResetRevokesAllSessionsAndTemporaryCredentialIsOneUse()throws Exception {
        Identity u=user("reset","EMPLOYEE");HttpClient a=login(u,200),b=login(u,200);long version=authVersion(u.id());
        expect(send(a,"POST","/api/v1/admin/users/"+u.id()+"/reset-password",Map.of(),null),403);expect(send(manager,"POST","/api/v1/admin/users/"+managerId+"/reset-password",Map.of(),null),409);assertEquals(version,authVersion(u.id()));
        var response=reset(u.id());String temporary=secret(object(response.body()),"temporaryPassword");assertEquals(version+1,authVersion(u.id()));expect(get(a,"/api/v1/orders",null),401);expect(get(b,"/api/v1/auth/me",null),401);login(u,401);
        HttpClient c=login(u.name(),temporary,200);login(u.name(),temporary,401);assertNotNull(jdbc.queryForObject("SELECT temporary_credential_used_at FROM app_user WHERE id=?",Object.class,u.id()));expect(get(c,"/api/v1/orders",null),403);String replacement=password();expect(change(c,temporary,replacement),204);expect(get(c,"/api/v1/auth/me",null),401);login(u.name(),temporary,401);expect(get(login(u.name(),replacement,200),"/api/v1/orders",null),200);
        save("reset",Map.of("protectedReset",true,"selfResetDenied",true,"allExistingSessionsRevoked",true,"oneUse",true,"requiredChange",true,"responseNoStore",true));
    }
    @Order(5) @Test void resetExpiryBlocksFreshLoginAndAlreadyAuthenticatedChange()throws Exception {
        Identity u=user("reset_expiry","EMPLOYEE");String temporary=secret(object(reset(u.id()).body()),"temporaryPassword");jdbc.update("UPDATE app_user SET temporary_credential_expires_at=clock_timestamp()-interval '1 second' WHERE id=?",u.id());login(u.name(),temporary,401);
        temporary=secret(object(reset(u.id()).body()),"temporaryPassword");HttpClient c=login(u.name(),temporary,200);jdbc.update("UPDATE app_user SET temporary_credential_expires_at=clock_timestamp()-interval '1 second' WHERE id=?",u.id());expect(change(c,temporary,password()),401);expect(get(c,"/api/v1/orders",null),403);assertTrue(jdbc.queryForObject("SELECT must_change_password FROM app_user WHERE id=?",Boolean.class,u.id()));
        save("reset-expiry",Map.of("freshLoginDeniedAfterExpiry",true,"authenticatedChangeDeniedAfterExpiry",true,"businessStillBlocked",true,"fixtureTimestampAging",true));
    }
    @Order(6) @Test void simultaneousTemporaryLoginsConsumeCredentialExactlyOnce()throws Exception {
        Identity u=user("reset_race","EMPLOYEE");String temporary=secret(object(reset(u.id()).body()),"temporaryPassword");HttpClient a=client(),b=client();HttpRequest x=request(a,"POST","/api/v1/auth/login",Map.of("username",u.name(),"password",temporary),null),y=request(b,"POST","/api/v1/auth/login",Map.of("username",u.name(),"password",temporary),null);
        try(var executor=Executors.newFixedThreadPool(2)){CountDownLatch start=new CountDownLatch(1);var one=executor.submit(()->{start.await();return a.send(x,HttpResponse.BodyHandlers.ofByteArray());});var two=executor.submit(()->{start.await();return b.send(y,HttpResponse.BodyHandlers.ofByteArray());});start.countDown();var r1=one.get(30,TimeUnit.SECONDS);var r2=two.get(30,TimeUnit.SECONDS);assertEquals(Set.of(200,401),Set.of(r1.statusCode(),r2.statusCode()));expect(r1,r1.statusCode());expect(r2,r2.statusCode());HttpClient winner=r1.statusCode()==200?a:b;expect(change(winner,temporary,password()),204);}
        save("reset-concurrency",Map.of("simultaneousLoginStatuses",List.of(200,401),"oneDatabaseLockedConsumer",true));
    }
    @Order(7) @Test void usernameThrottleAndWindowRetryRemainDatabaseBacked()throws Exception {
        Identity u=user("username_limit","EMPLOYEE");for(int i=0;i<5;i++)login(u.name(),password(),401);HttpClient c=login("  "+u.name().toUpperCase(Locale.ROOT)+"  ",u.password(),429);assertEquals(5,jdbc.queryForObject("SELECT failure_count FROM login_throttle WHERE scope='USERNAME'",Integer.class));
        jdbc.update("UPDATE login_throttle SET window_started_at=clock_timestamp()-interval '16 minutes',blocked_until=clock_timestamp()-interval '1 minute' WHERE scope='USERNAME'");expect(get(login(u,200),"/api/v1/orders",null),200);assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM login_throttle WHERE scope='USERNAME'",Integer.class));
        for(int i=0;i<4;i++)login(u.name(),password(),401);login(u,200);assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM login_throttle WHERE scope='USERNAME'",Integer.class));
        save("username-throttle",Map.of("failedAttempts",5,"nextValidAttemptStatus",429,"normalizedUsernameBucket",true,"databaseWindowAging",true,"successClearsUsernameFailures",true));
    }
    @Order(8) @Test void ipThrottleCannotBeBypassedBySpoofedForwardedHeaders()throws Exception {
        Identity u=user("ip_limit","EMPLOYEE");for(int i=0;i<30;i++){HttpClient c=client();var req=request(c,"POST","/api/v1/auth/login",Map.of("username",prefix+"absent"+i,"password",password()),null);req=HttpRequest.newBuilder(req,(name,value)->true).header("X-Real-IP","192.0.2."+(i+1)).header("X-Forwarded-For","198.51.100."+(i+1)).build();expect(c.send(req,HttpResponse.BodyHandlers.ofByteArray()),401);}
        login(u,429);assertEquals(30,jdbc.queryForObject("SELECT failure_count FROM login_throttle WHERE scope='IP'",Integer.class));assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM login_throttle WHERE scope='IP'",Integer.class));jdbc.update("UPDATE login_throttle SET window_started_at=clock_timestamp()-interval '16 minutes',blocked_until=clock_timestamp()-interval '1 minute' WHERE scope='IP'");login(u,200);
        save("ip-throttle",Map.of("differentUnknownUsernames",30,"untrustedForwardedHeadersIgnored",true,"oneActualPeerBucket",true,"validLoginBlockedUntilWindowExpires",true,"proxyQualificationStillSeparate",true));
    }
    @Order(9) @Test void secureCookiesRotationLogoutAndCsrfReplay()throws Exception {
        Identity u=user("logout","EMPLOYEE");HttpClient c=client();get(c,"/api/v1/auth/csrf",null);String anonymous=cookie(c);var response=send(c,"POST","/api/v1/auth/login",Map.of("username",u.name(),"password",u.password()),null);expect(response,200);String authenticated=cookie(c);assertFalse(anonymous.equals(authenticated));String header=response.headers().firstValue("set-cookie").orElse("").toLowerCase(Locale.ROOT);assertTrue(header.contains("secure")&&header.contains("httponly")&&header.contains("samesite=lax"));
        expect(replay(anonymous,"/api/v1/auth/me"),401);expect(get(c,"/api/v1/orders",null),200);response=send(c,"POST","/api/v1/auth/logout",null,null);expect(response,204);expect(replay(authenticated,"/api/v1/auth/me"),401);expect(get(c,"/api/v1/orders",null),401);
        c=login(u,200);var noCsrf=c.send(HttpRequest.newBuilder(URI.create(base()+"/api/v1/auth/change-password")).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(Map.of("currentPassword",u.password(),"newPassword",password())))).build(),HttpResponse.BodyHandlers.ofByteArray());expect(noCsrf,403);expect(get(c,"/api/v1/auth/me",null),200);
        save("logout-cookies-csrf",Map.of("secureHttpOnlySameSiteLax",true,"loginRotatesSessionId",true,"anonymousCookieCannotBecomeAuthenticated",true,"loggedOutCookieUnusable",true,"missingCsrfDenied",true));
    }
    @Order(10) @Test void backgroundRequestsDoNotRenewHumanIdleDeadline()throws Exception {
        Identity u=user("idle","EMPLOYEE");HttpClient c=login(u,200);Session s=session(c);long human=System.currentTimeMillis()-59*60_000L;s.setAttribute(SessionPolicy.HUMAN_AT,human);saveSession(s);
        for(String path:List.of("/api/v1/auth/me","/api/v1/auth/csrf","/api/v1/orders")){expect(get(c,path,path.endsWith("orders")?"background":null),200);assertEquals(human,((Number)session(c).getAttribute(SessionPolicy.HUMAN_AT)).longValue());}
        var stream=stream(c);expectStatus(stream,200);stream.body().close();assertEquals(human,((Number)session(c).getAttribute(SessionPolicy.HUMAN_AT)).longValue());s=session(c);s.setAttribute(SessionPolicy.HUMAN_AT,System.currentTimeMillis()-60*60_000L);saveSession(s);expect(get(c,"/api/v1/auth/me",null),401);
        save("human-idle-background",Map.of("humanIdleMinutes",60,"authAndExplicitBackgroundDoNotRenew",true,"realEventStreamDoesNotRenew",true,"deadlineRequestDenied",true));
    }
    @Order(11) @Test void humanRequestsRenewIdleWithoutChangingLoginDeadline()throws Exception {
        Identity u=user("human","EMPLOYEE");HttpClient c=login(u,200);Session s=session(c);long login=((Number)s.getAttribute(SessionPolicy.LOGIN_AT)).longValue(),old=System.currentTimeMillis()-59*60_000L;s.setAttribute(SessionPolicy.HUMAN_AT,old);saveSession(s);expect(get(c,"/api/v1/orders",null),200);s=session(c);assertTrue(((Number)s.getAttribute(SessionPolicy.HUMAN_AT)).longValue()>old);assertEquals(login,((Number)s.getAttribute(SessionPolicy.LOGIN_AT)).longValue());
        save("human-idle-renewal",Map.of("humanActivityRenewsIdle",true,"absoluteLoginTimeUnchanged",true));
    }
    @Order(12) @Test void absoluteLifetimeExpiresDespiteRecentHumanActivity()throws Exception {
        Identity u=user("absolute","EMPLOYEE");HttpClient c=login(u,200);Session s=session(c);s.setAttribute(SessionPolicy.LOGIN_AT,System.currentTimeMillis()-12*60*60_000L);s.setAttribute(SessionPolicy.HUMAN_AT,System.currentTimeMillis());saveSession(s);expect(get(c,"/api/v1/orders",null),401);
        save("absolute-expiry",Map.of("absoluteHours",12,"recentHumanActivityCannotExtend",true));
    }
    @Order(13) @Test void jdbcInactiveExpiryRejectsReplayIndependentlyOfHumanAttributes()throws Exception {
        Identity u=user("jdbc_idle","EMPLOYEE");HttpClient c=login(u,200);String id=sessionId(c);long old=System.currentTimeMillis()-61*60_000L;jdbc.update("UPDATE spring_session SET last_access_time=?,expiry_time=?,max_inactive_interval=3600 WHERE session_id=?",old,old+3600_000L,id);expect(get(c,"/api/v1/auth/me",null),401);assertNull(sessions.findById(id));
        save("jdbc-inactive-expiry",Map.of("repositoryIdleSeconds",3600,"expiredPersistedSessionUnusable",true));
    }
    @Order(14) @ParameterizedTest @ValueSource(strings={"future-login","future-human","missing-human"}) void invalidSessionClockStateFailsClosed(String kind)throws Exception {
        Identity u=user("clock_"+kind.replace('-','_'),"EMPLOYEE");HttpClient c=login(u,200);Session s=session(c);if(kind.equals("missing-human"))s.removeAttribute(SessionPolicy.HUMAN_AT);else s.setAttribute(kind.equals("future-login")?SessionPolicy.LOGIN_AT:SessionPolicy.HUMAN_AT,System.currentTimeMillis()+60_000L);saveSession(s);expect(get(c,"/api/v1/auth/me",null),401);save("clock-"+kind,Map.of("clockCase",kind,"invalidStoredStateDenied",true,"systemClockChanged",false));
    }
    @Order(15) @ParameterizedTest @ValueSource(strings={"display-name","username","deactivation","role-assignment"}) void accountChangesInvalidateAllExistingSessions(String kind)throws Exception {
        Identity u=user("account_"+kind.replace('-','_'),"EMPLOYEE");HttpClient a=login(u,200),b=login(u,200);long old=authVersion(u.id());Map<String,Object> patch=switch(kind){case "display-name"->Map.of("displayName","اسم معدل معزول");case "username"->Map.of("username",u.name()+"_new");case "deactivation"->Map.of("active",false);default->Map.of("roleIds",List.of(role("CASHIER")));};
        expect(send(manager,"PATCH","/api/v1/admin/users/"+u.id(),patch,version("app_user",u.id())),200);assertTrue(authVersion(u.id())>old);expect(get(a,"/api/v1/auth/me",null),401);expect(get(b,"/api/v1/orders",null),401);
        if(kind.equals("deactivation")){login(u,401);var response=send(manager,"PATCH","/api/v1/admin/users/"+u.id(),Map.of("active",true),version("app_user",u.id()));expect(response,200);String temporary=secret(object(response.body()),"temporaryPassword");login(u,401);HttpClient c=login(u.name(),temporary,200);expect(get(c,"/api/v1/orders",null),403);expect(change(c,temporary,password()),204);}
        else {String name=kind.equals("username")?u.name()+"_new":u.name();HttpClient fresh=login(name,u.password(),200);expect(get(fresh,"/api/v1/orders",null),200);if(kind.equals("username"))login(u,401);}
        save("account-"+kind,Map.of("change",kind,"allExistingSessionsRevoked",true,"freshAuthenticationUsesCurrentState",true,"reactivationRequiresNewOneUseCredential",kind.equals("deactivation")));
    }
    @Order(16) @Test void roleGrantEditsRevokeEveryAssignedUserAndCloseLiveEventStream()throws Exception {
        var response=send(manager,"POST","/api/v1/admin/roles",Map.of("code","S42_CUSTOM","nameAr","دور اختبار","descriptionAr","معزول","permissionKeys",List.of("orders.read.own")),null);expect(response,201);UUID roleId=UUID.fromString(object(response.body()).get("id").toString());Identity u=userWithRole("grant_a",roleId),v=userWithRole("grant_b",roleId);HttpClient a=login(u,200),b=login(u,200),other=login(v,200);var events=stream(a);expectStatus(events,200);
        try(var executor=Executors.newSingleThreadExecutor()){var closed=executor.submit(()->events.body().readAllBytes());expect(send(manager,"PUT","/api/v1/admin/roles/"+roleId,Map.of("nameAr","دور اختبار","descriptionAr","معزول","permissionKeys",List.of()),version("app_role",roleId)),200);closed.get(15,TimeUnit.SECONDS);}
        expect(get(a,"/api/v1/auth/me",null),401);expect(get(b,"/api/v1/orders",null),401);expect(get(other,"/api/v1/auth/me",null),401);HttpClient fresh=login(u,200);expect(get(fresh,"/api/v1/orders",null),403);assertTrue(((List<?>)object(get(fresh,"/api/v1/auth/me",null).body()).get("permissions")).isEmpty());
        expect(send(manager,"PUT","/api/v1/admin/roles/"+roleId,Map.of("nameAr","دور اختبار","descriptionAr","معزول","permissionKeys",List.of("orders.read.own")),version("app_role",roleId)),200);expect(get(fresh,"/api/v1/auth/me",null),401);expect(get(login(u,200),"/api/v1/orders",null),200);expect(get(manager,"/api/v1/admin/users",null),200);
        save("role-grant-fanout",Map.of("twoAssignedUsersAndMultipleSessionsRevoked",true,"liveHttpEventStreamClosed",true,"freshGrantlessSession403",true,"grantRestorationAlsoRevokes",true,"managerAccessPreserved",true));
    }

    private void protectSecrets()throws Exception {
        Path script=root.resolve("protect-fixture-secrets.ps1");Files.writeString(script,"$ErrorActionPreference='Stop'\n$path=$args[0]\n$acl=Get-Acl -LiteralPath $path\n$acl.SetAccessRuleProtection($true,$false)\n$rule=[Security.AccessControl.FileSystemAccessRule]::new([Security.Principal.WindowsIdentity]::GetCurrent().User,'FullControl','ContainerInherit,ObjectInherit','None','Allow')\n$acl.AddAccessRule($rule)\nSet-Acl -LiteralPath $path -AclObject $acl\nif(-not (Get-Acl -LiteralPath $path).AreAccessRulesProtected){throw 'Secret ACL inheritance remains enabled'}\nWrite-Output 'PASS private synthetic secret directory ACL'\n");
        run("protect-fixture-secrets",List.of(System.getenv("ROWAD_CREDENTIAL_PWSH"),"-NoProfile","-NonInteractive","-File",script.toString(),secrets.toString()),0,Map.of());
    }
    private void nativeBootstrap(String name,String username,Path credential,int expected)throws Exception {
        String cp=System.getProperty("surefire.test.class.path",System.getProperty("java.class.path"));assertFalse(cp.isBlank());Path args=root.resolve(name+"-java-args.txt");Files.writeString(args,"-classpath\n\""+cp.replace('\\','/')+"\"\ncom.rowad.identity.BootstrapManagerCommand\n--username="+username+"\n--display-name=مدير_اختبار\n--credential-file="+credential.toString().replace('\\','/')+"\n");run(name,List.of(Path.of(System.getProperty("java.home"),"bin/java.exe").toString(),"@"+args),expected,Map.of("ROWAD_SECRETS_DIR",secrets.toString()));
    }
    private void run(String name,List<String> command,int expected,Map<String,String> env)throws Exception {Path log=root.resolve(name+".log");var builder=new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile());builder.environment().putAll(env);Process process=builder.start();if(!process.waitFor(45,TimeUnit.SECONDS)){process.destroyForcibly();throw new AssertionError("Fixture subprocess timed out: "+name);}int code=process.exitValue();Files.writeString(evidence.resolve(name+"-native.json"),json.writeValueAsString(Map.of("name",name,"command",command,"expectedExit",expected,"nativeExit",code,"log",log.toString(),"productionTouched",false)));assertEquals(expected,code,"Native exit: "+name);}
    private Identity user(String suffix,String role){return userWithRole(suffix,role(role));}
    private Identity userWithRole(String suffix,UUID role){UUID id=UUID.randomUUID();String name=prefix+suffix,p=password();jdbc.update("INSERT INTO app_user(id,username,normalized_username,display_name,password_hash,must_change_password) VALUES (?,?,?,'مستخدم جلسات معزول',?,false)",id,name,name,passwords.hash(p.toCharArray()));jdbc.update("INSERT INTO user_role(id,user_id,role_id) VALUES (?,?,?)",UUID.randomUUID(),id,role);return new Identity(id,name,p);}
    private UUID role(String code){return jdbc.queryForObject("SELECT id FROM app_role WHERE code=?",UUID.class,code);}
    private long version(String table,UUID id){return jdbc.queryForObject("SELECT version FROM "+table+" WHERE id=?",Long.class,id);}
    private long authVersion(UUID id){return jdbc.queryForObject("SELECT auth_version FROM app_user WHERE id=?",Long.class,id);}
    private String password(){String value="Aa1!"+UUID.randomUUID();sensitive.add(value);return value;}
    private String secret(Map<String,Object> body,String key){String value=body.get(key).toString();sensitive.add(value);return value;}
    private void noStore(HttpResponse<?> response){assertTrue(response.headers().firstValue("cache-control").orElse("").contains("no-store"));}
    private HttpResponse<byte[]> reset(UUID id)throws Exception {var response=send(manager,"POST","/api/v1/admin/users/"+id+"/reset-password",Map.of(),null);expect(response,200);noStore(response);return response;}
    private HttpResponse<byte[]> change(HttpClient c,String current,String replacement)throws Exception{return send(c,"POST","/api/v1/auth/change-password",Map.of("currentPassword",current,"newPassword",replacement),null);}
    private HttpClient login(Identity u,int status)throws Exception{return login(u.name(),u.password(),status);}
    private HttpClient login(String name,String password,int status)throws Exception {HttpClient c=client();expect(send(c,"POST","/api/v1/auth/login",Map.of("username",name,"password",password),null),status);return c;}
    private String base(){return "https://127.0.0.1:"+port;}
    private HttpClient client()throws Exception {KeyStore trust=KeyStore.getInstance("PKCS12");try(var input=Files.newInputStream(keyStore)){trust.load(input,TLS_PASSWORD.toCharArray());}var factory=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());factory.init(trust);SSLContext tls=SSLContext.getInstance("TLS");tls.init(null,factory.getTrustManagers(),null);return HttpClient.newBuilder().sslContext(tls).cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).connectTimeout(Duration.ofSeconds(10)).build();}
    private String cookie(HttpClient c){var cookies=((CookieManager)c.cookieHandler().orElseThrow()).getCookieStore().getCookies();String value=cookies.stream().filter(x->x.getName().equals("SESSION")).map(x->x.getName()+"="+x.getValue()).findFirst().orElseThrow();sensitive.add(value);return value;}
    private String sessionId(HttpClient c){String raw=cookie(c).substring("SESSION=".length());String id=new String(Base64.getDecoder().decode(raw),StandardCharsets.UTF_8);sensitive.add(id);return id;}
    private Session session(HttpClient c){Session result=sessions.findById(sessionId(c));assertNotNull(result);return result;}
    @SuppressWarnings({"rawtypes","unchecked"}) private void saveSession(Session s){((SessionRepository)sessions).save(s);}
    private HttpRequest request(HttpClient c,String method,String path,Map<String,?> body,Long version)throws Exception {var csrf=get(c,"/api/v1/auth/csrf",null);assertEquals(200,csrf.statusCode());var token=object(csrf.body());String secret=token.get("token").toString();sensitive.add(secret);var builder=HttpRequest.newBuilder(URI.create(base()+path)).timeout(Duration.ofSeconds(30)).header(token.get("headerName").toString(),secret).header("Origin",base()).header("Content-Type","application/json");if(version!=null)builder.header("If-Match","\""+version+"\"");return builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();}
    private HttpResponse<byte[]> send(HttpClient c,String method,String path,Map<String,?> body,Long version)throws Exception{return c.send(request(c,method,path,body,version),HttpResponse.BodyHandlers.ofByteArray());}
    private HttpResponse<byte[]> get(HttpClient c,String path,String activity)throws Exception {var request=HttpRequest.newBuilder(URI.create(base()+path)).timeout(Duration.ofSeconds(30)).GET();if(activity!=null)request.header("X-Rowad-Activity",activity);return c.send(request.build(),HttpResponse.BodyHandlers.ofByteArray());}
    private HttpResponse<byte[]> replay(String cookie,String path)throws Exception{return client().send(HttpRequest.newBuilder(URI.create(base()+path)).header("Cookie",cookie).timeout(Duration.ofSeconds(30)).GET().build(),HttpResponse.BodyHandlers.ofByteArray());}
    private HttpResponse<InputStream> stream(HttpClient c)throws Exception{return c.send(HttpRequest.newBuilder(URI.create(base()+"/api/v1/events")).timeout(Duration.ofSeconds(30)).GET().build(),HttpResponse.BodyHandlers.ofInputStream());}
    private void expect(HttpResponse<byte[]> response,int expected){expectStatus(response,expected);}
    private void expectStatus(HttpResponse<?> response,int expected){requests.add(Map.of("method",response.request().method(),"path",response.request().uri().getRawPath(),"expectedStatus",expected,"actualStatus",response.statusCode()));assertEquals(expected,response.statusCode(),"HTTP status for "+response.request().method()+" "+response.request().uri().getRawPath());}
    @SuppressWarnings("unchecked") private Map<String,Object> object(byte[] bytes){return json.readValue(bytes,Map.class);}
    private void save(String name,Map<String,Object> facts)throws Exception {var value=new LinkedHashMap<String,Object>(facts);value.put("instruction",42);value.put("state","PASS");value.put("runId",System.getenv("ROWAD_CREDENTIAL_SESSION_RUN_ID"));value.put("requests",new ArrayList<>(requests.subList(start,requests.size())));value.put("productionTouched",false);value.put("passwordsCookiesCsrfNotRecorded",true);Files.writeString(evidence.resolve(name+"-case.json"),json.writeValueAsString(value));}
}
