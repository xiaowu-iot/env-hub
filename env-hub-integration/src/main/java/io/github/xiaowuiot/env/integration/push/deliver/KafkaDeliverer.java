package io.github.xiaowuiot.env.integration.push.deliver;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.integration.push.PushMessage;
import io.github.xiaowuiot.env.integration.push.PushTargetConfig;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.serialization.StringSerializer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Kafka 投递：消息键 = MN，同一台数采仪落在同一分区、分区内有序。
 * <p>
 * 一批消息先全部 send（生产者内部会攒批、压缩），再按顺序等结果；第一条失败的位置之前算成功，之后的整体重试。
 * 生产者开了幂等（{@code enable.idempotence}），重试不会在分区里产生重复。
 */
@Slf4j
public final class KafkaDeliverer implements Deliverer {

    private final PushTargetConfig.Kafka config;
    private final Supplier<Producer<String, String>> factory;
    private Producer<String, String> producer;

    public KafkaDeliverer(PushTargetConfig.Kafka config, Supplier<Producer<String, String>> factory) {
        this.config = config;
        this.factory = factory;
    }

    @Override
    public int maxBatch() {
        return 200;
    }

    @Override
    public Result deliver(List<PushMessage> batch) {
        long start = System.nanoTime();
        int done = 0;
        try {
            if (producer == null) {
                producer = factory.get();
            }
            List<Future<RecordMetadata>> futures = new ArrayList<>(batch.size());
            for (PushMessage m : batch) {
                futures.add(producer.send(new ProducerRecord<>(config.topic(), m.mn(), m.payload())));
            }
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(config.timeoutMs());
            for (Future<RecordMetadata> f : futures) {
                f.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                done++;
            }
            return Result.success(done, Duration.ofNanos(System.nanoTime() - start));
        } catch (ExecutionException e) {
            return Result.failure(done, Messages.get("push.deliver.kafkaFailed", String.valueOf(e.getCause())), true, Duration.ofNanos(System.nanoTime() - start));
        } catch (TimeoutException e) {
            return Result.failure(done, Messages.get("push.deliver.kafkaTimeout", String.valueOf(config.timeoutMs())), true,
                    Duration.ofNanos(System.nanoTime() - start));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.failure(done, Messages.get("push.deliver.interrupted"), true, Duration.ofNanos(System.nanoTime() - start));
        } catch (BizException e) {
            // 地址被出站规则拒绝：配置问题，重试没有意义
            closeProducer();
            return Result.failure(done, e.getMessage(), false, Duration.ofNanos(System.nanoTime() - start));
        } catch (RuntimeException e) {
            // 拿元数据超时（max.block.ms）、序列化失败等在 send 时同步抛出；生产者重建一次
            closeProducer();
            return Result.failure(done, Messages.get("push.deliver.kafkaFailed", String.valueOf(e)), true, Duration.ofNanos(System.nanoTime() - start));
        }
    }

    /** 生产环境的生产者：超时都收紧到目标的超时内，broker 挂了不会把投递线程卡住很久。 */
    public static Producer<String, String> newProducer(PushTargetConfig.Kafka config, String clientId) {
        int timeout = config.timeoutMs();
        Properties p = new Properties();
        p.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, config.bootstrapServers());
        p.put(ProducerConfig.CLIENT_ID_CONFIG, clientId);
        p.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        p.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        p.put(ProducerConfig.ACKS_CONFIG, "all");
        p.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true");
        p.put(ProducerConfig.LINGER_MS_CONFIG, "5");
        p.put(ProducerConfig.COMPRESSION_TYPE_CONFIG, "lz4");
        p.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, String.valueOf(timeout));
        p.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, String.valueOf(timeout));
        // delivery.timeout.ms 必须 >= linger.ms + request.timeout.ms
        p.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, String.valueOf(timeout + 1000));
        p.putAll(config.properties());
        return new KafkaProducer<>(p);
    }

    private void closeProducer() {
        if (producer != null) {
            try {
                producer.close(Duration.ofSeconds(2));
            } catch (RuntimeException e) {
                log.debug("关闭 Kafka 生产者出错", e);
            }
            producer = null;
        }
    }

    @Override
    public void close() {
        closeProducer();
    }
}
