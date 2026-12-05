package gtshop.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import gtshop.config.AppProperties;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class ResendIdentityMailTransportTest {
    @Test void sendsPlainTextThroughTheIsolatedResendContractWithStableIdempotency() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        AtomicReference<String> body=new AtomicReference<>(), key=new AtomicReference<>();
        server.createContext("/emails",exchange->{
            key.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            body.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(200,-1);exchange.close();
        });
        server.start();
        try {
            var props=new AppProperties();props.setSessionCookieSecure(false);
            var mail=new ResendIdentityMailTransport(new ObjectMapper(),props,"http://127.0.0.1:"+server.getAddress().getPort()+"/emails",
                    "isolated-test-key","","RewardHub <noreply@rewardhub.test>");
            var message=new IdentityMailTransport.Message("test-message","VERIFY","member@rewardhub.test",
                    "https://shop.rewardhub.test/confirma-email#token="+IdentityTokens.create());
            mail.send(message);
            var json=new ObjectMapper().readTree(body.get());
            assertThat(key.get()).isEqualTo("rewardhub-identity/test-message");
            assertThat(json.path("to").get(0).asText()).isEqualTo(message.email);
            assertThat(json.path("text").asText()).contains(message.link,"24 de ore");
            assertThat(json.has("html")).isFalse();
            mail.send(message);
            assertThat(key.get()).isEqualTo("rewardhub-identity/test-message");
        } finally { server.stop(0); }
    }

    @Test void redirectsCannotForwardCredentialsAndProviderBodiesStayPrivate() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        AtomicInteger redirected=new AtomicInteger();
        server.createContext("/emails",exchange->{
            exchange.getResponseHeaders().set("Location","/credential-target");
            exchange.sendResponseHeaders(307,-1);exchange.close();
        });
        server.createContext("/credential-target",exchange->{redirected.incrementAndGet();exchange.sendResponseHeaders(200,-1);exchange.close();});
        server.start();
        try {
            var props=new AppProperties();props.setSessionCookieSecure(false);
            var mail=new ResendIdentityMailTransport(new ObjectMapper(),props,"http://127.0.0.1:"+server.getAddress().getPort()+"/emails",
                    "isolated-test-key","","RewardHub <noreply@rewardhub.test>");
            assertThatThrownBy(()->mail.send(new IdentityMailTransport.Message("test","NOTICE","member@rewardhub.test",null)))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("status=307");
            assertThat(redirected.get()).isZero();
        } finally { server.stop(0); }
    }

    @Test void productionRejectsUnencryptedOrArbitraryMailEndpoints() {
        for(String endpoint:new String[]{"http://127.0.0.1:1234/emails","https://example.test/emails","https://api.resend.com.evil.test/emails"}) {
            assertThatThrownBy(()->new ResendIdentityMailTransport(new ObjectMapper(),new AppProperties(),endpoint,
                    "isolated-test-key","","noreply@rewardhub.test")).isInstanceOf(IllegalStateException.class);
        }
    }
}
