import com.rowad.tasks.files.UploadPolicy;
import com.rowad.tasks.files.FileValidationService;
import com.rowad.tasks.files.FilenamePolicy;
import java.io.*;
import java.nio.file.*;
public final class UploadSafetyProbe {
    public static void main(String[] args) throws Exception {
        var p=new UploadPolicy("");var names=new FilenamePolicy();var v=new FileValidationService(p,names);
        Path folder=Files.createTempDirectory("rowad82-cancel-");Path file=folder.resolve("interrupted.png");
        byte[] bytes=new byte[10000];System.arraycopy(new byte[]{(byte)137,80,78,71,13,10,26,10},0,bytes,0,8);
        InputStream interrupted=new InputStream(){int offset;public int read() throws IOException {if(offset==bytes.length)throw new IOException("controlled stream interruption");return bytes[offset++]&255;}public int read(byte[] b,int off,int len) throws IOException {if(offset==bytes.length)throw new IOException("controlled stream interruption");int n=Math.min(len,bytes.length-offset);System.arraycopy(bytes,offset,b,off,n);offset+=n;return n;}};
        try {try{v.validateAndCopy(interrupted,"interrupted.png",file);throw new AssertionError("interrupt accepted");}catch(IOException expected){if(!expected.getMessage().equals("controlled stream interruption"))throw expected;}if(Files.exists(file))throw new AssertionError("partial validation target remains");}
        finally{Files.deleteIfExists(file);Files.delete(folder);}
        if(!names.requireSafe("cafe\u0301.png").displayName().equals("caf\u00e9.png"))throw new AssertionError("NFC");
        System.out.println("{\"state\":\"PASS\",\"originalCandidateClasses\":true,\"interruptAfterPrefixBytes\":10000,\"partialTargetRemoved\":true,\"unicodeNfc\":true}");
    }
}
