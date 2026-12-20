package de.noizycologne.backend.instagram;

import org.jspecify.annotations.Nullable;

/** Durch Meta bestätigte Medien-ID; der Link wird separat gelesen und kann fehlen. */
public record PublishResult(String mediaId, @Nullable String permalink) {
}
