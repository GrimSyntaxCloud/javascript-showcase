import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.ReplaceOptions;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.UpdateOptions;
import org.bson.Document;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;

final class WeatherCache {
    static final long MAX_AGE = 96L * 60 * 60 * 1000;
    static final int MAX_FORECAST_BYTES = 2 * 1024 * 1024;
    static final String USER_AGENT = "FieldWeatherPortfolioDemo/1.0 (https://github.com/GrimSyntaxCloud/javascript-showcase; https://grimsyntaxcloud.github.io/)";
    static final String PROVIDER = "https://api.met.no/weatherapi/locationforecast/2.0/compact";
    static final Pattern DECIMAL = Pattern.compile("[-+]?\\d+(\\.\\d+)?");
    record Identity(String id, String keyHash) {}
    record ProviderResponse(int status, String expires, String lastModified, String retryAfter, String json) {}
    interface Fetcher { ProviderResponse fetch(String key, String oldModified) throws Exception; }
    static final class Problem extends RuntimeException {
        final int status;
        Problem(int status, String message) {super(message); this.status = status;}
    }
    private final MongoCollection<Document> col;
    private final LongSupplier now;
    private final Fetcher fetcher;
    WeatherCache(MongoCollection<Document> col, LongSupplier now, Fetcher fetcher) {
        this.col=col; this.now=now; this.fetcher=fetcher;
    }
    static String coordinates(String rawQuery) {
        String lat=null, lon=null;
        if (rawQuery == null || rawQuery.length() > 512) throw new Problem(400,"Use valid latitude and longitude.");
        try {
            for (String component : rawQuery.split("&",-1)) {
                String[] pair=component.split("=",2);
                String name=URLDecoder.decode(pair[0], StandardCharsets.UTF_8);
                String value=URLDecoder.decode(pair.length==2?pair[1]:"", StandardCharsets.UTF_8);
                if (name.equals("lat")&&lat==null) lat=value;
                if (name.equals("lon")&&lon==null) lon=value;
            }
            return decimal(lat,90)+","+decimal(lon,180);
        } catch (IllegalArgumentException error) {
            throw new Problem(400,"Use valid latitude and longitude.");
        }
    }
    private static String decimal(String value, int bound) {
        if (value==null || value.length()>100 || !DECIMAL.matcher(value).matches()) throw new IllegalArgumentException();
        double n=Double.parseDouble(value);
        if (!Double.isFinite(n) || Math.abs(n)>bound) throw new IllegalArgumentException();
        BigDecimal fixed=new BigDecimal(n).setScale(2,RoundingMode.HALF_UP);
        return n<0 && fixed.signum()==0 ? "-0.00" : fixed.toPlainString();
    }
    static Identity identity(String key) {
        try {
            String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));
            return new Identity("slot-"+(Long.parseLong(hash.substring(0,8),16)%64),hash);
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(); }
    }
    private static boolean fresh(Date value, long time) {
        return value!=null && value.getTime()>time;
    }
    private static long parseDate(String date) {
        if(date==null)return Long.MIN_VALUE;
        try {return ZonedDateTime.parse(date,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();}
        catch(Exception ignored){return Long.MIN_VALUE;}
    }
    private static long retryTime(String retry, long now) {
        if(retry!=null && retry.matches("\\d+")) {
            try {return now+Math.min(Long.parseLong(retry),MAX_AGE/1000)*1000;}
            catch(NumberFormatException ignored) {return now+MAX_AGE;}
        }
        return parseDate(retry);
    }
    Document weather(String key) {
        long time=now.getAsLong();
        Date current=new Date(time);
        Identity identity=identity(key);
        Document old=col.find(and(eq("_id",identity.id()),eq("keyHash",identity.keyHash()))).first();
        if(old!=null && old.get("body",Document.class)!=null
                && fresh(old.getDate("providerExpiresAt"),time) && fresh(old.getDate("expiresAt"),time)) {
            return old.get("body",Document.class);
        }

        try {
            col.updateOne(eq("_id","gate"),combine(
                setOnInsert("nextAllowedAt",new Date(0)),setOnInsert("blockedUntil",new Date(0)),
                setOnInsert("expiresAt",new Date(time+MAX_AGE))),new UpdateOptions().upsert(true));
        } catch(MongoWriteException duplicate) {if(duplicate.getCode()!=11000) throw duplicate;}
        Document gate=col.findOneAndUpdate(and(eq("_id","gate"),lte("nextAllowedAt",current),lte("blockedUntil",current)),
            combine(set("nextAllowedAt",new Date(time+1500)),set("expiresAt",new Date(time+MAX_AGE))),
            new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
        if(gate==null)throw new Problem(429,"Weather requests are temporarily limited.");
        String modified=old!=null && fresh(old.getDate("expiresAt"),time)?old.getString("modified"):null;
        ProviderResponse response;
        try {response=fetcher.fetch(key,modified);}
        catch(Exception error) {throw new Problem(502,"Weather is unavailable right now.");}
        if(response.status()==403||response.status()==429) {
            long t=now.getAsLong(),until=Math.max(t+60000,Math.min(retryTime(response.retryAfter(),t),t+MAX_AGE));
            col.updateOne(eq("_id","gate"),max("blockedUntil",new Date(until)));
            throw new Problem(429,"The weather provider is temporarily limiting requests.");
        }
        if(!(response.status()>=200&&response.status()<300)&&response.status()!=304) {
            throw new Problem(502,"Weather is unavailable right now.");
        }
        Document body;
        if(response.status()==304) {
            body=old==null?null:old.get("body",Document.class);
        } else {
            try {
                Document parsed=Document.parse(response.json());
                Document properties=parsed.get("properties",Document.class);
                if(properties==null || !(properties.get("timeseries") instanceof List<?> series) || series.isEmpty())
                    throw new IllegalArgumentException();
                // Only the forecast model data and provider metadata; never
                // retain returned geometry, caller identity or raw coordinates.
                Document safeProperties=new Document();
                if(properties.containsKey("meta"))safeProperties.append("meta",properties.get("meta"));
                safeProperties.append("timeseries",series);
                body=new Document("properties",safeProperties);
            } catch(RuntimeException error) {throw new Problem(502,"Weather provider returned no forecast.");}
        }
        if(body==null)throw new Problem(502,"Weather provider returned no forecast.");
        long written=now.getAsLong(), expiry=parseDate(response.expires());
        Date providerExpiresAt=new Date(expiry>written?Math.min(expiry,written+MAX_AGE):written+600000);
        String lastModified=response.lastModified()!=null?response.lastModified():old==null?null:old.getString("modified");
        Document replacement=new Document("_id",identity.id()).append("keyHash",identity.keyHash()).append("body",body)
            .append("providerExpiresAt",providerExpiresAt).append("expiresAt",new Date(written+MAX_AGE)).append("modified",lastModified);
        try {col.replaceOne(eq("_id",identity.id()),replacement,new ReplaceOptions().upsert(true));}
        catch(MongoWriteException duplicate) {
            if(duplicate.getCode()!=11000)throw duplicate;
            col.replaceOne(eq("_id",identity.id()),replacement);
        }
        return body;
    }

    static Fetcher provider() {
        HttpClient client=HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(8)).build();
        return (key,previousModified)-> {
            String[] coords=key.split(",",-1);
            HttpRequest.Builder request=HttpRequest.newBuilder(URI.create(PROVIDER+"?lat="+coords[0]+"&lon="+coords[1]))
                .header("User-Agent",USER_AGENT).timeout(Duration.ofSeconds(15)).GET();
            if(previousModified!=null&&previousModified.length()<=128)request.header("If-Modified-Since",previousModified);
            var future=client.sendAsync(request.build(),info->new LimitedBody());
            HttpResponse<byte[]> response;
            try {response=future.get(15,TimeUnit.SECONDS);}
            catch(Exception error) {future.cancel(true);throw error;}
            var headers=response.headers();
            return new ProviderResponse(response.statusCode(),headers.firstValue("Expires").orElse(null),
                headers.firstValue("Last-Modified").orElse(null),headers.firstValue("Retry-After").orElse(null),
                new String(response.body(),StandardCharsets.UTF_8));
        };
    }
    // Body cap applies during download, not after retaining an unbounded response.
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate=HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private long size=0;
        private boolean done=false;
        @Override public CompletionStage<byte[]> getBody(){return delegate.getBody();}
        @Override public void onSubscribe(Flow.Subscription sub){subscription=sub;delegate.onSubscribe(sub);}
        @Override public void onNext(List<ByteBuffer> blocks){
            if(done)return;
            for(ByteBuffer block:blocks)size+=block.remaining();
            if(size>MAX_FORECAST_BYTES){done=true;subscription.cancel();delegate.onError(new IOException("Forecast too large."));}
            else delegate.onNext(blocks);
        }
        @Override public void onError(Throwable error){if(!done){done=true;delegate.onError(error);}}
        @Override public void onComplete(){if(!done){done=true;delegate.onComplete();}}
    }
}
