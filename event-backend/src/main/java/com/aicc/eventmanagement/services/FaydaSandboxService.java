package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.exceptions.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.InvalidClaimException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.SignatureException;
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
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Starts and verifies an identity check with the Fayda sandbox service. */
@Service
@Slf4j
public class FaydaSandboxService {
    private static final String HOST = "https://esignet.ida.fayda.et";
    private static final String SANDBOX_ISSUER = HOST + "/v1/esignet";
    private static final String TOKEN_ENDPOINT = HOST + "/v1/esignet/oauth/v2/token";
    private static final String PURPOSE = "aicc-fayda-sandbox-verification";
    // The public sandbox currently returns PS256 ID tokens even though discovery advertises RS256.
    private static final Set<String> ID_TOKEN_ALGORITHMS = Set.of("RS256", "PS256");
    private static final Set<String> PROVIDER_ERRORS = Set.of("invalid_client", "invalid_assertion", "invalid_grant",
            "invalid_input", "invalid_assertion_type", "invalid_pkce_code_verifier", "pkce_failed", "unknown_error");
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
    @Value("${FAYDA_ISSUER:" + SANDBOX_ISSUER + "}") private String issuer;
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
        String stage = "verification attempt";
        try {
            String trimmedClientId = clientId.strip();
            String resolvedTokenUri = tokenUri.strip();
            var attempt = Jwts.parser().decryptWith(ticketKey()).requireIssuer(PURPOSE)
                    .requireSubject(account).require("state", state).build().parseEncryptedClaims(ticket).getPayload();
            String nonce = attempt.get("nonce", String.class);
            String verifier = attempt.get("verifier", String.class);
            stage = "client assertion";
            JsonNode key = parsePrivateJwk(privateJwk);
            var factory = KeyFactory.getInstance("RSA");
            var signer = (RSAPrivateKey) factory.generatePrivate(new RSAPrivateKeySpec(number(key, "n"), number(key, "d")));
            Instant now = Instant.now();
            String audience = assertionAudience.isBlank() ? resolvedTokenUri : assertionAudience.strip();
            String assertion = Jwts.builder().header().type("JWT").and()
                    .issuer(trimmedClientId).subject(trimmedClientId)
                    .audience().single(audience)
                    .id(UUID.randomUUID().toString()).issuedAt(Date.from(now))
                    .expiration(Date.from(now.plusSeconds(60))).signWith(signer, Jwts.SIG.RS256).compact();
            String form = Map.of("grant_type", "authorization_code", "client_id", trimmedClientId, "code", code.strip(),
                            "redirect_uri", redirectUri.strip(), "code_verifier", verifier, "client_assertion", assertion,
                            "client_assertion_type", "urn:ietf:params:oauth:client-assertion-type:jwt-bearer")
                    .entrySet().stream().map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                    .collect(Collectors.joining("&"));
            stage = "token exchange";
            JsonNode token = send(HttpRequest.newBuilder(URI.create(resolvedTokenUri)).timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build(), stage);
            stage = "ID token presence";
            String idToken = token.path("id_token").asText();
            if (idToken.isBlank() || idToken.length() > 16000) {
                log.warn("Fayda token response has type {}, access token present: {}, nested response present: {}",
                        token.getNodeType(), token.has("access_token"), token.has("response"));
                throw new IllegalArgumentException("Missing or invalid ID token");
            }
            stage = "ID token header";
            JsonNode header = json.readTree(Base64.getUrlDecoder().decode(idToken.split("\\.")[0]));
            String algorithm = header.path("alg").asText();
            if (!ID_TOKEN_ALGORITHMS.contains(algorithm)) {
                String algorithmLabel = algorithm.matches("(?i)(RS|PS|HS|ES)(256|384|512)|EdDSA|none") ? algorithm : "missing or unrecognized";
                log.warn("Fayda ID token uses an unsupported algorithm: {}", algorithmLabel);
                throw new IllegalArgumentException("Unsupported ID token signature algorithm");
            }
            String keyId = header.path("kid").asText();
            stage = "provider signing keys";
            JsonNode keys = send(HttpRequest.newBuilder(URI.create(jwksUri.strip())).timeout(Duration.ofSeconds(5)).GET().build(), stage);
            for (JsonNode candidate : keys.path("keys")) {
                if (!"RSA".equals(candidate.path("kty").asText())
                        || !"sig".equals(candidate.path("use").asText("sig"))
                        || !algorithm.equals(candidate.path("alg").asText(algorithm))
                        || (!keyId.isBlank() && !keyId.equals(candidate.path("kid").asText()))) continue;
                var publicKey = factory.generatePublic(new RSAPublicKeySpec(number(candidate, "n"), number(candidate, "e")));
                stage = "ID token validation";
                try {
                    var claims = Jwts.parser().verifyWith(publicKey).requireIssuer(issuer.strip()).requireAudience(trimmedClientId)
                            .require("nonce", nonce).build().parseSignedClaims(idToken).getPayload();
                    if (claims.getExpiration() == null || claims.getSubject() == null || claims.getSubject().isBlank()
                            || (claims.getAudience().size() > 1 || claims.containsKey("azp")) && !trimmedClientId.equals(claims.get("azp"))) {
                        throw new IllegalArgumentException();
                    }
                    return;
                } catch (SignatureException mismatch) {
                    // Tokens without a key ID can still be checked against Fayda's published signing keys.
                    if (!keyId.isBlank()) throw mismatch;
                }
            }
            log.warn("Fayda ID token did not match a published signing key");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        } catch (InvalidClaimException failure) {
            String claim = failure.getClaimName();
            log.warn("Fayda rejected the ID token {} claim", claim);
            if ("iss".equals(claim) && failure.getClaims() != null) {
                String actualIssuer = failure.getClaims().getIssuer();
                if (actualIssuer != null && actualIssuer.matches("https?://[A-Za-z0-9.-]+(?::[0-9]+)?(?:/[A-Za-z0-9_.-]+)*/?")) {
                    log.warn("Fayda ID token issuer was {}", actualIssuer);
                }
            }
        } catch (Exception failure) {
            // Provider bodies may contain identity data. Log only the exception type.
            log.warn("Fayda verification failed during {}: {}", stage, failure.getClass().getSimpleName());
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

    private JsonNode send(HttpRequest request, String stage) throws Exception {
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            String error = "";
            try {
                if (response.body().length() <= 2048) error = json.readTree(response.body()).path("error").asText();
            } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
                // The provider may return a non-JSON gateway error.
            }
            log.warn("Fayda {} returned HTTP {}{}", stage, response.statusCode(),
                    PROVIDER_ERRORS.contains(error) ? " (" + error + ")" : "");
            throw verificationFailed();
        }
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
