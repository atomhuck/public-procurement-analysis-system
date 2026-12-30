package ru.sfedu.procurement.web;

import jakarta.servlet.http.*;
import java.nio.file.*;
import java.security.*;
import java.time.*;
import java.util.*;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.springframework.beans.factory.annotation.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import static ru.sfedu.procurement.web.ApiErrors.error;

/** Отдельное подтверждение прав локального владельца. Секрет не сохраняется в сессии. */
@RestController
@RequestMapping("/api/v1/models/owner-session")
public class OwnerSession {
    private static final String KEY=OwnerSession.class.getName();
    private static final SecureRandom RANDOM=new SecureRandom();
    private static final HexFormat HEX=HexFormat.of();
    private final UUID instance=UUID.randomUUID();
    private final Path path;
    private final Clock clock;
    private int failures;
    private Instant retry=Instant.MIN;

    public record Access(UUID instance,String stamp,UUID binding,Instant until) {}

    @Autowired
    public OwnerSession(@Value("${MODEL_OWNER_FILE:}") String file) { this(file,Clock.systemUTC()); }

    OwnerSession(String file,Clock clock) {
        this.path=file.isBlank()?null:Path.of(file);
        this.clock=clock;
    }

    private static byte[] derive(char[] secret,byte[] salt) {
        var spec=new PBEKeySpec(secret,salt,600000,256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException unavailable) {
            throw error(503);
        } finally {
            spec.clearPassword();
            Arrays.fill(secret,'\0');
        }
    }

    static String verifier(char[] secret) {
        byte[] salt=new byte[16];
        RANDOM.nextBytes(salt);
        return HEX.formatHex(salt)+":"+HEX.formatHex(derive(secret,salt));
    }

    private String config() {
        try {
            if (path!=null && Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) && Files.size(path)<=128) {
                String text=Files.readString(path).strip();
                if (text.matches("[a-f0-9]{32}:[a-f0-9]{64}")) return text;
            }
        } catch (java.io.IOException denied) { /* Без локальной настройки доступны только общие сведения. */ }
        return "";
    }

    public boolean configured() { return !config().isEmpty(); }

    public boolean fresh(HttpSession session) {
        return session.getAttribute(KEY) instanceof Access access && access.instance().equals(instance)
                && clock.instant().isBefore(access.until()) && config().startsWith(access.stamp()+":");
    }

    public Access require(HttpSession session) {
        synchronized(session) {
            if (!fresh(session)) throw error(403);
            return (Access)session.getAttribute(KEY);
        }
    }

    private HttpSession rotate(HttpServletRequest request) {
        var session=request.getSession(false);
        request.changeSessionId();
        session.removeAttribute(KEY);
        session.setAttribute(LocalSecurity.KEY,UUID.randomUUID().toString());
        return session;
    }

    synchronized Instant login(HttpServletRequest request,String secret) {
        var setting=config();
        if (setting.isEmpty()) throw error(503);
        var now=clock.instant();
        if (!now.isBefore(retry)) failures=0;
        if (failures>=5) throw error(429);
        String[] parts=setting.split(":");
        if (secret==null || secret.length()>256 || !MessageDigest.isEqual(
                derive(secret.toCharArray(),HEX.parseHex(parts[0])),HEX.parseHex(parts[1]))) {
            if (++failures==1) retry=now.plusSeconds(60);
            throw error(403);
        }
        failures=0;
        var until=now.plusSeconds(300);
        synchronized(request.getSession(false)) {
            rotate(request).setAttribute(KEY,new Access(instance,parts[0],UUID.randomUUID(),until));
        }
        return until;
    }

    @PostMapping
    public ResponseEntity<?> authenticate(HttpServletRequest request,@RequestBody Map<String,String> body) {
        if (!body.keySet().equals(Set.of("secret"))) throw error(400);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Map.of("expiresAt",login(request,body.get("secret"))));
    }

    @DeleteMapping
    public ResponseEntity<?> logout(HttpServletRequest request) {
        synchronized(request.getSession(false)) { rotate(request); }
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
