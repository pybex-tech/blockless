package com.dailyupdates.location.domain;

import java.time.Instant;

import org.springframework.data.mongodb.core.mapping.Document;

/** One entry in the location history, a time series collection. */
@Document("positions")
public record Position(String personId, double lat, double lng, Double accuracyMetres, Instant recordedAt) {

    /** Keeps coordinates out of logs. */
    @Override
    public String toString() {
        return "Position[hidden]";
    }
}
