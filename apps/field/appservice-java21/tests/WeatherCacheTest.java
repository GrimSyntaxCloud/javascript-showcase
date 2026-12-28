import com.mongodb.client.*;
import org.bson.Document;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.logging.*;
import static com.mongodb.client.model.Filters.eq;

public final class WeatherCacheTest {
    static final long start=Instant.parse("2026-12-28T22:00:00Z").toEpochMilli();
    static final AtomicLong clock=new AtomicLong(start);
    static void check(boolean condition,String message){if(!condition)throw new AssertionError(message);}
    static void status(int expected,Runnable task){try{task.run();throw new AssertionError("Expected "+expected);}catch(WeatherCache.Problem p){check(p.status==expected,"unexpected status "+p.status);}}
    static String date(long t){return DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(t).atZone(ZoneOffset.UTC));}
    static WeatherCache.ProviderResponse response(int status,String retry){
        return new WeatherCache.ProviderResponse(status,date(clock.get()+600000),date(clock.get()),retry,
            "{\"geometry\":{\"coordinates\":[1,1]},\"properties\":{\"meta\":{\"updated_at\":\"2026-12-28T22:00:00Z\"},\"timeseries\":[{\"time\":\"2026-12-28T22:00:00Z\",\"data\":{\"instant\":{\"details\":{\"air_temperature\":12}}}}]}}");
    }
    static void reset(MongoCollection<Document> col){col.deleteMany(new Document());clock.set(start);}
    public static void main(String[] args)throws Exception {
        Logger.getLogger("org.mongodb.driver").setLevel(Level.OFF);
        String uri=System.getenv("TEST_MONGO_URI");
        if(uri==null||!uri.matches("mongodb://127\\.0\\.0\\.1:[0-9]+/.*"))throw new AssertionError("Only local test Mongo allowed.");
        try(MongoClient ca=MongoClients.create(uri);MongoClient cb=MongoClients.create(uri)){
            var a=ca.getDatabase("field_java_test").getCollection("cache");
            var b=cb.getDatabase("field_java_test").getCollection("cache");
            int cases=0;
            check(WeatherCache.coordinates("lat=41.586&lon=-93.625").equals("41.59,-93.63"),"rounding");
            check(WeatherCache.coordinates("lat=1.005&lon=-0").equals("1.00,0.00"),"binary rounding");
            status(400,()->WeatherCache.coordinates("lat=100&lon=1"));
            status(400,()->WeatherCache.coordinates("lat=&lon=1"));
            status(400,()->WeatherCache.coordinates("lat=inf&lon=1"));
            status(400,()->WeatherCache.coordinates("lat=%00&lon=1"));
            status(400,()->WeatherCache.coordinates("lat=0&lon=0&x="+"a".repeat(513)));
            for(int i=0;i<2000;i++)check(Integer.parseInt(WeatherCache.identity(""+i).id().substring(5))<64,"slot range");
            cases++;

            reset(a); AtomicInteger calls=new AtomicInteger();
            WeatherCache.Fetcher ok=(key,mod)->{calls.incrementAndGet();return response(200,null);};
            var one=new WeatherCache(a,clock::get,ok);var two=new WeatherCache(b,clock::get,ok);
            check(!one.weather("1.00,1.00").containsKey("geometry"),"geometry stripped");
            two.weather("1.00,1.00");
            check(calls.get()==1,"shared cache");
            Document saved=a.find(eq("_id",WeatherCache.identity("1.00,1.00").id())).first();
            check(saved.getDate("expiresAt").getTime()==start+WeatherCache.MAX_AGE,"hard expiry");
            check(!saved.get("body",Document.class).containsKey("geometry"),"geometry not stored");
            check(saved.keySet().equals(Set.of("_id","keyHash","body","providerExpiresAt","expiresAt","modified")),"only approved fields");
            cases++;

            reset(a);calls.set(0);
            WeatherCache.Fetcher limited=(key,mod)->{calls.incrementAndGet();return response(429,"120");};
            var left=new WeatherCache(a,clock::get,limited);var right=new WeatherCache(b,clock::get,limited);
            try(var exec=Executors.newFixedThreadPool(2)){
                Future<?> fa=exec.submit(()->status(429,()->left.weather("1.00,1.00")));
                Future<?> fb=exec.submit(()->status(429,()->right.weather("2.00,1.00")));
                fa.get();fb.get();
            }
            check(calls.get()==1,"single global provider call");
            clock.addAndGet(2000);
            status(429,()->right.weather("3.00,1.00"));
            clock.addAndGet(60000);
            status(429,()->right.weather("4.00,1.00"));
            check(calls.get()==1,"shared Retry-After 120 seconds survived another instance");
            cases++;

            reset(a);calls.set(0);
            var revalidate=new WeatherCache(a,clock::get,(key,mod)->{
                if(calls.incrementAndGet()==2){check(mod!=null,"provider Last-Modified honored");return response(304,null);}
                return response(200,null);
            });
            revalidate.weather("1.00,1.00");
            clock.addAndGet(601000);
            check(revalidate.weather("1.00,1.00").containsKey("properties"),"304 revalidation");
            revalidate.weather("1.00,1.00");
            check(calls.get()==2,"fresh 304 response reused");
            cases++;

            reset(a);calls.set(0);
            var hard=new WeatherCache(a,clock::get,(key,mod)->{
                check(mod==null,"hard expired item cannot revalidate stale content");
                calls.incrementAndGet();return response(200,null);
            });
            hard.weather("1.00,1.00");
            clock.addAndGet(WeatherCache.MAX_AGE+1000);
            hard.weather("1.00,1.00");
            check(calls.get()==2,"hard expiry forces new fetch");
            cases++;

            reset(a);String first="1.00,1.00",collision=null;
            for(int i=2;i<1000;i++){
                String key=String.format(Locale.ROOT,"%.2f,2.00",i/100.0);
                if(WeatherCache.identity(first).id().equals(WeatherCache.identity(key).id())){collision=key;break;}
            }
            check(collision!=null,"collision fixture");
            one.weather(first);clock.addAndGet(2000);two.weather(collision);
            check(a.countDocuments()==2,"collision remains one slot + gate");
            cases++;

            reset(a);calls.set(0);
            var failed=new WeatherCache(a,clock::get,(key,mod)->{calls.incrementAndGet();return response(500,null);});
            status(502,()->failed.weather("1.00,1.00"));
            check(calls.get()==1,"provider failure propagated");
            check(a.countDocuments()==1,"no bogus cache on failed provider");
            cases++;
            System.out.println("PASS "+cases+" cache/validation integration cases (two isolated clients, local Mongo)");
        }
    }
}
