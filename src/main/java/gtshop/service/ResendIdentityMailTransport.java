package gtshop.service;

import gtshop.config.AppProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(name="rewardhub.mail.enabled",havingValue="true",matchIfMissing=true)
public class ResendIdentityMailTransport implements IdentityMailTransport {
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final URI endpoint;
    private final String key, from;
    private final ObjectMapper json;

    public ResendIdentityMailTransport(ObjectMapper json,AppProperties props,
            @Value("${rewardhub.mail.api-url:https://api.resend.com/emails}") String endpoint,
            @Value("${rewardhub.mail.api-key:}") String key,
            @Value("${rewardhub.mail.api-key-file:}") String keyFile,
            @Value("${rewardhub.mail.from:RewardHub <noreply@micutu.com>}") String from) {
        this.json=json; this.from=from; this.endpoint=URI.create(endpoint);
        boolean production=this.endpoint.equals(URI.create("https://api.resend.com/emails"));
        boolean isolated=!props.isSessionCookieSecure() && "http".equals(this.endpoint.getScheme())
                && "127.0.0.1".equals(this.endpoint.getHost()) && this.endpoint.getUserInfo()==null
                && this.endpoint.getRawQuery()==null && this.endpoint.getRawFragment()==null;
        if (!production && !isolated) throw new IllegalStateException("Mail endpoint invalid");
        try { this.key=keyFile.isBlank()?key:Files.readString(Path.of(keyFile)).strip(); }
        catch (java.io.IOException ex) { throw new IllegalStateException("Mail credential unavailable"); }
        if (this.key.isBlank() || from.contains("\n") || from.contains("\r") || !from.contains("@")) {
            throw new IllegalStateException("Mail credential and sender are required");
        }
    }

    @Override public void send(Message message) {
        String subject, text;
        switch (message.purpose) {
            case "VERIFY" -> {
                subject="Confirmă emailul pentru RewardHub";
                text="Confirmă adresa ta de email pentru a primi și folosi punctele AP în RewardHub.\n\n"
                        +message.link+"\n\nLinkul este valabil 24 de ore de la solicitare și poate fi folosit o singură dată. "
                        +"Dacă nu ai cerut acest mesaj, îl poți ignora.\n\nEchipa RewardHub / Generația Tech";
            }
            case "RESET" -> {
                subject="Resetează parola RewardHub";
                text="Ai cerut schimbarea parolei RewardHub. Alege o parolă nouă aici:\n\n"+message.link
                        +"\n\nLinkul este valabil 30 de minute de la solicitare și poate fi folosit o singură dată. "
                        +"Dacă nu ai cerut resetarea, ignoră mesajul; parola și sesiunile tale rămân active.\n\nEchipa RewardHub / Generația Tech";
            }
            case "NOTICE" -> {
                subject="Parola RewardHub a fost schimbată";
                text="Parola contului tău RewardHub a fost schimbată și toate sesiunile au fost închise. "
                        +"Verificarea în doi pași rămâne activă dacă ai configurat-o. "
                        +"Dacă nu ai făcut această schimbare, folosește recuperarea contului pe shop.micutu.com "
                        +"și contactează operatorul la 984.alexmihai@proton.me.\n\nEchipa RewardHub / Generația Tech";
            }
            default -> throw new IllegalArgumentException("Invalid mail purpose");
        }
        try {
            Map<String,Object> body=new java.util.LinkedHashMap<>();
            body.put("from",from);body.put("to",List.of(message.email));body.put("subject",subject);body.put("text",text);
            var request=HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(6))
                    .header("Authorization","Bearer "+key).header("Content-Type","application/json")
                    .header("Idempotency-Key","rewardhub-identity/"+message.id)
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
            var response=http.send(request,HttpResponse.BodyHandlers.discarding());
            if (response.statusCode()<200 || response.statusCode()>=300) {
                throw new IllegalStateException("Identity mail provider rejected request; status="+response.statusCode());
            }
        } catch (java.io.IOException ex) { throw new IllegalStateException("Identity mail network failure"); }
        catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException("Identity mail interrupted"); }
    }
}
