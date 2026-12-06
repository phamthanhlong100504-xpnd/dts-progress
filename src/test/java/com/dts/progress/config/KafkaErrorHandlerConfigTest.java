package com.dts.progress.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;

class KafkaErrorHandlerConfigTest {

    @Test
    @SuppressWarnings("unchecked")
    void userEventListenerFactoryConfiguresBoundedErrorHandler() {
        KafkaConfig config = new KafkaConfig();
        ConsumerFactory<String, Object> consumerFactory = mock(ConsumerFactory.class);
        ObjectProvider<KafkaTemplate<Object, Object>> templateProvider = mock(ObjectProvider.class);

        ConcurrentKafkaListenerContainerFactory<String, Object> factory =
                config.kafkaListenerContainerFactory(consumerFactory, templateProvider);

        CommonErrorHandler errorHandler = (CommonErrorHandler) ReflectionTestUtils.getField(factory, "commonErrorHandler");
        assertNotNull(errorHandler);
        assertInstanceOf(DefaultErrorHandler.class, errorHandler);
    }
}
