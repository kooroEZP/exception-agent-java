package com.troubleshoot.agent.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import redis.clients.jedis.JedisPooled;
import redis.clients.jedis.Connection;
import org.apache.commons.pool2.impl.GenericObjectPoolConfig;

/**
 * Redis Stack连接池配置（Jedis客户端）
 *
 * <p>设计说明：
 * 项目中Redis承载三种职责，分别使用不同的客户端：
 * <ol>
 *   <li>向量检索（Jedis）— 需要直接执行FT.CREATE/FT.SEARCH等RediSearch模块命令，
 *       Lettuce不支持这些模块级命令</li>
 *   <li>会话缓存（Lettuce via Spring RedisTemplate）— Spring生态原生支持，异步性能好</li>
 *   <li>接口限流（Lettuce via Spring RedisTemplate + Lua脚本）— 利用Spring的脚本执行抽象</li>
 * </ol>
 * 本配置类专门负责Jedis连接池，用于向量检索场景。
 * </p>
 *
 * <p>连接池参数说明：
 * <ul>
 *   <li>maxTotal=8 — 向量检索并发不高，8个连接足够（避免与Lettuce抢占Redis连接）</li>
 *   <li>maxIdle=4 — 空闲连接保持4个，平衡内存占用和连接获取速度</li>
 *   <li>testOnBorrow=true — 每次借用连接前验证可用性，防止网络闪断导致查询失败</li>
 * </ul>
 * </p>
 */
@Slf4j
@Configuration
public class RedisStackConfig {

    @Value("${redis.stack.host}")
    private String host;

    @Value("${redis.stack.port}")
    private int port;

    @Value("${redis.stack.password:}")
    private String password;

    /**
     * Jedis连接池Bean
     *
     * <p>使用连接池而非单连接，原因：
     * <ul>
     *   <li>Jedis本身非线程安全，连接池保证每个线程获取独立连接</li>
     *   <li>连接复用减少TCP握手开销</li>
     *   <li>池化管理便于监控连接使用情况</li>
     * </ul>
     * </p>
     */
    @Bean
    public JedisPooled jedisPooled() {
        GenericObjectPoolConfig<Connection> poolConfig = new GenericObjectPoolConfig<>();
        // 最大连接数：向量检索并发较低，控制连接数避免资源浪费
        poolConfig.setMaxTotal(8);
        // 最大空闲连接：保持一定量热连接，减少首次请求延迟
        poolConfig.setMaxIdle(4);
        // 最小空闲连接：保证基本的连接可用性
        poolConfig.setMinIdle(1);
        // 借用连接时检测可用性，牺牲微小性能换取可靠性
        poolConfig.setTestOnBorrow(true);
        // 归还连接时检测，防止坏连接留在池中
        poolConfig.setTestOnReturn(true);
        // 空闲时检测，及时清理不可用连接
        poolConfig.setTestWhileIdle(true);
        // 连接耗尽时阻塞等待，而非直接抛异常
        poolConfig.setBlockWhenExhausted(true);
        // 最大等待时间5秒
        poolConfig.setMaxWaitMillis(5000);

        // 密码为空字符串时传null，Jedis对null密码会跳过AUTH命令
        String actualPassword = (password == null || password.isBlank()) ? null : password;

        log.info("初始化JedisPooled: host={}, port={}, maxTotal=8, maxIdle=4", host, port);
        return new JedisPooled(poolConfig, host, port, 5000, null, actualPassword);
    }
}
