package dev.pluglabs.w.doctor.model;

import com.google.gson.annotations.SerializedName;

/** Compatibility verdict, ordered most urgent first. */
public enum Compat {
    BROKEN("BROKEN"),
    ERROR("ERROR"),
    CHECK("CHECK"),
    @SerializedName("LIKELY OK") LIKELY_OK("LIKELY OK"),
    @SerializedName("N/A") NA("N/A");

    private final String label;

    Compat(String label) {
        this.label = label;
    }

    @Override
    public String toString() {
        return label;
    }
}
