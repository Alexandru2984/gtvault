package gtshop.service;

public interface IdentityMailTransport {
    // Nu se foloseste un record: toString() nu trebuie sa poata expune destinatarul sau linkul.
    final class Message {
        public final String id, purpose, email, link;
        public Message(String id, String purpose, String email, String link) {
            this.id = id; this.purpose = purpose; this.email = email; this.link = link;
        }
        @Override public String toString() { return "IdentityMailMessage[redacted]"; }
    }
    void send(Message message);
}
