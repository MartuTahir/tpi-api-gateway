package ar.edu.utn.frc.tup.p4.apigateway.support;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;

/** HTTP counterpart for existing routing tests; SQL fencing is exercised in Users' SQL/Redis IT. */
final class SessionAdmissionFixture extends Dispatcher {
    private final StringRedisTemplate redis;

    SessionAdmissionFixture(String host, int port) {
        var factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(host, port),
                LettuceClientConfiguration.builder().commandTimeout(Duration.ofMillis(500)).build());
        factory.afterPropertiesSet();
        redis = new StringRedisTemplate(factory);
    }

    @Override
    public MockResponse dispatch(RecordedRequest request) {
        try {
            String[] parts = request.getPath().split("/");
            if (parts.length != 6 || !"session-admission".equals(parts[2]) || !"v1".equals(parts[3])) {
                return new MockResponse().setResponseCode(404);
            }
            boolean active = Boolean.TRUE.equals(redis.hasKey("session:" + parts[4] + ":" + parts[5]));
            return new MockResponse().setHeader("Content-Type", "application/json")
                    .setBody("{\"version\":1,\"active\":" + active + "}");
        } catch (RuntimeException unavailable) {
            return new MockResponse().setResponseCode(503);
        }
    }
}
