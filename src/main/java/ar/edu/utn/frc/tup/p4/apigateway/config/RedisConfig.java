package ar.edu.utn.frc.tup.p4.apigateway.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.ReactiveRedisConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.StringRedisSerializer;

/**
 * Configures reactive Redis access with explicit UTF-8 string serialization.
 * Redis connection and pool settings remain externally configured under
 * {@code spring.data.redis.*}.
 */
// Boot auto-configures the ReactiveStringRedisTemplate; pinning the
// serializer here is deliberate. The default is the same StringRedisSerializer
// today, but relying on it is fragile across versions, and this is the single
// place that makes the key name visible: the gateway reads `session:{userId}`.
@Configuration
public class RedisConfig {

    /**
     * Creates the reactive template used for string keys and values.
     *
     * @param cf reactive Redis connection factory
     * @return template configured with UTF-8 string serialization
     */
    @Bean
    public ReactiveStringRedisTemplate reactiveStringRedisTemplate(ReactiveRedisConnectionFactory cf) {
        return new ReactiveStringRedisTemplate(cf, context().build());
    }

    private RedisSerializationContext.RedisSerializationContextBuilder<String, String> context() {
        return RedisSerializationContext.<String, String>newSerializationContext(
                StringRedisSerializer.UTF_8);
    }
}
