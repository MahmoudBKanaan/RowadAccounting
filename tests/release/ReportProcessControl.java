import java.time.*;
/** Test-only process control, inside the labelled isolated application container. */
public final class ReportProcessControl {
    public static void main(String[] args)throws Exception {
        if(args.length!=1||!args[0].equals("STOP"))throw new IllegalArgumentException("Unsupported fixture command");
        long end=System.nanoTime()+Duration.ofSeconds(20).toNanos();
        while(System.nanoTime()<end){
            var matches=ProcessHandle.allProcesses().filter(p->p.info().commandLine().orElse("").contains("-jar /opt/rowad/rowad-renderer.jar")&&p.parent().map(q->q.info().commandLine().orElse("").contains("-jar /opt/rowad/rowad-backend.jar")).orElse(false)).toList();
            if(!matches.isEmpty()){long pid=matches.getFirst().pid();int code=new ProcessBuilder("/bin/kill","-STOP",Long.toString(pid)).start().waitFor();System.out.println("{\"state\":\""+(code==0?"PASS":"FAIL")+"\",\"pid\":"+pid+",\"nativeExit\":"+code+"}");System.exit(code);}
            Thread.sleep(10);
        }
        throw new IllegalStateException("No isolated application renderer helper found");
    }
}
