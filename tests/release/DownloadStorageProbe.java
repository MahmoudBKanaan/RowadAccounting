import com.rowad.tasks.files.FileStore;
import com.rowad.tasks.files.FilenamePolicy;
import com.rowad.tasks.files.TaskItemFilename;
import com.rowad.tasks.files.UploadPolicy;
import com.rowad.operations.BusinessRuleException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.math.BigDecimal;
import java.util.*;
/** Isolated Linux /tmp fixture; invokes unchanged original filename/storage classes. */
public final class DownloadStorageProbe {
 static final List<Map<String,Object>> checks=new ArrayList<>();
 static void ok(String name, boolean condition){if(!condition)throw new AssertionError(name);checks.add(Map.of("name",name,"state","PASS"));}
 static void changed(String name,Runnable action){try{action.run();throw new AssertionError(name+" accepted");}catch(BusinessRuleException e){ok(name,e.status().value()==409&&e.code().equals("UPLOAD_CHANGED"));}}
 public static void main(String[] args)throws Exception{
  var names=new FilenamePolicy();String[] unsafe={"../escape.png","..\\escape.png","C:\\escape.png","%2fsecret.png","%5csecret.png","x\r\nInjected.png","x\u0000.png","x\u202e.png","x\u2066.png","CON.png","nul.png",".hidden.png","trailing.png.","quote\".png","pipe|.png"};
  for(int i=0;i<unsafe.length;i++){try{names.requireSafe(unsafe[i]);throw new AssertionError("Unsafe name accepted");}catch(BusinessRuleException e){ok("filename-reject-"+i,e.status().value()==422&&e.code().equals("UPLOAD_FILENAME"));}}
  String normalized=names.requireSafe("  تصميم e\u0301.png  ").displayName();ok("unicode-nfc",normalized.equals("تصميم é.png"));
  String disposition=names.requireSafe(normalized).attachmentDisposition();ok("rfc5987-attachment",disposition.startsWith("attachment;")&&disposition.contains("filename*=UTF-8''")&&disposition.chars().allMatch(c->c>=32&&c<=126));
  String item=TaskItemFilename.forItem("../CON: \"لوحة\" %2f "+"ع".repeat(400),new BigDecimal("10.50"),new BigDecimal("20.00"),"original.png");ok("derived-item-name",names.requireSafe(item).displayName().equals(item)&&item.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=255&&item.endsWith("-10.5-20.png")&&!item.contains("/")&&!item.contains("%"));
  Path root=Files.createTempDirectory(Path.of("/tmp"),"rowad87-storage-");if(!root.toRealPath().getParent().equals(Path.of("/tmp").toRealPath()))throw new AssertionError("Unexpected fixture path");
  try{
   Files.createDirectories(root.resolve("uploads/multipart-temp"));var store=new FileStore(root.resolve("uploads").toString(),root.resolve("uploads/multipart-temp").toString(),new UploadPolicy(""),names);UUID key=UUID.randomUUID();Path dir=root.resolve("uploads/final").resolve(key.toString());Files.createDirectory(dir);Path blob=dir.resolve("blob"),outside=root.resolve("controlled-original.png");byte[] original=Files.readAllBytes(Path.of("/opt/rowad/test-art/a.png"));Files.write(blob,original);Files.write(outside,original);String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(original));var descriptor=new FileStore.Blob(key,"safe.png",original.length,"PNG",hash);store.verifyFinal(descriptor);var bytes=new java.io.ByteArrayOutputStream();store.copyFinal(descriptor,bytes);ok("original-stream",Arrays.equals(original,bytes.toByteArray()));
   Files.delete(blob);changed("missing-final-blob",()->store.verifyFinal(descriptor));Files.createSymbolicLink(blob,outside);changed("symlink-final-blob",()->store.verifyFinal(descriptor));Files.delete(blob);Files.delete(dir);Files.createSymbolicLink(dir,root);changed("symlink-final-parent",()->store.verifyFinal(descriptor));Files.delete(dir);Files.createDirectory(dir);byte[] altered=original.clone();altered[altered.length-1]^=1;Files.write(blob,altered);changed("changed-final-hash",()->store.verifyFinal(descriptor));Files.write(blob,original);store.verifyFinal(descriptor);ok("restored-original",true);
  }finally{try(var paths=Files.walk(root)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.delete(p);}}
  String items=checks.stream().map(m->"{\"name\":\""+m.get("name")+"\",\"state\":\"PASS\"}").collect(java.util.stream.Collectors.joining(","));
  System.out.println("{\"state\":\"PASS\",\"originalCandidateClasses\":true,\"productionClassesRecompiled\":false,\"linuxIsolatedTmp\":true,\"temporaryFixtureRemoved\":"+(!Files.exists(root))+",\"checks\":["+items+"]}");
 }
}
