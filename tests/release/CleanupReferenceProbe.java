import com.rowad.tasks.files.*;
import com.rowad.tasks.files.FileStore;
import com.rowad.tasks.AttachmentKind;
import com.rowad.complaints.ComplaintService;
import com.rowad.identity.*;
import com.rowad.operations.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import java.time.*;
import java.util.*;
/** Test-only wiring of unchanged original services, real runtime PostgreSQL and an explicit clock. */
public final class CleanupReferenceProbe {
 public static void main(String[] args)throws Exception{
  String mode=args[0];UUID actor=UUID.fromString(args[1]);UUID upload=UUID.fromString(args[2]);Instant now=Instant.parse(args[3]);if(mode.equals("finalize")&&args.length>4)now=now.plusNanos(Long.parseLong(args[4])*1000);Clock clock=Clock.fixed(now,ZoneOffset.UTC);
  var ds=new DriverManagerDataSource(System.getenv("ROWAD_DB_URL"),System.getenv("ROWAD_DB_RUNTIME_USER"),System.getenv("ROWAD_DB_RUNTIME_PASSWORD"));var jdbc=new JdbcTemplate(ds);var tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
  Long version=jdbc.queryForObject("SELECT auth_version FROM app_user WHERE id=?",Long.class,actor);
  SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(new SessionActor(actor,version),null,List.of()));
  var auth=new AuthorizationPolicy(jdbc);var mutation=new BusinessMutationInterceptor(jdbc);var work=new LocalWorkRegistry(jdbc);var policy=new UploadPolicy("");var names=new FilenamePolicy();var store=new FileStore(System.getenv("ROWAD_UPLOAD_ROOT"),System.getenv("ROWAD_MULTIPART_TEMP_ROOT"),policy,names);var objects=new FileObjectRepository(jdbc);
  var uploads=new TemporaryUploadService(auth,mutation,work,null,new FileValidationService(policy,names),store,objects,jdbc,tx,clock);var cleanup=new FileCleanupWorker(jdbc,tx,mutation,work,uploads,store,clock);
  int status=200;String code="",extra="";
  try{
   switch(mode){
    case "finalize"->{var v=uploads.finalize(upload);extra=",\"fileId\":\""+v.fileId()+"\",\"uploadState\":\""+v.status()+"\",\"bytes\":"+v.byteSize()+",\"sha256\":\""+v.sha256()+"\"";}
    case "task"->{UUID task=UUID.fromString(args[4]),line=UUID.fromString(args[5]);var binding=new TaskAttachmentService(jdbc,clock,objects,store,cleanup);tx.executeWithoutResult(s->{mutation.admit();jdbc.queryForObject("SELECT id FROM production_task WHERE id=? FOR UPDATE",UUID.class,task);binding.replace(task,actor,List.of(new TaskAttachmentService.Selection(upload,null,AttachmentKind.DESIGN,1,line)));});}
    case "complaint"->{var service=new ComplaintService(auth,mutation,uploads,objects,store,jdbc,tx,clock);var c=service.create(new ComplaintService.CreateRequest(false,"OTHER","تحقق تاريخ الانتهاء","اختبار مستقل للخدمة الأصلية",List.of(upload)));extra=",\"complaintId\":\""+c.id()+"\"";}
    case "queueFile"->{tx.executeWithoutResult(t->cleanup.queueRemovedFiles(Set.of(UUID.fromString(args[4]))));}
    case "queueTask"->{tx.executeWithoutResult(t->cleanup.queueTaskFiles(UUID.fromString(args[4])));}
    case "cleanup"->{var s=cleanup.runOnce();extra=",\"expiredUploads\":"+s.expiredUploads()+",\"processedJobs\":"+s.processedJobs();}
    default->throw new IllegalArgumentException("mode");
   }
  }catch(BusinessRuleException e){status=e.status().value();code=e.code();}
  finally{SecurityContextHolder.clearContext();}
  System.out.println("{\"state\":\"EXECUTED_ORIGINAL_SERVICE\",\"mode\":\""+mode+"\",\"status\":"+status+",\"code\":\""+code+"\",\"clock\":\""+now+"\",\"originalCandidateClasses\":true,\"realPostgresRuntimeRole\":true"+extra+"}");
 }
}
