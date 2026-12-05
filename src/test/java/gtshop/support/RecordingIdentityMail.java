package gtshop.support;

import gtshop.service.IdentityMailTransport;
import java.util.concurrent.CopyOnWriteArrayList;

/** Cutie postala exclusiv sintetica, fara SMTP/retea. */
public class RecordingIdentityMail implements IdentityMailTransport {
    private final CopyOnWriteArrayList<Message> messages=new CopyOnWriteArrayList<>();
    public boolean fail;
    @Override public void send(Message message) {
        if(fail) throw new IllegalStateException("Synthetic provider unavailable");
        messages.add(message);
    }
    public String token(String email,String purpose) {
        for(int i=messages.size()-1;i>=0;i--) {
            var message=messages.get(i);
            if(message.email.equals(email) && message.purpose.equals(purpose))
                return java.net.URI.create(message.link).getRawFragment().substring("token=".length());
        }
        return null;
    }
    public long count(String email,String purpose) {
        return messages.stream().filter(m->m.email.equals(email)&&m.purpose.equals(purpose)).count();
    }
    public void clear(String email,String purpose) { messages.removeIf(m->m.email.equals(email)&&m.purpose.equals(purpose)); }
}
