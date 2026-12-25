package com.dailyupdates.common.web;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.springframework.data.mongodb.core.query.Criteria;

/** Marks a place in a list sorted by one text field and then by ID. */
public record Cursor(String sortValue, String id) {

    private static final char SEPARATOR = '\u0000';

    public String encode() {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((sortValue + SEPARATOR + id).getBytes(StandardCharsets.UTF_8));
    }

    public static Cursor decode(String text) {
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8);
            int split = decoded.lastIndexOf(SEPARATOR);
            return new Cursor(decoded.substring(0, split), decoded.substring(split + 1));
        } catch (RuntimeException e) {
            throw ApiException.invalid("INVALID_CURSOR", "The cursor is not valid");
        }
    }

    public Criteria after(String sortField) {
        return new Criteria().orOperator(
                Criteria.where(sortField).gt(sortValue),
                Criteria.where(sortField).is(sortValue).and("_id").gt(id));
    }

    /** For lists sorted by ID alone, which is the order things were created in. */
    public static Cursor byId(String id) {
        return new Cursor("", id);
    }

    /** For lists with the newest first. */
    public Criteria before(String sortField) {
        return new Criteria().orOperator(
                Criteria.where(sortField).lt(sortValue),
                Criteria.where(sortField).is(sortValue).and("_id").lt(id));
    }
}
