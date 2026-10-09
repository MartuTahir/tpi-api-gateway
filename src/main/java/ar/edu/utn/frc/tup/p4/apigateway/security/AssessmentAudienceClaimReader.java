package ar.edu.utn.frc.tup.p4.apigateway.security;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.security.oauth2.jwt.Jwt;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;

/** Reads the raw assessment audience claim before JWT decoding normalizes it. */
final class AssessmentAudienceClaimReader {

    /** Number of dot-separated parts in a compact signed JWT. */
    private static final int COMPACT_TOKEN_PART_COUNT = 3;
    /** JSON reader for the verified compact token payload. */
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * Returns a nonblank string audience from the verified JWT.
     *
     * @param jwt JWT validated by the resource-server decoder
     * @return the single string audience, or empty if the claim is not a string
     */
    static Optional<String> singleStringAudience(Jwt jwt) {
        String[] tokenParts = jwt.getTokenValue().split("\\.", -1);
        if (tokenParts.length == COMPACT_TOKEN_PART_COUNT) {
            return rawAudience(tokenParts[1]);
        }

        Object value = jwt.getClaims().get("aud");
        if (!(value instanceof String audience) || audience.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(audience);
    }

    private static Optional<String> rawAudience(String payloadSegment) {
        try {
            byte[] payloadBytes = Base64.getUrlDecoder().decode(payloadSegment);
            JsonNode claims = JSON.readTree(new String(payloadBytes, StandardCharsets.UTF_8));
            if (claims == null) {
                return Optional.empty();
            }
            JsonNode audience = claims.get("aud");
            if (audience == null || !audience.isTextual() || audience.textValue().isBlank()) {
                return Optional.empty();
            }
            return Optional.of(audience.textValue());
        } catch (JsonProcessingException | IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private AssessmentAudienceClaimReader() {
    }
}
