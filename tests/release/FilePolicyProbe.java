import com.rowad.tasks.files.UploadPolicy;
import com.rowad.tasks.files.FileValidationService;
import com.rowad.tasks.files.FilenamePolicy;
import com.rowad.operations.BusinessRuleException;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
public final class FilePolicyProbe {
    static void check(boolean condition) { if (!condition) throw new AssertionError(); }
    interface Action { void run() throws Exception; }
    static void rejects(String code, Action a) throws Exception {
        try { a.run(); throw new AssertionError("expected "+code); }
        catch (BusinessRuleException e) { check(e.code().equals(code)); }
    }
    static InputStream bytes(long length) {
        return new InputStream() {
            long left=length;
            public int read() { if(left<=0)return -1;left--;return 32; }
            public int read(byte[] b,int off,int len) { if(left<=0)return -1;int n=(int)Math.min(left,len);Arrays.fill(b,off,off+n,(byte)32);left-=n;return n; }
        };
    }
    public static void main(String[] args) throws Exception {
        UploadPolicy p=new UploadPolicy("");
        check(UploadPolicy.MAX_FILE_BYTES==20_000_000L && UploadPolicy.MAX_MULTIPART_REQUEST_BYTES==21_000_000L && UploadPolicy.MAX_ACTIVE_STREAMS==2 && UploadPolicy.MAX_TASK_ATTACHMENTS==10);
        p.requireFileSize(20_000_000);p.requireRequestSize(21_000_000);
        rejects("FILE_TOO_LARGE",()->p.requireFileSize(20_000_001));
        rejects("UPLOAD_REQUEST_TOO_LARGE",()->p.requireRequestSize(21_000_001));
        check(p.copyBounded(bytes(20_000_000),OutputStream.nullOutputStream())==20_000_000);
        rejects("FILE_TOO_LARGE",()->p.copyBounded(bytes(20_000_001),OutputStream.nullOutputStream()));
        rejects("UPLOAD_EMPTY",()->p.copyBounded(bytes(0),OutputStream.nullOutputStream()));
        p.requireSingleFile(1); rejects("UPLOAD_ONE_FILE",()->p.requireSingleFile(2));
        p.requireAttachmentCapacity(9,1);rejects("TASK_ATTACHMENT_LIMIT",()->p.requireAttachmentCapacity(10,1));
        var a=p.beginStream();var b=p.beginStream();rejects("UPLOAD_BUSY",()->p.beginStream());a.close();a.close();
        var c=p.beginStream();rejects("UPLOAD_BUSY",()->p.beginStream());b.close();c.close();
        try(var d=p.beginStream();var e=p.beginStream()){ rejects("UPLOAD_BUSY",()->p.beginStream()); }
        Path folder=Files.createTempDirectory("rowad81-probe-");
        try {
            FileValidationService validation=new FileValidationService(p,new FilenamePolicy());
            byte[] header="%PDF-1.4\n% policy fixture\n%%EOF\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            for(int size:new int[]{20_000_000,20_000_001}) {
                Path file=folder.resolve(size+".pdf");
                try(InputStream all=new SequenceInputStream(new ByteArrayInputStream(header),bytes(size-header.length))) {
                    if(size==20_000_000){var f=validation.validateAndCopy(all,"boundary.pdf",file);check(f.byteSize()==size && Files.size(file)==size);check(f.sha256().equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)))));Files.delete(file);}
                    else {rejects("FILE_TOO_LARGE",()->validation.validateAndCopy(all,"boundary.pdf",file));check(!Files.exists(file));}
                }
            }
        } finally { Files.delete(folder); }
        System.out.println("{\"state\":\"PASS\",\"fileBytes\":20000000,\"requestBytes\":21000000,\"taskAttachments\":10,\"activeStreams\":2,\"exactCopyAndValidation\":true,\"overflowPartialDeleted\":true,\"doubleCloseDoesNotIncreaseSlots\":true}");
    }
}
