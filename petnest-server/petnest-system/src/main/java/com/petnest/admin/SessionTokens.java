package com.petnest.admin;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class SessionTokens {
    static final Duration LIFETIME = Duration.ofHours(8);
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private final SecureRandom random = new SecureRandom();
    private final StringRedisTemplate redis;
    private final String prefix;

    public SessionTokens(StringRedisTemplate redis, @Value("${petnest.session.namespace:local}") String namespace) {
        this.redis = redis;
        this.prefix = "petnest:" + namespace + ":session:";
    }

    public String issue(String username) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        redis.opsForValue().set(key(token), generation(username) + ":" + username, LIFETIME);
        return token;
    }

    public String resolve(String token) {
        if (!valid(token)) return null;
        String value=redis.opsForValue().get(key(token));
        if(value==null || !value.contains(":")) return null;
        int split=value.indexOf(':');
        String username=value.substring(split+1);
        return generation(username).equals(value.substring(0,split)) ? username : null;
    }

    private String generation(String username) {
        return java.util.Objects.toString(redis.opsForValue().get(prefix+"version:"+username),"0");
    }

    void revokeAll(String username) {
        redis.opsForValue().set(prefix+"version:"+username,java.util.UUID.randomUUID().toString(),LIFETIME);
    }

    public void revoke(String token) {
        if (valid(token)) redis.delete(key(token));
    }

    static String fromHeader(String header) {
        return header != null && header.startsWith("Bearer ") ? header.substring(7) : null;
    }

    String fingerprint(String token) {
        if (!valid(token)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.UNAUTHORIZED, "INVALID_SESSION");
        }
        return key(token).substring(prefix.length());
    }

    private boolean valid(String token) { return token != null && TOKEN.matcher(token).matches(); }

    private String key(String token) {
        // Redis 中只保存令牌摘要，避免会话缓存泄露时直接暴露可用令牌。
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
            return prefix + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
