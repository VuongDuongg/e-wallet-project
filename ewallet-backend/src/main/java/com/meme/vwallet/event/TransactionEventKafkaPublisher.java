package com.meme.vwallet.event;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.ObjectMapper;

/**
 * Bộ phát sự kiện giao dịch sang Kafka bất đồng bộ SAU KHI DB đã commit thành công (AFTER_COMMIT).
 * Mọi ngoại lệ kết nối Kafka đều được bắt và ghi log để sự cố broker không làm ảnh hưởng giao dịch tài chính.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TransactionEventKafkaPublisher {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    @Value("${vwallet.kafka.topics.transaction-completed:vwallet.transaction.completed}")
    private String topic = "vwallet.transaction.completed";

    // Dùng AFTER_COMMIT + @Async để tách hoàn toàn độ trễ mạng Kafka khỏi giao dịch tiền tệ đã chốt trong DB
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onTransactionCompleted(TransactionCompletedEvent event) {
        if (event == null) {
            return;
        }
        try {
            String key = event.getTransactionId() != null
                    ? event.getTransactionId().toString()
                    : event.getEventId();
            String payloadJson = objectMapper.writeValueAsString(event);
            var future = kafkaTemplate.send(topic, key, payloadJson);
            if (future != null) {
                future.whenComplete((result, ex) -> {
                    if (ex != null) {
                        log.error("Failed to publish TransactionCompletedEvent txId={} to topic={}",
                                event.getTransactionId(), topic, ex);
                    }
                });
            }
        } catch (Exception ex) {
            log.error("Error publishing TransactionCompletedEvent txId={} to topic={}",
                    event.getTransactionId(), topic, ex);
        }
    }
}
