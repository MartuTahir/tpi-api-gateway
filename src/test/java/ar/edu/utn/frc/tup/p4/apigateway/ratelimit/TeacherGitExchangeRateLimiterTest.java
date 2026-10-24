package ar.edu.utn.frc.tup.p4.apigateway.ratelimit;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.TeacherGitExchangeRateLimitProperties;
import ar.edu.utn.frc.tup.p4.apigateway.ratelimit.impl.RedisTeacherGitExchangeRateLimiter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import reactor.core.publisher.Flux;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

class TeacherGitExchangeRateLimiterTest {
    @ParameterizedTest
    @ValueSource(strings = {"garbage", "2:1000", "1:10", "0:0", "0:-1", "0:abc"})
    void malformed_redis_decisions_fail_closed(String reply) {
        assertUnavailable(Flux.just(reply));
    }

    @Test
    void empty_error_and_timeout_fail_closed() {
        assertUnavailable(Flux.empty());
        assertUnavailable(Flux.error(new IllegalStateException("Redis unavailable")));
        assertUnavailable(Flux.never());
    }

    @Test
    void sub_millisecond_window_is_rejected() {
        assertThatThrownBy(() -> new TeacherGitExchangeRateLimitProperties(1, 1,
                Duration.ofNanos(1), Duration.ofSeconds(1), Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void assertUnavailable(Flux<String> reply) {
        ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
        doReturn(reply).when(redis).execute(any(), anyList(), anyList());
        var properties = new TeacherGitExchangeRateLimitProperties(10, 100,
                Duration.ofMinutes(1), Duration.ofMillis(20), Duration.ofSeconds(5));
        var decision = new RedisTeacherGitExchangeRateLimiter(redis, properties).acquire("verified-source").block();
        assertThat(decision.outcome()).isEqualTo(RedisTeacherGitExchangeRateLimiter.Outcome.UNAVAILABLE);
        assertThat(decision.retryAfter()).isEqualTo(Duration.ofSeconds(5));
    }
}
