import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.*;
import com.sun.net.httpserver.*;
import org.bson.Document;
import org.bson.json.JsonMode;
import org.bson.json.JsonWriterSettings;
import java.io.*;
import java.net.*;
import java.security.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.*;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Projections.include;

public final class FieldApp {
    private static final String CSP="default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; connect-src 'self'; object-src 'none'; base-uri 'self'; frame-ancestors 'none'";
    private static final JsonWriterSettings JSON=JsonWriterSettings.builder().outputMode(JsonMode.RELAXED).build();
    private static final String GEO="geolocation=(self), camera=(), microphone=()";
    private static final String PROBLEM="Weather is temporarily unavailable. Please try later.";
    private record Asset(String contentType,byte[] bytes){}
    private record Backend(MongoClient client, MongoCollection<Document> collection, WeatherCache service){}
    private final Map<String,Asset> assets=new HashMap<>();
    private final Backend backend;
    private FieldApp(Backend backend) throws IOException {
        this.backend=backend;
        register("/index.html","text/html; charset=utf-8");
        assets.put("/",assets.get("/index.html"));
        register("/app.js","text/javascript; charset=utf-8");
        register("/style.css","text/css; charset=utf-8");
        register("/core.mjs","text/javascript; charset=utf-8");
        register("/cities.json","application/json; charset=utf-8");
    }
    private void register(String path,String type) throws IOException {
        try(InputStream in=FieldApp.class.getResourceAsStream("/site"+path)){
            if(in==null)throw new IOException("Missing packaged asset.");
            assets.put(path,new Asset(type,in.readAllBytes()));
        }
    }
    private static void headers(HttpExchange ex){
        Headers h=ex.getResponseHeaders();
        h.set("X-Content-Type-Options","nosniff");
        h.set("X-Frame-Options","DENY");
        h.set("Referrer-Policy","no-referrer");
        h.set("Content-Security-Policy",CSP);
        h.set("Permissions-Policy",GEO);
        h.set("Strict-Transport-Security","max-age=31536000");
    }
    private static void json(HttpExchange ex,int status,Document doc)throws IOException{
        byte[] bytes=doc.toJson(JSON).getBytes(StandardCharsets.UTF_8);
        Headers h=ex.getResponseHeaders();
        h.set("Content-Type","application/json; charset=utf-8");
        h.set("Cache-Control","no-store");
        if(status==429)h.set("Retry-After","60");
        ex.sendResponseHeaders(status,bytes.length);
        ex.getResponseBody().write(bytes);
    }
    private static void error(HttpExchange ex,int status,String text)throws IOException {
        json(ex,status,new Document("error",text));
    }
    private void health(HttpExchange ex)throws IOException{
        try {
            if(backend==null)throw new IllegalStateException();
            backend.collection().find(eq("_id","gate")).projection(include("_id")).first();
            json(ex,200,new Document("status","ok").append("service","field-weather").append("cache","shared"));
        } catch(RuntimeException error){
            json(ex,503,new Document("status","unavailable").append("service","field-weather"));
        }
    }
    private void weather(HttpExchange ex)throws IOException{
        String key;
        try {key=WeatherCache.coordinates(ex.getRequestURI().getRawQuery());}
        catch(WeatherCache.Problem error){error(ex,400,"Use valid latitude and longitude.");return;}
        if(backend==null){error(ex,503,PROBLEM);return;}
        try {json(ex,200,backend.service().weather(key));}
        catch(WeatherCache.Problem problem){
            int status=Set.of(400,429,502).contains(problem.status)?problem.status:503;
            error(ex,status,status==429?"Weather is temporarily rate limited. Please wait a minute.":PROBLEM);
        }catch(RuntimeException error){
            // Deliberately no raw exception, URL, geo query, header or DB log.
            error(ex,503,PROBLEM);
        }
    }
    private void handle(HttpExchange ex)throws IOException{
        headers(ex);
        try {
            String path=ex.getRequestURI().getRawPath();
            String method=ex.getRequestMethod();
            if(path==null||!path.startsWith("/")||path.startsWith("//")||path.length()>256){
                error(ex,400,"Invalid request.");return;
            }
            boolean api=path.equals("/api/health")||path.equals("/api/weather");
            if(!method.equals("GET")&&!(method.equals("HEAD")&&!api)){
                ex.getResponseHeaders().set("Allow",api?"GET":"GET, HEAD");
                ex.getResponseHeaders().set("Connection","close");
                error(ex,405,"Method not allowed.");return;
            }
            // FIELD has no public writes: never process a request body.
            String length=ex.getRequestHeaders().getFirst("Content-Length");
            if(ex.getRequestHeaders().containsKey("Transfer-Encoding") || (length!=null&&!length.equals("0"))){
                ex.getResponseHeaders().set("Connection","close");
                error(ex,400,"Invalid request.");return;
            }
            if(path.equals("/api/health")){health(ex);return;}
            if(path.equals("/api/weather")){weather(ex);return;}
            Asset asset=assets.get(path);
            if(asset==null){error(ex,404,"Not found.");return;}
            Headers h=ex.getResponseHeaders();
            h.set("Content-Type",asset.contentType());
            h.set("Cache-Control","no-cache");
            if(method.equals("HEAD")){
                h.set("Content-Length",Integer.toString(asset.bytes.length));
                ex.sendResponseHeaders(200,-1);
                return;
            }
            ex.sendResponseHeaders(200,asset.bytes.length);
            ex.getResponseBody().write(asset.bytes);
        }finally{ex.close();}
    }
    static Backend database(boolean loopbackOnly){
        String uri=System.getenv("MONGODB_URI"),db=System.getenv("MONGODB_DATABASE"),collection=System.getenv("MONGODB_COLLECTION");
        if(uri==null||uri.isBlank()||db==null||db.isBlank()||collection==null||collection.isBlank())return null;
        MongoClient client=null;
        try {
            ConnectionString connection=new ConnectionString(uri);
            boolean localDatabase=loopbackOnly && connection.getHosts().stream().allMatch(h->h.startsWith("127.0.0.1:")||h.startsWith("localhost:"));
            if(!localDatabase && (!uri.startsWith("mongodb://") || !connection.getHosts().stream().allMatch(h->h.matches("(?i)[a-z0-9.-]+\\.mongo\\.cosmos\\.azure\\.com(:[0-9]+)?"))))
                return null;
            MongoClientSettings settings=MongoClientSettings.builder().applyConnectionString(connection)
                .retryWrites(false)
                .applyToConnectionPoolSettings(b->b.maxSize(3))
                .applyToClusterSettings(b->b.serverSelectionTimeout(8,TimeUnit.SECONDS))
                .applyToSocketSettings(b->b.connectTimeout(8,TimeUnit.SECONDS).readTimeout(8,TimeUnit.SECONDS))
                .applyToSslSettings(b->b.enabled(!localDatabase).invalidHostNameAllowed(false)).build();
            client=MongoClients.create(settings);
            var col=client.getDatabase(db).getCollection(collection);
            return new Backend(client,col,new WeatherCache(col,System::currentTimeMillis,WeatherCache.provider()));
        }catch(RuntimeException error){if(client!=null)client.close();return null;}
    }
    public static void main(String[] args) throws Exception{
        Logger.getLogger("org.mongodb.driver").setLevel(Level.OFF);
        int port=Integer.parseInt(System.getenv().getOrDefault("PORT","8080"));
        if(port<0||port>65535)throw new IllegalArgumentException("Invalid port.");
        boolean loopbackOnly="127.0.0.1".equals(System.getenv("HOST"));
        Backend backend=database(loopbackOnly);
        FieldApp app=new FieldApp(backend);
        HttpServer server=HttpServer.create(new InetSocketAddress(loopbackOnly?"127.0.0.1":"0.0.0.0",port),32);
        server.createContext("/",app::handle);
        ExecutorService threads=new ThreadPoolExecutor(4,4,0,TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(32),new ThreadPoolExecutor.AbortPolicy());
        server.setExecutor(threads);
        Runtime.getRuntime().addShutdownHook(new Thread(()->{server.stop(0);threads.shutdownNow();if(backend!=null)backend.client().close();}));
        server.start();
        System.out.println("FIELD Java candidate listening on port "+server.getAddress().getPort());
    }
}
