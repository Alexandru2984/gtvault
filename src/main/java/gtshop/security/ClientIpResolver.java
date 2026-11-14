package gtshop.security;

import gtshop.config.AppProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import org.springframework.stereotype.Component;

/**
 * Determina IP-ul real al clientului. Header-ul X-Real-IP (setat de nginx dupa validarea
 * CF-Connecting-IP) este de incredere DOAR daca cererea vine de pe loopback.
 */
@Component
public class ClientIpResolver {
    private final boolean trustProxy;

    public ClientIpResolver(AppProperties props) {
        this.trustProxy = props.isTrustProxyHeaders();
    }

    public String resolve(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        if (trustProxy && isLoopback(remote)) {
            String real = request.getHeader("X-Real-IP");
            if (real != null && !real.isBlank() && real.length() <= 64 && real.matches("[0-9a-fA-F:.]+")) {
                return real.trim();
            }
        }
        return remote;
    }

    /**
     * Cheia folosita pentru limitari per sursa. Adresele IPv6 sunt grupate pe prefixul /64
     * (de obicei alocat unui singur abonat), ca rotirea adreselor din aceeasi retea sa nu
     * ocoleasca limitele si sa nu umple tabela limitatorului.
     */
    public static String bucket(String ip) {
        if (ip == null || ip.isBlank() || ip.indexOf(':') < 0) {
            return ip;
        }
        try {
            // Sirurile care contin ':' sunt tratate strict ca literal IPv6, fara interogare DNS.
            byte[] raw = InetAddress.getByName(ip).getAddress();
            if (raw.length != 16) {
                return InetAddress.getByAddress(raw).getHostAddress();
            }
            StringBuilder sb = new StringBuilder(24);
            for (int i = 0; i < 8; i += 2) {
                sb.append(Integer.toHexString(((raw[i] & 0xff) << 8) | (raw[i + 1] & 0xff))).append(':');
            }
            return sb.append(":/64").toString();
        } catch (Exception e) {
            return ip;
        }
    }

    private static boolean isLoopback(String addr) {
        if (addr == null) return false;
        if (addr.startsWith("127.") || addr.equals("::1") || addr.equals("0:0:0:0:0:0:0:1")) return true;
        try {
            return InetAddress.getByName(addr).isLoopbackAddress();
        } catch (Exception e) {
            return false;
        }
    }
}
