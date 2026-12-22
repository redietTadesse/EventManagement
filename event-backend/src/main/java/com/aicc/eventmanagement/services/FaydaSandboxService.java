package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.exceptions.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;

import java.math.BigInteger;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.RSAPrivateKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Starts and verifies an identity check with the Fayda sandbox service. */
@Service
@Slf4j
public class FaydaSandboxService {
    private static final String HOST = "https://esignet.ida.fayda.et";
    private static final String TOKEN_ENDPOINT = HOST + "/v1/esignet/oauth/v2/token";
    private static final String PURPOSE = "aicc-fayda-sandbox-verification";
    private final ObjectMapper json;
    private final HttpClient http;
    private final SecureRandom random = new SecureRandom();
    /** Base64 of 32 random bytes. Keeps in-progress Fayda checks valid across restarts; unset means a per-start key. */
    @Value("${FAYDA_TICKET_KEY:}") private String ticketKeyBase64;
    private volatile javax.crypto.SecretKey ticketKey;

    @Value("${FAYDA_CLIENT_ID:}") private String clientId;
    @Value("${FAYDA_PRIVATE_JWK:}") private String privateJwk;
    @Value("${FAYDA_REDIRECT_URI:}") private String redirectUri;
    @Value("${FAYDA_AUTHORIZE_URI:" + HOST + "/authorize}") private String authorizeUri;
    @Value("${FAYDA_TOKEN_URI:" + TOKEN_ENDPOINT + "}") private String tokenUri;
    @Value("${FAYDA_ISSUER:" + HOST + "}") private String issuer;
    @Value("${FAYDA_JWKS_URI:" + HOST + "/.well-known/jwks.json}") private String jwksUri;
    @Value("${FAYDA_ACR_VALUES:mosip:idp:acr:generated-code}") private String acrValues;
    @Value("${FAYDA_ASSERTION_AUDIENCE:}") private String assertionAudience;

    @Autowired
    public FaydaSandboxService(ObjectMapper json) {
        this(json, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
    }

    FaydaSandboxService(ObjectMapper json, HttpClient http) {
        this.json = json;
        this.http = http;
    }

    public record Journey(String authorizationUrl, String state, String ticket) {}

    /** Uses FAYDA_TICKET_KEY when set, so a restart between start and callback does not void the attempt. */
    private javax.crypto.SecretKey ticketKey() {
        javax.crypto.SecretKey key = ticketKey;
        if (key != null) return key;
        synchronized (this) {
            if (ticketKey == null) {
                String configured = ticketKeyBase64 == null ? "" : ticketKeyBase64.strip();
                if (configured.isEmpty()) {
                    log.warn("FAYDA_TICKET_KEY is not set; Fayda checks in progress will fail after a restart.");
                    ticketKey = Jwts.ENC.A256GCM.key().build();
                } else {
                    byte[] bytes = Base64.getDecoder().decode(configured);
                    if (bytes.length != 32) {
                        throw new IllegalStateException("FAYDA_TICKET_KEY must be Base64 for exactly 32 bytes.");
                    }
                    ticketKey = new javax.crypto.spec.SecretKeySpec(bytes, "AES");
                }
            }
            return ticketKey;
        }
    }

    public boolean enabled() {
        return !clientId.isBlank() && !privateJwk.isBlank() && !redirectUri.isBlank()
                && !issuer.isBlank() && jwksUri.strip().startsWith("https://");
    }

    /** Creates a short-lived verification ticket and sign-in link tied to this account. */
    public Journey begin(String account) {
        requireEnabled();
        String state = randomValue();
        String nonce = randomValue();
        String verifier = randomValue();
        try {
            String challenge = encode(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
            String ticket = Jwts.builder().subject(account).issuer(PURPOSE)
                    .claim("state", state).claim("nonce", nonce).claim("verifier", verifier)
                    .expiration(Date.from(Instant.now().plusSeconds(600))).encryptWith(ticketKey(), Jwts.ENC.A256GCM).compact();
            String url = UriComponentsBuilder.fromUriString(authorizeUri.strip())
                    .queryParam("client_id", "{client}").queryParam("redirect_uri", "{redirect}")
                    .queryParam("response_type", "code").queryParam("scope", "openid")
                    .queryParam("state", state).queryParam("nonce", nonce)
                    .queryParam("acr_values", "{acr}")
                    .queryParam("code_challenge", challenge).queryParam("code_challenge_method", "S256")
                    .encode().buildAndExpand(Map.of(
                            "client", clientId.strip(),
                            "redirect", redirectUri.strip(),
                            "acr", acrValues.strip()
                    )).toUriString();
            return new Journey(url, state, ticket);
        } catch (Exception failure) {
            log.warn("Fayda authorization start failed: {}", failure.getClass().getSimpleName());
            throw verificationFailed();
        }
    }

    /** Exchanges the returned code and checks the signed response belongs to this request. */
    public void verify(String account, String code, String state, String ticket) {
        requireEnabled();
        if (code == null || code.isBlank() || code.length() > 4096 || state == null || ticket == null || ticket.length() > 4096) {
            throw verificationFailed();
        }
        try {
            String trimmedClientId = clientId.strip();
            String resolvedTokenUri = tokenUri.strip();
            var attempt = Jwts.parser().decryptWith(ticketKey()).requireIssuer(PURPOSE)
                    .requireSubject(account).require("state", state).build().parseEncryptedClaims(ticket).getPayload();
            String nonce = attempt.get("nonce", String.class);
            String verifier = attempt.get("verifier", String.class);
            JsonNode key = parsePrivateJwk(privateJwk);
            var factory = KeyFactory.getInstance("RSA");
            var signer = (RSAPrivateKey) factory.generatePrivate(new RSAPrivateKeySpec(number(key, "n"), number(key, "d")));
            Instant now = Instant.now();
            var headerBuilder = Jwts.builder().header().type("JWT");
            String kid = key.path("kid").asText();
            if (!kid.isBlank()) {
                headerBuilder.keyId(kid);
            }
            String audience = assertionAudience.isBlank() ? resolvedTokenUri : assertionAudience.strip();
            String assertion = headerBuilder.and()
                    .issuer(trimmedClientId).subject(trimmedClientId)
                    .audience().add(audience).and()
                    .id(UUID.randomUUID().toString()).issuedAt(Date.from(now))
                    .expiration(Date.from(now.plusSeconds(60))).signWith(signer, Jwts.SIG.RS256).compact();
            String form = Map.of("grant_type", "authorization_code", "client_id", trimmedClientId, "code", code.strip(),
                            "redirect_uri", redirectUri.strip(), "code_verifier", verifier, "client_assertion", assertion,
                            "client_assertion_type", "urn:ietf:params:oauth:client-assertion-type:jwt-bearer")
                    .entrySet().stream().map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                    .collect(Collectors.joining("&"));
            JsonNode token = send(HttpRequest.newBuilder(URI.create(resolvedTokenUri)).timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build());
            String idToken = token.path("id_token").asText();
            if (idToken.length() > 16000) throw new IllegalArgumentException();
            JsonNode header = json.readTree(Base64.getUrlDecoder().decode(idToken.split("\\.")[0]));
            if (!"RS256".equals(header.path("alg").asText()) || header.path("kid").asText().isBlank()) {
                throw new IllegalArgumentException();
            }
            JsonNode keys = send(HttpRequest.newBuilder(URI.create(jwksUri.strip())).timeout(Duration.ofSeconds(5)).GET().build());
            for (JsonNode candidate : keys.path("keys")) {
                if (!"RSA".equals(candidate.path("kty").asText()) || !header.path("kid").equals(candidate.path("kid"))) continue;
                var publicKey = factory.generatePublic(new RSAPublicKeySpec(number(candidate, "n"), number(candidate, "e")));
                var claims = Jwts.parser().verifyWith(publicKey).requireIssuer(issuer.strip()).requireAudience(trimmedClientId)
                        .require("nonce", nonce).build().parseSignedClaims(idToken).getPayload();
                if (claims.getExpiration() == null || claims.getSubject() == null || claims.getSubject().isBlank()
                        || (claims.getAudience().size() > 1 || claims.containsKey("azp")) && !trimmedClientId.equals(claims.get("azp"))) {
                    throw new IllegalArgumentException();
                }
                return;
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            // Provider bodies may contain identity data. Log only the exception type.
            log.warn("Fayda verification failed: {}", failure.getClass().getSimpleName());
        }
        throw verificationFailed();
    }

    private JsonNode parsePrivateJwk(String raw) throws Exception {
        String trimmed = raw.strip();
        if (trimmed.startsWith("{")) {
            return json.readTree(trimmed);
        }
        byte[] decoded = (trimmed.indexOf('-') >= 0 || trimmed.indexOf('_') >= 0)
                ? Base64.getUrlDecoder().decode(trimmed)
                : Base64.getDecoder().decode(trimmed);
        return json.readTree(decoded);
    }

    private void requireEnabled() {
        if (!enabled()) throw new BusinessException("Fayda sandbox is not configured.", "FAYDA_DISABLED");
    }

    private BusinessException verificationFailed() {
        return new BusinessException("Fayda verification did not finish. Start a new check and try again.", "FAYDA_VERIFICATION_FAILED");
    }

    private JsonNode send(HttpRequest request) throws Exception {
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new IllegalArgumentException();
        return json.readTree(response.body());
    }

    private String randomValue() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return encode(bytes);
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static BigInteger number(JsonNode key, String name) {
        return new BigInteger(1, Base64.getUrlDecoder().decode(key.path(name).asText()));
    }
}
