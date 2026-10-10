import java.net.ServerSocket;
import java.net.Socket;
import java.io.IOException;
import java.util.concurrent.Executors;
/** Test-controller TLS relay with one fixed private destination; no HTTP parsing. */
public final class OfflineTlsRelay {
    public static void main(String[] args) throws Exception {
        var pool=Executors.newFixedThreadPool(12);
        try(var server=new ServerSocket(8443)){
            System.out.println("OWNED_FIXED_TLS_RELAY_READY");System.out.flush();
            while(true){Socket client=server.accept();pool.submit(()->{
                try(client;Socket privateProxy=new Socket("web",8443)){
                    Thread upstream=Thread.ofVirtual().start(()->{
                        try{client.getInputStream().transferTo(privateProxy.getOutputStream());privateProxy.shutdownOutput();}catch(IOException ignored){}
                    });
                    privateProxy.getInputStream().transferTo(client.getOutputStream());upstream.join();
                }catch(Exception ignored){}
            });}
        }
    }
}
