import com.rowad.tasks.files.*;
import com.rowad.tasks.files.FileStore;
import com.rowad.operations.BusinessRuleException;
import java.io.*;
import java.nio.file.*;
import java.lang.management.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Original candidate classes only; no input-sized arrays and no application rebuild. */
public final class UploadStreamingProbe {
    static final byte[] HEADER="%PDF-1.4\n% inert streaming fixture\n%%EOF\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    static final AtomicInteger maxRead=new AtomicInteger(),active=new AtomicInteger(),peakActive=new AtomicInteger();
    static final AtomicLong peakHeap=new AtomicLong();
    static class Generated extends InputStream {
        final long size; long position; final CyclicBarrier gate; boolean met;
        Generated(long size,CyclicBarrier gate){this.size=size;this.gate=gate;}
        public int read() throws IOException {byte[] b=new byte[1];int n=read(b,0,1);return n<0?-1:b[0]&255;}
        public int read(byte[] b,int off,int len) throws IOException {
            maxRead.accumulateAndGet(len,Math::max);
            if(position>=size)return -1;
            if(!met&&position>=262144){met=true;try{int a=active.incrementAndGet();peakActive.accumulateAndGet(a,Math::max);gate.await(15,TimeUnit.SECONDS);Thread.sleep(75);active.decrementAndGet();}catch(Exception e){throw new IOException(e);}}
            int n=(int)Math.min(len,size-position);Arrays.fill(b,off,off+n,(byte)32);
            for(int i=0;i<n&&position+i<HEADER.length;i++)b[off+i]=HEADER[(int)position+i];
            position+=n;return n;
        }
    }
    static String hash(Path p)throws Exception{MessageDigest md=MessageDigest.getInstance("SHA-256");byte[] b=new byte[65536];try(InputStream in=Files.newInputStream(p)){int n;while((n=in.read(b))!=-1)md.update(b,0,n);}return HexFormat.of().formatHex(md.digest());}
    static String expected(long size)throws Exception{MessageDigest md=MessageDigest.getInstance("SHA-256");byte[] b=new byte[65536];Arrays.fill(b,(byte)32);long p=0;while(p<size){int n=(int)Math.min(b.length,size-p);if(p==0){byte[] first=b.clone();System.arraycopy(HEADER,0,first,0,HEADER.length);md.update(first,0,n);}else md.update(b,0,n);p+=n;}return HexFormat.of().formatHex(md.digest());}
    static void require(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    public static void main(String[] args)throws Exception{
        long heap=Runtime.getRuntime().maxMemory();require(heap<20_000_000,"heap must be smaller than one maximum upload");
        Path root=Files.createTempDirectory("rowad83-stream-");Files.setPosixFilePermissions(root,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        UploadPolicy p=new UploadPolicy("");FilenamePolicy n=new FilenamePolicy();FileValidationService v=new FileValidationService(p,n);FileStore store=new FileStore(root.toString(),"",p,n);
        AtomicBoolean sampling=new AtomicBoolean(true);Thread sampler=Thread.ofPlatform().daemon().start(()->{while(sampling.get()){peakHeap.accumulateAndGet(ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(),Math::max);try{Thread.sleep(5);}catch(InterruptedException e){return;}}});
        var mx=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();mx.setThreadAllocatedMemoryEnabled(true);
        List<String> results=new ArrayList<>();
        try{
            for(long size:new long[]{1_000_000,20_000_000}){
                CyclicBarrier gate=new CyclicBarrier(2);ExecutorService pool=Executors.newFixedThreadPool(2);List<Future<String>> jobs=new ArrayList<>();
                try{for(int i=0;i<2;i++){jobs.add(pool.submit(()->{long before=mx.getThreadAllocatedBytes(Thread.currentThread().threadId());UUID sk=UUID.randomUUID(),fk=UUID.randomUUID();Path target=root.resolve("staging").resolve(sk+".part");var verified=v.validateAndCopy(new Generated(size,gate),"stream.pdf",target);String expected=expected(size);require(verified.byteSize()==size&&verified.sha256().equals(expected)&&Files.size(target)==size&&hash(target).equals(expected),"staging integrity");var blob=store.finalizeStaged(sk,fk,"stream.pdf",size,verified.classification(),expected);require(!Files.exists(target),"atomic staging move");store.verifyFinal(blob);MessageDigest downloaded=MessageDigest.getInstance("SHA-256");AtomicLong count=new AtomicLong();store.copyFinal(blob,new OutputStream(){public void write(int b){downloaded.update((byte)b);count.incrementAndGet();}public void write(byte[] b,int off,int len){downloaded.update(b,off,len);count.addAndGet(len);}});require(count.get()==size&&HexFormat.of().formatHex(downloaded.digest()).equals(expected),"final download integrity");long allocated=mx.getThreadAllocatedBytes(Thread.currentThread().threadId())-before;return "{\"bytes\":"+size+",\"sha256\":\""+expected+"\",\"threadAllocatedBytes\":"+allocated+",\"consumptionChecks\":true}";}));}for(var f:jobs)results.add(f.get(120,TimeUnit.SECONDS));}finally{pool.shutdownNow();require(pool.awaitTermination(10,TimeUnit.SECONDS),"threads stop");}
            }
            UUID sk=UUID.randomUUID(),fk=UUID.randomUUID();Path staged=root.resolve("staging").resolve(sk+".part");byte[] shortFile=HEADER.clone();Files.write(staged,shortFile);String h=hash(staged);int rejected=0;for(boolean badSize:new boolean[]{true,false}){try{store.finalizeStaged(sk,fk,"stream.pdf",shortFile.length+(badSize?1:0),"application/pdf",badSize?h:"0".repeat(64));throw new AssertionError("invalid accepted");}catch(BusinessRuleException e){rejected++;require(Files.exists(staged)&&!Files.exists(root.resolve("final").resolve(fk.toString()).resolve("blob")),"failed check cannot move or publish");}}require(rejected==2,"size and hash checks");
            Path link=root.resolve("linked-root");Files.createSymbolicLink(link,root.resolve("staging"));try{new FileStore(link.toString(),"",p,n);throw new AssertionError("linked root accepted");}catch(IllegalStateException expected){}finally{Files.delete(link);}
            require(maxRead.get()<=65536&&peakActive.get()==2,"bounded reads and simultaneous stream overlap");
            System.out.println("{\"state\":\"PASS\",\"originalCandidateClasses\":true,\"maxHeapBytes\":"+heap+",\"sampledPeakHeapBytes\":"+peakHeap.get()+",\"maxReadRequestBytes\":"+maxRead.get()+",\"peakConcurrentStreams\":"+peakActive.get()+",\"runs\":["+String.join(",",results)+"],\"invalidSizeAndHashRejectedBeforeMove\":true,\"linkedRootRejected\":true,\"totalInputBytes\":42000000,\"cumulativeAllocationIsNotLiveHeap\":true}");
        }finally{sampling.set(false);sampler.interrupt();sampler.join();try(var walk=Files.walk(root)){for(Path path:walk.sorted(Comparator.reverseOrder()).toList())Files.delete(path);}}
    }
}
