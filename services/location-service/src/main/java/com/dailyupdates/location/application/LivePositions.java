package com.dailyupdates.location.application;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.dailyupdates.location.application.AreaNames.Area;
import com.dailyupdates.location.domain.Position;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Where people are now, in Redis. Entries disappear by themselves when work ends.
 * Whether one may be shown is decided by the reader, from what the person chose.
 */
@Component
class LivePositions {

    /** Google allows keeping a name only with the position it was looked up for, so names are never shared between people. */
    private record NamedArea(Instant recordedAt, Area area) {
    }

    private final StringRedisTemplate redis;
    private final JsonMapper json;

    LivePositions(StringRedisTemplate redis, JsonMapper json) {
        this.redis = redis;
        this.json = json;
    }

    void save(Position position, Duration lifetime) {
        redis.opsForValue().set(positionKey(position.personId()), json.writeValueAsString(position), lifetime);
    }

    void remove(String personId) {
        redis.delete(List.of(positionKey(personId), areaKey(personId)));
    }

    Map<String, Position> find(Collection<String> personIds) {
        if (personIds.isEmpty()) {
            return Map.of();
        }
        return redis.opsForValue().multiGet(personIds.stream().map(LivePositions::positionKey).toList()).stream()
                .filter(Objects::nonNull).map(value -> json.readValue(value, Position.class))
                .collect(Collectors.toMap(Position::personId, Function.identity()));
    }

    /** Names found earlier for exactly these positions, by person ID. */
    Map<String, Area> areas(Collection<Position> positions) {
        List<Position> wanted = List.copyOf(positions);
        List<String> saved = wanted.isEmpty() ? List.of()
                : redis.opsForValue().multiGet(wanted.stream().map(position -> areaKey(position.personId())).toList());
        Map<String, Area> areas = new HashMap<>();
        for (int i = 0; i < saved.size(); i++) {
            NamedArea named = saved.get(i) == null ? null : json.readValue(saved.get(i), NamedArea.class);
            if (named != null && named.recordedAt().equals(wanted.get(i).recordedAt())) {
                areas.put(wanted.get(i).personId(), named.area());
            }
        }
        return areas;
    }

    void saveArea(Position position, Area area, Duration lifetime) {
        redis.opsForValue().set(areaKey(position.personId()), json.writeValueAsString(new NamedArea(position.recordedAt(), area)), lifetime);
    }

    private static String positionKey(String personId) {
        return "location:live:" + personId;
    }

    private static String areaKey(String personId) {
        return "location:area:" + personId;
    }
}
