package com.qiming.ai.auth;

import com.qiming.ai.common.LoginUser;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;

@Component
public class JwtUtil {

    private final SecretKey key;
    private final long expireMillis;

    public JwtUtil(@Value("${qiming.jwt.secret}") String secret,
                   @Value("${qiming.jwt.expire-hours:72}") long expireHours) {
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.expireMillis = expireHours * 3600_000L;
    }

    public String generate(LoginUser user) {
        return generate(user, 0);
    }

    public String generate(LoginUser user, int tokenVersion) {
        Date now = new Date();
        return Jwts.builder()
                .subject(String.valueOf(user.id()))
                .claim("orgId", user.orgId())
                .claim("name", user.name())
                .claim("role", user.role())
                .claim("tv", tokenVersion)
                .issuedAt(now)
                .expiration(new Date(now.getTime() + expireMillis))
                .signWith(key)
                .compact();
    }

    public LoginUser parse(String token) {
        return parseWithVersion(token).user();
    }

    public ParsedToken parseWithVersion(String token) {
        Claims claims = Jwts.parser().verifyWith(key).build()
                .parseSignedClaims(token).getPayload();
        LoginUser user = new LoginUser(
                Long.valueOf(claims.getSubject()),
                claims.get("orgId", Number.class).longValue(),
                claims.get("name", String.class),
                claims.get("role", String.class));
        Number tv = claims.get("tv", Number.class);
        return new ParsedToken(user, tv == null ? 0 : tv.intValue());
    }

    public record ParsedToken(LoginUser user, int tokenVersion) {
    }

    /**
     * 课件播放短时凭证：只允许拿到凭证的本人播放指定版本，过期后页图接口直接失效
     */
    public String generatePlayToken(Long userId, Long orgId, Long versionId, Long logId, long minutes) {
        Date now = new Date();
        return Jwts.builder()
                .subject(String.valueOf(userId))
                .claim("orgId", orgId)
                .claim("vid", versionId)
                .claim("lid", logId)
                .claim("typ", "CWPLAY")
                .issuedAt(now)
                .expiration(new Date(now.getTime() + Math.max(1, minutes) * 60_000L))
                .signWith(key)
                .compact();
    }

    public PlayClaim parsePlayToken(String token) {
        Claims claims;
        try {
            claims = Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
        } catch (Exception e) {
            throw new com.qiming.ai.common.BizException(401, "播放凭证已失效，请重新打开课件");
        }
        if (!"CWPLAY".equals(claims.get("typ", String.class))) {
            throw new com.qiming.ai.common.BizException(401, "播放凭证无效");
        }
        Number versionId = claims.get("vid", Number.class);
        Number logId = claims.get("lid", Number.class);
        return new PlayClaim(Long.valueOf(claims.getSubject()),
                claims.get("orgId", Number.class).longValue(),
                versionId == null ? null : versionId.longValue(),
                logId == null ? null : logId.longValue());
    }

    public record PlayClaim(Long userId, Long orgId, Long versionId, Long logId) {
    }
}
