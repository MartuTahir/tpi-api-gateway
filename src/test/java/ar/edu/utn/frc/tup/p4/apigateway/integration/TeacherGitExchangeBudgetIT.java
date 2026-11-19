package ar.edu.utn.frc.tup.p4.apigateway.integration;

import ar.edu.utn.frc.tup.p4.apigateway.config.properties.TeacherGitExchangeRateLimitProperties;
import ar.edu.utn.frc.tup.p4.apigateway.ratelimit.impl.RedisTeacherGitExchangeRateLimiter;
import ar.edu.utn.frc.tup.p4.apigateway.support.AbstractGatewayTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static ar.edu.utn.frc.tup.p4.apigateway.ratelimit.impl.RedisTeacherGitExchangeRateLimiter.Outcome.ALLOWED;
import static ar.edu.utn.frc.tup.p4.apigateway.ratelimit.impl.RedisTeacherGitExchangeRateLimiter.Outcome.LIMITED;

class TeacherGitExchangeBudgetIT extends AbstractGatewayTest {
    @Autowired
    ReactiveStringRedisTemplate redis;

    @BeforeEach
    void clearTeacherBudget() {
        redis.keys("gateway:teacher-git:exchange:*").collectList()
                .flatMap(keys -> keys.isEmpty() ? Mono.just(0L) : redis.delete(Flux.fromIterable(keys))).block();
    }

    @Test
    void replicas_share_source_and_global_budgets_and_expiration() {
        var properties = new TeacherGitExchangeRateLimitProperties(2, 3,
                Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(1));
        var first = new RedisTeacherGitExchangeRateLimiter(redis, properties);
        var second = new RedisTeacherGitExchangeRateLimiter(redis, properties);
        assertThat(first.acquire("source-a").block().outcome()).isEqualTo(ALLOWED);
        assertThat(second.acquire("source-a").block().outcome()).isEqualTo(ALLOWED);
        assertThat(first.acquire("source-a").block().outcome()).isEqualTo(LIMITED);
        assertThat(second.acquire("source-b").block().outcome()).isEqualTo(ALLOWED);
        var rejected = first.acquire("source-c").block();
        assertThat(rejected.outcome()).isEqualTo(LIMITED);
        assertThat(rejected.retryAfter()).isPositive();
        Mono.delay(Duration.ofMillis(1100)).block();
        assertThat(second.acquire("source-a").block().outcome()).isEqualTo(ALLOWED);
    }

    @Test
    void allowlisted_teacher_git_without_a_service_instance_returns_503() {
        client.get().uri("/api/practical-challenge/challenges/"
                + "11111111-1111-4111-8111-111111111111/git-local/repository.git/info/refs?service=git-upload-pack")
                .header("Authorization", "Basic opaque-device-credential")
                .exchange().expectStatus().isEqualTo(503).expectHeader().exists("Retry-After");
    }

    @Test
    void concurrent_replicas_cannot_overspend_the_global_budget() {
        var properties = new TeacherGitExchangeRateLimitProperties(20, 5,
                Duration.ofMinutes(1), Duration.ofSeconds(2), Duration.ofSeconds(1));
        var first = new RedisTeacherGitExchangeRateLimiter(redis, properties);
        var second = new RedisTeacherGitExchangeRateLimiter(redis, properties);
        var decisions = Flux.range(0, 30).flatMap(index -> (index % 2 == 0 ? first : second)
                .acquire("source-" + index)).collectList().block();
        assertThat(decisions.stream().filter(result -> result.outcome() == ALLOWED).count()).isEqualTo(5);
        assertThat(decisions.stream().filter(result -> result.outcome() == LIMITED).count()).isEqualTo(25);
    }
}
