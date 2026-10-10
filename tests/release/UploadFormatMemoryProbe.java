import com.rowad.tasks.files.*;
import java.io.*;
import java.nio.file.*;
import java.lang.management.*;
import java.util.concurrent.atomic.*;
public final class UploadFormatMemoryProbe {
 public static void main(String[] args)throws Exception{
  Path input=Path.of(args[0]),folder=Files.createTempDirectory("rowad83-format-"),target=folder.resolve("validated.part");
  long heap=Runtime.getRuntime().maxMemory(),bytes=Files.size(input);AtomicLong peak=new AtomicLong();AtomicBoolean running=new AtomicBoolean(true);
  Thread sample=Thread.ofPlatform().daemon().start(()->{while(running.get()){peak.accumulateAndGet(ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(),Math::max);try{Thread.sleep(2);}catch(InterruptedException e){return;}}});
  var mx=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();mx.setThreadAllocatedMemoryEnabled(true);long before=mx.getThreadAllocatedBytes(Thread.currentThread().threadId());
  boolean passed=false,remaining=false;String error="",classification="",hash="";long allocated=0;
  try{
   var validator=new FileValidationService(new UploadPolicy(""),new FilenamePolicy());
   try(InputStream stream=Files.newInputStream(input)){var valid=validator.validateAndCopy(stream,input.getFileName().toString(),target);if(valid.byteSize()!=bytes||Files.size(target)!=bytes)throw new AssertionError("byte count");hash=valid.sha256();classification=valid.classification();passed=true;}
  }catch(OutOfMemoryError e){error="OutOfMemoryError";}catch(Throwable e){error=e.getClass().getSimpleName();}
  finally{allocated=mx.getThreadAllocatedBytes(Thread.currentThread().threadId())-before;peak.accumulateAndGet(ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(),Math::max);running.set(false);sample.interrupt();sample.join();remaining=Files.exists(target);Files.deleteIfExists(target);Files.delete(folder);}
  System.out.println("{\"state\":\""+(passed?"PASS":"FAIL")+"\",\"bytes\":"+bytes+",\"maxHeapBytes\":"+heap+",\"sampledPeakHeapBytes\":"+peak.get()+",\"threadAllocatedBytes\":"+allocated+",\"error\":\""+error+"\",\"classification\":\""+classification+"\",\"sha256\":\""+hash+"\",\"validationTargetExistedBeforeProbeCleanup\":"+remaining+",\"probeScratchRemoved\":true,\"originalCandidateClasses\":true}");
  if(!passed)System.exit(1);
 }
}
