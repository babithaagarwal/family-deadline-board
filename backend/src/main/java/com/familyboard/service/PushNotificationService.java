package com.familyboard.service;
import com.familyboard.model.PushSubscription;
import com.familyboard.model.VapidKeys;
import com.familyboard.repository.PushSubscriptionRepository;
import com.familyboard.repository.VapidKeysRepository;
import nl.martijndwars.webpush.Notification;
import nl.martijndwars.webpush.PushService;
import nl.martijndwars.webpush.Subscription;
import org.apache.http.HttpResponse;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import java.math.BigInteger;
import java.security.*;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.*;

// Web push (VAPID) sender. No manual setup needed: if
// VAPID_PUBLIC_KEY/VAPID_PRIVATE_KEY env vars are set they win;
// otherwise an EC prime256v1 keypair is generated once, persisted
// in the vapid_keys table (singleton row), and reused across
// restarts so subscriptions tied to the public key keep working.
// Dead subscriptions (404/410 from the push service) are deleted.
@Service
public class PushNotificationService {
  private static final Logger log = LoggerFactory.getLogger(PushNotificationService.class);
  private final PushSubscriptionRepository subscriptions;
  private final VapidKeysRepository vapidKeys;
  private final String envPublicKey;
  private final String envPrivateKey;
  private final String subject;
  private volatile String[] resolvedKeys; // [publicKey, privateKey] base64url
  private volatile PushService pushService;

  public PushNotificationService(PushSubscriptionRepository subscriptions,
      VapidKeysRepository vapidKeys,
      @Value("${VAPID_PUBLIC_KEY:}") String publicKey,
      @Value("${VAPID_PRIVATE_KEY:}") String privateKey,
      @Value("${VAPID_SUBJECT:https://snapnudge.vercel.app}") String subject) {
    this.subscriptions = subscriptions;
    this.vapidKeys = vapidKeys;
    this.envPublicKey = publicKey == null ? "" : publicKey.trim();
    this.envPrivateKey = privateKey == null ? "" : privateKey.trim();
    this.subject = subject == null || subject.isBlank()
        ? "https://snapnudge.vercel.app" : subject.trim();
  }

  public boolean isConfigured() {
    return keys() != null;
  }

  public String publicKey() {
    String[] keys = keys();
    return keys == null ? "" : keys[0];
  }

  // Resolves the VAPID keypair once: env vars if both set, else the
  // persisted DB row, generating + persisting it on first use.
  // Returns null only if generation/persistence fails.
  private String[] keys() {
    String[] local = resolvedKeys;
    if (local != null) return local;
    synchronized (this) {
      if (resolvedKeys != null) return resolvedKeys;
      try {
        if (!envPublicKey.isBlank() && !envPrivateKey.isBlank()) {
          resolvedKeys = new String[] {envPublicKey, envPrivateKey};
          return resolvedKeys;
        }
        if (!envPublicKey.isBlank() || !envPrivateKey.isBlank()) {
          log.warn("Only one of VAPID_PUBLIC_KEY/VAPID_PRIVATE_KEY is set; "
              + "ignoring env and using the auto-generated keypair");
        }
        Optional<VapidKeys> existing = vapidKeys.findById(1L);
        if (existing.isPresent()
            && existing.get().publicKey != null && !existing.get().publicKey.isBlank()
            && existing.get().privateKey != null && !existing.get().privateKey.isBlank()) {
          resolvedKeys = new String[] {existing.get().publicKey, existing.get().privateKey};
          return resolvedKeys;
        }
        String[] generated = generateKeypair();
        VapidKeys row = existing.orElseGet(VapidKeys::new);
        row.id = 1L;
        row.publicKey = generated[0];
        row.privateKey = generated[1];
        try {
          vapidKeys.saveAndFlush(row);
          log.info("Generated and persisted VAPID keypair (vapid_keys row 1)");
          resolvedKeys = generated;
        } catch (DataIntegrityViolationException e) {
          // Another instance won the race; use the stored row so all
          // instances share one public key.
          VapidKeys stored = vapidKeys.findById(1L).orElseThrow(() -> e);
          resolvedKeys = new String[] {stored.publicKey, stored.privateKey};
        }
        return resolvedKeys;
      } catch (Exception e) {
        log.warn("Could not resolve VAPID keys: {}", e.getMessage());
        return null;
      }
    }
  }

  // EC prime256v1 (secp256r1) keypair encoded the way webpush-java's
  // PushService expects: public = uncompressed point 0x04||X||Y,
  // private = 32-byte scalar, both base64url without padding.
  private static String[] generateKeypair() throws Exception {
    if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
      Security.addProvider(new BouncyCastleProvider());
    }
    KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
    generator.initialize(new ECGenParameterSpec("secp256r1"), new SecureRandom());
    KeyPair pair = generator.generateKeyPair();
    ECPublicKey pub = (ECPublicKey) pair.getPublic();
    ECPrivateKey priv = (ECPrivateKey) pair.getPrivate();
    byte[] uncompressed = new byte[65];
    uncompressed[0] = 0x04;
    System.arraycopy(pad32(pub.getW().getAffineX()), 0, uncompressed, 1, 32);
    System.arraycopy(pad32(pub.getW().getAffineY()), 0, uncompressed, 33, 32);
    Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
    return new String[] {
        encoder.encodeToString(uncompressed),
        encoder.encodeToString(pad32(priv.getS()))};
  }

  private static byte[] pad32(BigInteger value) {
    byte[] raw = value.toByteArray();
    byte[] out = new byte[32];
    int length = Math.min(raw.length, 32);
    System.arraycopy(raw, raw.length - length, out, 32 - length, length);
    return out;
  }

  private PushService service() throws Exception {
    PushService local = pushService;
    if (local == null) {
      synchronized (this) {
        if (pushService == null) {
          if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
          }
          String[] keys = keys();
          if (keys == null) throw new IllegalStateException("VAPID keys unavailable");
          pushService = new PushService(keys[0], keys[1], subject);
        }
        local = pushService;
      }
    }
    return local;
  }

  // Sends to every subscribed phone/browser on the family board.
  // Returns how many push services accepted the message.
  public int sendToFamily(UUID familyId, String title, String body, String url) {
    if (!isConfigured()) {
      log.debug("Push unavailable (VAPID keys could not be resolved); skipping push for family {}", familyId);
      return 0;
    }
    List<PushSubscription> subs = subscriptions.findByFamilyId(familyId);
    if (subs.isEmpty()) return 0;
    String payload = "{\"title\":\"" + esc(title) + "\",\"body\":\"" + esc(body)
        + "\",\"url\":\"" + esc(url == null || url.isBlank() ? "/" : url) + "\"}";
    int sent = 0;
    for (PushSubscription sub : subs) {
      try {
        Subscription subscription = new Subscription(sub.endpoint,
            new Subscription.Keys(sub.p256dh, sub.auth));
        HttpResponse response = service().send(new Notification(subscription, payload));
        int status = response.getStatusLine().getStatusCode();
        if (status >= 200 && status < 300) {
          sent++;
        } else if (status == 404 || status == 410) {
          log.info("Deleting dead push subscription for family {} (status {})", familyId, status);
          subscriptions.delete(sub);
        } else {
          log.warn("Push send failed with status {} for family {}", status, familyId);
        }
      } catch (Exception e) {
        log.warn("Push send failed for family {}: {}", familyId, e.getMessage());
      }
    }
    if (sent > 0) log.info("Push reminder sent to {} device(s) for family {}", sent, familyId);
    return sent;
  }

  private static String esc(String s) {
    if (s == null) return "";
    return s.replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "\\r");
  }
}
