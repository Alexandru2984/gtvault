package gtshop.service;

import gtshop.util.SafeLog;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class IdentityMailDelivery {
    private final IdentityMailStore store;
    private final ObjectProvider<IdentityMailTransport> transports;
    private final boolean enabled;
    public IdentityMailDelivery(IdentityMailStore store,ObjectProvider<IdentityMailTransport> transports,
                               @Value("${rewardhub.mail.delivery-enabled:true}") boolean enabled) {
        this.store=store; this.transports=transports; this.enabled=enabled;
    }
    @Scheduled(fixedDelayString="${rewardhub.mail.delivery-delay-ms:1000}",initialDelay=1000)
    public void tick() { if (enabled) deliverOne(); }
    @Scheduled(fixedDelay=3_600_000,initialDelay=3_600_000)
    public void cleanup() { store.cleanup(); }
    public boolean deliverOne() {
        var transport=transports.getIfAvailable();
        if (transport==null) return false;
        String id=store.claim();
        if (id==null) return false;
        try {
            var message=store.prepare(id);
            if (message.isEmpty()) return true;
            transport.send(message.get());
            store.complete(id,true);
        } catch (RuntimeException ex) {
            SafeLog.failure(LoggerFactory.getLogger(IdentityMailDelivery.class),"Identity mail delivery failed",ex);
            store.complete(id,false);
        }
        return true;
    }
}
