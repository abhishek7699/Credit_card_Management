package com.creditcard.booking.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

/** One picture of a room: a path to an illustration bundled with the frontend, and its alt text. */
@Embeddable
public class RoomPhoto {

    @Column(name = "url", nullable = false, length = 200)
    private String url;

    @Column(name = "alt", nullable = false, length = 200)
    private String alt;

    public RoomPhoto() {}

    public RoomPhoto(String url, String alt) {
        this.url = url;
        this.alt = alt;
    }

    public String getUrl() { return url; }
    public String getAlt() { return alt; }
}
