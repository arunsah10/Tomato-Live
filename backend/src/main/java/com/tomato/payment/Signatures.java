package com.tomato.payment;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Header format: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")> */
public final class Signatures {
    private Signatures() {}
    public static final long TOLERANCE_SECONDS = 300;

    public static String sign(String secret, long t, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((t + ".").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(mac.doFinal(body));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    public static boolean valid(String secret, String header, byte[] body, long now) {
        if (header == null) return false;
        Long t = null;
        String v1 = null;
        for (String part : header.split(",")) {
            String[] kv = part.trim().split("=", 2);
            if (kv.length != 2) return false;
            if (kv[0].equals("t")) { try { t = Long.parseLong(kv[1]); } catch (NumberFormatException e) { return false; } }
            if (kv[0].equals("v1")) v1 = kv[1];
        }
        if (t == null || v1 == null || Math.abs(now - t) > TOLERANCE_SECONDS) return false;
        return MessageDigest.isEqual(sign(secret, t, body).getBytes(StandardCharsets.UTF_8), v1.getBytes(StandardCharsets.UTF_8));
    }
}
