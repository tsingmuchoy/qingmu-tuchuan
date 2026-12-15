package com.qingmu.tuchuan;

/** Immutable snapshot of everything the editor lets the user change for a given photo. */
final class ExportSettings {
    final int frame, filter, strength, quality;

    ExportSettings(int frame, int filter, int strength, int quality) {
        this.frame = frame;
        this.filter = filter;
        this.strength = filter < 0 ? 0 : strength;
        this.quality = quality;
    }

    boolean matches(ExportSettings other) {
        return other != null && frame == other.frame && filter == other.filter
                && strength == other.strength && quality == other.quality;
    }
}
