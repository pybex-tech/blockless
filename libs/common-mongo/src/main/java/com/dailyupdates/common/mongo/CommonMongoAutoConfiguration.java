package com.dailyupdates.common.mongo;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import com.mongodb.ReadConcern;
import com.mongodb.TransactionOptions;
import com.mongodb.WriteConcern;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration;
import org.springframework.boot.mongodb.autoconfigure.MongoClientSettingsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.core.convert.converter.Converter;
import org.springframework.data.convert.ReadingConverter;
import org.springframework.data.convert.WritingConverter;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.MongoTransactionManager;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;

@AutoConfiguration(before = DataMongoAutoConfiguration.class)
public class CommonMongoAutoConfiguration {

    /** Without this bean Spring runs transactional code with no transaction and no warning. */
    @Bean
    MongoTransactionManager mongoTransactionManager(MongoDatabaseFactory factory) {
        return new MongoTransactionManager(factory, TransactionOptions.builder()
                .readConcern(ReadConcern.SNAPSHOT)
                .writeConcern(WriteConcern.MAJORITY)
                .build());
    }

    @Bean
    MongoTransactions mongoTransactions(MongoTransactionManager manager) {
        return new MongoTransactions(manager);
    }

    @Bean
    MongoClientSettingsBuilderCustomizer majorityWrites() {
        return settings -> settings.writeConcern(WriteConcern.MAJORITY);
    }

    @Bean
    CollectionSetup collectionSetup(MongoTemplate mongo) {
        return new CollectionSetup(mongo);
    }

    /** Dates are stored as ISO text. The default would shift them by the server's time zone. */
    @Bean
    @ConditionalOnMissingBean
    MongoCustomConversions mongoCustomConversions() {
        return new MongoCustomConversions(List.of(
                DateToText.INSTANCE, TextToDate.INSTANCE, TimeToText.INSTANCE, TextToTime.INSTANCE));
    }

    @WritingConverter
    enum DateToText implements Converter<LocalDate, String> {
        INSTANCE;
        @Override public String convert(LocalDate date) { return date.toString(); }
    }

    @ReadingConverter
    enum TextToDate implements Converter<String, LocalDate> {
        INSTANCE;
        @Override public LocalDate convert(String text) { return LocalDate.parse(text); }
    }

    @WritingConverter
    enum TimeToText implements Converter<LocalTime, String> {
        INSTANCE;
        @Override public String convert(LocalTime time) { return time.toString(); }
    }

    @ReadingConverter
    enum TextToTime implements Converter<String, LocalTime> {
        INSTANCE;
        @Override public LocalTime convert(String text) { return LocalTime.parse(text); }
    }
}
