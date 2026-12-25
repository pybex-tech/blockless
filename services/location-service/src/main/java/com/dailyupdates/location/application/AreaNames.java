package com.dailyupdates.location.application;

import java.util.Optional;

/** Turns coordinates into a name people recognise. */
public interface AreaNames {

    /** @param area such as Shivajinagar. The city itself if nothing smaller is known
     *  @param city such as Pune, may be null */
    record Area(String area, String city) {
    }

    /** Empty if there is no name, or the provider doesn't answer. Never fails. */
    Optional<Area> find(double lat, double lng);
}
