package com.aicc.eventmanagement.services;

import com.aicc.eventmanagement.exceptions.BusinessException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigInteger;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FaydaSandboxServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void authorizationEncodesTheCallbackAndBindsTheEncryptedAttemptToTheVendor() {
        var service = new FaydaSandboxService(JSON);
        ReflectionTestUtils.setField(service, "clientId", "sandbox-client");
        ReflectionTestUtils.setField(service, "privateJwk", "configured");
        ReflectionTestUtils.setField(service, "redirectUri", "http://localhost:3000/callback");
        ReflectionTestUtils.setField(service, "authorizeUri", "https://esignet.ida.fayda.et/authorize");
        ReflectionTestUtils.setField(service, "tokenUri", "https://esignet.ida.fayda.et/v1/esignet/oauth/v2/token");
        ReflectionTestUtils.setField(service, "issuer", "https://esignet.ida.fayda.et");
        ReflectionTestUtils.setField(service, "jwksUri", "https://esignet.ida.fayda.et/.well-known/jwks.json");
        ReflectionTestUtils.setField(service, "acrValues", "mosip:idp:acr:generated-code");
        ReflectionTestUtils.setField(service, "assertionAudience", "");

        var attempt = service.begin("vendor-a");

        assertThat(attempt.authorizationUrl()).startsWith("https://esignet.ida.fayda.et/authorize?")
                .contains("redirect_uri=http%3A%2F%2Flocalhost%3A3000%2Fcallback",
                        "scope=openid", "state=" + attempt.state(), "code_challenge_method=S256");
        assertThat(attempt.ticket().split("\\.", -1)).hasSize(5);
        assertThatThrownBy(() -> service.verify("vendor-b", "code", attempt.state(), attempt.ticket()))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.verify("vendor-a", "code", "wrong-state", attempt.ticket()))
                .isInstanceOf(BusinessException.class);

        var applicationAttempt = service.begin("applicant@example.test");
        assertThatThrownBy(() -> service.verify("another@example.test", "code",
                applicationAttempt.state(), applicationAttempt.ticket()))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void verifySignsClientAssertionValidatesIdTokenAndSupportsFlexibleJwkFormats() throws Exception {
        var kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        var clientKeys = kpg.generateKeyPair();
        var idpKeys = kpg.generateKeyPair();

        var clientPub = (RSAPublicKey) clientKeys.getPublic();
        var clientPriv = (RSAPrivateKey) clientKeys.getPrivate();
        var idpPub = (RSAPublicKey) idpKeys.getPublic();
        var idpPriv = (RSAPrivateKey) idpKeys.getPrivate();

        String clientJwkJson = JSON.writeValueAsString(Map.of(
                "kty", "RSA",
                "kid", "rp-key-1",
                "n", b64u(clientPub.getModulus()),
                "e", b64u(clientPub.getPublicExponent()),
                "d", b64u(clientPriv.getPrivateExponent())
        ));
        String idpJwksJson = JSON.writeValueAsString(Map.of("keys", List.of(Map.of(
                "kty", "RSA", "kid", "other-provider-key", "use", "sig",
                "n", b64u(clientPub.getModulus()), "e", b64u(clientPub.getPublicExponent())
        ), Map.of(
                "kty", "RSA",
                "kid", "idp-key-1",
                "n", b64u(idpPub.getModulus()),
                "e", b64u(idpPub.getPublicExponent())
        ))));

        List<String> jwkFormats = List.of(
                "  " + Base64.getEncoder().encodeToString(clientJwkJson.getBytes(StandardCharsets.UTF_8)) + "\n",
                Base64.getUrlEncoder().withoutPadding().encodeToString(clientJwkJson.getBytes(StandardCharsets.UTF_8)),
                clientJwkJson
        );

        for (String encodedJwk : jwkFormats) {
            HttpClient http = mock(HttpClient.class);
            var service = new FaydaSandboxService(JSON, http);
            ReflectionTestUtils.setField(service, "clientId", "sandbox-client");
            ReflectionTestUtils.setField(service, "privateJwk", encodedJwk);
            ReflectionTestUtils.setField(service, "redirectUri", "https://portal.example.test/callback");
            ReflectionTestUtils.setField(service, "authorizeUri", "https://esignet.ida.fayda.et/authorize");
            ReflectionTestUtils.setField(service, "tokenUri", "https://esignet.ida.fayda.et/v1/esignet/oauth/v2/token");
            ReflectionTestUtils.setField(service, "issuer", "https://esignet.ida.fayda.et/v1/esignet");
            ReflectionTestUtils.setField(service, "jwksUri", "https://esignet.ida.fayda.et/.well-known/jwks.json");
            ReflectionTestUtils.setField(service, "acrValues", "mosip:idp:acr:generated-code");
            ReflectionTestUtils.setField(service, "assertionAudience", "");

            var journey = service.begin("vendor-a");
            String nonce = queryParam(journey.authorizationUrl(), "nonce");
            String challenge = queryParam(journey.authorizationUrl(), "code_challenge");

            var idTokenBuilder = Jwts.builder();
            boolean sandboxFormat = encodedJwk.equals(clientJwkJson);
            if (!sandboxFormat) idTokenBuilder.header().keyId("idp-key-1");
            String idToken = idTokenBuilder
                    .issuer("https://esignet.ida.fayda.et/v1/esignet")
                    .subject("fayda-subject-123")
                    .audience().add("sandbox-client").and()
                    .claim("nonce", nonce)
                    .expiration(Date.from(Instant.now().plusSeconds(300)))
                    .signWith(idpPriv, sandboxFormat ? Jwts.SIG.PS256 : Jwts.SIG.RS256)
                    .compact();

            HttpResponse<String> tokenResponse = mock(HttpResponse.class);
            when(tokenResponse.statusCode()).thenReturn(200);
            when(tokenResponse.body()).thenReturn(JSON.writeValueAsString(Map.of("id_token", idToken)));

            HttpResponse<String> jwksResponse = mock(HttpResponse.class);
            when(jwksResponse.statusCode()).thenReturn(200);
            when(jwksResponse.body()).thenReturn(idpJwksJson);

            when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenAnswer(inv -> {
                HttpRequest req = inv.getArgument(0);
                return req.uri().toString().endsWith("/token") ? tokenResponse : jwksResponse;
            });

            service.verify("vendor-a", "auth-code-1", journey.state(), journey.ticket());

            ArgumentCaptor<HttpRequest> requests = ArgumentCaptor.forClass(HttpRequest.class);
            org.mockito.Mockito.verify(http, org.mockito.Mockito.times(2)).send(requests.capture(), any());
            HttpRequest tokenReq = requests.getAllValues().get(0);
            Map<String, String> form = parseForm(readBody(tokenReq));
            assertThat(form.get("grant_type")).isEqualTo("authorization_code");
            assertThat(form.get("client_id")).isEqualTo("sandbox-client");
            assertThat(form.get("code")).isEqualTo("auth-code-1");
            assertThat(form.get("client_assertion_type")).isEqualTo("urn:ietf:params:oauth:client-assertion-type:jwt-bearer");

            String expectedChallenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(form.get("code_verifier").getBytes(StandardCharsets.US_ASCII)));
            assertThat(expectedChallenge).isEqualTo(challenge);

            String[] assertionSegments = form.get("client_assertion").split("\\.");
            var assertionHeader = JSON.readTree(Base64.getUrlDecoder().decode(assertionSegments[0]));
            var assertionPayload = JSON.readTree(Base64.getUrlDecoder().decode(assertionSegments[1]));
            assertThat(assertionHeader.has("kid")).isFalse();
            assertThat(assertionPayload.path("aud").isTextual()).isTrue();
            var assertion = Jwts.parser().verifyWith(clientPub)
                    .requireIssuer("sandbox-client").requireSubject("sandbox-client")
                    .requireAudience("https://esignet.ida.fayda.et/v1/esignet/oauth/v2/token")
                    .build().parseSignedClaims(form.get("client_assertion")).getPayload();
            assertThat(assertion.getId()).isNotBlank();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void verifyRejectsWrongNonceOrIssuer() throws Exception {
        var kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        var clientKeys = kpg.generateKeyPair();
        var idpKeys = kpg.generateKeyPair();
        var clientPub = (RSAPublicKey) clientKeys.getPublic();
        var clientPriv = (RSAPrivateKey) clientKeys.getPrivate();
        var idpPub = (RSAPublicKey) idpKeys.getPublic();
        var idpPriv = (RSAPrivateKey) idpKeys.getPrivate();

        String clientJwkJson = JSON.writeValueAsString(Map.of(
                "kty", "RSA",
                "n", b64u(clientPub.getModulus()),
                "e", b64u(clientPub.getPublicExponent()),
                "d", b64u(clientPriv.getPrivateExponent())
        ));
        String idpJwksJson = JSON.writeValueAsString(Map.of("keys", List.of(Map.of(
                "kty", "RSA", "kid", "idp-key-1",
                "n", b64u(idpPub.getModulus()), "e", b64u(idpPub.getPublicExponent())
        ))));

        HttpClient http = mock(HttpClient.class);
        var service = new FaydaSandboxService(JSON, http);
        ReflectionTestUtils.setField(service, "clientId", "sandbox-client");
        ReflectionTestUtils.setField(service, "privateJwk", clientJwkJson);
        ReflectionTestUtils.setField(service, "redirectUri", "https://portal.example.test/callback");
        ReflectionTestUtils.setField(service, "authorizeUri", "https://esignet.ida.fayda.et/authorize");
        ReflectionTestUtils.setField(service, "tokenUri", "https://esignet.ida.fayda.et/v1/esignet/oauth/v2/token");
        ReflectionTestUtils.setField(service, "issuer", "https://esignet.ida.fayda.et");
        ReflectionTestUtils.setField(service, "jwksUri", "https://esignet.ida.fayda.et/.well-known/jwks.json");
        ReflectionTestUtils.setField(service, "acrValues", "mosip:idp:acr:generated-code");
        ReflectionTestUtils.setField(service, "assertionAudience", "");

        var journey = service.begin("vendor-a");
        String badNonceIdToken = Jwts.builder()
                .header().keyId("idp-key-1").and()
                .issuer("https://esignet.ida.fayda.et")
                .subject("fayda-subject-123")
                .audience().add("sandbox-client").and()
                .claim("nonce", "wrong-nonce")
                .expiration(Date.from(Instant.now().plusSeconds(300)))
                .signWith(idpPriv, Jwts.SIG.RS256)
                .compact();

        HttpResponse<String> tokenResponse = mock(HttpResponse.class);
        when(tokenResponse.statusCode()).thenReturn(200);
        when(tokenResponse.body()).thenReturn(JSON.writeValueAsString(Map.of("id_token", badNonceIdToken)));
        HttpResponse<String> jwksResponse = mock(HttpResponse.class);
        when(jwksResponse.statusCode()).thenReturn(200);
        when(jwksResponse.body()).thenReturn(idpJwksJson);
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenAnswer(inv -> {
            HttpRequest req = inv.getArgument(0);
            return req.uri().toString().endsWith("/token") ? tokenResponse : jwksResponse;
        });

        assertThatThrownBy(() -> service.verify("vendor-a", "code", journey.state(), journey.ticket()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo("FAYDA_VERIFICATION_FAILED");
    }

    private static String b64u(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            bytes = Arrays.copyOfRange(bytes, 1, bytes.length);
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String queryParam(String url, String name) {
        String query = url.substring(url.indexOf('?') + 1);
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals(name)) {
                return URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing query param: " + name);
    }

    private static Map<String, String> parseForm(String body) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String pair : body.split("&")) {
            int eq = pair.indexOf('=');
            result.put(pair.substring(0, eq), URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return result;
    }

    private static String readBody(HttpRequest request) {
        var publisher = request.bodyPublisher().orElseThrow();
        var out = new StringBuilder();
        publisher.subscribe(new Flow.Subscriber<>() {
            @Override public void onSubscribe(Flow.Subscription s) { s.request(Long.MAX_VALUE); }
            @Override public void onNext(ByteBuffer item) { out.append(StandardCharsets.UTF_8.decode(item)); }
            @Override public void onError(Throwable t) { throw new RuntimeException(t); }
            @Override public void onComplete() {}
        });
        return out.toString();
    }
}

