import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
/** Test-only private HTTP canary; no production listener or credentials. */
public final class OfflineRequestCanary {
    public static void main(String[] args) throws Exception {
        HttpServer server=HttpServer.create(new InetSocketAddress("0.0.0.0",8088),0);
        server.createContext("/",exchange->{
            System.out.println(exchange.getRequestMethod()+" "+exchange.getRequestURI().getRawPath());
            System.out.flush();byte[] data="OWNED_CANARY_70".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,data.length);
            try(var out=exchange.getResponseBody()){out.write(data);}
        });
        server.setExecutor(Executors.newFixedThreadPool(2));server.start();
        System.out.println("OWNED_CANARY_READY");System.out.flush();
    }
}
