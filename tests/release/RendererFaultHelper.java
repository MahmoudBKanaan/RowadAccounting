import java.nio.file.*;
public final class RendererFaultHelper {
    public static void main(String[] args) throws Exception {
        if(args.length==1 && args[0].equals("child")){Thread.sleep(3_600_000);return;}
        String mode=System.getenv("S71_FAULT_MODE");
        if(!"no-read".equals(mode))System.in.readAllBytes();
        Process child=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-cp",System.getProperty("java.class.path"),"RendererFaultHelper","child").start();
        Files.writeString(Path.of("/tmp/s71-fault-ready-"+ProcessHandle.current().pid()),Long.toString(child.pid()));
        Thread.sleep(3_600_000);
    }
}
