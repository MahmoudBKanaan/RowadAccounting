import java.net.ServerSocket;
import java.net.Socket;
import java.io.IOException;
import java.util.concurrent.Executors;
/** Test-controller debugger relay with one fixed private destination; no HTTP parsing. */
public final class UploadDebugRelay {
    public static void main(String[] args) throws Exception {
        var pool=Executors.newFixedThreadPool(12);
        try(var server=new ServerSocket(5005)){
            System.out.println("OWNED_FIXED_DEBUG_RELAY_READY");System.out.flush();
            while(true){Socket client=server.accept();pool.submit(()->{
                try(client;Socket privateProxy=new Socket("app",5005)){
                    Thread upstream=Thread.ofVirtual().start(()->{
                        try{client.getInputStream().transferTo(privateProxy.getOutputStream());privateProxy.shutdownOutput();}catch(IOException ignored){}
                    });
                    privateProxy.getInputStream().transferTo(client.getOutputStream());client.shutdownOutput();client.shutdownInput();upstream.join();
                }catch(Exception ignored){}
            });}
        }
    }
}
