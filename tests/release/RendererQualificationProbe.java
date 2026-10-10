package com.rowad.documents.render;
import tools.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.io.*;
import java.lang.reflect.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Test-only harness around exact release LocalPdfRenderer bytecode. */
public final class RendererQualificationProbe {
    static final Map<String,Object> facts=new LinkedHashMap<>();
    static final Set<ProcessHandle> observed=ConcurrentHashMap.newKeySet();
    static final List<String> failures=new ArrayList<>();
    static String html;
    static void check(boolean yes,String label){facts.put(label,yes);if(!yes)failures.add(label);}
    static void pause(long ms)throws Exception{Thread.sleep(ms);}
    static List<ProcessHandle> descendants(){var list=ProcessHandle.current().descendants().filter(ProcessHandle::isAlive).toList();observed.addAll(list);return list;}
    static List<ProcessHandle> helpers(){return descendants().stream().filter(p->p.info().commandLine().orElse("").contains("rowad-renderer.jar")||p.info().commandLine().orElse("").contains("s71-fault.jar")).toList();}
    static String commandLine(ProcessHandle p){try{return Files.readString(Path.of("/proc",Long.toString(p.pid()),"cmdline")).replace('\0',' ');}catch(IOException ex){return p.info().commandLine().orElse("");}}
    static boolean browserProcess(ProcessHandle p){String c=commandLine(p).split(" ",2)[0];if(c.isEmpty())return false;return Set.of("chrome-headless-shell","headless_shell","chrome").contains(Path.of(c).getFileName().toString());}
    static Map<String,Object> processFacts(ProcessHandle p){var m=new LinkedHashMap<String,Object>();m.put("pid",p.pid());m.put("parentPid",p.parent().map(ProcessHandle::pid).orElse(-1L));m.put("command",p.info().command().orElse(""));m.put("arguments",p.info().arguments().orElse(new String[0]));m.put("startedAt",p.info().startInstant().map(Instant::toString).orElse(""));try{m.put("procStat",Files.readString(Path.of("/proc",Long.toString(p.pid()),"stat")));m.put("procCmdline",Files.readString(Path.of("/proc",Long.toString(p.pid()),"cmdline")).replace('\0',' '));}catch(IOException ex){m.put("procReadError",ex.getClass().getSimpleName());}return m;}
    static boolean browserRoot(ProcessHandle p){return browserProcess(p)&&!commandLine(p).contains("--type=");}
    static void killObserved(){for(var p:observed)if(p.isAlive())p.destroyForcibly();}
    static ThreadPoolExecutor worker(LocalPdfRenderer r)throws Exception{Field f=LocalPdfRenderer.class.getDeclaredField("worker");f.setAccessible(true);return (ThreadPoolExecutor)f.get(r);}
    static long scratchCount()throws Exception{try(var s=Files.list(Path.of(System.getProperty("java.io.tmpdir")))){return s.filter(p->p.getFileName().toString().startsWith("rowad-pdf-render-")).count();}}
    static Thread call(LocalPdfRenderer r,AtomicReference<Object> result){Thread t=new Thread(()->{try{result.set(r.renderReportHtml(html));}catch(Throwable ex){result.set(ex.getClass().getSimpleName()+":"+ex.getMessage());}});t.start();return t;}
    static void waitHelper()throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);while(helpers().isEmpty()&&System.nanoTime()<end)pause(20);check(!helpers().isEmpty(),"helperStarted");}
    static void cleanupFacts()throws Exception{pause(2000);var alive=observed.stream().filter(ProcessHandle::isAlive).map(ProcessHandle::pid).toList();facts.put("remainingObservedPids",alive);facts.put("remainingProcessDetails",observed.stream().filter(ProcessHandle::isAlive).map(RendererQualificationProbe::processFacts).toList());facts.put("remainingScratchDirectories",scratchCount());check(alive.isEmpty(),"noSurvivingChildren");check(scratchCount()==0,"scratchCleaned");}
    static void concurrency(String jar)throws Exception{
        try(var r=new LocalPdfRenderer(jar);var pool=Executors.newFixedThreadPool(8)){
            var w=worker(r);AtomicBoolean stop=new AtomicBoolean();AtomicInteger peakHelpers=new AtomicInteger(),peakBrowser=new AtomicInteger(),peakChildren=new AtomicInteger(),peakQueue=new AtomicInteger();
            Thread monitor=new Thread(()->{while(!stop.get()){var ds=descendants();peakHelpers.accumulateAndGet(helpers().size(),Math::max);peakChildren.accumulateAndGet(ds.size(),Math::max);int roots=(int)ds.stream().filter(RendererQualificationProbe::browserRoot).count();if(roots>peakBrowser.get())facts.put("peakBrowserProcessDetails",ds.stream().filter(RendererQualificationProbe::browserProcess).map(RendererQualificationProbe::processFacts).toList());peakBrowser.accumulateAndGet(roots,Math::max);peakQueue.accumulateAndGet(w.getQueue().size(),Math::max);try{Thread.sleep(10);}catch(InterruptedException e){break;}}});monitor.start();
            int ok=0,busy=0;List<String> other=new ArrayList<>();
            try{for(int wave=0;wave<3;wave++){var gate=new CountDownLatch(1);List<Future<Object>> fs=new ArrayList<>();for(int n=0;n<8;n++)fs.add(pool.submit(()->{gate.await();try{return r.renderReportHtml(html);}catch(Exception e){return e.getMessage();}}));gate.countDown();for(var f:fs){Object x=f.get(120,TimeUnit.SECONDS);if(x instanceof byte[] b && b.length>10000&&new String(b,0,5,StandardCharsets.US_ASCII).equals("%PDF-"))ok++;else if(x instanceof String s && s.contains("one-worker limit"))busy++;else other.add(String.valueOf(x));}}}finally{stop.set(true);monitor.join();}
            facts.put("successfulRealPdfs",ok);facts.put("busyRejections",busy);facts.put("unexpectedResults",other);facts.put("peakHelperProcesses",peakHelpers.get());facts.put("peakBrowserRoots",peakBrowser.get());facts.put("peakDescendantProcesses",peakChildren.get());facts.put("peakWaitingSlots",peakQueue.get());
            check(ok>=3&&busy>=12&&ok+busy==24&&other.isEmpty(),"boundedBurstOutcomes");check(peakHelpers.get()==1&&peakBrowser.get()==1&&peakQueue.get()<=1,"oneWorkerOneBrowserTreeOneWaitingSlot");
        }cleanupFacts();
    }
    static void timeout(String jar)throws Exception{
        try(var r=new LocalPdfRenderer(jar)){
            var value=new AtomicReference<Object>();long start=System.nanoTime();Thread t=call(r,value);waitHelper();
            while(t.isAlive()&&Duration.ofNanos(System.nanoTime()-start).toSeconds()<115){descendants();pause(50);}
            facts.put("elapsedMillis",Duration.ofNanos(System.nanoTime()-start).toMillis());facts.put("result",String.valueOf(value.get()));
            check(!t.isAlive()&&value.get() instanceof String&&String.valueOf(value.get()).contains("failed"),"nativeTimeoutRejected");check(Duration.ofNanos(System.nanoTime()-start).toSeconds()>=89&&Duration.ofNanos(System.nanoTime()-start).toSeconds()<110,"ninetySecondProcessDeadline");
            if(t.isAlive())t.interrupt();t.join(3000);
        }cleanupFacts();
    }
    static void cancel(String jar)throws Exception{
        try(var r=new LocalPdfRenderer(jar)){
            var value=new AtomicReference<Object>();Thread t=call(r,value);waitHelper();pause(300);descendants();t.interrupt();t.join(3000);facts.put("result",String.valueOf(value.get()));check(!t.isAlive()&&String.valueOf(value.get()).contains("interrupted"),"callerCancellationReturns");cleanupFacts();
            facts.put("activeWorkerAfterCancellation",worker(r).getActiveCount());check(worker(r).getActiveCount()==0,"cancelledWorkerReleased");killObserved();
        }
    }
    static void shutdown(String jar)throws Exception{
        var r=new LocalPdfRenderer(jar);var a=new AtomicReference<Object>();var b=new AtomicReference<Object>();Thread first=call(r,a);waitHelper();Thread second=call(r,b);long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(worker(r).getQueue().size()!=1&&System.nanoTime()<end)pause(10);check(worker(r).getQueue().size()==1,"queuedCallerEstablished");descendants();r.close();first.join(3000);second.join(3000);facts.put("firstResult",String.valueOf(a.get()));facts.put("queuedResult",String.valueOf(b.get()));check(!first.isAlive(),"shutdownActiveCallerCompletes");check(!second.isAlive(),"shutdownQueuedCallerCompletes");cleanupFacts();first.interrupt();second.interrupt();killObserved();first.join(3000);second.join(3000);
    }
    static void crash(String jar)throws Exception{
        List<Map<String,Object>> rounds=new ArrayList<>();for(int round=1;round<=5;round++){facts.put("crashRound",round);try(var r=new LocalPdfRenderer(jar)){
            var value=new AtomicReference<Object>();Thread t=call(r,value);waitHelper();long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(12);ProcessHandle root=null;
            while(System.nanoTime()<end){var hs=helpers();if(!hs.isEmpty()&&hs.getFirst().descendants().anyMatch(RendererQualificationProbe::browserProcess)){root=hs.getFirst();break;}pause(10);}
            check(root!=null,"realChromiumTreeObservedBeforeCrash");if(root!=null){observed.addAll(root.descendants().toList());facts.put("killedHelperPid",root.pid());root.destroyForcibly();}t.join(10000);facts.put("result",String.valueOf(value.get()));check(!t.isAlive()&&value.get() instanceof String,"abruptHelperCrashRejected");pause(3000);cleanupFacts();rounds.add(new LinkedHashMap<>(facts));killObserved();
        }
        }facts.put("crashRounds",rounds);
    }
    static void disk(String jar)throws Exception{
        Path filler=Path.of(System.getProperty("java.io.tmpdir"),"owned-pressure.bin");try(var out=Files.newOutputStream(filler)){byte[] block=new byte[4096];try{while(true)out.write(block);}catch(IOException full){facts.put("fillError",full.getMessage());}}
        facts.put("fullDiskUsableBytes",Files.getFileStore(filler).getUsableSpace());try(var r=new LocalPdfRenderer(jar)){
            boolean failed=false;try{r.renderReportHtml(html);}catch(Exception e){failed=true;facts.put("fullDiskRenderError",e.getClass().getSimpleName());}check(failed,"fullDiskFailsWithoutPdf");
            try(var ch=java.nio.channels.FileChannel.open(filler,StandardOpenOption.WRITE)){ch.truncate(Math.max(0,Files.size(filler)-8192));}
            boolean partial=false;try{r.renderReportHtml(html);}catch(Exception e){partial=true;facts.put("outputPressureError",e.getClass().getSimpleName());}check(partial,"partialOutputDiskPressureFails");check(scratchCount()==0,"partialOutputAndScratchRemoved");Files.delete(filler);byte[] pdf=r.renderReportHtml(html);facts.put("recoveredRealPdfBytes",pdf.length);check(pdf.length>10000,"sameRendererRecoversAfterDiskFreed");
        }cleanupFacts();
    }
    static void appControl(String mode)throws Exception{
        if(mode.equals("fill-app")){Path p=Path.of("/tmp/s71-app-owned-fill");try(var out=Files.newOutputStream(p)){byte[] block=new byte[4096];try{while(true)out.write(block);}catch(IOException e){facts.put("fillError",e.getMessage());}}facts.put("usableBytes",Files.getFileStore(p).getUsableSpace());check(Files.getFileStore(p).getUsableSpace()==0,"tmpfsFull");return;}
        if(mode.equals("free-app")){Files.delete(Path.of("/tmp/s71-app-owned-fill"));facts.put("usableBytes",Files.getFileStore(Path.of("/tmp")).getUsableSpace());return;}
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);while(System.nanoTime()<end){var hs=ProcessHandle.allProcesses().filter(p->p.info().commandLine().orElse("").contains("-jar /opt/rowad/rowad-renderer.jar")&&p.parent().map(parent->parent.info().commandLine().orElse("").contains("-jar /opt/rowad/rowad-backend.jar")).orElse(false)).toList();if(!hs.isEmpty()){var p=hs.getFirst();int rc=new ProcessBuilder("/bin/kill","-STOP",Long.toString(p.pid())).start().waitFor();facts.put("stoppedHelperPid",p.pid());facts.put("stopNativeExit",rc);check(rc==0,"ownedActualAppHelperStopped");return;}pause(20);}check(false,"ownedActualAppHelperStopped");
    }
    public static void main(String[] args)throws Exception{
        String mode=args[0];facts.put("mode",mode);facts.put("startedAtUtc",Instant.now().toString());
        try{
            if(mode.endsWith("-app")||mode.equals("stop-app-helper"))appControl(mode);
            else{html=Files.readString(Path.of(args[2]));switch(mode){case "concurrency"->concurrency(args[1]);case "timeout"->timeout(args[1]);case "cancel","cancel-blocked-input"->cancel(args[1]);case "shutdown"->shutdown(args[1]);case "crash"->crash(args[1]);case "disk"->disk(args[1]);default->throw new IllegalArgumentException(mode);}}
        }catch(Throwable t){failures.add("unexpected:"+t.getClass().getSimpleName()+":"+t.getMessage());}
        finally{killObserved();facts.put("completedAtUtc",Instant.now().toString());facts.put("failures",failures);facts.put("state",failures.isEmpty()?"PASS":"FAIL");System.out.println(new ObjectMapper().writeValueAsString(facts));}
        System.exit(failures.isEmpty()?0:1);
    }
}
