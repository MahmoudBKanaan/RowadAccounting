/** Controlled test-only child: consumes trusted HTML, then waits for real timeout/cancellation. */
public final class ReportTimeoutFixture {
    public static void main(String[] args) throws Exception {
        System.in.readAllBytes();
        String ready=System.getenv("ROWAD_TEST_FAULT_READY");
        if(ready!=null){
            var destination=java.nio.file.Path.of(ready);
            var pending=java.nio.file.Files.createTempFile(destination.getParent(),"child-ready-",".tmp");
            java.nio.file.Files.writeString(pending,Long.toString(ProcessHandle.current().pid()));
            java.nio.file.Files.move(pending,destination,java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        Thread.sleep(3_600_000);
    }
}
