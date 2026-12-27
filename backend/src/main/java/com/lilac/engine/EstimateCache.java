package com.lilac.engine;

import cn.hutool.json.JSONUtil;
import com.lilac.config.RedisKeys;
import com.lilac.domain.vo.EstimateBatchVO;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

/**
 * 预估结果缓存，供页面与邮件共用同一份当日结果，并带出数据日期
 */
@Slf4j
@Component
public class EstimateCache {

    private static final String VERSION_KEY = "fund:estimate:version";

    @Resource
    private RedissonClient redissonClient;

    @Value("${fund.estimate.cache-ttl-seconds:1800}")
    private long ttlSeconds;

    /**
     * 写入当日预估结果，Redis 不可用时只告警不阻断
     *
     * @param result    预估总览
     * @param tradeDate 数据日期
     */
    public void save(EstimateBatchVO result, LocalDate tradeDate, String version) {
        if (result == null || tradeDate == null || version == null) {
            return;
        }
        try {
            bucket(version, tradeDate).set(JSONUtil.toJsonStr(result), Duration.ofSeconds(ttlSeconds));
        } catch (RuntimeException e) {
            // 缓存只是省一次重算，写失败不能让预估本身失败
            log.warn("预估缓存写入失败 {}：{}", tradeDate, e.getMessage());
        }
    }

    /**
     * 读取指定数据日期的预估结果
     *
     * @param tradeDate 数据日期
     * @return 预估总览，无缓存或 Redis 不可用时为空
     */
    public Optional<EstimateBatchVO> read(LocalDate tradeDate, String version) {
        if (tradeDate == null || version == null) {
            return Optional.empty();
        }
        try {
            String json = bucket(version, tradeDate).get();
            return json == null ? Optional.empty() : Optional.of(JSONUtil.toBean(json, EstimateBatchVO.class));
        } catch (RuntimeException e) {
            log.warn("预估缓存读取失败 {}：{}", tradeDate, e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 清掉指定日期的缓存，供强制刷新使用
     *
     * @param tradeDate 数据日期
     */
    public void evict(LocalDate tradeDate) {
        advanceVersion();
    }

    /**
     * 取当前缓存版本，缺失时生成随机版本，Redis 不可用返回 null
     *
     * @return 当前版本，无法可靠读取时返回 null
     */
    public String currentVersion() {
        try {
            RBucket<String> versionBucket = redissonClient.getBucket(VERSION_KEY, StringCodec.INSTANCE);
            String existing = versionBucket.get();
            if (existing != null && !existing.isBlank()) {
                return existing;
            }
            String created = UUID.randomUUID().toString();
            if (versionBucket.setIfAbsent(created, Duration.ofDays(1))) {
                return created;
            }
            String raced = versionBucket.get();
            return raced == null || raced.isBlank() ? null : raced;
        } catch (RuntimeException e) {
            log.warn("预估缓存版本读取失败，本次绕过缓存：{}", e.getMessage());
            return null;
        }
    }

    /**
     * 推进缓存版本，让写入前取得的旧版本键自然淘汰；失败时兜底删除全量缓存
     */
    public void advanceVersion() {
        try {
            redissonClient.getBucket(VERSION_KEY, StringCodec.INSTANCE).set(UUID.randomUUID().toString());
        } catch (RuntimeException e) {
            log.warn("预估缓存版本推进失败，尝试清理旧缓存：{}", e.getMessage());
            evictAll();
        }
    }

    /**
     * 清掉全部日期的全量预估缓存，供持仓或预估参数提交后调用
     */
    public void evictAll() {
        try {
            redissonClient.getKeys().deleteByPattern(RedisKeys.ESTIMATE_FULL + "*");
        } catch (RuntimeException e) {
            // 缓存失效只影响新鲜度，清理失败不能反过来阻断持仓写入
            log.warn("预估缓存全量清理失败：{}", e.getMessage());
        }
    }

    /**
     * 取指定日期的缓存桶，key 按日期区分，跨日不串数据
     *
     * @param tradeDate 数据日期
     * @return 缓存桶
     */
    private RBucket<String> bucket(String version, LocalDate tradeDate) {
        return redissonClient.getBucket(RedisKeys.estimateKey(version, tradeDate.toString()), StringCodec.INSTANCE);
    }
}
